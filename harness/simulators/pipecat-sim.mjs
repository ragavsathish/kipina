#!/usr/bin/env node
// Zero-dependency offline simulator of Kipinä's Slice 02 Pipecat SmallWebRTC + VoxLock/RNNoise sidecar.
// Mimics /health, /api/features, /api/offer, /api/transcribe, /api/speech, /api/barge-in, and /api/state
// with zero network/MLX deps so clean-room cycles verify @item-02-007..@item-02-011 offline.
import http from 'node:http';
import crypto from 'node:crypto';

const PORT = Number(process.env.PIPECAT_SIM_PORT ?? process.argv[2] ?? 18940);
const DEFAULT_FILTER = (process.env.VOICE_INPUT_FILTER ?? 'voxlock').trim().toLowerCase();
const VOXLOCK_READY = (process.env.PIPECAT_SIM_VOXLOCK_READY ?? '1') !== '0';
const SUPPORTED_FILTERS = ['voxlock', 'rnnoise'];
const sessions = new Map();

function readRaw(req) {
  return new Promise((resolve, reject) => {
    const chunks = [];
    req.on('data', (chunk) => chunks.push(chunk));
    req.on('end', () => resolve(Buffer.concat(chunks)));
    req.on('error', reject);
  });
}

async function readJson(req) {
  const raw = (await readRaw(req)).toString('utf8').trim();
  return raw ? JSON.parse(raw) : {};
}

function sendJson(res, status, payload) {
  const body = JSON.stringify(payload);
  res.writeHead(status, {
    'Content-Type': 'application/json; charset=utf-8',
    'Content-Length': Buffer.byteLength(body),
    'Cache-Control': 'no-store',
  });
  res.end(body);
}

function filterReady(name) {
  return name === 'rnnoise' ? true : name === 'voxlock' && VOXLOCK_READY;
}

function readyAlternatives(exclude) {
  return SUPPORTED_FILTERS.filter((f) => f !== exclude && filterReady(f));
}

function unreadyReason(name) {
  return name === 'voxlock' ? 'enrollment sample missing or invalid' : 'filter runtime unavailable';
}

function validateFilter(requested) {
  const name = (requested || DEFAULT_FILTER).trim().toLowerCase();
  if (!SUPPORTED_FILTERS.includes(name)) {
    return { status: 400, error: `Input filter ${name} is not supported; choose voxlock or rnnoise.` };
  }
  if (!filterReady(name)) {
    const alts = readyAlternatives(name);
    const reason = unreadyReason(name);
    const altHint = alts.length ? `Retry with ready filter ${alts.join(' or ')}` : 'Check host filter installation';
    return {
      status: 503,
      error: `Selected input filter ${name} is not ready (${reason}). ${altHint} or provide a valid 3-second mono 16kHz voice sample and inspect GET /api/voice/features.`,
      reason,
      readyAlternatives: alts,
      offers: ['StartVoiceSession', 'ReadVoiceDiagnostics'],
    };
  }
  return { ok: true, name };
}

function buildLocalAnswerSdp(pcId) {
  return [
    'v=0',
    'o=kipina-pipecat-sim 0 2 IN IP4 127.0.0.1',
    's=kipina-local-voice',
    't=0 0',
    'm=audio 9 UDP/TLS/RTP/SAVPF 111',
    'c=IN IP4 127.0.0.1',
    'a=rtpmap:111 opus/48000/2',
    'a=sendrecv',
    `a=ice-ufrag:${pcId.slice(0, 8)}`,
    'a=candidate:1 1 udp 2122260223 127.0.0.1 9 typ host',
    '',
  ].join('\r\n');
}

function buildSyntheticWav() {
  const samples = 1600;
  const buf = Buffer.alloc(44 + samples * 2);
  buf.write('RIFF', 0);
  buf.writeUInt32LE(36 + samples * 2, 4);
  buf.write('WAVEfmt ', 8);
  buf.writeUInt32LE(16, 16);
  buf.writeUInt16LE(1, 20);
  buf.writeUInt16LE(1, 22);
  buf.writeUInt32LE(16000, 24);
  buf.writeUInt32LE(32000, 28);
  buf.writeUInt16LE(2, 32);
  buf.writeUInt16LE(16, 34);
  buf.write('data', 36);
  buf.writeUInt32LE(samples * 2, 40);
  return buf;
}

function handleFeatures(res) {
  const active = SUPPORTED_FILTERS.includes(DEFAULT_FILTER) ? DEFAULT_FILTER : 'rnnoise';
  const reasons = VOXLOCK_READY ? {} : { voxlock: unreadyReason('voxlock') };
  return sendJson(res, 200, {
    audioLocalOnly: true,
    sttProvider: 'parakeet',
    whisperFallbackEnabled: false,
    audioFilter: {
      name: active,
      ready: filterReady(active),
      supported: SUPPORTED_FILTERS,
      readiness: { voxlock: VOXLOCK_READY, rnnoise: true },
      reasons,
    },
  });
}

function filterErrorPayload(checked, extra = {}) {
  const out = { error: checked.error, ...extra };
  if (checked.reason) out.reason = checked.reason;
  if (checked.readyAlternatives) out.readyAlternatives = checked.readyAlternatives;
  if (checked.offers) out.offers = checked.offers;
  return out;
}

function handleOffer(body, res) {
  if (!body.sdp || body.type !== 'offer') {
    return sendJson(res, 400, { error: 'invalid_offer', message: 'Expected {type:"offer", sdp:"..."}' });
  }
  const checked = validateFilter(body.inputFilter);
  if (!checked.ok) return sendJson(res, checked.status, filterErrorPayload(checked));
  const pcId = body.pc_id || `pc-${crypto.randomBytes(6).toString('hex')}`;
  const voiceSessionId = body.voiceSessionId || pcId;
  sessions.set(voiceSessionId, {
    pcId,
    voiceSessionId,
    inputFilter: checked.name,
    state: 'listening',
    bargeInCount: 0,
    audioLocalOnly: true,
    createdAt: Date.now(),
  });
  return sendJson(res, 200, {
    type: 'answer',
    sdp: buildLocalAnswerSdp(pcId),
    pc_id: pcId,
    voiceSessionId,
    inputFilter: checked.name,
    transport: 'small-webrtc-local',
    audioLocalOnly: true,
    datachannel: 'kipina-voice-events',
  });
}

async function handleTranscribe(req, res) {
  const checked = validateFilter(req.headers['x-voice-input-filter']);
  if (!checked.ok) return sendJson(res, checked.status, filterErrorPayload(checked, { provider: 'parakeet' }));
  const raw = await readRaw(req);
  if (raw.length < 44 || raw.subarray(0, 4).toString('ascii') !== 'RIFF') {
    return sendJson(res, 400, { error: 'Expected 16kHz mono WAV audio payload.', provider: 'parakeet' });
  }
  return sendJson(res, 200, {
    text: 'Simulated Parakeet transcript after input audio filtering.',
    provider: 'parakeet',
    model: 'parakeet-tdt-0.6b-v3',
    inputFilter: checked.name,
    filterMetrics: { latencyMs: 4.2, suppressionDb: 6.5, droppedChunks: 0 },
  });
}

async function handleSpeech(req, res) {
  const body = await readJson(req);
  if (!String(body.input || '').trim()) {
    return sendJson(res, 400, { error: 'Speech input must be nonempty.' });
  }
  const wav = buildSyntheticWav();
  res.writeHead(200, { 'Content-Type': 'audio/wav', 'Content-Length': wav.length, 'Cache-Control': 'no-store' });
  res.end(wav);
}

function handleBargeIn(body, res) {
  const started = Date.now();
  const id = body.voiceSessionId || body.pc_id || 'default';
  const existing = sessions.get(id) ?? { voiceSessionId: id, bargeInCount: 0 };
  existing.state = 'listening';
  existing.bargeInCount += 1;
  existing.lastBargeInAt = Date.now();
  sessions.set(id, existing);
  return sendJson(res, 200, {
    ok: true,
    voiceSessionId: id,
    state: 'listening',
    ttsCancelled: true,
    elapsedMs: Date.now() - started,
    bargeInCount: existing.bargeInCount,
  });
}

const WS_MAGIC = '258EAFA5-E914-47DA-95CA-C5AB0DC85B11';

function wsTextFrame(payload) {
  const data = Buffer.from(JSON.stringify(payload), 'utf8');
  if (data.length < 126) return Buffer.concat([Buffer.from([0x81, data.length]), data]);
  const hdr = Buffer.alloc(4);
  hdr[0] = 0x81;
  hdr[1] = 126;
  hdr.writeUInt16BE(data.length, 2);
  return Buffer.concat([hdr, data]);
}

function rejectUpgrade(socket, status, payload) {
  const body = JSON.stringify(payload);
  socket.write(`HTTP/1.1 ${status} Error\r\nContent-Type: application/json\r\nContent-Length: ${Buffer.byteLength(body)}\r\nConnection: close\r\n\r\n${body}`);
  socket.destroy();
}

function parseWsHeader(buf) {
  if (buf.length < 2) return null;
  const code = buf[1] & 0x7f;
  if (code < 126) return { len: code, off: 2 };
  if (code === 126) return buf.length < 4 ? null : { len: buf.readUInt16BE(2), off: 4 };
  return buf.length < 10 ? null : { len: Number(buf.readBigUInt64BE(2)), off: 10 };
}

function unmaskBytes(body, mask) {
  if (!mask) return Buffer.from(body);
  const out = Buffer.allocUnsafe(body.length);
  for (let i = 0; i < body.length; i += 1) out[i] = body[i] ^ mask[i & 3];
  return out;
}

function decodeWsFrame(buf) {
  const hdr = parseWsHeader(buf);
  if (!hdr) return null;
  const masked = (buf[1] & 0x80) !== 0;
  const maskEnd = hdr.off + (masked ? 4 : 0);
  if (buf.length < maskEnd + hdr.len) return null;
  const mask = masked ? buf.subarray(hdr.off, maskEnd) : null;
  const body = buf.subarray(maskEnd, maskEnd + hdr.len);
  return { opcode: buf[0] & 0x0f, payload: unmaskBytes(body, mask), rest: buf.subarray(maskEnd + hdr.len) };
}

function pcmRms(pcm) {
  const n = Math.floor(pcm.length / 2);
  if (n <= 0) return 0;
  let sumSq = 0;
  for (let i = 0; i < n; i += 1) {
    const s = pcm.readInt16LE(i * 2) / 32768;
    sumSq += s * s;
  }
  return Math.sqrt(sumSq / n);
}

const SIM_EMPTY_TRANSCRIPT = process.env.PIPECAT_SIM_EMPTY_TRANSCRIPT === '1';

function parseControlType(payload) {
  try {
    const parsed = JSON.parse(payload.toString('utf8'));
    return parsed && typeof parsed.type === 'string' ? parsed.type.trim().toLowerCase() : '';
  } catch {
    return '';
  }
}

function createStreamState(socket, inputFilter, emptyMode) {
  let speaking = false;
  let speechChunks = 0;
  let quietChunks = 0;

  function resetTurn() {
    speaking = false;
    speechChunks = 0;
    quietChunks = 0;
  }

  function completeTurn() {
    resetTurn();
    const metrics = { latencyMs: 4.2, suppressionDb: 6.5, droppedChunks: 0 };
    socket.write(wsTextFrame({ type: 'vad', state: 'quiet' }));
    socket.write(wsTextFrame({ type: 'turn_complete', phase: 'thinking', turnDetector: 'LocalSmartTurnAnalyzerV3' }));
    if (emptyMode) {
      socket.write(wsTextFrame({
        type: 'transcript_empty',
        inputFilter,
        turnDetector: 'LocalSmartTurnAnalyzerV3',
        filterMetrics: metrics,
      }));
      return;
    }
    socket.write(wsTextFrame({
      type: 'transcript',
      text: 'Simulated hands-free Parakeet transcript after Smart Turn completion.',
      provider: 'parakeet',
      model: 'parakeet-tdt-0.6b-v3',
      inputFilter,
      turnDetector: 'LocalSmartTurnAnalyzerV3',
      filterMetrics: metrics,
    }));
  }

  function onBinary(pcm) {
    const loud = pcmRms(pcm) >= 0.02;
    if (loud) {
      if (!speaking) {
        speaking = true;
        socket.write(wsTextFrame({ type: 'vad', state: 'speaking' }));
      }
      speechChunks += 1;
      quietChunks = 0;
      return;
    }
    if (!speaking) return;
    quietChunks += 1;
    if (speechChunks >= 2 && quietChunks >= 8) completeTurn();
  }

  function onText(payload) {
    const kind = parseControlType(payload);
    if (kind === 'barge_in') resetTurn();
    else if (kind === 'flush' && speaking) completeTurn();
  }

  return { onBinary, onText };
}

function dispatchWsFrame(socket, handlers, frame) {
  if (frame.opcode === 0x8) {
    socket.end();
    return false;
  }
  if (frame.opcode === 0x2) handlers.onBinary(frame.payload);
  else if (frame.opcode === 0x1) handlers.onText(frame.payload);
  return true;
}

function attachWsHandlers(socket, handlers) {
  let rx = Buffer.alloc(0);
  socket.on('data', (chunk) => {
    rx = Buffer.concat([rx, chunk]);
    for (let f = decodeWsFrame(rx); f; f = decodeWsFrame(rx)) {
      rx = f.rest;
      if (!dispatchWsFrame(socket, handlers, f)) return;
    }
  });
}

function handleUpgrade(req, socket) {
  const url = new URL(req.url ?? '/', `http://127.0.0.1:${PORT}`);
  if (url.pathname !== '/api/stream') return rejectUpgrade(socket, 404, { error: 'not_found' });
  const checked = validateFilter(url.searchParams.get('inputFilter') || req.headers['x-voice-input-filter']);
  if (!checked.ok) return rejectUpgrade(socket, checked.status, filterErrorPayload(checked, { provider: 'parakeet' }));
  const key = req.headers['sec-websocket-key'];
  if (!key) return rejectUpgrade(socket, 400, { error: 'Missing Sec-WebSocket-Key header.' });
  const accept = crypto.createHash('sha1').update(key + WS_MAGIC).digest('base64');
  socket.write(`HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: ${accept}\r\n\r\n`);
  socket.write(wsTextFrame({
    type: 'ready',
    inputFilter: checked.name,
    vad: { analyzer: 'DiagnosticSileroVADAnalyzer', stopSecs: 0.2 },
    turnDetector: 'LocalSmartTurnAnalyzerV3',
  }));
  const emptyMode = SIM_EMPTY_TRANSCRIPT || url.searchParams.get('simEmpty') === '1';
  attachWsHandlers(socket, createStreamState(socket, checked.name, emptyMode));
}

const ROUTES = {
  'GET /health': (_req, res) => sendJson(res, 200, { ok: true, service: 'pipecat-sim', transport: 'small-webrtc-local' }),
  'GET /api/features': (_req, res) => handleFeatures(res),
  'GET /api/state': (_req, res) => sendJson(res, 200, { ok: true, sessions: Array.from(sessions.values()) }),
  'POST /api/offer': async (req, res) => handleOffer(await readJson(req), res),
  'POST /api/transcribe': (req, res) => handleTranscribe(req, res),
  'POST /api/speech': (req, res) => handleSpeech(req, res),
  'POST /api/barge-in': async (req, res) => handleBargeIn(await readJson(req), res),
};

const server = http.createServer(async (req, res) => {
  const url = new URL(req.url ?? '/', `http://127.0.0.1:${PORT}`);
  const handler = ROUTES[`${req.method} ${url.pathname}`];
  return handler ? handler(req, res) : sendJson(res, 404, { error: 'not_found' });
});
server.on('upgrade', handleUpgrade);

server.listen(PORT, '127.0.0.1', () => {
  console.log(`[pipecat-sim] listening on http://127.0.0.1:${PORT}`);
});
