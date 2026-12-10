#!/usr/bin/env node
// Harness-owned Slice 01 gate probe: boots impl/start.sh and verifies the 4
// critical public wire contracts (turns readback, loopback proxy auth, live
// KIPINA_ACP_CMD stdio delegation, and in-flight cancel + completed cancel refusal).
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { mkdtempSync, rmSync } from 'node:fs';
import os from 'node:os';
import path from 'node:path';

const ROOT = path.resolve(process.argv[2] ?? process.cwd());
const PORT = Number(process.env.PROBE_PORT ?? 18932);
const BASE = `http://127.0.0.1:${PORT}`;
const AUTH = { Authorization: 'Bearer alice-token' };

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
    const r = await req('GET', `/api/tasks/${taskId}`, { headers: AUTH });
    const status = r.json?.status ?? r.json?.task?.status;
    if (status === 'completed' || status === 'failed' || status === 'cancelled') {
      return { status, body: r.json };
    }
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

async function checkTurnsAndAuth() {
  const proxyOk = await req('GET', '/api/workspace', { headers: { 'Tailscale-User-Login': 'alice' } });
  assert.equal(proxyOk.status, 200, '01-009: loopback Tailscale-User-Login must return 200');
  const spoof = await req('GET', '/api/workspace', { headers: { 'X-Owner': 'alice' } });
  assert.equal(spoof.status, 401, '01-009: spoofed X-Owner must return 401');

  const conv = await req('POST', '/api/conversations', { headers: AUTH, json: { title: 'Probe' } });
  const convId = conv.json?.id ?? conv.json?.conversation?.id;
  assert.ok(convId, '01-003: POST /api/conversations must return conversation id');
  const turn = await req('POST', `/api/conversations/${convId}/turns`, {
    headers: AUTH,
    json: { content: 'Summarize today', text: 'Summarize today' },
  });
  assert.ok(turn.status === 200 || turn.status === 201, '01-003: POST turn must succeed');
  const readConv = await req('GET', `/api/conversations/${convId}`, { headers: AUTH });
  assert.equal(readConv.status, 200, '01-003: GET /api/conversations/:id must return 200');
  assert.ok(readConv.text.includes('Summarize today'), '01-003: GET /api/conversations/:id must include saved turn');
  const ws = await req('GET', '/api/workspace', { headers: AUTH });
  assert.ok(ws.text.includes('Summarize today'), '01-003: GET /api/workspace must include saved turns');
}

async function checkAcpAndCancel(dbPath) {
  const acpCmd = `node ${path.join(ROOT, 'harness', 'simulators', 'acp-sim.mjs')}`;
  let srv = startServer(dbPath, { KIPINA_ACP_CMD: acpCmd });
  try {
    await waitHealthy();
    const t1 = await req('POST', '/api/tasks', {
      headers: AUTH,
      json: { requestId: 'probe-acp-1', instruction: 'Run ACP check', workspace: 'main' },
    });
    const id1 = t1.json?.id ?? t1.json?.task?.id;
    assert.ok(id1, '01-011: POST /api/tasks must return task id');
    const done1 = await waitTaskDone(id1);
    assert.equal(done1.status, 'completed', '01-011: ACP task must complete');
    const audit1 = await req('GET', `/api/tasks/${id1}/audit`, { headers: AUTH });
    assert.ok(/acp|sim|tool/i.test(audit1.text), '01-011: audit must record ACP agent/tool trace');
    const badCancel = await req('POST', `/api/tasks/${id1}/cancel`, { headers: AUTH });
    assert.ok(badCancel.status >= 400, `01-012: cancel on completed task must refuse (got ${badCancel.status})`);
  } finally {
    await stopServer(srv);
  }

  srv = startServer(dbPath, { KIPINA_ACP_CMD: acpCmd, ACP_SIM_MODE: 'slow' });
  try {
    await waitHealthy();
    const t2 = await req('POST', '/api/tasks', {
      headers: AUTH,
      json: { requestId: 'probe-cancel-1', instruction: 'Slow ACP task', workspace: 'main' },
    });
    const id2 = t2.json?.id ?? t2.json?.task?.id;
    await new Promise((r) => setTimeout(r, 400));
    const cancelled = await req('POST', `/api/tasks/${id2}/cancel`, { headers: AUTH });
    assert.ok(cancelled.status === 200 || cancelled.status === 202, '01-012: cancel in-flight task must succeed');
    const after = await req('GET', `/api/tasks/${id2}`, { headers: AUTH });
    assert.equal(after.json?.status ?? after.json?.task?.status, 'cancelled', '01-012: task status must be cancelled');
  } finally {
    await stopServer(srv);
  }
}

const tmpDir = mkdtempSync(path.join(os.tmpdir(), 'kipina-probe01-'));
const dbPath = path.join(tmpDir, 'probe.sqlite');
let srv = startServer(dbPath);
try {
  await waitHealthy();
  await checkTurnsAndAuth();
} finally {
  await stopServer(srv);
}
try {
  await checkAcpAndCancel(dbPath);
  console.log('probe-slice01 OK (turns readback, loopback proxy auth, live ACP, cancel + completed-cancel refusal)');
} finally {
  rmSync(tmpDir, { recursive: true, force: true });
}
