"""Unit & HTTP integration tests for Kipinä's private Parakeet/Kokoro + VoxLock/RNNoise sidecar."""
from __future__ import annotations

import contextlib
import io
import json
import os
import tempfile
import threading
import unittest
import urllib.error
import urllib.request
import wave
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

import audio_filter
import fetch_voxlock_model
import mlx_client
import pipecat_voice
import turn_stream


def make_synthetic_wav(duration_ms: int = 100, rate: int = 16000, amp: int = 1000) -> bytes:
    """Generate a valid mono 16-bit PCM WAV payload in memory."""
    frames = int(rate * duration_ms / 1000)
    sample = int(amp).to_bytes(2, byteorder="little", signed=True)
    buf = io.BytesIO()
    with wave.open(buf, "wb") as dst:
        dst.setnchannels(1)
        dst.setsampwidth(2)
        dst.setframerate(rate)
        dst.writeframes(sample * frames)
    return buf.getvalue()


def _create_voxlock_fixture(root: Path, sample_duration_ms: int = 3200) -> tuple[Path, Path]:
    model_dir = root / "models"
    model_dir.mkdir(parents=True, exist_ok=True)
    (model_dir / "enroll.onnx").write_bytes(b"fake-enroll-onnx")
    (model_dir / "chunk_int8.onnx").write_bytes(b"fake-chunk-onnx")
    (model_dir / "provenance.json").write_text(json.dumps({"revision": "pinned"}), encoding="utf-8")
    sample_path = root / "owner-sample.wav"
    sample_path.write_bytes(make_synthetic_wav(duration_ms=sample_duration_ms))
    return model_dir, sample_path


class _FakeMlxBroker(BaseHTTPRequestHandler):
    token = "test-private-broker-token-0123456789abcdef"
    expected_text = "parakeet private transcription ok"
    calls = 0

    def log_message(self, format: str, *args: object) -> None:  # noqa: A002
        return None

    def _authorized(self) -> bool:
        return self.headers.get("Authorization") == f"Bearer {self.token}"

    def do_POST(self) -> None:  # noqa: N802
        length = int(self.headers.get("Content-Length", "0"))
        _body = self.rfile.read(length)
        if not self._authorized():
            self.send_response(401)
            self.end_headers()
            return
        _FakeMlxBroker.calls += 1
        if self.path == "/v1/audio/transcriptions":
            out = json.dumps({"text": self.expected_text}).encode("utf-8")
            self.send_response(200)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(out)))
            self.end_headers()
            self.wfile.write(out)
        elif self.path == "/v1/audio/speech":
            pcm = b"\x02\x00" * 2400
            self.send_response(200)
            self.send_header("Content-Type", "application/octet-stream")
            self.send_header("Content-Length", str(len(pcm)))
            self.end_headers()
            self.wfile.write(pcm)
        else:
            self.send_response(404)
            self.end_headers()


EXPECTED_TEXT = _FakeMlxBroker.expected_text


def runtime_cfg() -> dict[str, object]:
    """Return active sidecar runtime config for streaming tests."""
    return pipecat_voice.runtime_config()


class SidecarTestBase(unittest.TestCase):
    def setUp(self) -> None:
        self._old_env = dict(os.environ)
        self._tmp = tempfile.TemporaryDirectory()
        self.tmp_root = Path(self._tmp.name)
        self.model_dir, self.sample_path = _create_voxlock_fixture(self.tmp_root)
        _FakeMlxBroker.calls = 0
        self.filter_invocations: list[str] = []

        def _fake_runner(name: str):
            def _run(wav: bytes) -> tuple[bytes, dict[str, object]]:
                self.filter_invocations.append(name)
                return wav, {"suppressionDb": 6.5, "droppedChunks": 0}
            return _run

        audio_filter.register_filter_runner("voxlock", _fake_runner("voxlock"))
        audio_filter.register_filter_runner("rnnoise", _fake_runner("rnnoise"))

        self.broker = ThreadingHTTPServer(("127.0.0.1", 0), _FakeMlxBroker)
        self.broker_port = self.broker.server_address[1]
        self.broker_thread = threading.Thread(target=self.broker.serve_forever, daemon=True)
        self.broker_thread.start()

        os.environ["MLX_BROKER_URL"] = f"http://127.0.0.1:{self.broker_port}/v1"
        os.environ["MLX_BROKER_TOKEN"] = _FakeMlxBroker.token
        os.environ["KIPINA_STT_MODEL"] = "parakeet-tdt-0.6b-v3"
        os.environ["KIPINA_TTS_MODEL"] = "kokoro"
        os.environ["KIPINA_VOICE_SIDECAR_TOKEN"] = "internal-sidecar-secret"
        os.environ["VOICE_INPUT_FILTER"] = "voxlock"
        os.environ["VOXLOCK_MODEL_PATH"] = str(self.model_dir)
        os.environ["VOXLOCK_VOICE_SAMPLE_PATH"] = str(self.sample_path)

        self.sidecar = pipecat_voice.create_server("127.0.0.1", 0)
        self.sidecar_port = self.sidecar.server_address[1]
        self.sidecar_thread = threading.Thread(target=self.sidecar.serve_forever, daemon=True)
        self.sidecar_thread.start()

    def tearDown(self) -> None:
        turn_stream.reset_stream_hooks()
        audio_filter.reset_filter_runners()
        audio_filter.reset_cached_filters()
        self.sidecar.shutdown()
        self.sidecar.server_close()
        self.broker.shutdown()
        self.broker.server_close()
        self._tmp.cleanup()
        os.environ.clear()
        os.environ.update(self._old_env)

    def _get(self, path: str, token: str | None = "internal-sidecar-secret") -> tuple[int, bytes]:
        headers = {"X-Voice-Sidecar-Token": token} if token is not None else {}
        req = urllib.request.Request(
            f"http://127.0.0.1:{self.sidecar_port}{path}", headers=headers, method="GET"
        )
        try:
            with urllib.request.urlopen(req, timeout=10) as resp:
                return resp.status, resp.read()
        except urllib.error.HTTPError as exc:
            return exc.code, exc.read()


class VoiceSidecarTest(SidecarTestBase):

    def _post(
        self,
        path: str,
        body: bytes,
        content_type: str,
        headers: dict[str, str] | None = None,
    ) -> tuple[int, bytes, str]:
        merged = {"Content-Type": content_type, "X-Voice-Sidecar-Token": "internal-sidecar-secret"}
        if headers is not None:
            merged.update(headers)
        merged = {k: v for k, v in merged.items() if v is not None}
        req = urllib.request.Request(
            f"http://127.0.0.1:{self.sidecar_port}{path}",
            data=body,
            headers=merged,
            method="POST",
        )
        try:
            with urllib.request.urlopen(req, timeout=10) as resp:
                return resp.status, resp.read(), resp.headers.get("Content-Type", "")
        except urllib.error.HTTPError as exc:
            return exc.code, exc.read(), exc.headers.get("Content-Type", "")

    def test_features_exposes_readiness_without_leaking_paths(self) -> None:
        status_unauth, _ = self._get("/api/features", token=None)
        self.assertEqual(status_unauth, 401)
        status, body = self._get("/api/features")
        self.assertEqual(status, 200)
        text = body.decode("utf-8")
        data = json.loads(text)
        self.assertTrue(data["audioLocalOnly"])
        self.assertEqual(data["sttProvider"], "parakeet")
        self.assertFalse(data["whisperFallbackEnabled"])
        self.assertEqual(data["audioFilter"]["name"], "voxlock")
        self.assertTrue(data["audioFilter"]["ready"])
        self.assertEqual(data["audioFilter"]["supported"], ["voxlock", "rnnoise"])
        self.assertEqual(data["audioFilter"]["readiness"], {"voxlock": True, "rnnoise": True})
        self.assertEqual(data["audioFilter"]["reasons"], {})
        self.assertNotIn(str(self.tmp_root), text)
        self.assertNotIn("owner-sample.wav", text)

    def test_parakeet_transcribe_raw_wav_and_no_logging(self) -> None:
        wav = make_synthetic_wav()
        stdout_buf, stderr_buf = io.StringIO(), io.StringIO()
        with contextlib.redirect_stdout(stdout_buf), contextlib.redirect_stderr(stderr_buf):
            status, body, _ = self._post("/api/transcribe", wav, "audio/wav")
        self.assertEqual(status, 200)
        data = json.loads(body.decode("utf-8"))
        self.assertEqual(data["text"], _FakeMlxBroker.expected_text)
        self.assertEqual(data["provider"], "parakeet")
        self.assertEqual(data["inputFilter"], "voxlock")
        self.assertEqual(data["filterMetrics"]["suppressionDb"], 6.5)
        self.assertEqual(self.filter_invocations, ["voxlock"])
        self.assertNotIn(_FakeMlxBroker.expected_text, stdout_buf.getvalue())
        self.assertNotIn(_FakeMlxBroker.expected_text, stderr_buf.getvalue())

    def test_transcribe_routes_through_rnnoise_when_requested(self) -> None:
        status, body, _ = self._post(
            "/api/transcribe",
            make_synthetic_wav(),
            "audio/wav",
            {"X-Voice-Input-Filter": "rnnoise"},
        )
        self.assertEqual(status, 200)
        data = json.loads(body.decode("utf-8"))
        self.assertEqual(data["inputFilter"], "rnnoise")
        self.assertEqual(self.filter_invocations, ["rnnoise"])
        self.assertIn("latencyMs", data["filterMetrics"])

    def test_unsupported_filter_returns_400_without_calling_broker(self) -> None:
        status, body, _ = self._post(
            "/api/transcribe",
            make_synthetic_wav(),
            "audio/wav",
            {"X-Voice-Input-Filter": "bogus"},
        )
        self.assertEqual(status, 400)
        self.assertIn("not supported", json.loads(body.decode("utf-8"))["error"].lower())
        self.assertEqual(_FakeMlxBroker.calls, 0)

    def test_unready_voxlock_missing_sample_or_model_returns_503_no_bypass(self) -> None:
        os.environ["VOXLOCK_VOICE_SAMPLE_PATH"] = str(self.tmp_root / "missing.wav")
        s1, b1 = self._get("/api/features")
        self.assertEqual(s1, 200)
        feat = json.loads(b1.decode("utf-8"))["audioFilter"]
        self.assertFalse(feat["readiness"]["voxlock"])
        self.assertIn("enrollment sample", feat["reasons"]["voxlock"])
        self.assertNotIn(str(self.tmp_root), b1.decode("utf-8"))

        status, body, _ = self._post("/api/transcribe", make_synthetic_wav(), "audio/wav")
        self.assertEqual(status, 503)
        err = json.loads(body.decode("utf-8"))
        self.assertIn("not ready", err["error"].lower())
        self.assertIn("get /api/voice/features", err["error"].lower())
        self.assertIn("enrollment sample", err["reason"])
        self.assertEqual(err["readyAlternatives"], ["rnnoise"])
        self.assertEqual(err["offers"], ["StartVoiceSession", "ReadVoiceDiagnostics"])
        self.assertNotIn(str(self.tmp_root), body.decode("utf-8"))
        self.assertNotIn("missing.wav", body.decode("utf-8"))
        self.assertEqual(_FakeMlxBroker.calls, 0)

        short_sample = self.tmp_root / "short.wav"
        short_sample.write_bytes(make_synthetic_wav(duration_ms=1000))
        os.environ["VOXLOCK_VOICE_SAMPLE_PATH"] = str(short_sample)
        s_short, b_short, _ = self._post("/api/transcribe", make_synthetic_wav(), "audio/wav")
        self.assertEqual(s_short, 503)
        self.assertNotIn(str(self.tmp_root), b_short.decode("utf-8"))

        os.environ["VOXLOCK_VOICE_SAMPLE_PATH"] = str(self.sample_path)
        os.environ["VOXLOCK_MODEL_PATH"] = str(self.tmp_root / "no-models")
        s_model, b_model, _ = self._post("/api/transcribe", make_synthetic_wav(), "audio/wav")
        self.assertEqual(s_model, 503)
        model_err = json.loads(b_model.decode("utf-8"))
        self.assertIn("pinned filter model", model_err["reason"])
        self.assertNotIn(str(self.tmp_root), b_model.decode("utf-8"))
        self.assertEqual(_FakeMlxBroker.calls, 0)

    def test_offer_validates_filter_and_echoes_selected_filter(self) -> None:
        ok_status, ok_body, _ = self._post(
            "/api/offer",
            json.dumps({"sdp": "v=0\r\n", "voiceSessionId": "vs-1", "inputFilter": "rnnoise"}).encode("utf-8"),
            "application/json",
        )
        self.assertEqual(ok_status, 200)
        self.assertEqual(json.loads(ok_body.decode("utf-8"))["inputFilter"], "rnnoise")

        bad_status, _, _ = self._post(
            "/api/offer",
            json.dumps({"sdp": "v=0\r\n", "inputFilter": "invalid"}).encode("utf-8"),
            "application/json",
        )
        self.assertEqual(bad_status, 400)

        os.environ["VOXLOCK_VOICE_SAMPLE_PATH"] = str(self.tmp_root / "missing.wav")
        unready_status, unready_body, _ = self._post(
            "/api/offer",
            json.dumps({"sdp": "v=0\r\n", "inputFilter": "voxlock"}).encode("utf-8"),
            "application/json",
        )
        self.assertEqual(unready_status, 503)
        offer_err = json.loads(unready_body.decode("utf-8"))
        self.assertEqual(offer_err["readyAlternatives"], ["rnnoise"])
        self.assertEqual(offer_err["offers"], ["StartVoiceSession", "ReadVoiceDiagnostics"])
        self.assertNotIn(str(self.tmp_root), unready_body.decode("utf-8"))

    def test_sidecar_denies_unauthorized_caller(self) -> None:
        status, _, _ = self._post(
            "/api/transcribe",
            make_synthetic_wav(),
            "audio/wav",
            {"X-Voice-Sidecar-Token": ""},
        )
        self.assertEqual(status, 401)

    def test_stopped_broker_returns_503_without_whisper_fallback(self) -> None:
        self.broker.shutdown()
        self.broker.server_close()
        status, body, _ = self._post("/api/transcribe", make_synthetic_wav(), "audio/wav")
        self.assertEqual(status, 503)
        data = json.loads(body.decode("utf-8"))
        self.assertEqual(data["provider"], "parakeet")
        self.assertIn("unavailable", data["error"].lower())

    def test_kokoro_speech_returns_valid_wav(self) -> None:
        payload = json.dumps({"input": "Hello Kipina"}).encode("utf-8")
        status, body, content_type = self._post("/api/speech", payload, "application/json")
        self.assertEqual(status, 200)
        self.assertEqual(content_type, "audio/wav")
        self.assertTrue(body.startswith(b"RIFF"))
        with wave.open(io.BytesIO(body), "rb") as parsed:
            self.assertEqual(parsed.getframerate(), 24000)
            self.assertEqual(parsed.getnchannels(), 1)

    def test_rejects_public_broker_and_whisper_model(self) -> None:
        with self.assertRaises(mlx_client.VoiceClientError):
            mlx_client.validate_broker_url("https://api.openai.com/v1")
        with self.assertRaises(mlx_client.VoiceClientError):
            mlx_client.validate_broker_url("http://8.8.8.8:8787/v1")
        with self.assertRaises(mlx_client.VoiceClientError):
            mlx_client.validate_stt_model("whisper-large-v3")
        self.assertEqual(
            mlx_client.validate_broker_url("http://host.docker.internal:8787/v1"),
            "http://host.docker.internal:8787/v1",
        )

    def test_audio_filter_sha256_pins_and_runner_exception_fails_closed(self) -> None:
        self.assertEqual(
            fetch_voxlock_model.PINNED_FILES["enroll.onnx"],
            "86645cba23f207def0b31a6e74a615d3b7a813b4fdf957c53b3af2905ba2ffd3",
        )
        self.assertEqual(
            fetch_voxlock_model.PINNED_FILES["chunk_int8.onnx"],
            "f0d2b0aaf95affe8894ea008d0105be4f5f5354f7244835534c31b1a7dd4699a",
        )

        def _boom(_wav: bytes) -> tuple[bytes, dict[str, object]]:
            raise RuntimeError("boom")

        audio_filter.register_filter_runner("rnnoise", _boom)
        with self.assertRaises(mlx_client.VoiceClientError) as ctx:
            audio_filter.filter_wav_bytes(make_synthetic_wav(), "rnnoise")
        self.assertEqual(ctx.exception.status, 503)

    def test_missing_voxlock_package_reason_is_path_free(self) -> None:
        audio_filter.reset_filter_runners()
        info = audio_filter.audio_filter_readiness()
        self.assertFalse(info["readiness"]["voxlock"])
        self.assertEqual(info["reasons"]["voxlock"], "voxlock package unavailable")
        self.assertNotIn(str(self.tmp_root), json.dumps(info))

    def test_warm_voxlock_filter_cache_reuses_and_invalidates_on_sample_change(self) -> None:
        audio_filter.reset_filter_runners()
        audio_filter.reset_cached_filters()
        stats = {"created": 0, "started": 0, "stream_resets": 0, "stopped": 0}

        class _FakeVl:
            def stream(self, _emb: object = None) -> object:
                stats["stream_resets"] += 1
                return object()

        class _FakeVoxLockFilter:
            def __init__(self) -> None:
                self._vl = _FakeVl()
                self._emb = b"emb"
                self._stream = None

            async def start(self, _rate: int) -> None:
                stats["started"] += 1
                self._stream = object()

            async def filter(self, chunk: bytes) -> bytes:
                return chunk

            async def stop(self) -> None:
                stats["stopped"] += 1

        orig_importable = audio_filter._module_importable
        orig_create = audio_filter._create_voxlock_filter

        def _fake_create() -> _FakeVoxLockFilter:
            stats["created"] += 1
            return _FakeVoxLockFilter()

        audio_filter._module_importable = lambda name: name == "voxlock"
        audio_filter._create_voxlock_filter = _fake_create
        try:
            wav = make_synthetic_wav(duration_ms=160)
            audio_filter.filter_wav_bytes(wav, "voxlock")
            audio_filter.filter_wav_bytes(wav, "voxlock")
            self.assertEqual(stats["created"], 1)
            self.assertEqual(stats["started"], 1)
            self.assertEqual(stats["stream_resets"], 1)
            self.assertEqual(stats["stopped"], 0)

            self.sample_path.write_bytes(make_synthetic_wav(duration_ms=3400))
            audio_filter.filter_wav_bytes(wav, "voxlock")
            self.assertEqual(stats["created"], 2)
            self.assertEqual(stats["stopped"], 1)

            audio_filter.reset_cached_filters()
            self.assertEqual(stats["stopped"], 2)
        finally:
            audio_filter._module_importable = orig_importable
            audio_filter._create_voxlock_filter = orig_create


if __name__ == "__main__":
    unittest.main()
