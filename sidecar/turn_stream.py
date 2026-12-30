"""Continuous hands-free WebSocket voice turn streaming (ADR-015, @item-02-012).

Pipeline per connection (strictly in memory, zero logging, zero Whisper fallback):
  Selected Input Filter (VoxLockFilter / RNNoiseFilter)
    -> DiagnosticSileroVAD(stop_secs=0.2)
    -> LocalSmartTurnAnalyzerV3
    -> Parakeet STT (private MLX broker)
"""
from __future__ import annotations

import inspect
import json
import math
import time
from array import array
from collections import deque
from dataclasses import dataclass
from typing import Any, Awaitable, Callable

from audio_filter import CHUNK_BYTES, TARGET_SAMPLE_RATE, acquire_stream_filter
from mlx_client import transcribe_parakeet
from wav_io import MAX_AUDIO_SECONDS, VoiceClientError, pcm_to_wav

VAD_FRAME_SAMPLES = 512
VAD_FRAME_BYTES = VAD_FRAME_SAMPLES * 2  # 1024 bytes = 32 ms at 16 kHz mono PCM16
PRE_ROLL_FRAMES = 10  # 320 ms ring buffer to preserve word onsets
MAX_SILENCE_SECS = 3.0
MAX_SILENCE_FRAMES = math.ceil(MAX_SILENCE_SECS * TARGET_SAMPLE_RATE / VAD_FRAME_SAMPLES)
MAX_SPEECH_BYTES = TARGET_SAMPLE_RATE * 2 * MAX_AUDIO_SECONDS
TURN_DETECTOR_NAME = "LocalSmartTurnAnalyzerV3"
VOXLOCK_ALIGN_BYTES = 2560

try:
    import numpy as np  # type: ignore[import-not-found]
    from pipecat.audio.vad.silero import SileroVADAnalyzer  # type: ignore[import-not-found]
    from pipecat.audio.vad.vad_analyzer import VADParams  # type: ignore[import-not-found]
except ImportError:
    np = None  # type: ignore[assignment]
    SileroVADAnalyzer = object  # type: ignore[assignment,misc]
    VADParams = None  # type: ignore[assignment,misc]


class DiagnosticSileroVAD(SileroVADAnalyzer):  # type: ignore[misc,valid-type]
    """Silero VAD wrapper matching origin AWP scalar float confidence casting."""

    def __init__(self, stop_secs: float = 0.2, sample_rate: int = TARGET_SAMPLE_RATE) -> None:
        if SileroVADAnalyzer is object or VADParams is None:
            raise RuntimeError("Pipecat Silero VAD runtime is unavailable.")
        super().__init__(params=VADParams(stop_secs=stop_secs))
        self.set_sample_rate(sample_rate)

    def voice_confidence(self, buffer: bytes) -> float:
        raw = super().voice_confidence(buffer)
        return float(np.asarray(raw).item())


_stream_hooks: dict[str, Callable[..., Any]] = {}


def register_stream_hooks(
    filter_factory: Callable[[str], tuple[Any, Callable[[], None]]] | None = None,
    vad_factory: Callable[[float], Any] | None = None,
    smart_turn_factory: Callable[[], Any] | None = None,
    transcribe_fn: Callable[[bytes, dict[str, Any]], dict[str, Any]] | None = None,
) -> None:
    """Register injectable factories/hooks for bare-host unit testing."""
    mapping = {
        "filter_factory": filter_factory,
        "vad_factory": vad_factory,
        "smart_turn_factory": smart_turn_factory,
        "transcribe_fn": transcribe_fn,
    }
    for key, val in mapping.items():
        if val is not None:
            _stream_hooks[key] = val


def reset_stream_hooks() -> None:
    """Clear any registered streaming test hooks."""
    _stream_hooks.clear()


def _create_smart_turn() -> Any:
    factory = _stream_hooks.get("smart_turn_factory")
    if factory is not None:
        return factory()
    from pipecat.audio.turn.smart_turn.local_smart_turn_v3 import (  # type: ignore[import-not-found]
        LocalSmartTurnAnalyzerV3,
    )

    analyzer = LocalSmartTurnAnalyzerV3()
    analyzer.set_sample_rate(TARGET_SAMPLE_RATE)
    return analyzer


def _create_vad(stop_secs: float) -> Any:
    factory = _stream_hooks.get("vad_factory")
    if factory is not None:
        return factory(stop_secs)
    return DiagnosticSileroVAD(stop_secs=stop_secs, sample_rate=TARGET_SAMPLE_RATE)


def _acquire_filter(input_filter: str) -> tuple[str, Any, Callable[[], None]]:
    factory = _stream_hooks.get("filter_factory")
    if factory is not None:
        flt, release = factory(input_filter)
        return input_filter, flt, release
    return acquire_stream_filter(input_filter)


async def _maybe_await(value: Any) -> Any:
    return await value if inspect.isawaitable(value) else value


def _state_name(state: Any) -> str:
    return str(getattr(state, "name", state) or "").upper()


def _pcm_energy(pcm_bytes: bytes) -> tuple[float, int]:
    sample_count = len(pcm_bytes) // 2
    if sample_count <= 0:
        return 0.0, 0
    samples = array("h")
    samples.frombytes(pcm_bytes[: sample_count * 2])
    return float(sum(sample * sample for sample in samples)), sample_count


def _db_from_energy(sum_sq: float, count: int) -> float:
    if count <= 0 or sum_sq <= 0.0:
        return -96.0
    return 20.0 * math.log10(math.sqrt(sum_sq / count) / 32768.0)


def _pad_bytes(data: bytearray, align: int) -> None:
    rem = len(data) % align
    if rem:
        data.extend(b"\x00" * (align - rem))


def _clear_smart_turn(smart_turn: Any) -> None:
    clear_fn = getattr(smart_turn, "clear", None)
    if callable(clear_fn):
        clear_fn()


def _parse_control(payload: bytes) -> str:
    try:
        parsed = json.loads(payload.decode("utf-8"))
    except (UnicodeDecodeError, ValueError):
        return ""
    if not isinstance(parsed, dict):
        return ""
    return str(parsed.get("type") or "").strip().lower()


@dataclass(frozen=True)
class StreamDeps:
    """Injected per-connection streaming pipeline components."""

    audio_filter: Any
    vad: Any
    smart_turn: Any
    transcribe_fn: Callable[[bytes, dict[str, Any]], dict[str, Any]] | None = None


class TurnStreamSession:
    """In-memory streaming state machine for one WebSocket voice connection."""

    def __init__(
        self,
        input_filter: str,
        deps: StreamDeps,
        cfg: dict[str, Any],
        emit: Callable[[dict[str, Any]], Awaitable[None] | None],
    ) -> None:
        self.input_filter = input_filter
        self._filter = deps.audio_filter
        self._vad = deps.vad
        self._smart_turn = deps.smart_turn
        self._cfg = cfg
        self._emit = emit
        self._transcribe = deps.transcribe_fn or transcribe_parakeet
        self._raw_buf = bytearray()
        self._filtered_buf = bytearray()
        self._pre_roll: deque[bytes] = deque(maxlen=PRE_ROLL_FRAMES)
        self._speech_buf = bytearray()
        self._speaking = False
        self._last_vad_speaking = False
        self._silence_frames = 0
        self._reset_metrics()

    async def _send_event(self, payload: dict[str, Any]) -> None:
        await _maybe_await(self._emit(payload))

    def _reset_metrics(self) -> None:
        self._filter_ns = 0
        self._in_sq = 0.0
        self._in_n = 0
        self._out_sq = 0.0
        self._out_n = 0
        self._dropped_chunks = 0

    def _metrics(self) -> dict[str, Any]:
        in_db = _db_from_energy(self._in_sq, self._in_n)
        out_db = _db_from_energy(self._out_sq, self._out_n)
        return {
            "latencyMs": round(self._filter_ns / 1_000_000.0, 2),
            "suppressionDb": round(max(0.0, in_db - out_db), 2),
            "droppedChunks": self._dropped_chunks,
        }

    def _reset_turn(self, clear_io: bool = False) -> None:
        self._speaking = False
        self._last_vad_speaking = False
        self._silence_frames = 0
        self._speech_buf.clear()
        self._pre_roll.clear()
        if clear_io:
            self._raw_buf.clear()
            self._filtered_buf.clear()
        self._reset_metrics()
        _clear_smart_turn(self._smart_turn)

    async def _filter_chunk(self, chunk: bytes) -> None:
        in_sq, in_n = _pcm_energy(chunk)
        self._in_sq += in_sq
        self._in_n += in_n
        started = time.monotonic_ns()
        try:
            out = await _maybe_await(self._filter.filter(chunk))
        except Exception as exc:
            self._dropped_chunks += 1
            raise VoiceClientError(
                f"Selected input filter {self.input_filter} failed during streaming.", 503
            ) from exc
        self._filter_ns += time.monotonic_ns() - started
        if out:
            out_sq, out_n = _pcm_energy(out)
            self._out_sq += out_sq
            self._out_n += out_n
            self._filtered_buf.extend(out)

    async def _drain_raw(self) -> None:
        while len(self._raw_buf) >= CHUNK_BYTES:
            chunk = bytes(self._raw_buf[:CHUNK_BYTES])
            del self._raw_buf[:CHUNK_BYTES]
            await self._filter_chunk(chunk)

    async def _drain_frames(self) -> None:
        while len(self._filtered_buf) >= VAD_FRAME_BYTES:
            frame = bytes(self._filtered_buf[:VAD_FRAME_BYTES])
            del self._filtered_buf[:VAD_FRAME_BYTES]
            await self._process_frame(frame)

    async def _begin_speech(self, frame: bytes) -> None:
        self._speaking = True
        self._silence_frames = 0
        for prev in self._pre_roll:
            self._speech_buf.extend(prev)
        self._pre_roll.clear()
        self._speech_buf.extend(frame)
        await self._send_event({"type": "vad", "state": "speaking"})

    async def _check_end_of_turn(self, vad_quiet: bool, append_state: Any) -> bool:
        if len(self._speech_buf) >= MAX_SPEECH_BYTES:
            return True
        if self._silence_frames >= MAX_SILENCE_FRAMES:
            return True
        if _state_name(append_state) == "COMPLETE":
            eot_state, _ = await _maybe_await(self._smart_turn.analyze_end_of_turn())
            return _state_name(eot_state) == "COMPLETE"
        if vad_quiet:
            eot_state, _ = await _maybe_await(self._smart_turn.analyze_end_of_turn())
            return _state_name(eot_state) == "COMPLETE"
        return False

    async def _handle_idle_frame(self, frame: bytes, vad_name: str) -> None:
        if vad_name != "SPEAKING":
            self._pre_roll.append(frame)
            return
        self._last_vad_speaking = True
        await self._begin_speech(frame)
        await _maybe_await(self._smart_turn.append_audio(frame, True))

    def _update_last_vad(self, vad_name: str, is_speech: bool) -> bool:
        vad_quiet = self._last_vad_speaking and vad_name == "QUIET"
        if vad_name == "QUIET":
            self._last_vad_speaking = False
        elif is_speech or vad_name == "STOPPING":
            self._last_vad_speaking = True
        return vad_quiet

    async def _handle_active_frame(self, frame: bytes, vad_name: str, is_speech: bool) -> None:
        self._speech_buf.extend(frame)
        self._silence_frames = 0 if is_speech else self._silence_frames + 1
        append_state = await _maybe_await(self._smart_turn.append_audio(frame, is_speech))
        vad_quiet = self._update_last_vad(vad_name, is_speech)
        if await self._check_end_of_turn(vad_quiet, append_state):
            await self._finalize_turn()

    async def _process_frame(self, frame: bytes) -> None:
        vad_name = _state_name(await _maybe_await(self._vad.analyze_audio(frame)))
        is_speech = vad_name in ("SPEAKING", "STARTING")
        if not self._speaking:
            await self._handle_idle_frame(frame, vad_name)
            return
        await self._handle_active_frame(frame, vad_name, is_speech)

    async def _emit_transcript(self, wav_bytes: bytes, metrics: dict[str, Any]) -> None:
        try:
            result = self._transcribe(wav_bytes, self._cfg)
        except VoiceClientError as exc:
            await self._send_event(
                {
                    "type": "error",
                    "status": exc.status,
                    "error": exc.message,
                    "provider": "parakeet",
                }
            )
            return
        text = str(result.get("text") or "").strip()
        if not text:
            await self._send_event(
                {
                    "type": "transcript_empty",
                    "inputFilter": self.input_filter,
                    "turnDetector": TURN_DETECTOR_NAME,
                    "filterMetrics": metrics,
                }
            )
            return
        await self._send_event(
            {
                "type": "transcript",
                "text": text,
                "provider": result.get("provider", "parakeet"),
                "model": result.get("model", self._cfg["stt_model"]),
                "inputFilter": self.input_filter,
                "turnDetector": TURN_DETECTOR_NAME,
                "filterMetrics": metrics,
            }
        )

    async def _finalize_turn(self) -> None:
        if not self._speech_buf:
            self._reset_turn()
            return
        pcm = bytes(self._speech_buf)
        metrics = self._metrics()
        self._reset_turn()
        await self._send_event({"type": "vad", "state": "quiet"})
        await self._send_event(
            {
                "type": "turn_complete",
                "phase": "thinking",
                "turnDetector": TURN_DETECTOR_NAME,
            }
        )
        await self._emit_transcript(pcm_to_wav(pcm, TARGET_SAMPLE_RATE), metrics)

    async def process_pcm(self, pcm_bytes: bytes) -> None:
        """Buffer, filter, VAD-score, and turn-detect an incoming PCM16 chunk."""
        if not pcm_bytes:
            return
        self._raw_buf.extend(pcm_bytes)
        await self._drain_raw()
        await self._drain_frames()

    async def handle_control(self, payload: bytes) -> None:
        """Handle client JSON control frames (flush or barge_in)."""
        control_type = _parse_control(payload)
        if control_type == "barge_in":
            self._reset_turn(clear_io=True)
            return
        if control_type == "flush":
            if self._raw_buf:
                align = VOXLOCK_ALIGN_BYTES if self.input_filter == "voxlock" else CHUNK_BYTES
                _pad_bytes(self._raw_buf, align)
                await self._drain_raw()
            if self._filtered_buf:
                _pad_bytes(self._filtered_buf, VAD_FRAME_BYTES)
                await self._drain_frames()
            if self._speaking or self._speech_buf:
                await self._finalize_turn()


def _create_session(
    input_filter: str,
    audio_filter: Any,
    cfg: dict[str, Any],
    emit: Callable[[dict[str, Any]], Awaitable[None] | None],
) -> TurnStreamSession:
    stop_secs = float(cfg.get("vad_stop_secs", 0.2))
    deps = StreamDeps(
        audio_filter=audio_filter,
        vad=_create_vad(stop_secs),
        smart_turn=_create_smart_turn(),
        transcribe_fn=_stream_hooks.get("transcribe_fn") or transcribe_parakeet,
    )
    return TurnStreamSession(input_filter, deps, cfg, emit)


async def _dispatch_ws_message(session: TurnStreamSession, msg: dict[str, Any]) -> bool:
    if msg.get("type") == "websocket.disconnect":
        return False
    binary = msg.get("bytes")
    if binary is not None:
        await session.process_pcm(binary)
        return True
    text = msg.get("text")
    if text is not None:
        await session.handle_control(text.encode("utf-8"))
    return True


async def run_ws_session(ws: Any, input_filter: str, cfg: dict[str, Any]) -> None:
    """Run the streaming voice turn loop natively over an accepted ASGI WebSocket."""
    selected, audio_filter, release = _acquire_filter(input_filter)
    try:
        session = _create_session(selected, audio_filter, cfg, ws.send_json)
        while True:
            msg = await ws.receive()
            if not await _dispatch_ws_message(session, msg):
                return
    except VoiceClientError as exc:
        await ws.send_json(
            {"type": "error", "status": exc.status, "error": exc.message, "provider": "parakeet"}
        )
    except (BrokenPipeError, ConnectionResetError, OSError, RuntimeError):
        return None
    finally:
        release()
