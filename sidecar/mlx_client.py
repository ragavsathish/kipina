"""Private MLX speech broker client for Parakeet STT and Kokoro TTS.

All audio bytes and transcripts stay strictly in memory: nothing is logged
or persisted to disk. No silent Whisper fallback is ever permitted.
"""
from __future__ import annotations

import ipaddress
import json
import urllib.error
import urllib.parse
import urllib.request
import uuid
from typing import Any

from wav_io import (
    MAX_AUDIO_BYTES,
    VoiceClientError,
    extract_wav_payload,
    pcm_to_wav,
    validate_wav,
)

MAX_TTS_CHARS = 2000
PRIVATE_HOSTNAMES = {"localhost", "host.docker.internal", "gateway.docker.internal"}

__all__ = [
    "MAX_AUDIO_BYTES",
    "VoiceClientError",
    "extract_wav_payload",
    "synthesize_kokoro",
    "transcribe_parakeet",
    "validate_broker_url",
    "validate_stt_model",
]


def _is_private_hostname(host: str) -> bool:
    if host in PRIVATE_HOSTNAMES:
        return True
    return host.endswith(".local") or host.endswith(".internal")


def _is_private_ip(host: str) -> bool:
    try:
        addr = ipaddress.ip_address(host)
    except ValueError:
        return False
    return any((addr.is_loopback, addr.is_private, addr.is_link_local))


def validate_broker_url(url: str) -> str:
    """Require an http(s) URL pointing strictly to a loopback or private host."""
    parsed = urllib.parse.urlparse(url.strip())
    if parsed.scheme not in {"http", "https"} or not parsed.hostname:
        raise VoiceClientError("MLX broker URL must be a valid private http(s) URL.", 503)
    host = parsed.hostname.lower().rstrip(".")
    if not (_is_private_hostname(host) or _is_private_ip(host)):
        raise VoiceClientError("Refusing non-private MLX broker host.", 503)
    return url.strip().rstrip("/")


def validate_stt_model(model: str) -> str:
    """Enforce Parakeet STT and refuse any Whisper fallback configuration."""
    clean = (model or "").strip()
    lowered = clean.lower()
    if "whisper" in lowered or "parakeet" not in lowered:
        raise VoiceClientError(
            "Only Parakeet STT models are permitted; Whisper fallback is disabled.", 503
        )
    return clean


def _multipart_wav(wav_bytes: bytes, model: str) -> tuple[bytes, str]:
    boundary = f"----kipina-{uuid.uuid4().hex}"
    chunks = [
        f"--{boundary}\r\n"
        f'Content-Disposition: form-data; name="model"\r\n\r\n{model}\r\n'.encode("utf-8"),
        f"--{boundary}\r\n"
        f'Content-Disposition: form-data; name="file"; filename="audio.wav"\r\n'
        f"Content-Type: audio/wav\r\n\r\n".encode("utf-8"),
        wav_bytes,
        f"\r\n--{boundary}--\r\n".encode("utf-8"),
    ]
    return b"".join(chunks), f"multipart/form-data; boundary={boundary}"


def _broker_headers(content_type: str, token: str) -> dict[str, str]:
    headers = {"Content-Type": content_type}
    if token:
        headers["Authorization"] = f"Bearer {token}"
    return headers


def _send_broker(req: urllib.request.Request, unavailable_msg: str) -> bytes:
    try:
        with urllib.request.urlopen(req, timeout=60) as resp:
            return resp.read()
    except urllib.error.HTTPError as exc:
        if exc.code in (400, 413):
            raise VoiceClientError("Audio rejected by MLX speech broker.", exc.code) from exc
        raise VoiceClientError(unavailable_msg, 503) from exc
    except (urllib.error.URLError, TimeoutError, OSError) as exc:
        raise VoiceClientError(unavailable_msg, 503) from exc


def _parse_transcript(body: bytes) -> str:
    try:
        text = json.loads(body.decode("utf-8"))["text"]
    except (ValueError, KeyError, TypeError) as exc:
        raise VoiceClientError("Invalid transcription response from Parakeet broker.", 503) from exc
    if not isinstance(text, str):
        raise VoiceClientError("Invalid transcription response from Parakeet broker.", 503)
    return text


def transcribe_parakeet(wav_bytes: bytes, cfg: dict[str, Any]) -> dict[str, Any]:
    """Call private MLX broker /audio/transcriptions for Parakeet STT."""
    base = validate_broker_url(cfg["mlx_broker_url"])
    model = validate_stt_model(cfg["stt_model"])
    payload, content_type = _multipart_wav(validate_wav(wav_bytes), model)
    req = urllib.request.Request(
        f"{base}/audio/transcriptions",
        data=payload,
        headers=_broker_headers(content_type, cfg.get("mlx_broker_token", "")),
        method="POST",
    )
    body = _send_broker(req, "Parakeet transcription broker is unavailable.")
    return {"text": _parse_transcript(body), "provider": "parakeet", "model": model}


def synthesize_kokoro(payload: dict[str, Any], cfg: dict[str, Any]) -> bytes:
    """Call private MLX broker /audio/speech for Kokoro TTS and return WAV bytes."""
    base = validate_broker_url(cfg["mlx_broker_url"])
    text = str(payload.get("input") or "").strip()
    if not text or len(text) > MAX_TTS_CHARS:
        raise VoiceClientError("Speech input must be 1..2000 characters.", 400)
    body = json.dumps(
        {
            "model": cfg["tts_model"],
            "input": text,
            "voice": str(payload.get("voice") or "alloy"),
            "response_format": "pcm",
            "speed": float(payload.get("speed") or 1.0),
        }
    ).encode("utf-8")
    req = urllib.request.Request(
        f"{base}/audio/speech",
        data=body,
        headers=_broker_headers("application/json", cfg.get("mlx_broker_token", "")),
        method="POST",
    )
    raw = _send_broker(req, "Kokoro speech broker is unavailable.")
    return raw if raw.startswith(b"RIFF") else pcm_to_wav(raw)
