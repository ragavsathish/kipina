"""In-memory WAV parsing, validation, and PCM-to-WAV framing for Kipinä voice."""
from __future__ import annotations

import wave
from email.parser import BytesParser
from email.policy import default as email_policy
from io import BytesIO

from typing import Any

MAX_AUDIO_BYTES = 4 * 1024 * 1024
MAX_AUDIO_SECONDS = 45


class VoiceClientError(Exception):
    """Explicit HTTP status error for the voice sidecar."""

    def __init__(
        self, message: str, status: int, metadata: dict[str, Any] | None = None
    ) -> None:
        super().__init__(message)
        self.message = message
        self.status = status
        self.metadata = dict(metadata) if metadata else {}


def _find_multipart_file(raw_body: bytes, content_type: str) -> bytes:
    header = f"Content-Type: {content_type}\r\nMIME-Version: 1.0\r\n\r\n".encode("latin-1")
    message = BytesParser(policy=email_policy).parsebytes(header + raw_body)
    for part in message.iter_parts():
        if part.get_param("name", header="content-disposition") == "file":
            payload = part.get_payload(decode=True) or b""
            if payload:
                return payload
    raise VoiceClientError("Multipart upload missing 'file' audio part.", 400)


def extract_wav_payload(raw_body: bytes, content_type: str) -> bytes:
    """Extract WAV bytes from raw audio/wav or multipart/form-data in memory."""
    if not raw_body:
        raise VoiceClientError("Empty audio payload.", 400)
    if len(raw_body) > MAX_AUDIO_BYTES:
        raise VoiceClientError("Audio payload exceeds 4 MiB limit.", 413)
    if "multipart/form-data" in (content_type or "").lower():
        return _find_multipart_file(raw_body, content_type)
    return raw_body


def _read_wav_header(wav_bytes: bytes) -> tuple[int, int, int, int]:
    try:
        with wave.open(BytesIO(wav_bytes), "rb") as src:
            return (
                src.getnchannels(),
                src.getsampwidth(),
                src.getframerate(),
                src.getnframes(),
            )
    except (wave.Error, EOFError) as exc:
        raise VoiceClientError("Invalid WAV audio payload.", 400) from exc


def validate_wav(wav_bytes: bytes) -> bytes:
    """Validate mono 16-bit 16 kHz PCM WAV strictly in memory."""
    if len(wav_bytes) > MAX_AUDIO_BYTES:
        raise VoiceClientError("Audio payload exceeds 4 MiB limit.", 413)
    channels, width, rate, frames = _read_wav_header(wav_bytes)
    if (channels, width, rate) != (1, 2, 16000) or frames <= 0:
        raise VoiceClientError("Audio must be non-empty mono 16-bit PCM at 16kHz.", 400)
    if frames > 16000 * MAX_AUDIO_SECONDS:
        raise VoiceClientError("Audio segment exceeds 45 second limit.", 413)
    return wav_bytes


def pcm_to_wav(pcm_bytes: bytes, sample_rate: int = 24000) -> bytes:
    """Wrap raw 16-bit mono PCM speech bytes into a browser-playable WAV."""
    out = BytesIO()
    with wave.open(out, "wb") as dst:
        dst.setnchannels(1)
        dst.setsampwidth(2)
        dst.setframerate(sample_rate)
        dst.writeframes(pcm_bytes)
    return out.getvalue()
