#!/usr/bin/env node
// Harness-owned Slice 01 gate probe: boots impl/start.sh and verifies all
// critical public wire contracts (UI shell, cross-owner 404, turns readback,
// loopback proxy auth, live KIPINA_ACP_CMD stdio delegation, and cancel + audit).
import assert from 'node:assert/strict';
import { execFileSync, spawn } from 'node:child_process';
import { mkdtempSync, rmSync } from 'node:fs';
import os from 'node:os';
import path from 'node:path';

const ROOT = path.resolve(process.argv[2] ?? process.cwd());
const PORT = Number(process.env.PROBE_PORT ?? 18932);
const BASE = `http://127.0.0.1:${PORT}`;
const ALICE = { Authorization: 'Bearer alice-token' };
const BOB = { Authorization: 'Bearer bob-token' };
const TERMINAL_STATUSES = new Set(['completed', 'failed', 'cancelled']);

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

async function waitHealthy() {
  for (let i = 0; i < 60; i++) {
    try {
      const r = await req('GET', '/health');
      if (r.status === 200) return;
    } catch {
      // Server still starting.
    }
    await new Promise((r) => setTimeout(r, 250));
  }
  throw new Error('probe-slice01: impl/start.sh did not answer /health within 15s');
}

async function waitTaskDone(taskId, timeoutMs = 10_000) {
  const deadline = Date.now() + timeoutMs;
  while (Date.now() < deadline) {
    const r = await req('GET', `/api/tasks/${taskId}`, { headers: ALICE });
    const status = r.json?.status ?? r.json?.task?.status;
    if (TERMINAL_STATUSES.has(status)) return { status, body: r.json };
    await new Promise((res) => setTimeout(res, 150));
  }
  throw new Error(`probe-slice01: task ${taskId} did not settle within ${timeoutMs}ms`);
}

function startServer(dbPath, extraEnv = {}) {
  return spawn(path.join(ROOT, 'impl', 'start.sh'), [String(PORT)], {
    cwd: ROOT,
    env: {
      ...process.env,
      PORT: String(PORT),
      KIPINA_DB_PATH: dbPath,
      KIPINA_TOKENS: 'alice=alice-token,bob=bob-token',
      ...extraEnv,
    },
    stdio: ['ignore', 'pipe', 'pipe'],
  });
}

async function stopServer(child) {
  if (!child || child.exitCode !== null) return;
  child.kill('SIGTERM');
  await new Promise((r) => setTimeout(r, 400));
  if (child.exitCode === null) child.kill('SIGKILL');
}

async function withServer(dbPath, extraEnv, fn) {
  const srv = startServer(dbPath, extraEnv);
  try {
    await waitHealthy();
    return await fn();
  } finally {
    await stopServer(srv);
  }
}

async function checkUiAuthAndTurns() {
  const ui = await req('GET', '/');
  assert.equal(ui.status, 200, 'UI: GET / must return 200 HTML shell');
  for (const href of ['/voice', '/canvas', '/knowledge']) {
    assert.ok(ui.text.includes(href), `UI: GET / missing navigation link ${href}`);
  }
  assert.ok(!ui.text.includes('/assets/workspace.js'), 'UI: GET / must not load retired custom workspace.js chat UI (ADR-011)');
  assert.ok(!ui.text.includes('toolname="submitTurn"'), 'UI: GET / must not render retired custom chat composer (ADR-011)');
  const proxyOk = await req('GET', '/api/workspace', { headers: { 'Tailscale-User-Login': 'alice' } });
  assert.equal(proxyOk.status, 200, '01-009: loopback Tailscale-User-Login must return 200');
  const spoof = await req('GET', '/api/workspace', { headers: { 'X-Owner': 'alice' } });
  assert.equal(spoof.status, 401, '01-009: spoofed X-Owner must return 401');

  const conv = await req('POST', '/api/conversations', { headers: ALICE, json: { title: 'Probe' } });
  const convId = conv.json?.id ?? conv.json?.conversation?.id;
  assert.ok(convId, '01-003: POST /api/conversations must return conversation id');
  await req('POST', `/api/conversations/${convId}/turns`, {
    headers: ALICE,
    json: { content: 'Summarize today', text: 'Summarize today' },
  });
  const readConv = await req('GET', `/api/conversations/${convId}`, { headers: ALICE });
  assert.equal(readConv.status, 200, '01-003: GET /api/conversations/:id must return 200');
  assert.ok(readConv.text.includes('Summarize today'), '01-003: GET /api/conversations/:id must include saved turn');
  const ws = await req('GET', '/api/workspace', { headers: ALICE });
  assert.ok(ws.text.includes('Summarize today'), '01-003: GET /api/workspace must include saved turns');
}

function taskIdOf(json) {
  return json?.id ?? json?.task?.id;
}

function taskStatusOf(json) {
  return json?.status ?? json?.task?.status;
}

function assertCancelAccepted(res, msg) {
  assert.ok([200, 202].includes(res.status), msg);
}

async function checkAcpRun() {
  const t1 = await req('POST', '/api/tasks', {
    headers: ALICE,
    json: { requestId: 'probe-acp-1', instruction: 'Run ACP check', workspace: 'main' },
  });
  const id1 = taskIdOf(t1.json);
  assert.ok(id1, '01-011: POST /api/tasks must return task id');
  const done1 = await waitTaskDone(id1);
  assert.equal(done1.status, 'completed', '01-011: ACP task must complete');
  const audit1 = await req('GET', `/api/tasks/${id1}/audit`, { headers: ALICE });
  assert.ok(/acp|sim|tool/i.test(audit1.text), '01-011: audit must record ACP agent/tool trace');
  const bobCancel = await req('POST', `/api/tasks/${id1}/cancel`, { headers: BOB });
  assert.equal(bobCancel.status, 404, `01-002: cross-owner cancel must return 404 (got ${bobCancel.status})`);
  const badCancel = await req('POST', `/api/tasks/${id1}/cancel`, { headers: ALICE });
  assert.equal(badCancel.status, 409, `01-012: cancel on completed task must return 409 (got ${badCancel.status})`);
}

async function checkBlankAcpFallback() {
  const t = await req('POST', '/api/tasks', {
    headers: ALICE,
    json: { requestId: 'probe-acp-blank', instruction: 'Offline blank env', workspace: 'main' },
  });
  const id = taskIdOf(t.json);
  assert.ok(id, '01-011: blank KIPINA_ACP_CMD task must be accepted');
  const done = await waitTaskDone(id);
  assert.equal(done.status, 'completed', `01-011: blank KIPINA_ACP_CMD must complete offline (got ${done.status})`);
}

async function checkCancelAndAudit() {
  const t2 = await req('POST', '/api/tasks', {
    headers: ALICE,
    json: { requestId: 'probe-cancel-1', instruction: 'Slow ACP task', workspace: 'main' },
  });
  const id2 = taskIdOf(t2.json);
  await new Promise((r) => setTimeout(r, 400));
  const bobCancel = await req('POST', `/api/tasks/${id2}/cancel`, { headers: BOB });
  assert.equal(bobCancel.status, 404, `01-002: cross-owner cancel on running task must return 404 (got ${bobCancel.status})`);
  const cancelled = await req('POST', `/api/tasks/${id2}/cancel`, { headers: ALICE });
  assertCancelAccepted(cancelled, '01-012: cancel in-flight task must succeed');
  const after = await req('GET', `/api/tasks/${id2}`, { headers: ALICE });
  assert.equal(taskStatusOf(after.json), 'cancelled', '01-012: task status must be cancelled');
  const audit2 = await req('GET', `/api/tasks/${id2}/audit`, { headers: ALICE });
  assert.ok(audit2.text.includes('cancelled'), '01-012: audit must contain a cancelled entry');
  const repeatCancel = await req('POST', `/api/tasks/${id2}/cancel`, { headers: ALICE });
  assert.equal(repeatCancel.status, 409, `01-012: cancel on cancelled task must return 409 (got ${repeatCancel.status})`);
}

function countTaggedProcs(tag) {
  try {
    const out = execFileSync('pgrep', ['-f', tag], { encoding: 'utf8' }).trim();
    return out ? out.split('\n').length : 0;
  } catch {
    return 0;
  }
}

async function cancelAfterDelay(id, delayMs) {
  if (delayMs > 0) await new Promise((r) => setTimeout(r, delayMs));
  const res = await req('POST', `/api/tasks/${id}/cancel`, { headers: ALICE });
  assertCancelAccepted(res, `01-012: concurrent pre-spawn cancel (${delayMs}ms) must succeed`);
}

async function checkConcurrentPreSpawnCancel(probeTag) {
  const delays = [0, 10, 50];
  const created = await Promise.all(
    delays.map((d, i) =>
      req('POST', '/api/tasks', {
        headers: ALICE,
        json: { requestId: `probe-race-${i}-${d}`, instruction: 'Concurrent race cancel', workspace: 'main' },
      }),
    ),
  );
  const ids = created.map((r) => taskIdOf(r.json));
  await Promise.all(ids.map((id, i) => cancelAfterDelay(id, delays[i])));
  await new Promise((r) => setTimeout(r, 1500));
  for (const id of ids) {
    const after = await req('GET', `/api/tasks/${id}`, { headers: ALICE });
    assert.equal(taskStatusOf(after.json), 'cancelled', `01-012: concurrent race task ${id} must stay cancelled`);
  }
  const orphans = countTaggedProcs(probeTag);
  assert.equal(orphans, 0, `01-012: concurrent pre-spawn cancel leaked ${orphans} orphan acp-sim process(es)`);
}

const tmpDir = mkdtempSync(path.join(os.tmpdir(), 'kipina-probe01-'));
const dbPath = path.join(tmpDir, 'probe.sqlite');
const probeTag = `kipina-probe01-${process.pid}-${Date.now()}`;
const acpCmd = `node ${path.join(ROOT, 'harness', 'simulators', 'acp-sim.mjs')} --${probeTag}`;
try {
  await withServer(dbPath, { KIPINA_ACP_CMD: '' }, async () => {
    await checkUiAuthAndTurns();
    await checkBlankAcpFallback();
  });
  await withServer(dbPath, { KIPINA_ACP_CMD: acpCmd }, checkAcpRun);
  await withServer(dbPath, { KIPINA_ACP_CMD: acpCmd, ACP_SIM_MODE: 'slow' }, async () => {
    await checkCancelAndAudit();
    await checkConcurrentPreSpawnCancel(probeTag);
  });
  console.log('probe-slice01 OK (UI shell, cross-owner 404, turns readback, proxy auth, blank ACP fallback, live ACP, cancel + concurrent zero-orphan race)');
} finally {
  rmSync(tmpDir, { recursive: true, force: true });
}
