"""Server-side Pipecat input audio filter support (VoxLock and RNNoise).

Strictly in-memory processing with fail-closed readiness validation:
unsupported filters raise 400 and unready/missing artifacts raise 503.
File paths, raw audio bytes, and speaker embeddings are never logged or exposed.
"""
from __future__ import annotations

import asyncio
import importlib.util
import json
import math
import os
import time
import wave
from array import array
from io import BytesIO
from pathlib import Path
from typing import Any, Callable

from wav_io import VoiceClientError, pcm_to_wav, validate_wav

SUPPORTED_FILTERS = ("voxlock", "rnnoise")
REQUIRED_VOXLOCK_FILES = ("enroll.onnx", "chunk_int8.onnx", "provenance.json")
TARGET_SAMPLE_RATE = 16000
MIN_SAMPLE_SECONDS = 3.0
CHUNK_BYTES = 640  # 20ms at 16 kHz mono PCM16

FilterRunner = Callable[[bytes], tuple[bytes, dict[str, Any]]]
_filter_runners: dict[str, FilterRunner] = {}


def register_filter_runner(name: str, runner: FilterRunner) -> None:
    """Register an in-memory test filter runner for unit testing."""
    _filter_runners[name] = runner


def reset_filter_runners() -> None:
    """Clear any registered test filter runners."""
    _filter_runners.clear()


def _model_dir() -> Path:
    return Path(os.environ.get("VOXLOCK_MODEL_PATH", "/app/models/voxlock"))


def _sample_path() -> Path:
    return Path(os.environ.get("VOXLOCK_VOICE_SAMPLE_PATH", "/run/secrets/voxlock-voice-sample"))


def active_filter_name() -> str:
    """Return the configured default input audio filter name."""
    raw = os.environ.get("VOICE_INPUT_FILTER", "voxlock")
    return raw.strip().lower() or "voxlock"


def _module_importable(module_name: str) -> bool:
    try:
        return importlib.util.find_spec(module_name) is not None
    except (ImportError, ModuleNotFoundError, ValueError):
        return False


def _voxlock_model_ready(model_dir: Path) -> bool:
    for name in REQUIRED_VOXLOCK_FILES:
        path = model_dir / name
        if not path.is_file() or path.stat().st_size <= 0:
            return False
    try:
        parsed = json.loads((model_dir / "provenance.json").read_text(encoding="utf-8"))
        return isinstance(parsed, dict)
    except (OSError, ValueError):
        return False


def _voxlock_sample_ready(sample_path: Path) -> bool:
    try:
        if not sample_path.is_file() or sample_path.stat().st_size < 44:
            return False
        with wave.open(str(sample_path), "rb") as src:
            params = (src.getnchannels(), src.getsampwidth(), src.getframerate())
            min_frames = int(TARGET_SAMPLE_RATE * MIN_SAMPLE_SECONDS)
            return params == (1, 2, TARGET_SAMPLE_RATE) and src.getnframes() >= min_frames
    except (OSError, wave.Error, EOFError):
        return False


def _is_voxlock_ready() -> bool:
    pkg_ok = "voxlock" in _filter_runners or _module_importable("voxlock")
    return pkg_ok and _voxlock_model_ready(_model_dir()) and _voxlock_sample_ready(_sample_path())


def _is_rnnoise_ready() -> bool:
    return "rnnoise" in _filter_runners or _module_importable("pipecat.audio.filters.rnnoise_filter")


def audio_filter_readiness() -> dict[str, Any]:
    """Return payload-free readiness metadata without disclosing paths or samples."""
    active = active_filter_name()
    readiness = {
        "voxlock": _is_voxlock_ready(),
        "rnnoise": _is_rnnoise_ready(),
    }
    return {
        "name": active,
        "ready": bool(readiness.get(active, False)),
        "supported": list(SUPPORTED_FILTERS),
        "readiness": readiness,
    }


def validate_filter_ready(requested: str | None) -> str:
    """Validate that a requested filter is supported (400) and ready (503)."""
    name = (requested or active_filter_name()).strip().lower()
    if name not in SUPPORTED_FILTERS:
        raise VoiceClientError(
            f"Input filter {name} is not supported; choose voxlock or rnnoise.", 400
        )
    if not audio_filter_readiness()["readiness"].get(name, False):
        raise VoiceClientError(
            f"Selected input filter {name} is not ready on this host.", 503
        )
    return name


def _extract_pcm16(wav_bytes: bytes) -> bytes:
    with wave.open(BytesIO(wav_bytes), "rb") as src:
        return src.readframes(src.getnframes())


def _rms_db(pcm_bytes: bytes) -> float:
    sample_count = len(pcm_bytes) // 2
    if sample_count <= 0:
        return -96.0
    samples = array("h")
    samples.frombytes(pcm_bytes[: sample_count * 2])
    mean_sq = sum(sample * sample for sample in samples) / sample_count
    if mean_sq <= 0.0:
        return -96.0
    return 20.0 * math.log10(math.sqrt(mean_sq) / 32768.0)


def _compute_metrics(
    pcm_in: bytes, pcm_out: bytes, started_ns: int, dropped_chunks: int
) -> dict[str, Any]:
    latency_ms = round((time.monotonic_ns() - started_ns) / 1_000_000.0, 2)
    suppression_db = round(max(0.0, _rms_db(pcm_in) - _rms_db(pcm_out)), 2)
    return {
        "latencyMs": latency_ms,
        "suppressionDb": suppression_db,
        "droppedChunks": dropped_chunks,
    }


def _create_voxlock_filter() -> Any:
    try:
        from voxlock import load_audio, loud_sample  # type: ignore[import-not-found]
        from voxlock.pipecat import VoxLockFilter  # type: ignore[import-not-found]

        sample = loud_sample(load_audio(str(_sample_path())), sec=3.0, within=15.0)
        return VoxLockFilter(voice_sample=sample, model_dir=str(_model_dir()), precision="int8")
    except Exception as exc:
        raise VoiceClientError("Selected input filter voxlock is not ready on this host.", 503) from exc


def _create_rnnoise_filter() -> Any:
    try:
        from pipecat.audio.filters.rnnoise_filter import RNNoiseFilter  # type: ignore[import-not-found]

        return RNNoiseFilter()
    except Exception as exc:
        raise VoiceClientError("Selected input filter rnnoise is not ready on this host.", 503) from exc


def create_pipecat_audio_filter(filter_name: str | None = None) -> Any:
    """Create a Pipecat BaseAudioFilter for SmallWebRTCTransport pipelines."""
    name = validate_filter_ready(filter_name)
    return _create_voxlock_filter() if name == "voxlock" else _create_rnnoise_filter()


def _pad_to_frame(pcm_in: bytes, frame_bytes: int = 2560) -> bytes:
    rem = len(pcm_in) % frame_bytes
    return pcm_in if rem == 0 else pcm_in + (b"\x00" * (frame_bytes - rem))


async def _process_chunks(audio_filter: Any, pcm_in: bytes) -> tuple[bytes, int]:
    chunks_out: list[bytes] = []
    padded = _pad_to_frame(pcm_in)
    await audio_filter.start(TARGET_SAMPLE_RATE)
    try:
        for offset in range(0, len(padded), CHUNK_BYTES):
            out = await audio_filter.filter(padded[offset : offset + CHUNK_BYTES])
            if out:
                chunks_out.append(out)
    finally:
        await audio_filter.stop()
    return b"".join(chunks_out), 0


def _run_pipecat_filter(wav_bytes: bytes, name: str) -> tuple[bytes, dict[str, Any]]:
    started_ns = time.monotonic_ns()
    pcm_in = _extract_pcm16(wav_bytes)
    try:
        audio_filter = create_pipecat_audio_filter(name)
        pcm_out, dropped = asyncio.run(_process_chunks(audio_filter, pcm_in))
    except VoiceClientError:
        raise
    except Exception as exc:
        raise VoiceClientError(
            f"Selected input filter {name} failed during processing.", 503
        ) from exc
    return pcm_to_wav(pcm_out, TARGET_SAMPLE_RATE), _compute_metrics(
        pcm_in, pcm_out, started_ns, dropped
    )


def _run_registered_runner(
    runner: FilterRunner, wav_bytes: bytes, name: str
) -> tuple[bytes, dict[str, Any]]:
    started_ns = time.monotonic_ns()
    pcm_in = _extract_pcm16(wav_bytes)
    try:
        filtered_wav, metrics = runner(wav_bytes)
    except VoiceClientError:
        raise
    except Exception as exc:
        raise VoiceClientError(
            f"Selected input filter {name} failed during processing.", 503
        ) from exc
    pcm_out = _extract_pcm16(filtered_wav)
    defaults = _compute_metrics(pcm_in, pcm_out, started_ns, 0)
    return filtered_wav, {**defaults, **(metrics or {})}


def filter_wav_bytes(
    wav_bytes: bytes, filter_name: str | None = None
) -> tuple[bytes, dict[str, Any]]:
    """Filter mono 16 kHz PCM16 WAV bytes in memory via the selected input filter."""
    name = validate_filter_ready(filter_name)
    valid_wav = validate_wav(wav_bytes)
    runner = _filter_runners.get(name)
    if runner is not None:
        return _run_registered_runner(runner, valid_wav, name)
    return _run_pipecat_filter(valid_wav, name)
