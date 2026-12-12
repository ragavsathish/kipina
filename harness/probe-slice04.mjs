#!/usr/bin/env node
// Harness-owned Slice 04 black-box gate probe: boots impl/start.sh + mattermost-sim.mjs
// and verifies @item-04-001..@item-04-008 (bi-temporal supersede, human attribution,
// read-only catch-up briefing, auth/isolation + proposed supersede 409, SIGKILL durability
// + domain_events, W3C JSON-LD/N-Quads export, raw discovery bundle + kipina-pull-raw,
// and Mattermost bridge interactive approve/reject + voice mirroring).
import assert from 'node:assert/strict';
import { execFileSync, spawn } from 'node:child_process';
import { mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import os from 'node:os';
import path from 'node:path';

const ROOT = path.resolve(process.argv[2] ?? process.cwd());
const PORT = Number(process.env.PROBE_PORT ?? 18938);
const MM_PORT = Number(process.env.MM_SIM_PORT ?? 18948);
const BASE = `http://127.0.0.1:${PORT}`;
const MM_BASE = `http://127.0.0.1:${MM_PORT}`;
const ALICE = { Authorization: 'Bearer alice-token' };
const BOB = { Authorization: 'Bearer bob-token' };
const BRIDGE = { Authorization: 'Bearer mm-bot-secret' };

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
      // Starting up.
    }
    await new Promise((r) => setTimeout(r, 250));
  }
  throw new Error(`probe-slice04: ${url} did not answer 200 within 15s`);
}

function startCore(dbPath) {
  return spawn(path.join(ROOT, 'impl', 'start.sh'), [String(PORT)], {
    cwd: ROOT,
    env: {
      ...process.env,
      PORT: String(PORT),
      KIPINA_DB_PATH: dbPath,
      KIPINA_TOKENS: 'alice=alice-token,bob=bob-token',
      KIPINA_MATTERMOST_URL: MM_BASE,
      KIPINA_MATTERMOST_BOT_TOKEN: 'mm-bot-secret',
    },
    stdio: ['ignore', 'pipe', 'pipe'],
  });
}

async function stopProc(child) {
  if (!child || child.exitCode !== null) return;
  child.kill('SIGKILL');
  await new Promise((r) => setTimeout(r, 300));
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

async function checkUiScreens() {
  const home = await req('GET', '/');
  assert.ok(home.text.includes('/briefing'), '04-ui: GET / missing /briefing link');
  const briefing = await req('GET', '/briefing');
  assert.equal(briefing.status, 200, '04-ui: GET /briefing must return 200');
  assert.ok(briefing.text.includes('Catch me up'), '04-ui: /briefing missing heading/button');
  assert.ok(briefing.text.includes('readCatchUpBriefing'), '04-ui: /briefing missing toolname');
  assertCssVarsDefined(briefing.text, '04-ui /briefing');

  const kb = await req('GET', '/knowledge');
  for (const tok of ['supersedeNote', 'attributeNoteSource', 'exportKnowledge']) {
    assert.ok(kb.text.includes(tok), `04-ui: /knowledge missing ${tok}`);
  }
}

async function checkSupersedeAndAttribution() {
  const conv = await req('POST', '/api/conversations', { headers: ALICE, json: { title: 'my-new-repo discovery' } });
  const convId = conv.json.id;
  await req('POST', `/api/conversations/${convId}/turns`, {
    headers: ALICE,
    json: { content: 'Capture my-new-repo design goals' },
  });

  const n1 = (await req('POST', '/api/knowledge', {
    headers: ALICE,
    json: { title: 'Barge-in stops voice', summary: 'Old behavior', topics: 'my-new-repo, Voice', conversationId: convId },
  })).json;

  // Proposed note supersede must be refused (04-004)
  const badSup = await req('POST', `/api/knowledge/${n1.id}/supersede`, {
    headers: ALICE,
    json: { title: 'Too early', summary: 'Not confirmed yet' },
  });
  assert.ok([400, 409].includes(badSup.status), `04-004: supersede proposed note must fail (got ${badSup.status})`);

  await req('POST', `/api/knowledge/${n1.id}/approve`, { headers: ALICE, json: {} });

  // Supersede confirmed note (04-001)
  const sup = await req('POST', `/api/knowledge/${n1.id}/supersede`, {
    headers: ALICE,
    json: { title: 'Barge-in keeps voice listening', summary: 'Interrupt speech without closing session' },
  });
  assert.ok([200, 201].includes(sup.status), `04-001: supersede failed (${sup.status}): ${sup.text}`);
  const newId = sup.json?.newNoteId ?? sup.json?.id ?? sup.json?.note?.id;
  assert.ok(newId && newId !== n1.id, '04-001: new replacement note id required');

  const activeIds = notesOf((await req('GET', '/api/knowledge', { headers: ALICE })).json).map((n) => n.id);
  assert.ok(activeIds.includes(newId), '04-001: replacement note missing from active search');
  assert.ok(!activeIds.includes(n1.id), '04-001: superseded note must be excluded from default active search');

  const supList = notesOf((await req('GET', '/api/knowledge?status=superseded', { headers: ALICE })).json);
  assert.ok(supList.some((n) => n.id === n1.id), '04-001: superseded note must remain inspectable on demand');

  // Attribute to Chad Fowler (04-002)
  const badAttr = await req('POST', `/api/knowledge/${newId}/attributions`, {
    headers: ALICE,
    json: { person: '', source: '', url: 'not-a-url' },
  });
  assert.equal(badAttr.status, 400, '04-002: invalid attribution must return 400');

  const attr = await req('POST', `/api/knowledge/${newId}/attributions`, {
    headers: ALICE,
    json: {
      person: 'Chad Fowler',
      avatarUrl: 'https://example.org/chad.png',
      source: 'Ep. #11: Durable Systems, Disposable Code',
      url: 'https://www.youtube.com/watch?v=3SxrSf3W0XQ',
    },
  });
  assert.ok([200, 201].includes(attr.status), `04-002: attribution failed (${attr.status}): ${attr.text}`);

  const byChad = notesOf((await req('GET', '/api/knowledge?person=Chad%20Fowler', { headers: ALICE })).json);
  assert.ok(byChad.some((n) => n.id === newId), '04-002: filter by attributed person Chad Fowler failed');

  // Bob isolation (04-004)
  await req('POST', '/api/knowledge', {
    headers: BOB,
    json: { title: 'Bob secret note', summary: 'Private to bob', topics: 'my-new-repo' },
  });
  assert.equal((await req('POST', `/api/knowledge/${newId}/supersede`, { headers: BOB, json: { title: 'x', summary: 'y' } })).status, 404);
  assert.equal((await req('POST', `/api/knowledge/${newId}/attributions`, { headers: BOB, json: { person: 'X', source: 'Y', url: 'https://x.test' } })).status, 404);
  assert.equal((await req('GET', '/api/briefing')).status, 401);

  return { convId, oldId: n1.id, newId };
}

async function checkBriefingAndExports(tmpDir) {
  const evBefore = (await req('GET', '/api/events', { headers: ALICE })).json;
  const brief = await req('GET', '/api/briefing', { headers: ALICE });
  assert.equal(brief.status, 200, '04-003: GET /api/briefing must return 200');
  assert.ok(brief.text.includes('Chad Fowler'), '04-003: briefing missing attributed source');
  assert.ok(!brief.text.includes('Bob secret note'), '04-004: briefing leaked Bob note');
  const evAfter = (await req('GET', '/api/events', { headers: ALICE })).json;
  assert.deepEqual(evAfter, evBefore, '04-003: briefing must not mutate domain events');

  // W3C JSON-LD & N-Quads (04-006)
  const jld = await req('GET', '/api/knowledge/export?format=jsonld', { headers: ALICE });
  assert.equal(jld.status, 200, '04-006: JSON-LD export must return 200');
  assert.ok(jld.text.includes('http://www.w3.org/ns/prov#'), '04-006: JSON-LD missing PROV-O');
  assert.ok(!jld.text.includes('Bob secret note'), '04-006: JSON-LD leaked Bob note');
  const nq = await req('GET', '/api/knowledge/export?format=nquads', { headers: ALICE });
  assert.equal(nq.status, 200, '04-006: N-Quads export must return 200');
  assert.ok(nq.text.includes('<http://purl.org/dc/terms/title>'), '04-006: N-Quads missing dcterms:title');
  assert.equal((await req('GET', '/api/knowledge/export?format=xml', { headers: ALICE })).status, 400);

  // Raw discovery bundle + kipina-pull-raw (04-007)
  assert.equal((await req('GET', '/api/raw/export?topic=my-new-repo')).status, 401);
  assert.equal((await req('GET', '/api/raw/export', { headers: ALICE })).status, 400);
  const rawDir = path.join(tmpDir, 'ext-raw');
  const pullArgs = [path.join(ROOT, 'bin', 'kipina-pull-raw'), '--topic', 'my-new-repo', '--out', rawDir, '--url', BASE, '--token', 'alice-token'];
  const pull1 = JSON.parse(execFileSync('node', pullArgs, { encoding: 'utf8' }));
  assert.equal(pull1.ok, true, '04-007: kipina-pull-raw first pull failed');
  const sums = readFileSync(path.join(rawDir, 'SHA256SUMS'), 'utf8');
  assert.ok(sums.includes('provenance.jsonld'), '04-007: SHA256SUMS missing provenance.jsonld');
  const pull2 = JSON.parse(execFileSync('node', pullArgs, { encoding: 'utf8' }));
  assert.equal(pull2.written.length, 0, '04-007: repeat pull must skip identical files');
  const targetFile = pull1.written.find((f) => f !== 'provenance.jsonld');
  writeFileSync(path.join(rawDir, targetFile), 'tampered');
  assert.throws(() => execFileSync('node', pullArgs, { stdio: 'pipe' }), '04-007: pull must refuse to overwrite modified immutable raw file');
}

async function checkMattermostBridge(convId) {
  const proposed = (await req('POST', '/api/knowledge', {
    headers: ALICE,
    json: { title: 'Bridge approval note', summary: 'Approve via Mattermost', topics: 'Chat' },
  })).json;
  const mmState1 = await (await fetch(`${MM_BASE}/_sim/state`)).json();
  const post = mmState1.posts.find((p) => p.message.includes('Bridge approval note') || JSON.stringify(p.props).includes(proposed.id));
  assert.ok(post, '04-008: proposed note was not posted to Mattermost simulator');

  assert.equal((await req('POST', '/api/bridge/mattermost/action', { json: { action: 'approve', noteId: proposed.id, postId: post.id } })).status, 401);
  assert.equal((await req('POST', '/api/bridge/mattermost/action', { headers: BRIDGE, json: { action: 'bogus', noteId: proposed.id, postId: post.id } })).status, 400);

  const act = await req('POST', '/api/bridge/mattermost/action', {
    headers: BRIDGE,
    json: { action: 'approve', noteId: proposed.id, postId: post.id },
  });
  assert.equal(act.status, 200, `04-008: bridge approve failed (${act.status}): ${act.text}`);
  const afterNote = (await req('GET', `/api/knowledge/${proposed.id}`, { headers: ALICE })).json;
  assert.equal(afterNote.status, 'confirmed', '04-008: bridge approve must confirm note');
  const mmPostAfter = await (await fetch(`${MM_BASE}/api/v4/posts/${post.id}`)).json();
  assert.ok(mmPostAfter.edit_at > 0, '04-008: Mattermost post must be updated in place (edit_at > 0)');

  // Voice turn mirror check
  const vs = (await req('POST', `/api/conversations/${convId}/voice`, { headers: ALICE, json: {} })).json;
  await req('POST', `/api/voice/${vs.id}/turns`, { headers: ALICE, json: { transcript: 'Mirror this voice note' } });
  const mmState2 = await (await fetch(`${MM_BASE}/_sim/state`)).json();
  assert.ok(mmState2.posts.some((p) => p.message.includes('Mirror this voice note')), '04-008: spoken voice turn must mirror to Mattermost');
}

const tmpDir = mkdtempSync(path.join(os.tmpdir(), 'kipina-probe04-'));
const dbPath = path.join(tmpDir, 'probe04.sqlite');
const mmSim = spawn('node', [path.join(ROOT, 'harness', 'simulators', 'mattermost-sim.mjs')], {
  cwd: ROOT,
  env: { ...process.env, PORT: String(MM_PORT), HOST: '127.0.0.1' },
  stdio: ['ignore', 'pipe', 'pipe'],
});
let core;
try {
  await waitUrl(`${MM_BASE}/health`);
  core = startCore(dbPath);
  await waitUrl(`${BASE}/health`);
  await checkUiScreens();
  const ctx = await checkSupersedeAndAttribution();
  await checkBriefingAndExports(tmpDir);
  await checkMattermostBridge(ctx.convId);
  await stopProc(core);
  // Abrupt restart persistence check (04-005)
  core = startCore(dbPath);
  await waitUrl(`${BASE}/health`);
  const after = (await req('GET', `/api/knowledge/${ctx.newId}`, { headers: ALICE })).json;
  assert.equal(after.status, 'confirmed', '04-005: confirmed replacement must survive SIGKILL');
  assert.ok(JSON.stringify(after).includes('Chad Fowler'), '04-005: attribution must survive SIGKILL');
  const ev = (await req('GET', '/api/events', { headers: ALICE })).json;
  assert.ok(JSON.stringify(ev).includes('NoteSuperseded'), '04-005: NoteSuperseded audit event must survive SIGKILL');
  console.log('probe-slice04 OK (supersede, attribution, briefing, W3C JSON-LD/N-Quads, raw-export + pull-raw, Mattermost bridge, SIGKILL durability)');
} finally {
  await stopProc(core);
  await stopProc(mmSim);
  rmSync(tmpDir, { recursive: true, force: true });
}
