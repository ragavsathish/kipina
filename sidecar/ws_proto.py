"""Zero-dependency RFC 6455 WebSocket framing helper for Kipinä's voice sidecar.

Operates directly over BaseHTTPRequestHandler streams so ThreadingHTTPServer
serves HTTP and GET /api/stream WebSockets on port 18940 with zero extra deps.
Audio and transcript payloads are handled strictly in memory with zero logging.
"""
from __future__ import annotations

import base64
import hashlib
import json
import struct
import threading
from typing import Any, BinaryIO

WS_MAGIC = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"
MAX_FRAME_BYTES = 1024 * 1024

OP_CONT = 0x0
OP_TEXT = 0x1
OP_BINARY = 0x2
OP_CLOSE = 0x8
OP_PING = 0x9
OP_PONG = 0xA


class WebSocketError(Exception):
    """Protocol violation or oversized frame on a WebSocket connection."""


def compute_accept_key(client_key: str) -> str:
    """Compute the RFC 6455 Sec-WebSocket-Accept header value."""
    digest = hashlib.sha1((client_key.strip() + WS_MAGIC).encode("ascii")).digest()
    return base64.b64encode(digest).decode("ascii")


def accept_upgrade(handler: Any) -> bool:
    """Validate WebSocket upgrade headers and write a 101 Switching Protocols reply."""
    upgrade = (handler.headers.get("Upgrade") or "").strip().lower()
    client_key = (handler.headers.get("Sec-WebSocket-Key") or "").strip()
    if upgrade != "websocket" or not client_key:
        return False
    accept = compute_accept_key(client_key)
    response = (
        "HTTP/1.1 101 Switching Protocols\r\n"
        "Upgrade: websocket\r\n"
        "Connection: Upgrade\r\n"
        f"Sec-WebSocket-Accept: {accept}\r\n"
        "\r\n"
    ).encode("ascii")
    handler.wfile.write(response)
    handler.wfile.flush()
    return True


def _read_exact(rfile: BinaryIO, count: int) -> bytes | None:
    if count <= 0:
        return b""
    chunks: list[bytes] = []
    remaining = count
    while remaining > 0:
        part = rfile.read(remaining)
        if not part:
            return None
        chunks.append(part)
        remaining -= len(part)
    return b"".join(chunks)


def _read_length(rfile: BinaryIO, code: int) -> int | None:
    if code < 126:
        return code
    if code == 126:
        raw = _read_exact(rfile, 2)
        return struct.unpack("!H", raw)[0] if raw is not None else None
    raw = _read_exact(rfile, 8)
    return struct.unpack("!Q", raw)[0] if raw is not None else None


def _unmask(payload: bytes, mask: bytes | None) -> bytes:
    if not mask or not payload:
        return payload
    repeated = (mask * ((len(payload) + 3) // 4))[: len(payload)]
    xored = int.from_bytes(payload, "big") ^ int.from_bytes(repeated, "big")
    return xored.to_bytes(len(payload), "big")


def _read_raw_frame(rfile: BinaryIO, max_bytes: int) -> tuple[bool, int, bytes] | None:
    header = _read_exact(rfile, 2)
    if header is None:
        return None
    fin = bool(header[0] & 0x80)
    opcode = header[0] & 0x0F
    masked = bool(header[1] & 0x80)
    length = _read_length(rfile, header[1] & 0x7F)
    if length is None:
        return None
    if length > max_bytes:
        raise WebSocketError("WebSocket frame exceeds 1 MB limit.")
    mask = _read_exact(rfile, 4) if masked else b""
    if mask is None:
        return None
    body = _read_exact(rfile, length)
    if body is None:
        return None
    return fin, opcode, _unmask(body, mask or None)


class _FrameAssembler:
    """Reassemble fragmented RFC 6455 client data messages within max_bytes."""

    def __init__(self, max_bytes: int) -> None:
        self._max_bytes = max_bytes
        self._opcode: int | None = None
        self._parts: list[bytes] = []
        self._total = 0

    def _start_or_return(self, fin: bool, opcode: int, payload: bytes) -> tuple[int, bytes] | None:
        if opcode == OP_CONT:
            raise WebSocketError("Unexpected continuation frame.")
        if fin:
            return opcode, payload
        self._opcode = opcode
        self._parts = [payload]
        self._total = len(payload)
        return None

    def push(self, fin: bool, opcode: int, payload: bytes) -> tuple[int, bytes] | None:
        if self._opcode is None:
            return self._start_or_return(fin, opcode, payload)
        if opcode != OP_CONT:
            raise WebSocketError("Expected continuation frame.")
        self._total += len(payload)
        if self._total > self._max_bytes:
            raise WebSocketError("Fragmented WebSocket message exceeds 1 MB limit.")
        self._parts.append(payload)
        if not fin:
            return None
        return self._opcode, b"".join(self._parts)


def _handle_control(
    opcode: int, payload: bytes, wfile: BinaryIO | None, lock: threading.Lock | None
) -> bool:
    if opcode == OP_PING and wfile is not None:
        send_pong(wfile, payload, lock=lock)
    return opcode == OP_CLOSE


def _step_frame(
    assembler: _FrameAssembler,
    raw: tuple[bool, int, bytes],
    wfile: BinaryIO | None,
    lock: threading.Lock | None,
) -> tuple[int, bytes] | None:
    fin, opcode, payload = raw
    if opcode >= OP_CLOSE:
        return (OP_CLOSE, payload) if _handle_control(opcode, payload, wfile, lock) else None
    return assembler.push(fin, opcode, payload)


def read_frame(
    rfile: BinaryIO,
    wfile: BinaryIO | None = None,
    lock: threading.Lock | None = None,
    max_bytes: int = MAX_FRAME_BYTES,
) -> tuple[int, bytes] | None:
    """Read one complete (possibly fragmented) RFC 6455 message silently."""
    assembler = _FrameAssembler(max_bytes)
    while True:
        raw = _read_raw_frame(rfile, max_bytes)
        if raw is None:
            return None
        message = _step_frame(assembler, raw, wfile, lock)
        if message is not None:
            return message


def _encode_frame(opcode: int, payload: bytes) -> bytes:
    first = 0x80 | (opcode & 0x0F)
    size = len(payload)
    if size < 126:
        header = bytes((first, size))
    elif size < 65536:
        header = struct.pack("!BBH", first, 126, size)
    else:
        header = struct.pack("!BBQ", first, 127, size)
    return header + payload


def _write_frame(
    wfile: BinaryIO, opcode: int, payload: bytes, lock: threading.Lock | None = None
) -> None:
    frame = _encode_frame(opcode, payload)
    if lock is not None:
        with lock:
            wfile.write(frame)
            wfile.flush()
    else:
        wfile.write(frame)
        wfile.flush()


def send_text(
    wfile: BinaryIO, payload: str | dict[str, Any] | list[Any], lock: threading.Lock | None = None
) -> None:
    """Send a JSON-serializable object or text string as a single text frame."""
    encoded = (
        json.dumps(payload).encode("utf-8")
        if isinstance(payload, (dict, list))
        else str(payload).encode("utf-8")
    )
    _write_frame(wfile, OP_TEXT, encoded, lock=lock)


def send_pong(
    wfile: BinaryIO, payload: bytes = b"", lock: threading.Lock | None = None
) -> None:
    """Send a WebSocket pong control frame echoing up to 125 payload bytes."""
    _write_frame(wfile, OP_PONG, payload[:125], lock=lock)


def send_close(
    wfile: BinaryIO, code: int = 1000, reason: str = "", lock: threading.Lock | None = None
) -> None:
    """Send a close control frame best-effort without raising on closed sockets."""
    payload = struct.pack("!H", code) + reason.encode("utf-8")[:123]
    try:
        _write_frame(wfile, OP_CLOSE, payload, lock=lock)
    except (BrokenPipeError, ConnectionResetError, OSError):
        return None
