#!/usr/bin/env node
// Harness-owned Slice 03 black-box gate probe: boots impl/start.sh and verifies
// @item-03-001..@item-03-004 (source-linked proposed note capture, auth/owner isolation,
// explicit approve/reject & blank refusal, private search/filter + restart durability, and /knowledge UI).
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
      // Server still booting.
    }
    await new Promise((r) => setTimeout(r, 250));
  }
  throw new Error('probe-slice03: impl/start.sh did not answer /health within 15s');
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

async function stopCore(child) {
  if (!child || child.exitCode !== null) return;
  child.kill('SIGKILL');
  await new Promise((r) => setTimeout(r, 300));
}

async function withServer(dbPath, fn) {
  const srv = startCore(dbPath);
  try {
    await waitHealthy();
    return await fn();
  } finally {
    await stopCore(srv);
  }
}

function noteIdOf(json) {
  return json?.id ?? json?.note?.id;
}

function notesOf(json) {
  return Array.isArray(json) ? json : (json?.notes ?? json?.items ?? []);
}

function assertCssVarsDefined(html, label) {
  const used = [...html.matchAll(/var\((--[a-z0-9-]+)\)/gi)].map((m) => m[1]);
  for (const name of new Set(used)) {
    assert.ok(html.includes(`${name}:`), `${label}: CSS var ${name} undefined`);
  }
}

async function checkKnowledgeUi() {
  const home = await req('GET', '/');
  assert.equal(home.status, 200, '03-ui: GET / must return 200');
  assert.ok(home.text.includes('/knowledge'), '03-ui: GET / missing /knowledge navigation link');

  const page = await req('GET', '/knowledge');
  assert.equal(page.status, 200, '03-ui: GET /knowledge must return 200 HTML');
  for (const tok of ['Journal &amp; knowledge', 'Capture note', 'Approve', 'Reject', 'Search']) {
    const raw = tok.replace('&amp;', '&');
    assert.ok(page.text.includes(tok) || page.text.includes(raw), `03-ui: /knowledge missing "${raw}"`);
  }
  for (const tool of ['captureNote', 'approveNote', 'rejectNote', 'searchKnowledge']) {
    assert.ok(page.text.includes(tool), `03-ui: /knowledge missing toolname ${tool}`);
  }
  assertCssVarsDefined(page.text, '03-ui /knowledge');
}

async function checkIsolation(noteId) {
  const unauthList = await req('GET', '/api/knowledge');
  assert.equal(unauthList.status, 401, '03-002: unauth GET /api/knowledge must return 401');
  const unauthApprove = await req('POST', `/api/knowledge/${noteId}/approve`, { json: {} });
  assert.equal(unauthApprove.status, 401, '03-002: unauth approve must return 401');
  const bobList = await req('GET', '/api/knowledge', { headers: BOB });
  assert.equal(bobList.status, 200, '03-002: bob GET /api/knowledge must return 200');
  assert.equal(notesOf(bobList.json).length, 0, '03-002: bob must see zero of alice notes');
  const bobApprove = await req('POST', `/api/knowledge/${noteId}/approve`, { headers: BOB, json: {} });
  assert.equal(bobApprove.status, 404, '03-002: bob approve alice note must return 404');
}

async function captureNote(payload) {
  const res = await req('POST', '/api/knowledge', { headers: ALICE, json: payload });
  assert.ok([200, 201].includes(res.status), `03-001: capture failed (${res.status}): ${res.text}`);
  return res.json;
}

async function checkCaptureAndReview() {
  const conv = await req('POST', '/api/conversations', { headers: ALICE, json: { title: 'Release prep' } });
  const convId = conv.json?.id ?? conv.json?.conversation?.id;
  await req('POST', `/api/conversations/${convId}/turns`, {
    headers: ALICE,
    json: { content: 'Verify checksums before release' },
  });

  const blank = await req('POST', '/api/knowledge', { headers: ALICE, json: { title: '  ', summary: '' } });
  assert.equal(blank.status, 400, '03-003: blank note title must return 400');

  const n1 = await captureNote({
    title: 'Release checklist',
    summary: 'Always verify OCI digests before promoting.',
    topics: 'Operations, Architecture',
    person: 'Sami',
    conversationId: convId,
  });
  const id1 = noteIdOf(n1);
  assert.ok(id1, '03-001: note id missing');
  assert.equal(n1.status, 'proposed', '03-001: new note must start as proposed');
  assert.equal(n1.conversationId ?? n1.conversation_id ?? n1.source_conversation_id, convId, '03-001: missing source conv link');

  await checkIsolation(id1);

  const n2 = await captureNote({
    title: 'UX topic rail sync',
    summary: 'Clicking a topic filters the journal list.',
    topics: 'User experience',
    person: 'Mika',
    conversationId: convId,
  });
  const id2 = noteIdOf(n2);
  const n3 = await captureNote({
    title: 'Stale draft',
    summary: 'Outdated idea to reject.',
    topics: 'Architecture',
  });
  const id3 = noteIdOf(n3);

  const app = await req('POST', `/api/knowledge/${id1}/approve`, { headers: ALICE, json: {} });
  assert.equal(app.status, 200, '03-003: approve must return 200');
  assert.equal(app.json?.status, 'confirmed', '03-003: approved note must transition to confirmed');

  const rej = await req('POST', `/api/knowledge/${id3}/reject`, { headers: ALICE, json: {} });
  assert.equal(rej.status, 200, '03-003: reject must return 200');
  assert.equal(rej.json?.status, 'rejected', '03-003: rejected note must transition to rejected');

  return { id1, id2, id3 };
}

async function checkSearchAndPersistence({ id1, id2 }) {
  const byStatus = await req('GET', '/api/knowledge?status=confirmed', { headers: ALICE });
  assert.equal(byStatus.status, 200);
  const confirmedIds = notesOf(byStatus.json).map((n) => n.id);
  assert.deepEqual(confirmedIds, [id1], '03-004: status=confirmed filter mismatch');

  const byTopic = await req('GET', '/api/knowledge?topic=User%20experience', { headers: ALICE });
  assert.deepEqual(notesOf(byTopic.json).map((n) => n.id), [id2], '03-004: topic filter mismatch');

  const byPerson = await req('GET', '/api/knowledge?person=Sami', { headers: ALICE });
  assert.deepEqual(notesOf(byPerson.json).map((n) => n.id), [id1], '03-004: person filter mismatch');

  const byQuery = await req('GET', '/api/knowledge?q=Mika', { headers: ALICE });
  assert.deepEqual(notesOf(byQuery.json).map((n) => n.id), [id2], '03-004: q=person keyword search mismatch');
}

const tmpDir = mkdtempSync(path.join(os.tmpdir(), 'kipina-probe03-'));
const dbPath = path.join(tmpDir, 'probe03.sqlite');
try {
  const ids = await withServer(dbPath, async () => {
    await checkKnowledgeUi();
    return await checkCaptureAndReview();
  });
  await withServer(dbPath, async () => {
    await checkSearchAndPersistence(ids);
  });
  console.log('probe-slice03 OK (UI /knowledge, source-linked proposed capture, isolation, approve/reject, blank refusal, search/filter + SIGKILL persistence)');
} finally {
  rmSync(tmpDir, { recursive: true, force: true });
}
