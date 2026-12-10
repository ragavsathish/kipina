#!/usr/bin/env node
// Zero-dependency offline simulator of Kipinä's Slice 02 Pipecat SmallWebRTC voice sidecar.
// Mimics SmallWebRTCTransport (/api/offer -> SDP answer + local-only ICE), sub-300ms
// barge-in (/api/barge-in), and session status (/health, /api/state) with zero network/MLX deps.
import http from 'node:http';
import crypto from 'node:crypto';

const PORT = Number(process.env.PIPECAT_SIM_PORT ?? process.argv[2] ?? 18940);
const sessions = new Map();

function readJson(req) {
  return new Promise((resolve, reject) => {
    let raw = '';
    req.on('data', (chunk) => {
      raw += chunk;
    });
    req.on('end', () => {
      try {
        resolve(raw.trim() ? JSON.parse(raw) : {});
      } catch (err) {
        reject(err);
      }
    });
    req.on('error', reject);
  });
}

function sendJson(res, status, payload) {
  const body = JSON.stringify(payload);
  res.writeHead(status, {
    'Content-Type': 'application/json; charset=utf-8',
    'Content-Length': Buffer.byteLength(body),
  });
  res.end(body);
}

function buildLocalAnswerSdp(pcId) {
  return [
    'v=0',
    `o=kipina-pipecat-sim 0 2 IN IP4 127.0.0.1`,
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

function handleOffer(body, res) {
  if (!body.sdp || body.type !== 'offer') {
    return sendJson(res, 400, { error: 'invalid_offer', message: 'Expected {type:"offer", sdp:"..."}' });
  }
  const pcId = body.pc_id || `pc-${crypto.randomBytes(6).toString('hex')}`;
  const voiceSessionId = body.voiceSessionId || pcId;
  sessions.set(voiceSessionId, {
    pcId,
    voiceSessionId,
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
    transport: 'small-webrtc-local',
    audioLocalOnly: true,
    datachannel: 'kipina-voice-events',
  });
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

const server = http.createServer(async (req, res) => {
  const url = new URL(req.url ?? '/', `http://127.0.0.1:${PORT}`);
  if (req.method === 'GET' && url.pathname === '/health') {
    return sendJson(res, 200, { ok: true, service: 'pipecat-sim', transport: 'small-webrtc-local' });
  }
  if (req.method === 'GET' && url.pathname === '/api/state') {
    return sendJson(res, 200, { ok: true, sessions: Array.from(sessions.values()) });
  }
  if (req.method === 'POST' && url.pathname === '/api/offer') {
    return handleOffer(await readJson(req), res);
  }
  if (req.method === 'POST' && url.pathname === '/api/barge-in') {
    return handleBargeIn(await readJson(req), res);
  }
  return sendJson(res, 404, { error: 'not_found' });
});

server.listen(PORT, '127.0.0.1', () => {
  console.log(`[pipecat-sim] listening on http://127.0.0.1:${PORT}`);
});
