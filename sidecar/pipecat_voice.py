"""Slim Kipinä Slice 02 Pipecat SmallWebRTC voice sidecar (ADR-013).

Runs loopback-only behind Kipinä Core (`--profile voice`).
Reuses the host's native MLX Speech Broker (`parakeet-tdt-0.6b-v3` STT +
`Kokoro-82M-bf16` TTS) and routes LLM/Q&A turns exclusively to Kipinä Core's
context-bound read-only HTTP API (`KIPINA_CORE_URL`). Audio stays strictly local.
"""
from __future__ import annotations

import os
import time
from typing import Any

KIPINA_CORE_URL = os.environ.get("KIPINA_CORE_URL", "http://127.0.0.1:8921")
MLX_BROKER_URL = os.environ.get("MLX_BROKER_URL", "http://127.0.0.1:8787/v1")
STT_MODEL = os.environ.get("KIPINA_STT_MODEL", "parakeet-tdt-0.6b-v3")
TTS_MODEL = os.environ.get("KIPINA_TTS_MODEL", "Kokoro-82M-bf16")
VAD_STOP_SECS = float(os.environ.get("KIPINA_VAD_STOP_SECS", "0.2"))


def pipeline_config() -> dict[str, Any]:
    """Return the immutable local-only Pipecat pipeline settings."""
    return {
        "transport": "SmallWebRTCTransport",
        "audio_local_only": True,
        "core_url": KIPINA_CORE_URL,
        "mlx_broker_url": MLX_BROKER_URL,
        "stt_model": STT_MODEL,
        "tts_model": TTS_MODEL,
        "vad": {"analyzer": "DiagnosticSileroVADAnalyzer", "stop_secs": VAD_STOP_SECS},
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


if __name__ == "__main__":
    import json

    print(json.dumps(pipeline_config(), indent=2))
