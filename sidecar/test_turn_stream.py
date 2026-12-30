"""Async ASGI WebSocket /api/stream, SmartTurn v3, and barge-in sidecar tests."""
from __future__ import annotations

import asyncio
import contextlib
import io
import json
import os
import socket
import unittest
from collections import deque
from typing import Any

from wsproto import ConnectionType, WSConnection
from wsproto.events import (
    AcceptConnection,
    BytesMessage,
    CloseConnection,
    Message,
    Request as WsRequest,
    TextMessage,
)

import test_pipecat_voice
import turn_stream


def _pcm_frame(amp: int, size: int = 1024) -> bytes:
    sample = int(amp).to_bytes(2, "little", signed=True)
    return sample * (size // 2)


def _register_fake_vad_and_turn(speaking_threshold: int = 500) -> dict[str, int]:
    stats = {"analyze_eot": 0, "cleared": 0}

    class _FakeVad:
        async def analyze_audio(self, frame: bytes) -> str:
            amp = int.from_bytes(frame[:2], "little", signed=True)
            return "SPEAKING" if abs(amp) >= speaking_threshold else "QUIET"

    class _FakeSmartTurn:
        def append_audio(self, _frame: bytes, _is_speech: bool) -> str:
            return "INCOMPLETE"

        async def analyze_end_of_turn(self) -> tuple[str, dict[str, object]]:
            stats["analyze_eot"] += 1
            return "COMPLETE", {}

        def clear(self) -> None:
            stats["cleared"] += 1

    turn_stream.register_stream_hooks(
        vad_factory=lambda _stop_secs: _FakeVad(),
        smart_turn_factory=_FakeSmartTurn,
    )
    return stats


class _WsTestClient:
    """Thin wsproto client for verifying real Uvicorn WebSocket connections."""

    def __init__(self, port: int, query: str = "", token: str | None = "internal-sidecar-secret") -> None:
        self._sock = socket.create_connection(("127.0.0.1", port), timeout=5)
        self._ws = WSConnection(ConnectionType.CLIENT)
        self._events: deque[Any] = deque()
        headers = [(b"X-Voice-Sidecar-Token", token.encode("ascii"))] if token is not None else []
        req = WsRequest(host=f"127.0.0.1:{port}", target=f"/api/stream{query}", extra_headers=headers)
        self._sock.sendall(self._ws.send(req))
        ev = self._next_event()
        if not isinstance(ev, AcceptConnection):
            raise AssertionError(f"Expected AcceptConnection, got {ev!r}")

    def _next_event(self) -> Any:
        while not self._events:
            data = self._sock.recv(65536)
            if not data:
                raise EOFError("WebSocket connection closed")
            self._ws.receive_data(data)
            self._events.extend(self._ws.events())
        return self._events.popleft()

    def send_bytes(self, data: bytes, message_finished: bool = True) -> None:
        self._sock.sendall(self._ws.send(BytesMessage(data=data, message_finished=message_finished)))

    def recv_json(self) -> dict[str, Any]:
        chunks: list[str] = []
        while True:
            ev = self._next_event()
            if isinstance(ev, TextMessage):
                chunks.append(ev.data)
                if ev.message_finished:
                    return json.loads("".join(chunks))
            elif isinstance(ev, Message):
                continue

    def close(self) -> None:
        try:
            self._sock.sendall(self._ws.send(CloseConnection(code=1000)))
        except OSError:
            pass
        self._sock.close()


class _PassthroughFilter:
    async def filter(self, chunk: bytes) -> bytes:
        return chunk


class _SpeakingVad:
    async def analyze_audio(self, _frame: bytes) -> str:
        return "SPEAKING"


class _IncompleteTurn:
    def append_audio(self, _frame: bytes, _is_speech: bool) -> str:
        return "INCOMPLETE"

    async def analyze_end_of_turn(self) -> tuple[str, dict[str, object]]:
        return "INCOMPLETE", {}

    def clear(self) -> None:
        return None


class VoiceStreamTest(test_pipecat_voice.SidecarTestBase):
    """WebSocket /api/stream, SmartTurn v3, and barge-in tests over ASGI."""

    def test_stream_rejects_unauth_unsupported_and_unready_before_upgrade(self) -> None:
        self.assertEqual(self._get("/api/stream?inputFilter=rnnoise", token=None)[0], 401)
        s_bad, b_bad = self._get("/api/stream?inputFilter=bogus")
        self.assertEqual(s_bad, 400)
        self.assertIn("not supported", b_bad.decode("utf-8").lower())
        os.environ["VOXLOCK_VOICE_SAMPLE_PATH"] = str(self.tmp_root / "missing.wav")
        s_unready, b_unready = self._get("/api/stream?inputFilter=voxlock")
        self.assertEqual(s_unready, 503)
        err = json.loads(b_unready.decode("utf-8"))
        self.assertEqual(err["readyAlternatives"], ["rnnoise"])
        self.assertEqual(err["offers"], ["StartVoiceSession", "ReadVoiceDiagnostics"])
        self.assertNotIn(str(self.tmp_root), b_unready.decode("utf-8"))
        self.assertEqual(self._get("/api/stream?inputFilter=rnnoise")[0], 400)

    def test_stream_vad_smart_turn_parakeet_and_no_logging(self) -> None:
        stats = _register_fake_vad_and_turn()
        stdout_buf, stderr_buf = io.StringIO(), io.StringIO()
        with contextlib.redirect_stdout(stdout_buf), contextlib.redirect_stderr(stderr_buf):
            client = _WsTestClient(self.sidecar_port, "?inputFilter=rnnoise")
            try:
                ready = client.recv_json()
                speech = _pcm_frame(2000, 2048)
                client.send_bytes(speech[:1024], message_finished=False)
                client.send_bytes(speech[1024:], message_finished=True)
                client.send_bytes(_pcm_frame(0, 4096))
                vad_on = client.recv_json()
                vad_off = client.recv_json()
                turn_done = client.recv_json()
                transcript = client.recv_json()
            finally:
                client.close()
        self.assertEqual(ready["type"], "ready")
        self.assertEqual(ready["vad"], {"analyzer": "DiagnosticSileroVADAnalyzer", "stopSecs": 0.2})
        self.assertEqual(ready["turnDetector"], "LocalSmartTurnAnalyzerV3")
        self.assertEqual(vad_on, {"type": "vad", "state": "speaking"})
        self.assertEqual(vad_off, {"type": "vad", "state": "quiet"})
        self.assertEqual(turn_done["turnDetector"], "LocalSmartTurnAnalyzerV3")
        self.assertEqual(transcript["text"], test_pipecat_voice.EXPECTED_TEXT)
        self.assertEqual(transcript["provider"], "parakeet")
        self.assertEqual(transcript["inputFilter"], "rnnoise")
        self.assertEqual(transcript["filterMetrics"]["droppedChunks"], 0)
        self.assertIn("rnnoise", self.filter_invocations)
        self.assertGreaterEqual(stats["analyze_eot"], 1)
        self.assertGreaterEqual(stats["cleared"], 1)
        self.assertNotIn(test_pipecat_voice.EXPECTED_TEXT, stdout_buf.getvalue() + stderr_buf.getvalue())

    def test_stream_stopped_broker_emits_503_error_without_whisper_fallback(self) -> None:
        _register_fake_vad_and_turn()
        self.broker.shutdown()
        self.broker.server_close()
        client = _WsTestClient(self.sidecar_port, "?inputFilter=rnnoise")
        try:
            self.assertEqual(client.recv_json()["type"], "ready")
            client.send_bytes(_pcm_frame(2000, 2048))
            client.send_bytes(_pcm_frame(0, 4096))
            self.assertEqual(client.recv_json()["state"], "speaking")
            self.assertEqual(client.recv_json()["state"], "quiet")
            self.assertEqual(client.recv_json()["type"], "turn_complete")
            err = client.recv_json()
        finally:
            client.close()
        self.assertEqual(err["type"], "error")
        self.assertEqual(err["status"], 503)
        self.assertEqual(err["provider"], "parakeet")
        self.assertIn("unavailable", str(err["error"]).lower())

    def test_stream_barge_in_flush_and_empty_transcript_skip(self) -> None:
        events: list[dict[str, object]] = []
        calls = {"n": 0}

        def _fake_transcribe(_wav: bytes, _cfg: dict[str, object]) -> dict[str, object]:
            calls["n"] += 1
            return {
                "text": "   " if calls["n"] == 1 else "flushed ok",
                "provider": "parakeet",
                "model": "parakeet-tdt-0.6b-v3",
            }

        deps = turn_stream.StreamDeps(
            audio_filter=_PassthroughFilter(),
            vad=_SpeakingVad(),
            smart_turn=_IncompleteTurn(),
            transcribe_fn=_fake_transcribe,
        )
        session = turn_stream.TurnStreamSession("rnnoise", deps, test_pipecat_voice.runtime_cfg(), events.append)
        asyncio.run(session.process_pcm(_pcm_frame(2000, 2048)))
        asyncio.run(session.handle_control(b'{"type":"barge_in"}'))
        asyncio.run(session.process_pcm(_pcm_frame(2000, 2048)))
        asyncio.run(session.handle_control(b'{"type":"flush"}'))
        self.assertEqual([e for e in events if e["type"] == "transcript"], [])
        empty_events = [e for e in events if e["type"] == "transcript_empty"]
        self.assertEqual(len(empty_events), 1)
        self._assert_empty_event(empty_events[0], "rnnoise")
        asyncio.run(session.process_pcm(_pcm_frame(2000, 2048)))
        asyncio.run(session.handle_control(b'{"type":"flush"}'))
        transcripts = [e for e in events if e["type"] == "transcript"]
        self.assertEqual(len(transcripts), 1)
        self.assertEqual(transcripts[0]["text"], "flushed ok")

    def _assert_empty_event(self, event: dict[str, object], expected_filter: str) -> None:
        self.assertEqual(
            set(event.keys()),
            {"type", "inputFilter", "turnDetector", "filterMetrics"},
        )
        self.assertEqual(event["type"], "transcript_empty")
        self.assertEqual(event["inputFilter"], expected_filter)
        self.assertEqual(event["turnDetector"], "LocalSmartTurnAnalyzerV3")
        metrics = event["filterMetrics"]
        assert isinstance(metrics, dict)
        self.assertIsInstance(metrics["latencyMs"], (int, float))
        self.assertIsInstance(metrics["suppressionDb"], (int, float))
        self.assertEqual(metrics["droppedChunks"], 0)

    def test_stream_empty_transcript_emits_metrics_without_logging(self) -> None:
        _register_fake_vad_and_turn()
        raw_marker = "secret-empty-marker"
        turn_stream.register_stream_hooks(
            transcribe_fn=lambda _wav, _cfg: {
                "text": "   \t  ",
                "provider": "parakeet",
                "model": "parakeet-tdt-0.6b-v3",
                "debug": raw_marker,
            }
        )
        stdout_buf, stderr_buf = io.StringIO(), io.StringIO()
        with contextlib.redirect_stdout(stdout_buf), contextlib.redirect_stderr(stderr_buf):
            client = _WsTestClient(self.sidecar_port, "?inputFilter=rnnoise")
            try:
                self.assertEqual(client.recv_json()["type"], "ready")
                client.send_bytes(_pcm_frame(2000, 2048))
                client.send_bytes(_pcm_frame(0, 4096))
                self.assertEqual(client.recv_json(), {"type": "vad", "state": "speaking"})
                self.assertEqual(client.recv_json(), {"type": "vad", "state": "quiet"})
                self.assertEqual(client.recv_json()["type"], "turn_complete")
                empty_evt = client.recv_json()
            finally:
                client.close()
        self._assert_empty_event(empty_evt, "rnnoise")
        logged = stdout_buf.getvalue() + stderr_buf.getvalue()
        self.assertNotIn(raw_marker, logged)
        self.assertNotIn("transcript_empty", logged)


if __name__ == "__main__":
    unittest.main()
