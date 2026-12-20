#!/usr/bin/env node
// Harness-owned Slice 05 black-box gate probe: boots impl/start.sh and verifies
// @item-05-001..@item-05-006 (multimodal canvas creation, append-only version lineage
// across SIGKILL restart, 401/404 owner isolation, promote-to-knowledge linkage,
// unsupported modality & blank content refusals, and first-party ui:// MCP Apps
// catalog, strict-CSP resource delivery, and /canvas + /voice MCP App host assets).
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { mkdtempSync, rmSync } from 'node:fs';
import os from 'node:os';
import path from 'node:path';

const ROOT = path.resolve(process.argv[2] ?? process.cwd());
const PORT = Number(process.env.PROBE_PORT ?? 18936);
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
  let json = null;
  try {
    json = JSON.parse(text);
  } catch {
    json = null;
  }
  return { status: res.status, headers: res.headers, json, text };
}

async function waitHealth() {
  for (let i = 0; i < 60; i++) {
    try {
      const r = await fetch(`${BASE}/health`);
      if (r.status === 200) return;
    } catch {
      // Server still booting.
    }
    await new Promise((r) => setTimeout(r, 250));
  }
  throw new Error(`probe-slice05: ${BASE}/health did not answer 200 within 15s`);
}

function startCore(dbPath) {
  return spawn(path.join(ROOT, 'impl', 'start.sh'), [String(PORT)], {
    cwd: ROOT,
    env: {
      ...process.env,
      PORT: String(PORT),
      KIPINA_DB_PATH: dbPath,
      KIPINA_TOKENS: 'alice=alice-token,bob=bob-token',
    },
    stdio: ['ignore', 'pipe', 'pipe'],
  });
}

async function killCore(child, sig = 'SIGTERM') {
  if (!child || child.exitCode !== null) return;
  child.kill(sig);
  await new Promise((r) => setTimeout(r, 500));
  if (child.exitCode === null) child.kill('SIGKILL');
}

function assertCssVarsDefined(html, label) {
  const used = [...html.matchAll(/var\((--[a-z0-9-]+)\)/gi)].map((m) => m[1]);
  for (const name of new Set(used)) {
    assert.ok(html.includes(`${name}:`), `${label}: CSS variable ${name} missing definition`);
  }
}

async function checkUiAndMcpAssets() {
  const page = await req('GET', '/canvas');
  assert.equal(page.status, 200, '05: GET /canvas must return 200 HTML');
  assert.ok(page.text.trim().endsWith('</html>'), '05: /canvas must end cleanly with </html>');
  assertCssVarsDefined(page.text, '05 /canvas');
  for (const token of ['Multimodal canvas', 'transformReply', 'saveCanvasEdit', 'readCanvas', 'promoteCanvasInsight', 'mcp-app-host.js']) {
    assert.ok(page.text.includes(token), `05: /canvas missing "${token}"`);
  }

  const hostJs = await req('GET', '/assets/mcp-app-host.js');
  assert.equal(hostJs.status, 200, '05-006: GET /assets/mcp-app-host.js must return 200');
  for (const token of ['ui/initialize', 'ui/notifications/tool-result', 'ui/notifications/host-context-changed', 'allow-scripts']) {
    assert.ok(hostJs.text.includes(token), `05-006: mcp-app-host.js missing "${token}"`);
  }

  const voice = await req('GET', '/voice');
  assert.equal(voice.status, 200, '05-006: GET /voice must return 200');
  assert.ok(voice.text.includes('mcp-app-host.js'), '05-006: /voice must include mcp-app-host.js');
}

async function checkMcpAppsEndpoints() {
  const unauthList = await req('GET', '/api/mcp-apps');
  assert.equal(unauthList.status, 401, '05-006: unauthenticated GET /api/mcp-apps must return 401');

  const list = await req('GET', '/api/mcp-apps', { headers: ALICE });
  assert.equal(list.status, 200, '05-006: authenticated GET /api/mcp-apps must return 200');
  const uris = (list.json?.apps ?? []).map((a) => a.resourceUri);
  for (const uri of ['ui://diagram/main', 'ui://slides/main', 'ui://canvas/main', 'ui://audio-transform/main']) {
    assert.ok(uris.includes(uri), `05-006: catalog missing ${uri}`);
  }

  const badScheme = await req('GET', '/api/mcp-apps/resource?uri=https://evil.example/x', { headers: ALICE });
  assert.equal(badScheme.status, 400, '05-006: non-ui:// URI must return 400');

  const unknownUri = await req('GET', '/api/mcp-apps/resource?uri=ui://unknown/main', { headers: ALICE });
  assert.equal(unknownUri.status, 404, '05-006: unknown ui:// URI must return 404');

  const res = await req('GET', '/api/mcp-apps/resource?uri=ui://diagram/main', { headers: ALICE });
  assert.equal(res.status, 200, '05-006: valid ui://diagram/main must return 200');
  const csp = res.headers.get('content-security-policy') || '';
  assert.ok(csp.includes("default-src 'none'"), `05-006: strict CSP required, got "${csp}"`);
  assert.ok(res.text.includes('ui/initialize'), '05-006: MCP App resource must implement ui/initialize');
}

async function checkRefusals(convId) {
  const before = await req('GET', '/api/canvas', { headers: ALICE });
  assert.equal(before.status, 200, '05-001: GET /api/canvas must return 200');
  const beforeCount = (before.json?.canvases ?? []).length;
  const beforeEvents = before.json?.eventCount;
  assert.equal(typeof beforeEvents, 'number', '05-001: GET /api/canvas must expose numeric eventCount');

  const unauth = await req('POST', '/api/canvas', {
    json: { conversationId: convId, modality: 'diagram', title: 'T', content: 'A -> B' },
  });
  assert.equal(unauth.status, 401, '05-003: unauthenticated POST /api/canvas must return 401');

  const badMod = await req('POST', '/api/canvas', {
    headers: ALICE,
    json: { conversationId: convId, modality: 'hologram', title: 'T', content: 'A -> B' },
  });
  assert.equal(badMod.status, 400, '05-005: unsupported modality must return 400');
  for (const m of ['diagram', 'slides', 'canvas', 'audio_transform']) {
    assert.ok((badMod.json?.error || '').includes(m), `05-005: refusal must name ${m}`);
  }

  const blank = await req('POST', '/api/canvas', {
    headers: ALICE,
    json: { conversationId: convId, modality: 'diagram', title: '  ', content: '  ' },
  });
  assert.equal(blank.status, 400, '05-005: blank title/content must return 400');

  const after = await req('GET', '/api/canvas', { headers: ALICE });
  assert.equal((after.json?.canvases ?? []).length, beforeCount, '05-005: refused requests must append zero canvases');
  assert.equal(after.json?.eventCount, beforeEvents, '05-005: refused requests must append zero domain events');
}

async function checkPromoteAndKnowledge(id, convId) {
  const promoted = await req('POST', `/api/canvas/${id}/promote`, {
    headers: ALICE,
    json: { title: 'MCP App boundary decision', summary: 'Canvas views render inside opaque-origin iframes.' },
  });
  assert.equal(promoted.status, 201, '05-004: promote insight must return 201');
  assert.equal(promoted.json?.status, 'proposed', '05-004: promoted note must be proposed');
  assert.equal(promoted.json?.sourceCanvasId, id, '05-004: promoted note must link sourceCanvasId');
  assert.equal(promoted.json?.sourceConversationId, convId, '05-004: promoted note must link sourceConversationId');

  const klist = await req('GET', '/api/knowledge?status=proposed', { headers: ALICE });
  assert.equal(klist.status, 200, '05-004: GET /api/knowledge must return 200');
  const found = (klist.json?.notes ?? []).find((n) => n.id === promoted.json.id);
  assert.ok(found, '05-004: promoted note must appear in GET /api/knowledge');
  assert.equal(found.sourceCanvasId, id, '05-004: GET /api/knowledge must preserve sourceCanvasId');
}

async function checkCanvasLifecycle(convId) {
  const created = await req('POST', '/api/canvas', {
    headers: ALICE,
    json: { conversationId: convId, modality: 'diagram', title: 'Discovery to C4 flow', content: 'Event Storming -> Event Modeling -> C4' },
  });
  assert.equal(created.status, 201, `05-001: create canvas expected 201, got ${created.status}`);
  const id = created.json?.id ?? created.json?.canvasId;
  assert.ok(id, '05-001: canvas id missing');
  assert.equal(created.json?.version, 1, '05-001: initial version must be 1');
  assert.equal(created.json?.resourceUri, 'ui://diagram/main', '05-006: diagram canvas must bind ui://diagram/main');

  const bobRead = await req('GET', `/api/canvas/${id}`, { headers: BOB });
  assert.equal(bobRead.status, 404, '05-003: cross-owner canvas read must return 404');
  const bobEdit = await req('POST', `/api/canvas/${id}/edits`, { headers: BOB, json: { content: 'hacked' } });
  assert.equal(bobEdit.status, 404, '05-003: cross-owner canvas edit must return 404');

  const edited = await req('POST', `/api/canvas/${id}/edits`, {
    headers: ALICE,
    json: { content: 'Event Storming -> Event Modeling -> C4 -> MCP App', summary: 'Added MCP App stage' },
  });
  assert.equal(edited.status, 201, '05-002: save edit must return 201');
  assert.equal(edited.json?.version, 2, '05-002: saved edit must advance version to 2');

  await checkPromoteAndKnowledge(id, convId);
  return id;
}

const tmpDir = mkdtempSync(path.join(os.tmpdir(), 'kipina-probe05-'));
const dbPath = path.join(tmpDir, 'probe05.sqlite');
let core = startCore(dbPath);
try {
  await waitHealth();
  await checkUiAndMcpAssets();
  await checkMcpAppsEndpoints();
  const conv = await req('POST', '/api/conversations', { headers: ALICE, json: { title: 'Canvas session' } });
  assert.equal(conv.status, 201);
  const convId = conv.json.id;
  await checkRefusals(convId);
  const canvasId = await checkCanvasLifecycle(convId);

  await killCore(core, 'SIGKILL');
  core = startCore(dbPath);
  await waitHealth();

  const after = await req('GET', `/api/canvas/${canvasId}`, { headers: ALICE });
  assert.equal(after.status, 200, '05-002: canvas must survive SIGKILL');
  assert.equal(after.json?.versions?.length, 2, '05-002: both v1 and v2 must survive SIGKILL');
  assert.equal(after.json.versions[0].version, 1);
  assert.equal(after.json.versions[1].version, 2);
  const evTypes = (after.json?.events ?? []).map((e) => e.eventType);
  assert.deepEqual(evTypes, ['CanvasCreated', 'CanvasVersionSaved', 'CanvasInsightPromoted'], '05-001/05-002/05-004: durable domain events must survive SIGKILL');
  console.log('probe-slice05 OK (UI + MCP Apps host, 4 modalities, append-only v1/v2 & durable events across SIGKILL, 401/404 isolation, promote-to-knowledge sourceCanvasId, strict CSP)');
} finally {
  await killCore(core, 'SIGTERM');
  rmSync(tmpDir, { recursive: true, force: true });
}
