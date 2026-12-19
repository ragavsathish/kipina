"""Server-side Pipecat input audio filter support (VoxLock and RNNoise).

Strictly in-memory processing with fail-closed readiness validation:
unsupported filters raise 400 and unready/missing artifacts raise 503.
File paths, raw audio bytes, and speaker embeddings are never logged or exposed.
"""
from __future__ import annotations

import asyncio
import importlib.util
import inspect
import json
import math
import os
import threading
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
_voxlock_lock = threading.Lock()
_rnnoise_lock = threading.Lock()
_cached_voxlock: tuple[tuple[str, str, int, int], Any] | None = None
_cached_rnnoise: Any | None = None


def register_filter_runner(name: str, runner: FilterRunner) -> None:
    """Register an in-memory test filter runner for unit testing."""
    _filter_runners[name] = runner


def reset_filter_runners() -> None:
    """Clear any registered test filter runners."""
    _filter_runners.clear()


async def _safe_stop(flt: Any) -> None:
    stop = getattr(flt, "stop", None)
    if not callable(stop):
        return
    try:
        res = stop()
        if inspect.isawaitable(res):
            await res
    except Exception:
        return


def _stop_best_effort(flt: Any | None) -> None:
    if flt is None:
        return
    try:
        asyncio.run(_safe_stop(flt))
    except RuntimeError:
        return


def reset_cached_filters() -> None:
    """Invalidate and stop any warmed in-memory audio filter instances."""
    global _cached_voxlock, _cached_rnnoise
    with _voxlock_lock:
        old_vl = _cached_voxlock[1] if _cached_voxlock is not None else None
        _cached_voxlock = None
    with _rnnoise_lock:
        old_rn = _cached_rnnoise
        _cached_rnnoise = None
    _stop_best_effort(old_vl)
    _stop_best_effort(old_rn)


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


def _voxlock_reason() -> str | None:
    pkg_ok = "voxlock" in _filter_runners or _module_importable("voxlock")
    if not pkg_ok:
        return "voxlock package unavailable"
    if not _voxlock_model_ready(_model_dir()):
        return "pinned filter model files missing or invalid"
    if not _voxlock_sample_ready(_sample_path()):
        return "enrollment sample missing or invalid (<3s mono 16kHz WAV required)"
    return None


def _is_rnnoise_ready() -> bool:
    return "rnnoise" in _filter_runners or _module_importable("pipecat.audio.filters.rnnoise_filter")


def _filter_reason(name: str) -> str | None:
    if name == "voxlock":
        return _voxlock_reason()
    if name == "rnnoise":
        return None if _is_rnnoise_ready() else "rnnoise filter runtime unavailable"
    return "filter runtime unavailable"


def audio_filter_readiness() -> dict[str, Any]:
    """Return payload-free readiness metadata without disclosing paths or samples."""
    active = active_filter_name()
    readiness: dict[str, bool] = {}
    reasons: dict[str, str] = {}
    for name in SUPPORTED_FILTERS:
        reason = _filter_reason(name)
        readiness[name] = reason is None
        if reason is not None:
            reasons[name] = reason
    return {
        "name": active,
        "ready": bool(readiness.get(active, False)),
        "supported": list(SUPPORTED_FILTERS),
        "readiness": readiness,
        "reasons": reasons,
    }


def _unready_filter_error(name: str, info: dict[str, Any]) -> VoiceClientError:
    readiness = info["readiness"]
    reason = info.get("reasons", {}).get(name) or "filter runtime unavailable"
    ready_alternatives = [f for f in SUPPORTED_FILTERS if f != name and readiness.get(f)]
    alt_hint = (
        f"Retry with ready filter {' or '.join(ready_alternatives)}"
        if ready_alternatives
        else "Check host filter installation"
    )
    message = (
        f"Selected input filter {name} is not ready ({reason}). "
        f"{alt_hint} or configure a valid 3-second mono 16kHz voice sample/model "
        "and inspect GET /api/voice/features."
    )
    metadata = {
        "reason": reason,
        "readyAlternatives": ready_alternatives,
        "offers": ["StartVoiceSession", "ReadVoiceDiagnostics"],
    }
    return VoiceClientError(message, 503, metadata)


def validate_filter_ready(requested: str | None) -> str:
    """Validate that a requested filter is supported (400) and ready (503)."""
    name = (requested or active_filter_name()).strip().lower()
    if name not in SUPPORTED_FILTERS:
        raise VoiceClientError(
            f"Input filter {name} is not supported; choose voxlock or rnnoise.", 400
        )
    info = audio_filter_readiness()
    if not info["readiness"].get(name, False):
        raise _unready_filter_error(name, info)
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
        raise _unready_filter_error("voxlock", audio_filter_readiness()) from exc


def _create_rnnoise_filter() -> Any:
    try:
        from pipecat.audio.filters.rnnoise_filter import RNNoiseFilter  # type: ignore[import-not-found]

        return RNNoiseFilter()
    except Exception as exc:
        raise _unready_filter_error("rnnoise", audio_filter_readiness()) from exc


def create_pipecat_audio_filter(filter_name: str | None = None) -> Any:
    """Create a Pipecat BaseAudioFilter for SmallWebRTCTransport pipelines."""
    name = validate_filter_ready(filter_name)
    return _create_voxlock_filter() if name == "voxlock" else _create_rnnoise_filter()


def _pad_to_frame(pcm_in: bytes, frame_bytes: int = 2560) -> bytes:
    rem = len(pcm_in) % frame_bytes
    return pcm_in if rem == 0 else pcm_in + (b"\x00" * (frame_bytes - rem))


def _voxlock_cache_key() -> tuple[str, str, int, int]:
    model_dir = _model_dir()
    sample_path = _sample_path()
    stat = sample_path.stat()
    return (str(model_dir), str(sample_path), stat.st_mtime_ns, stat.st_size)


def _new_voxlock_stream(flt: Any, vl: Any) -> Any:
    for attr in ("_voice_sample", "_embedding", "_emb", "_speaker_emb", "_target_embedding", "_voice_emb"):
        emb = getattr(flt, attr, None)
        if emb is not None:
            return vl.stream(emb)
    return vl.stream()


async def _call_reset_if_present(obj: Any) -> bool:
    for attr in ("_reset", "reset"):
        reset = getattr(obj, attr, None)
        if callable(reset):
            res = reset()
            if inspect.isawaitable(res):
                await res
            return True
    return False


async def _reset_voxlock_stream(flt: Any) -> None:
    if getattr(flt, "_vl", None) is not None and await _call_reset_if_present(flt):
        return
    vl = getattr(flt, "_vl", None)
    if vl is not None and callable(getattr(vl, "stream", None)):
        try:
            flt._stream = _new_voxlock_stream(flt, vl)
            return
        except TypeError:
            pass
    if await _call_reset_if_present(getattr(flt, "_stream", None)):
        return
    await flt.start(TARGET_SAMPLE_RATE)


async def _reset_rnnoise_filter(flt: Any) -> None:
    if await _call_reset_if_present(flt):
        return
    await flt.start(TARGET_SAMPLE_RATE)


async def _run_chunks(audio_filter: Any, pcm_in: bytes) -> tuple[bytes, int]:
    chunks_out: list[bytes] = []
    padded = _pad_to_frame(pcm_in)
    for offset in range(0, len(padded), CHUNK_BYTES):
        out = await audio_filter.filter(padded[offset : offset + CHUNK_BYTES])
        if out:
            chunks_out.append(out)
    return b"".join(chunks_out), 0


async def _filter_voxlock_turn(pcm_in: bytes, key: tuple[str, str, int, int]) -> tuple[bytes, int]:
    global _cached_voxlock
    if _cached_voxlock is not None and _cached_voxlock[0] == key:
        audio_filter = _cached_voxlock[1]
        await _reset_voxlock_stream(audio_filter)
        return await _run_chunks(audio_filter, pcm_in)
    if _cached_voxlock is not None:
        old_flt = _cached_voxlock[1]
        _cached_voxlock = None
        await _safe_stop(old_flt)
    audio_filter = _create_voxlock_filter()
    await audio_filter.start(TARGET_SAMPLE_RATE)
    _cached_voxlock = (key, audio_filter)
    return await _run_chunks(audio_filter, pcm_in)


async def _filter_rnnoise_turn(pcm_in: bytes) -> tuple[bytes, int]:
    global _cached_rnnoise
    if _cached_rnnoise is None:
        audio_filter = _create_rnnoise_filter()
        await audio_filter.start(TARGET_SAMPLE_RATE)
        _cached_rnnoise = audio_filter
        return await _run_chunks(audio_filter, pcm_in)
    await _reset_rnnoise_filter(_cached_rnnoise)
    return await _run_chunks(_cached_rnnoise, pcm_in)


def _evict_cached(name: str) -> None:
    global _cached_voxlock, _cached_rnnoise
    if name == "voxlock":
        _cached_voxlock = None
    elif name == "rnnoise":
        _cached_rnnoise = None


def _run_pipecat_filter(wav_bytes: bytes, name: str) -> tuple[bytes, dict[str, Any]]:
    started_ns = time.monotonic_ns()
    pcm_in = _extract_pcm16(wav_bytes)
    lock = _voxlock_lock if name == "voxlock" else _rnnoise_lock
    with lock:
        try:
            if name == "voxlock":
                pcm_out, dropped = asyncio.run(_filter_voxlock_turn(pcm_in, _voxlock_cache_key()))
            else:
                pcm_out, dropped = asyncio.run(_filter_rnnoise_turn(pcm_in))
        except VoiceClientError:
            _evict_cached(name)
            raise
        except Exception as exc:
            _evict_cached(name)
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


class _RunnerStreamFilter:
    """Adapter wrapping a registered WAV test runner for continuous PCM16 streams."""

    def __init__(self, runner: FilterRunner) -> None:
        self._runner = runner

    async def filter(self, chunk: bytes) -> bytes:
        filtered_wav, _ = self._runner(pcm_to_wav(chunk, TARGET_SAMPLE_RATE))
        return _extract_pcm16(filtered_wav)


def _acquire_voxlock_stream() -> tuple[Any, Callable[[], None]]:
    global _cached_voxlock
    if not _voxlock_lock.acquire(blocking=False):
        flt = _create_voxlock_filter()
        asyncio.run(flt.start(TARGET_SAMPLE_RATE))
        return flt, lambda: _stop_best_effort(flt)
    try:
        key = _voxlock_cache_key()
        if _cached_voxlock is not None and _cached_voxlock[0] == key:
            flt = _cached_voxlock[1]
            asyncio.run(_reset_voxlock_stream(flt))
        else:
            old_flt = _cached_voxlock[1] if _cached_voxlock is not None else None
            _cached_voxlock = None
            _stop_best_effort(old_flt)
            flt = _create_voxlock_filter()
            asyncio.run(flt.start(TARGET_SAMPLE_RATE))
            _cached_voxlock = (key, flt)
        return flt, _voxlock_lock.release
    except Exception:
        _cached_voxlock = None
        _voxlock_lock.release()
        raise


def _acquire_rnnoise_stream() -> tuple[Any, Callable[[], None]]:
    global _cached_rnnoise
    if not _rnnoise_lock.acquire(blocking=False):
        flt = _create_rnnoise_filter()
        asyncio.run(flt.start(TARGET_SAMPLE_RATE))
        return flt, lambda: _stop_best_effort(flt)
    try:
        if _cached_rnnoise is None:
            flt = _create_rnnoise_filter()
            asyncio.run(flt.start(TARGET_SAMPLE_RATE))
            _cached_rnnoise = flt
        else:
            asyncio.run(_reset_rnnoise_filter(_cached_rnnoise))
            flt = _cached_rnnoise
        return flt, _rnnoise_lock.release
    except Exception:
        _cached_rnnoise = None
        _rnnoise_lock.release()
        raise


def acquire_stream_filter(
    filter_name: str | None = None,
) -> tuple[str, Any, Callable[[], None]]:
    """Validate and acquire a warm input audio filter instance for one WS stream."""
    name = validate_filter_ready(filter_name)
    runner = _filter_runners.get(name)
    if runner is not None:
        return name, _RunnerStreamFilter(runner), lambda: None
    flt, release = (
        _acquire_voxlock_stream() if name == "voxlock" else _acquire_rnnoise_stream()
    )
    return name, flt, release

