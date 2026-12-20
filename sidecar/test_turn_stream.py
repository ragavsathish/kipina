"""WebSocket /api/stream, SmartTurn v3, barge-in, and RFC 6455 sidecar tests."""
from __future__ import annotations

import asyncio
import base64
import contextlib
import io
import json
import os
import socket
import struct
import unittest

import test_pipecat_voice
import turn_stream
import ws_proto


class _BufferedSocketReader:
    """Binary reader prepending bytes read alongside the HTTP 101 header."""

    def __init__(self, prefix: bytes, rfile: io.BufferedIOBase) -> None:
        self._buf = bytearray(prefix)
        self._rfile = rfile

    def read(self, count: int) -> bytes:
        if not self._buf:
            return self._rfile.read(count) or b""
        chunk = bytes(self._buf[:count])
        del self._buf[:count]
        if len(chunk) == count:
            return chunk
        return chunk + (self._rfile.read(count - len(chunk)) or b"")


def _masked_ws_frame(opcode: int, payload: bytes, fin: bool = True) -> bytes:
    first = (0x80 if fin else 0x00) | (opcode & 0x0F)
    mask = b"\x37\xfa\x21\x3d"
    size = len(payload)
    if size < 126:
        header = bytes((first, 0x80 | size))
    elif size < 65536:
        header = struct.pack("!BBH", first, 0x80 | 126, size)
    else:
        header = struct.pack("!BBQ", first, 0x80 | 127, size)
    masked = bytes(b ^ mask[i & 3] for i, b in enumerate(payload))
    return header + mask + masked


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


def _open_stream_ws(
    port: int, query: str = "", token: str | None = "internal-sidecar-secret"
) -> tuple[socket.socket, bytes, _BufferedSocketReader, io.BufferedIOBase]:
    sock = socket.create_connection(("127.0.0.1", port), timeout=5)
    key = base64.b64encode(os.urandom(16)).decode("ascii")
    lines = [
        f"GET /api/stream{query} HTTP/1.1",
        f"Host: 127.0.0.1:{port}",
        "Upgrade: websocket",
        "Connection: Upgrade",
        f"Sec-WebSocket-Key: {key}",
        "Sec-WebSocket-Version: 13",
    ]
    if token is not None:
        lines.append(f"X-Voice-Sidecar-Token: {token}")
    sock.sendall(("\r\n".join(lines) + "\r\n\r\n").encode("ascii"))
    buf = b""
    while b"\r\n\r\n" not in buf:
        chunk = sock.recv(4096)
        if not chunk:
            break
        buf += chunk
    head, rest = buf.split(b"\r\n\r\n", 1)
    rfile = sock.makefile("rb")
    return sock, head, _BufferedSocketReader(rest, rfile), rfile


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
    """WebSocket /api/stream, SmartTurn v3, barge-in, and RFC 6455 tests."""

    def _read_json(self, reader: _BufferedSocketReader) -> dict[str, object]:
        frame = ws_proto.read_frame(reader)  # type: ignore[arg-type]
        self.assertIsNotNone(frame)
        assert frame is not None
        self.assertEqual(frame[0], ws_proto.OP_TEXT)
        return json.loads(frame[1].decode("utf-8"))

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
            sock, head, reader, rfile = _open_stream_ws(self.sidecar_port, "?inputFilter=rnnoise")
            try:
                self.assertIn(b"101 Switching Protocols", head)
                ready = self._read_json(reader)
                speech = _pcm_frame(2000, 2048)
                sock.sendall(_masked_ws_frame(ws_proto.OP_BINARY, speech[:1024], fin=False))
                sock.sendall(_masked_ws_frame(ws_proto.OP_CONT, speech[1024:], fin=True))
                sock.sendall(_masked_ws_frame(ws_proto.OP_BINARY, _pcm_frame(0, 4096)))
                vad_on = self._read_json(reader)
                vad_off = self._read_json(reader)
                turn_done = self._read_json(reader)
                transcript = self._read_json(reader)
                sock.sendall(_masked_ws_frame(ws_proto.OP_CLOSE, b""))
            finally:
                rfile.close()
                sock.close()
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
        sock, head, reader, rfile = _open_stream_ws(self.sidecar_port, "?inputFilter=rnnoise")
        try:
            self.assertIn(b"101 Switching Protocols", head)
            self.assertEqual(self._read_json(reader)["type"], "ready")
            sock.sendall(_masked_ws_frame(ws_proto.OP_BINARY, _pcm_frame(2000, 2048)))
            sock.sendall(_masked_ws_frame(ws_proto.OP_BINARY, _pcm_frame(0, 4096)))
            self.assertEqual(self._read_json(reader)["state"], "speaking")
            self.assertEqual(self._read_json(reader)["state"], "quiet")
            self.assertEqual(self._read_json(reader)["type"], "turn_complete")
            err = self._read_json(reader)
            sock.sendall(_masked_ws_frame(ws_proto.OP_CLOSE, b""))
        finally:
            rfile.close()
            sock.close()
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
            sock, head, reader, rfile = _open_stream_ws(self.sidecar_port, "?inputFilter=rnnoise")
            try:
                self.assertIn(b"101 Switching Protocols", head)
                self.assertEqual(self._read_json(reader)["type"], "ready")
                sock.sendall(_masked_ws_frame(ws_proto.OP_BINARY, _pcm_frame(2000, 2048)))
                sock.sendall(_masked_ws_frame(ws_proto.OP_BINARY, _pcm_frame(0, 4096)))
                self.assertEqual(self._read_json(reader), {"type": "vad", "state": "speaking"})
                self.assertEqual(self._read_json(reader), {"type": "vad", "state": "quiet"})
                self.assertEqual(self._read_json(reader)["type"], "turn_complete")
                empty_evt = self._read_json(reader)
                sock.sendall(_masked_ws_frame(ws_proto.OP_CLOSE, b""))
            finally:
                rfile.close()
                sock.close()
        self._assert_empty_event(empty_evt, "rnnoise")
        logged = stdout_buf.getvalue() + stderr_buf.getvalue()
        self.assertNotIn(raw_marker, logged)
        self.assertNotIn("transcript_empty", logged)

    def test_ws_proto_rejects_oversized_frame_and_replies_pong(self) -> None:
        oversized = _masked_ws_frame(ws_proto.OP_BINARY, b"x" * (ws_proto.MAX_FRAME_BYTES + 1))
        with self.assertRaises(ws_proto.WebSocketError):
            ws_proto.read_frame(io.BytesIO(oversized))
        out = io.BytesIO()
        ping_and_text = _masked_ws_frame(ws_proto.OP_PING, b"hi") + _masked_ws_frame(
            ws_proto.OP_TEXT, b'{"type":"flush"}'
        )
        frame = ws_proto.read_frame(io.BytesIO(ping_and_text), wfile=out)
        self.assertEqual(frame, (ws_proto.OP_TEXT, b'{"type":"flush"}'))
        self.assertEqual(out.getvalue(), bytes((0x8A, 2)) + b"hi")


if __name__ == "__main__":
    unittest.main()
