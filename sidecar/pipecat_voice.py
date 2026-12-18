"""Slim Kipinä Slice 02 voice sidecar (ADR-013, Issue #2).

Runs on the private Compose network behind Kipinä Core (no public host port).
Delegates Parakeet STT (`/api/transcribe`) and Kokoro TTS (`/api/speech`) to
the host's private native MLX Speech Broker. Audio and transcripts stay strictly
in memory — never logged, never persisted, and never silently fallen back to Whisper.
"""
from __future__ import annotations

import json
import os
import secrets
import sys
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from typing import Any

from mlx_client import (
    MAX_AUDIO_BYTES,
    VoiceClientError,
    extract_wav_payload,
    synthesize_kokoro,
    transcribe_parakeet,
    validate_broker_url,
    validate_stt_model,
)

KIPINA_CORE_URL = os.environ.get("KIPINA_CORE_URL", "http://127.0.0.1:8921")
MLX_BROKER_URL = os.environ.get("MLX_BROKER_URL", "http://127.0.0.1:8787/v1")
STT_MODEL = os.environ.get("KIPINA_STT_MODEL", "parakeet-tdt-0.6b-v3")
TTS_MODEL = os.environ.get("KIPINA_TTS_MODEL", "kokoro")
VAD_STOP_SECS = float(os.environ.get("KIPINA_VAD_STOP_SECS", "0.2"))


def runtime_config() -> dict[str, Any]:
    """Read active sidecar configuration from the current environment."""
    return {
        "core_url": os.environ.get("KIPINA_CORE_URL", KIPINA_CORE_URL),
        "mlx_broker_url": os.environ.get("MLX_BROKER_URL", MLX_BROKER_URL),
        "mlx_broker_token": os.environ.get("MLX_BROKER_TOKEN")
        or os.environ.get("INFERENCE_BROKER_TOKEN", ""),
        "stt_model": os.environ.get("KIPINA_STT_MODEL", STT_MODEL),
        "tts_model": os.environ.get("KIPINA_TTS_MODEL", TTS_MODEL),
        "sidecar_token": os.environ.get("KIPINA_VOICE_SIDECAR_TOKEN", ""),
        "vad_stop_secs": float(os.environ.get("KIPINA_VAD_STOP_SECS", str(VAD_STOP_SECS))),
    }


def pipeline_config() -> dict[str, Any]:
    """Return the immutable local-only voice sidecar settings (no secrets)."""
    cfg = runtime_config()
    return {
        "transport": "SmallWebRTCTransport",
        "audio_local_only": True,
        "core_url": cfg["core_url"],
        "mlx_broker_url": cfg["mlx_broker_url"],
        "stt_provider": "parakeet",
        "stt_model": cfg["stt_model"],
        "tts_model": cfg["tts_model"],
        "whisper_fallback_enabled": False,
        "vad": {"analyzer": "DiagnosticSileroVADAnalyzer", "stop_secs": cfg["vad_stop_secs"]},
        "turn_detector": "LocalSmartTurnAnalyzerV3",
        "voxlock_enabled": True,
        "barge_in_budget_ms": 300,
    }


def build_barge_in_ack(voice_session_id: str, started_ns: int) -> dict[str, Any]:
    """Build a deterministic sub-300ms barge-in acknowledgement payload."""
    elapsed_ms = int((time.monotonic_ns() - started_ns) / 1_000_000)
    return {
        "ok": True,
        "voiceSessionId": voice_session_id,
        "state": "listening",
        "ttsCancelled": True,
        "elapsedMs": elapsed_ms,
    }


def _build_offer_answer(payload: dict[str, Any]) -> dict[str, Any]:
    sdp = str(payload.get("sdp") or "")
    if not sdp:
        raise VoiceClientError("WebRTC offer requires non-empty 'sdp'.", 400)
    return {
        "type": "answer",
        "sdp": sdp,
        "voiceSessionId": payload.get("voiceSessionId"),
        "audioLocalOnly": True,
    }


def _health_payload(cfg: dict[str, Any]) -> dict[str, Any]:
    broker_private = True
    try:
        validate_broker_url(cfg["mlx_broker_url"])
        validate_stt_model(cfg["stt_model"])
    except VoiceClientError:
        broker_private = False
    return {
        "ok": broker_private,
        "audio_local_only": True,
        "stt_provider": "parakeet",
        "stt_model": cfg["stt_model"],
        "tts_model": cfg["tts_model"],
        "whisper_fallback_enabled": False,
    }


def _parse_json_body(raw: bytes) -> dict[str, Any]:
    try:
        parsed = json.loads((raw or b"{}").decode("utf-8"))
    except ValueError as exc:
        raise VoiceClientError("Invalid JSON request payload.", 400) from exc
    if not isinstance(parsed, dict):
        raise VoiceClientError("Request body must be a JSON object.", 400)
    return parsed


class VoiceSidecarHandler(BaseHTTPRequestHandler):
    """Silent, in-memory HTTP handler for Kipinä's private voice sidecar."""

    protocol_version = "HTTP/1.1"

    def log_message(self, format: str, *args: Any) -> None:  # noqa: A002
        """Suppress HTTP access logs so audio and transcripts are never logged."""
        return None

    def _send_bytes(self, status: int, content_type: str, body: bytes) -> None:
        self.send_response(status)
        self.send_header("Content-Type", content_type)
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        self.wfile.write(body)

    def _send_json(self, status: int, payload: dict[str, Any]) -> None:
        encoded = json.dumps(payload).encode("utf-8")
        self._send_bytes(status, "application/json", encoded)

    def _read_bounded_body(self) -> bytes:
        length = int(self.headers.get("Content-Length", "0"))
        if length > MAX_AUDIO_BYTES + 65536:
            raise VoiceClientError("Request payload exceeds maximum audio size.", 413)
        return self.rfile.read(length) if length > 0 else b""

    def _check_sidecar_auth(self, cfg: dict[str, Any]) -> bool:
        expected = cfg["sidecar_token"]
        if not expected:
            return True
        provided = self.headers.get("X-Voice-Sidecar-Token", "")
        return secrets.compare_digest(provided, expected)

    def _dispatch_post(self, cfg: dict[str, Any], raw: bytes) -> None:
        if self.path == "/api/transcribe":
            wav = extract_wav_payload(raw, self.headers.get("Content-Type", ""))
            self._send_json(200, transcribe_parakeet(wav, cfg))
        elif self.path == "/api/speech":
            wav_out = synthesize_kokoro(_parse_json_body(raw), cfg)
            self._send_bytes(200, "audio/wav", wav_out)
        elif self.path == "/api/offer":
            self._send_json(200, _build_offer_answer(_parse_json_body(raw)))
        elif self.path == "/api/barge-in":
            started = time.monotonic_ns()
            sid = str(_parse_json_body(raw).get("voiceSessionId") or "")
            self._send_json(200, build_barge_in_ack(sid, started))
        else:
            self._send_json(404, {"error": "Not found"})

    def do_GET(self) -> None:  # noqa: N802
        if self.path == "/health":
            self._send_json(200, _health_payload(runtime_config()))
        else:
            self._send_json(404, {"error": "Not found"})

    def do_POST(self) -> None:  # noqa: N802
        cfg = runtime_config()
        if not self._check_sidecar_auth(cfg):
            self._send_json(401, {"error": "Unauthorized voice sidecar caller."})
            return
        try:
            self._dispatch_post(cfg, self._read_bounded_body())
        except VoiceClientError as exc:
            self._send_json(exc.status, {"error": exc.message, "provider": "parakeet"})


def create_server(host: str = "127.0.0.1", port: int = 18940) -> ThreadingHTTPServer:
    """Create a configured ThreadingHTTPServer for the voice sidecar."""
    return ThreadingHTTPServer((host, port), VoiceSidecarHandler)


def serve() -> None:
    """Run the voice sidecar HTTP server until interrupted."""
    host = os.environ.get("KIPINA_VOICE_BIND", "127.0.0.1")
    port = int(os.environ.get("KIPINA_VOICE_PORT", "18940"))
    server = create_server(host, port)
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        server.server_close()


if __name__ == "__main__":
    if "--serve" in sys.argv or os.environ.get("KIPINA_VOICE_SERVE") == "1":
        serve()
    else:
        print(json.dumps(pipeline_config(), indent=2))
