"""Unit & HTTP integration tests for Kipinä's private Parakeet/Kokoro voice sidecar."""
from __future__ import annotations

import contextlib
import io
import json
import os
import threading
import unittest
import urllib.error
import urllib.request
import wave
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

import mlx_client
import pipecat_voice


def make_synthetic_wav(duration_ms: int = 100, rate: int = 16000) -> bytes:
    """Generate a valid mono 16-bit PCM WAV payload in memory."""
    frames = int(rate * duration_ms / 1000)
    buf = io.BytesIO()
    with wave.open(buf, "wb") as dst:
        dst.setnchannels(1)
        dst.setsampwidth(2)
        dst.setframerate(rate)
        dst.writeframes(b"\x01\x00" * frames)
    return buf.getvalue()


class _FakeMlxBroker(BaseHTTPRequestHandler):
    token = "test-private-broker-token-0123456789abcdef"
    expected_text = "parakeet private transcription ok"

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


class VoiceSidecarTest(unittest.TestCase):
    def setUp(self) -> None:
        self._old_env = dict(os.environ)
        self.broker = ThreadingHTTPServer(("127.0.0.1", 0), _FakeMlxBroker)
        self.broker_port = self.broker.server_address[1]
        self.broker_thread = threading.Thread(target=self.broker.serve_forever, daemon=True)
        self.broker_thread.start()

        os.environ["MLX_BROKER_URL"] = f"http://127.0.0.1:{self.broker_port}/v1"
        os.environ["MLX_BROKER_TOKEN"] = _FakeMlxBroker.token
        os.environ["KIPINA_STT_MODEL"] = "parakeet-tdt-0.6b-v3"
        os.environ["KIPINA_TTS_MODEL"] = "kokoro"
        os.environ["KIPINA_VOICE_SIDECAR_TOKEN"] = "internal-sidecar-secret"

        self.sidecar = pipecat_voice.create_server("127.0.0.1", 0)
        self.sidecar_port = self.sidecar.server_address[1]
        self.sidecar_thread = threading.Thread(target=self.sidecar.serve_forever, daemon=True)
        self.sidecar_thread.start()

    def tearDown(self) -> None:
        self.sidecar.shutdown()
        self.sidecar.server_close()
        self.broker.shutdown()
        self.broker.server_close()
        os.environ.clear()
        os.environ.update(self._old_env)

    def _post(self, path: str, body: bytes, content_type: str, token: str | None = "internal-sidecar-secret") -> tuple[int, bytes, str]:
        headers = {"Content-Type": content_type}
        if token is not None:
            headers["X-Voice-Sidecar-Token"] = token
        req = urllib.request.Request(
            f"http://127.0.0.1:{self.sidecar_port}{path}",
            data=body,
            headers=headers,
            method="POST",
        )
        try:
            with urllib.request.urlopen(req, timeout=10) as resp:
                return resp.status, resp.read(), resp.headers.get("Content-Type", "")
        except urllib.error.HTTPError as exc:
            return exc.code, exc.read(), exc.headers.get("Content-Type", "")

    def test_parakeet_transcribe_raw_wav_and_no_logging(self) -> None:
        wav = make_synthetic_wav()
        stdout_buf, stderr_buf = io.StringIO(), io.StringIO()
        with contextlib.redirect_stdout(stdout_buf), contextlib.redirect_stderr(stderr_buf):
            status, body, _ = self._post("/api/transcribe", wav, "audio/wav")
        self.assertEqual(status, 200)
        data = json.loads(body.decode("utf-8"))
        self.assertEqual(data["text"], _FakeMlxBroker.expected_text)
        self.assertEqual(data["provider"], "parakeet")
        self.assertNotIn(_FakeMlxBroker.expected_text, stdout_buf.getvalue())
        self.assertNotIn(_FakeMlxBroker.expected_text, stderr_buf.getvalue())

    def test_sidecar_denies_unauthorized_caller(self) -> None:
        status, _, _ = self._post("/api/transcribe", make_synthetic_wav(), "audio/wav", token=None)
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


if __name__ == "__main__":
    unittest.main()
