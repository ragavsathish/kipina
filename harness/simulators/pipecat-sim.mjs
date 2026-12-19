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

server.listen(PORT, '127.0.0.1', () => {
  console.log(`[pipecat-sim] listening on http://127.0.0.1:${PORT}`);
});
