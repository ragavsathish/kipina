"""Slim async ASGI voice sidecar for Kipinä (ADR-014, ADR-015, ADR-020).

Runs on the private Compose network behind Kipinä Core (no public host port).
Serves HTTP endpoints (/health, /api/features, /api/transcribe, /api/speech,
/api/barge-in) and native async WebSocket streaming (/api/stream) over Starlette
and Uvicorn with zero access logging, zero hand-rolled RFC 6455 framing, and
zero Whisper fallback.
"""
from __future__ import annotations

import json
import os
import secrets
import sys
import time
from typing import Any

import uvicorn
from starlette.applications import Starlette
from starlette.requests import Request
from starlette.responses import JSONResponse, Response
from starlette.routing import Route, WebSocketRoute
from starlette.websockets import WebSocket

from audio_filter import audio_filter_readiness, filter_wav_bytes, validate_filter_ready
from mlx_client import (
    MAX_AUDIO_BYTES,
    VoiceClientError,
    extract_wav_payload,
    synthesize_kokoro,
    transcribe_parakeet,
    validate_broker_url,
    validate_stt_model,
)
from turn_stream import TURN_DETECTOR_NAME, run_ws_session

NO_STORE_HEADERS = {"Cache-Control": "no-store"}
MAX_REQUEST_BYTES = MAX_AUDIO_BYTES + 65536


def _silence_loguru() -> None:
    try:
        from loguru import logger as loguru_logger  # type: ignore[import-not-found]

        loguru_logger.remove()
    except ImportError:
        return None


_silence_loguru()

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


def _features_payload() -> dict[str, Any]:
    return {
        "audioLocalOnly": True,
        "sttProvider": "parakeet",
        "whisperFallbackEnabled": False,
        "audioFilter": audio_filter_readiness(),
    }


def pipeline_config() -> dict[str, Any]:
    """Return the immutable local-only voice sidecar settings (no secrets or paths)."""
    cfg = runtime_config()
    return {
        "transport": "WebSocketPCM16",
        "audio_local_only": True,
        "core_url": cfg["core_url"],
        "mlx_broker_url": cfg["mlx_broker_url"],
        "stt_provider": "parakeet",
        "stt_model": cfg["stt_model"],
        "tts_model": cfg["tts_model"],
        "whisper_fallback_enabled": False,
        "vad": {"analyzer": "DiagnosticSileroVADAnalyzer", "stop_secs": cfg["vad_stop_secs"]},
        "turn_detector": TURN_DETECTOR_NAME,
        "audio_filter": audio_filter_readiness(),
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


def _json_response(status: int, payload: dict[str, Any]) -> JSONResponse:
    return JSONResponse(payload, status_code=status, headers=NO_STORE_HEADERS)


def _error_response(exc: VoiceClientError, provider: str | None = None) -> JSONResponse:
    body: dict[str, Any] = {"error": exc.message}
    if exc.metadata:
        body.update(exc.metadata)
    if provider:
        body["provider"] = provider
    return _json_response(exc.status, body)


def _authorized_headers(headers: Any, cfg: dict[str, Any]) -> bool:
    expected = cfg["sidecar_token"]
    if not expected:
        return True
    provided = headers.get("x-voice-sidecar-token", "")
    return secrets.compare_digest(provided, expected)


def _parse_json_body(raw: bytes) -> dict[str, Any]:
    try:
        parsed = json.loads((raw or b"{}").decode("utf-8"))
    except ValueError as exc:
        raise VoiceClientError("Invalid JSON request payload.", 400) from exc
    if not isinstance(parsed, dict):
        raise VoiceClientError("Request body must be a JSON object.", 400)
    return parsed


async def _read_bounded_body(request: Request) -> bytes:
    content_length = request.headers.get("content-length")
    if content_length and int(content_length) > MAX_REQUEST_BYTES:
        raise VoiceClientError("Request payload exceeds maximum audio size.", 413)
    raw = await request.body()
    if len(raw) > MAX_REQUEST_BYTES:
        raise VoiceClientError("Request payload exceeds maximum audio size.", 413)
    return raw


def _handle_transcribe(
    raw: bytes, content_type: str, requested_filter: str | None, cfg: dict[str, Any]
) -> dict[str, Any]:
    selected_filter = validate_filter_ready(requested_filter)
    wav = extract_wav_payload(raw, content_type)
    filtered_wav, metrics = filter_wav_bytes(wav, selected_filter)
    result = transcribe_parakeet(filtered_wav, cfg)
    return {**result, "inputFilter": selected_filter, "filterMetrics": metrics}


def _ready_event(selected_filter: str, cfg: dict[str, Any]) -> dict[str, Any]:
    return {
        "type": "ready",
        "inputFilter": selected_filter,
        "vad": {"analyzer": "DiagnosticSileroVADAnalyzer", "stopSecs": cfg["vad_stop_secs"]},
        "turnDetector": TURN_DETECTOR_NAME,
    }


async def _route_health(_request: Request) -> JSONResponse:
    return _json_response(200, _health_payload(runtime_config()))


async def _route_features(request: Request) -> JSONResponse:
    if not _authorized_headers(request.headers, runtime_config()):
        return _json_response(401, {"error": "Unauthorized voice sidecar caller."})
    return _json_response(200, _features_payload())


async def _route_transcribe(request: Request) -> JSONResponse:
    cfg = runtime_config()
    if not _authorized_headers(request.headers, cfg):
        return _json_response(401, {"error": "Unauthorized voice sidecar caller."})
    try:
        raw = await _read_bounded_body(request)
        result = _handle_transcribe(
            raw,
            request.headers.get("content-type", ""),
            request.headers.get("x-voice-input-filter"),
            cfg,
        )
        return _json_response(200, result)
    except VoiceClientError as exc:
        return _error_response(exc, provider="parakeet")


async def _route_speech(request: Request) -> Response:
    cfg = runtime_config()
    if not _authorized_headers(request.headers, cfg):
        return _json_response(401, {"error": "Unauthorized voice sidecar caller."})
    try:
        raw = await _read_bounded_body(request)
        wav_out = synthesize_kokoro(_parse_json_body(raw), cfg)
        return Response(content=wav_out, status_code=200, media_type="audio/wav", headers=NO_STORE_HEADERS)
    except VoiceClientError as exc:
        return _error_response(exc)


async def _route_barge_in(request: Request) -> JSONResponse:
    cfg = runtime_config()
    if not _authorized_headers(request.headers, cfg):
        return _json_response(401, {"error": "Unauthorized voice sidecar caller."})
    try:
        started = time.monotonic_ns()
        raw = await _read_bounded_body(request)
        sid = str(_parse_json_body(raw).get("voiceSessionId") or "")
        return _json_response(200, build_barge_in_ack(sid, started))
    except VoiceClientError as exc:
        return _error_response(exc)


async def _route_stream_http(request: Request) -> JSONResponse:
    cfg = runtime_config()
    if not _authorized_headers(request.headers, cfg):
        return _json_response(401, {"error": "Unauthorized voice sidecar caller."})
    requested = request.query_params.get("inputFilter") or request.headers.get("x-voice-input-filter")
    try:
        validate_filter_ready(requested)
    except VoiceClientError as exc:
        return _error_response(exc, provider="parakeet")
    return _json_response(400, {"error": "WebSocket upgrade required."})


async def _route_stream_ws(websocket: WebSocket) -> None:
    cfg = runtime_config()
    if not _authorized_headers(websocket.headers, cfg):
        await websocket.close(code=1008)
        return
    requested = websocket.query_params.get("inputFilter") or websocket.headers.get("x-voice-input-filter")
    try:
        selected = validate_filter_ready(requested)
    except VoiceClientError:
        await websocket.close(code=1008)
        return
    await websocket.accept()
    try:
        await websocket.send_json(_ready_event(selected, cfg))
        await run_ws_session(websocket, selected, cfg)
    finally:
        try:
            await websocket.close()
        except Exception:
            pass


def create_app() -> Starlette:
    """Build the slim async ASGI Starlette application for the voice sidecar."""
    routes = [
        Route("/health", _route_health, methods=["GET"]),
        Route("/api/features", _route_features, methods=["GET"]),
        Route("/api/transcribe", _route_transcribe, methods=["POST"]),
        Route("/api/speech", _route_speech, methods=["POST"]),
        Route("/api/barge-in", _route_barge_in, methods=["POST"]),
        Route("/api/stream", _route_stream_http, methods=["GET"]),
        WebSocketRoute("/api/stream", _route_stream_ws),
    ]
    return Starlette(routes=routes)


def serve() -> None:
    """Run the async ASGI voice sidecar until interrupted (zero access logging)."""
    host = os.environ.get("KIPINA_VOICE_BIND", "127.0.0.1")
    port = int(os.environ.get("KIPINA_VOICE_PORT", "18940"))
    uvicorn.run(
        create_app(),
        host=host,
        port=port,
        ws="wsproto",
        access_log=False,
        log_level="critical",
    )


if __name__ == "__main__":
    if "--serve" in sys.argv or os.environ.get("KIPINA_VOICE_SERVE") == "1":
        serve()
    else:
        print(json.dumps(pipeline_config(), indent=2))
