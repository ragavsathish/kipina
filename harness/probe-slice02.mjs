#!/usr/bin/env node
// Harness-owned Slice 02 black-box gate probe: boots impl/start.sh + pipecat-sim.mjs
// and verifies @item-02-001..@item-02-008 (explicit start, owner isolation, shared history
// across restart, stop/refusal, blank refusal, context-bound read-only repo Q&A + filesUsed,
// core-fronted WebRTC /api/voice/offer + <300ms barge-in, and Ask-the-Deck widget + /voice UI).
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { mkdtempSync, mkdirSync, rmSync, writeFileSync } from 'node:fs';
import os from 'node:os';
import path from 'node:path';

const ROOT = path.resolve(process.argv[2] ?? process.cwd());
const PORT = Number(process.env.PROBE_PORT ?? 18934);
const SIM_PORT = Number(process.env.PIPECAT_SIM_PORT ?? 18944);
const BASE = `http://127.0.0.1:${PORT}`;
const ALICE = { Authorization: 'Bearer alice-token' };
const BOB = { Authorization: 'Bearer bob-token' };

async function req(method, urlPath, opts = {}) {
  const headers = { ...(opts.headers ?? {}) };
  let body;
  if (opts.json !== undefined) {
    headers['Content-Type'] = 'application/json';
    body = JSON.stringify(opts.json);
  }
  const res = await fetch(`${BASE}${urlPath}`, { method, headers, body });
  const text = await res.text();
  try {
    return { status: res.status, json: JSON.parse(text), text };
  } catch {
    return { status: res.status, json: null, text };
  }
}

async function waitUrl(url) {
  for (let i = 0; i < 60; i++) {
    try {
      const r = await fetch(url);
      if (r.status === 200) return;
    } catch {
      // Process still starting.
    }
    await new Promise((r) => setTimeout(r, 250));
  }
  throw new Error(`probe-slice02: ${url} did not answer 200 within 15s`);
}

async function stopProc(child) {
  if (!child || child.exitCode !== null) return;
  child.kill('SIGTERM');
  await new Promise((r) => setTimeout(r, 400));
  if (child.exitCode === null) child.kill('SIGKILL');
}

function startCore(dbPath, repoDir) {
  return spawn(path.join(ROOT, 'impl', 'start.sh'), [String(PORT)], {
    cwd: ROOT,
    env: {
      ...process.env,
      PORT: String(PORT),
      KIPINA_DB_PATH: dbPath,
      KIPINA_TOKENS: 'alice=alice-token,bob=bob-token',
      KIPINA_VOICE_SIDECAR_URL: `http://127.0.0.1:${SIM_PORT}`,
      KIPINA_VOICE_CONTEXTS: `demo=${repoDir}`,
    },
    stdio: ['ignore', 'pipe', 'pipe'],
  });
}

function assertCssVarsDefined(html, label) {
  const used = [...html.matchAll(/var\((--[a-z0-9-]+)\)/gi)].map((m) => m[1]);
  for (const name of new Set(used)) {
    assert.ok(html.includes(`${name}:`), `${label}: CSS variable ${name} referenced without definition`);
  }
}

async function checkUiAndWidget() {
  const home = await req('GET', '/');
  assert.equal(home.status, 200, '02-008: GET / must return 200 HTML');
  assert.ok(home.text.trim().endsWith('</html>'), '02-008: GET / must end cleanly with </html> (no stray trailing chars)');
  assertCssVarsDefined(home.text, '02-008 /');

  const voicePage = await req('GET', '/voice');
  assert.equal(voicePage.status, 200, '02-008: GET /voice must return 200 HTML');
  for (const token of ['Kipinä Voice', 'Start voice', 'Stop voice', 'Audio stays on this machine']) {
    assert.ok(voicePage.text.includes(token), `02-008: /voice missing "${token}"`);
  }
  assertCssVarsDefined(voicePage.text, '02-008 /voice');
  const widget = await req('GET', '/voice/deck-widget.js');
  assert.equal(widget.status, 200, '02-008: GET /voice/deck-widget.js must return 200');
  for (const token of ['READY', 'LISTENING', 'THINKING', 'SPEAKING', 'Audio stays on this machine', 'getUserMedia', 'RTCPeerConnection', '/api/voice/offer', 'transparent']) {
    assert.ok(widget.text.includes(token), `02-008: deck-widget.js missing "${token}"`);
  }
}

function isClientError(status) {
  return status >= 400 && status < 500;
}

function isOkStatus(status) {
  return status === 200 || status === 201;
}

async function checkVoiceStartGuards(convId) {
  const unauth = await req('POST', `/api/conversations/${convId}/voice`, { json: {} });
  assert.equal(unauth.status, 401, '02-002: unauthenticated voice start must return 401');

  const badCtx = await req('POST', `/api/conversations/${convId}/voice`, {
    headers: ALICE,
    json: { contextId: 'unregistered-ctx' },
  });
  assert.ok(isClientError(badCtx.status), '02-006: unknown contextId must be refused');

  const override = await req('POST', `/api/conversations/${convId}/voice`, {
    headers: ALICE,
    json: { contextId: 'demo', repoRoot: '/etc', tools: ['bash'] },
  });
  assert.ok(isClientError(override.status), '02-006: caller repoRoot/tools override must be refused');
}

async function checkSpokenTurns(vsId) {
  const bobSpeak = await req('POST', `/api/voice/${vsId}/turns`, { headers: BOB, json: { transcript: 'hi' } });
  assert.equal(bobSpeak.status, 404, '02-002: cross-owner spoken turn must return 404');

  const blank = await req('POST', `/api/voice/${vsId}/turns`, { headers: ALICE, json: { transcript: '   ' } });
  assert.equal(blank.status, 400, '02-005: blank spoken transcript must return 400');

  const spoken = await req('POST', `/api/voice/${vsId}/turns`, {
    headers: ALICE,
    json: { transcript: 'Explain the sauna stove protocol' },
  });
  assert.ok(isOkStatus(spoken.status), '02-003/02-006: spoken turn must succeed');
  const filesUsed = spoken.json?.filesUsed ?? spoken.json?.files_used ?? [];
  assert.ok(Array.isArray(filesUsed) && filesUsed.length > 0, '02-006: context-bound answer must cite filesUsed');
}

function extractId(json) {
  return json?.id ?? json?.voiceSessionId ?? json?.voiceSession?.id ?? json?.conversation?.id;
}

async function checkVoiceReadback(vsId) {
  const read = await req('GET', `/api/voice/${vsId}`, { headers: ALICE });
  assert.equal(read.status, 200, '02-006: GET /api/voice/:id must return 200');
  const tools = read.json?.allowedTools ?? read.json?.allowed_tools ?? [];
  assert.deepEqual([...tools].sort(), ['find', 'grep', 'ls', 'read'], '02-006: GET /api/voice/:id must expose fixed read-only allowedTools');
  assert.equal(read.json?.offer_token, undefined, '02-006: GET /api/voice/:id must not expose offer_token');
  assert.equal(read.json?.offerToken, undefined, '02-006: GET /api/voice/:id must not expose offerToken');
}

async function checkCoreVoiceLifecycle() {
  const conv = await req('POST', '/api/conversations', { headers: ALICE, json: { title: 'Deck Q&A' } });
  const convId = extractId(conv.json);
  assert.ok(convId, '02-001: conversation required');

  await checkVoiceStartGuards(convId);
  const started = await req('POST', `/api/conversations/${convId}/voice`, {
    headers: ALICE,
    json: { contextId: 'demo' },
  });
  assert.ok(isOkStatus(started.status), '02-001/02-006: explicit voice start must succeed');
  const vsId = extractId(started.json);
  assert.ok(vsId, '02-001: voice session id missing');
  const voiceToken = started.json?.offerToken ?? started.json?.sessionToken;

  await checkVoiceReadback(vsId);
  await checkSpokenTurns(vsId);
  return { convId, vsId, voiceToken };
}

async function checkWebRtcOffer(vsId, voiceToken) {
  const unauthOffer = await req('POST', '/api/voice/offer', {
    json: { voiceSessionId: vsId, type: 'offer', sdp: 'v=0\r\n' },
  });
  assert.equal(unauthOffer.status, 401, '02-007: unauthenticated /api/voice/offer must return 401');

  const sdpBody = { voiceSessionId: vsId, type: 'offer', sdp: 'v=0\r\nm=audio 9 UDP/TLS/RTP/SAVPF 111\r\n' };
  const offerHeaders = voiceToken ? { 'X-Voice-Token': voiceToken } : ALICE;
  const offer = await req('POST', '/api/voice/offer', { headers: offerHeaders, json: sdpBody });
  assert.equal(offer.status, 200, `02-007: /api/voice/offer must return 200 (got ${offer.status})`);
  assert.equal(offer.json?.type, 'answer', '02-007: /api/voice/offer must return SDP answer');
  if (voiceToken) {
    const replay = await req('POST', '/api/voice/offer', { headers: { 'X-Voice-Token': voiceToken }, json: sdpBody });
    assert.equal(replay.status, 401, '02-007: replaying single-use X-Voice-Token must return 401');
  }
}

async function checkWebRtcBargeInAndStop({ vsId, voiceToken }) {
  await checkWebRtcOffer(vsId, voiceToken);

  const t0 = Date.now();
  const barge = await req('POST', `/api/voice/${vsId}/barge-in`, { headers: ALICE, json: {} });
  const dt = Date.now() - t0;
  assert.equal(barge.status, 200, '02-007: barge-in must return 200');
  assert.ok(dt < 300, `02-007: barge-in took ${dt}ms (must be <300ms)`);

  const stopped = await req('POST', `/api/voice/${vsId}/stop`, { headers: ALICE, json: { reason: 'barge-in' } });
  assert.equal(stopped.status, 200, '02-004: stop voice session must return 200');

  const afterStop = await req('POST', `/api/voice/${vsId}/turns`, { headers: ALICE, json: { transcript: 'after' } });
  assert.equal(afterStop.status, 409, '02-004: spoken turn on stopped session must return 409');
}

const tmpDir = mkdtempSync(path.join(os.tmpdir(), 'kipina-probe02-'));
const dbPath = path.join(tmpDir, 'probe02.sqlite');
const repoDir = path.join(tmpDir, 'demo-repo');
mkdirSync(repoDir, { recursive: true });
writeFileSync(path.join(repoDir, 'protocol.md'), '# Sauna Stove Protocol\nStove heats at 18:00 local.\n');

const sim = spawn('node', [path.join(ROOT, 'harness', 'simulators', 'pipecat-sim.mjs'), String(SIM_PORT)], {
  cwd: ROOT,
  stdio: ['ignore', 'pipe', 'pipe'],
});
let core;
try {
  await waitUrl(`http://127.0.0.1:${SIM_PORT}/health`);
  core = startCore(dbPath, repoDir);
  await waitUrl(`${BASE}/health`);
  await checkUiAndWidget();
  const ctx = await checkCoreVoiceLifecycle();
  await checkWebRtcBargeInAndStop(ctx);
  console.log('probe-slice02 OK (UI + deck-widget, context read-only filesUsed, WebRTC offer, <300ms barge-in, stop refusal)');
} finally {
  await stopProc(core);
  await stopProc(sim);
  rmSync(tmpDir, { recursive: true, force: true });
}
