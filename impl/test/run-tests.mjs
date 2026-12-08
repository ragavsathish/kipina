import test from "node:test";
import assert from "node:assert/strict";
import { spawn, spawnSync, execFile } from "node:child_process";
import { createServer } from "node:http";
import { mkdtempSync, rmSync, writeFileSync, readFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join, dirname } from "node:path";
import { fileURLToPath } from "node:url";

import { start_app } from "../dist/kipina/main.mjs";
import { create_sqlite_store, create_memory_store } from "../dist/kipina/store.mjs";
import { load_token_map } from "../dist/kipina/service/auth.mjs";

const __dirname = dirname(fileURLToPath(import.meta.url));
const IMPL_DIR = join(__dirname, "..");

const ALICE_AUTH = { Authorization: "Bearer alice-token" };
const BOB_AUTH = { Authorization: "Bearer bob-token" };

async function jsonReq(baseUrl, path, { method = "GET", headers = {}, body } = {}) {
  const h = { ...headers };
  let rawBody;
  if (body !== undefined) {
    h["Content-Type"] = "application/json";
    rawBody = JSON.stringify(body);
  }
  const res = await fetch(`${baseUrl}${path}`, { method, headers: h, body: rawBody });
  const text = await res.text();
  let json = null;
  try {
    json = JSON.parse(text);
  } catch {
    json = null;
  }
  return { status: res.status, headers: res.headers, text, json };
}

function makeTempDir() {
  return mkdtempSync(join(tmpdir(), "kipina-c4-test-"));
}

async function waitForHealth(baseUrl, timeoutMs = 8000) {
  const deadline = Date.now() + timeoutMs;
  while (Date.now() < deadline) {
    try {
      const res = await fetch(`${baseUrl}/health`);
      if (res.ok) return await res.json();
    } catch {}
    await new Promise((r) => setTimeout(r, 40));
  }
  throw new Error(`Server at ${baseUrl} did not become healthy within ${timeoutMs}ms`);
}

function spawnServer({ port, dbPath, tokens = "alice=alice-token,bob=bob-token", extraEnv = {} }) {
  const child = spawn("node", ["dist/kipina/main.mjs"], {
    cwd: IMPL_DIR,
    env: {
      ...process.env,
      PORT: String(port),
      KIPINA_HOST: "127.0.0.1",
      KIPINA_DB_PATH: dbPath,
      KIPINA_TOKENS: tokens,
      ...extraEnv,
    },
    stdio: ["ignore", "pipe", "pipe"],
  });
  let logs = "";
  child.stdout.on("data", (d) => { logs += d.toString(); });
  child.stderr.on("data", (d) => { logs += d.toString(); });
  return { child, getLogs: () => logs };
}

async function getFreePort() {
  const srv = createServer();
  await new Promise((resolve) => srv.listen(0, "127.0.0.1", resolve));
  const { port } = srv.address();
  await new Promise((resolve) => srv.close(resolve));
  return port;
}

test("Health & Auth boundaries (@item-01-001, @item-01-002, @item-01-009, NFR-01)", async () => {
  const tmp = makeTempDir();
  const dbPath = join(tmp, "auth.db");
  const tokFile = join(tmp, "tokens.json");
  writeFileSync(tokFile, JSON.stringify({ alice: "alice-token", bob: "bob-token" }));
  const tokenMap = load_token_map({ KIPINA_TOKENS_PATH: tokFile });
  const app = await start_app({ port: 0, dbPath, tokenMap });
  const baseUrl = `http://127.0.0.1:${app.port}`;

  try {
    // Health
    const health = await jsonReq(baseUrl, "/health");
    assert.equal(health.status, 200);
    assert.deepEqual(health.json, { ok: true, service: "kipina", runtime: "squint-cljs+pi-durable" });

    // Alice creates conversation & task
    const cRes = await jsonReq(baseUrl, "/api/conversations", {
      method: "POST",
      headers: ALICE_AUTH,
      body: { title: "Alice Secret" },
    });
    assert.equal(cRes.status, 201);
    const convId = cRes.json.conversationId;

    const tRes = await jsonReq(baseUrl, "/api/tasks", {
      method: "POST",
      headers: ALICE_AUTH,
      body: { requestId: "req-auth-1", workspace: "main", instruction: "Secret task" },
    });
    assert.equal(tRes.status, 201);
    const taskId = tRes.json.taskId;

    // @item-01-001 Unauthenticated refusal with zero disclosure
    for (const ep of ["/api/workspace", `/api/conversations/${convId}`, `/api/tasks/${taskId}`, "/api/knowledge", "/api/briefing", "/api/canvas", "/api/diagnostics"]) {
      const r = await jsonReq(baseUrl, ep);
      assert.equal(r.status, 401, `Expected 401 for unauth ${ep}`);
      assert.ok(!r.text.includes("Alice Secret"));
      assert.ok(!r.text.includes("Secret task"));
    }
    const htmlHome = await fetch(`${baseUrl}/`).then((r) => r.text());
    assert.ok(!htmlHome.includes("Alice Secret"));
    assert.ok(!htmlHome.includes("Secret task"));

    // @item-01-009 Spoofed X-Owner alone MUST be 401; Tailscale-User-Login on loopback authenticates
    const spoof = await jsonReq(baseUrl, "/api/workspace", { headers: { "X-Owner": "alice" } });
    assert.equal(spoof.status, 401);

    const badBearer = await jsonReq(baseUrl, "/api/workspace", { headers: { Authorization: "Bearer wrong" } });
    assert.equal(badBearer.status, 401);

    const tsLogin = await jsonReq(baseUrl, "/api/workspace", { headers: { "Tailscale-User-Login": "alice" } });
    assert.equal(tsLogin.status, 200);
    assert.equal(tsLogin.json.owner, "alice");
    assert.equal(tsLogin.json.conversations.length, 1);

    // @item-01-002 Strict cross-owner isolation (Bob cannot see or mutate Alice's state)
    assert.equal((await jsonReq(baseUrl, `/api/conversations/${convId}`, { headers: BOB_AUTH })).status, 404);
    assert.equal((await jsonReq(baseUrl, `/api/conversations/${convId}/turns`, { method: "POST", headers: BOB_AUTH, body: { message: "hijack" } })).status, 404);
    assert.equal((await jsonReq(baseUrl, `/api/tasks/${taskId}`, { headers: BOB_AUTH })).status, 404);
    assert.equal((await jsonReq(baseUrl, `/api/tasks/${taskId}/cancel`, { method: "POST", headers: BOB_AUTH })).status, 404);
  } finally {
    await app.stop();
    rmSync(tmp, { recursive: true, force: true });
  }
});

test("Slice 01 conversations, uncertain gate, compaction hold, idempotency, race & task lifecycle (@item-01-003..008, SR-01, SR-04)", async () => {
  const tmp = makeTempDir();
  const dbPath = join(tmp, "slice01.db");
  const app = await start_app({ port: 0, dbPath, tokenMap: load_token_map({ KIPINA_TOKENS: "alice=alice-token,bob=bob-token" }) });
  const baseUrl = `http://127.0.0.1:${app.port}`;

  try {
    // @item-01-003 Conversations & switching
    const c1 = await jsonReq(baseUrl, "/api/conversations", { method: "POST", headers: ALICE_AUTH, body: { title: "First" } });
    const c2 = await jsonReq(baseUrl, "/api/conversations", { method: "POST", headers: ALICE_AUTH, body: { title: "Second" } });
    const t1 = await jsonReq(baseUrl, `/api/conversations/${c1.json.conversationId}/turns`, {
      method: "POST",
      headers: ALICE_AUTH,
      body: { message: "Summarize today's open tasks" },
    });
    assert.equal(t1.status, 201);
    assert.equal(t1.json.turns.length, 2);
    assert.equal(t1.json.turns[0].author, "owner");
    assert.equal(t1.json.turns[1].author, "assistant");

    // Empty message refused
    const emptyTurn = await jsonReq(baseUrl, `/api/conversations/${c1.json.conversationId}/turns`, {
      method: "POST",
      headers: ALICE_AUTH,
      body: { message: "   " },
    });
    assert.equal(emptyTurn.status, 400);
    assert.equal(emptyTurn.json.message, "Enter a nonempty message before sending.");

    // Uncertain turn gate + abort
    const unc = await jsonReq(baseUrl, `/api/conversations/${c2.json.conversationId}/turns`, {
      method: "POST",
      headers: ALICE_AUTH,
      body: { message: "In-flight", uncertain: true },
    });
    assert.equal(unc.status, 202);
    const blocked = await jsonReq(baseUrl, `/api/conversations/${c2.json.conversationId}/turns`, {
      method: "POST",
      headers: ALICE_AUTH,
      body: { message: "Different message" },
    });
    assert.equal(blocked.status, 409);
    assert.equal(blocked.json.error, "PendingTurnUnresolved");
    const aborted = await jsonReq(baseUrl, `/api/conversations/${c2.json.conversationId}/turns/${unc.json.turnId}/abort`, {
      method: "POST",
      headers: ALICE_AUTH,
    });
    assert.equal(aborted.status, 200);

    // Compaction hold + clear
    const held = await jsonReq(baseUrl, `/api/conversations/${c1.json.conversationId}/compact`, {
      method: "POST",
      headers: ALICE_AUTH,
      body: { commandId: "cmp-1", interrupted: true },
    });
    assert.equal(held.status, 202);
    assert.equal(held.json.held, true);
    const ack = await jsonReq(baseUrl, `/api/conversations/${c1.json.conversationId}/compaction-ack`, {
      method: "POST",
      headers: ALICE_AUTH,
      body: { commandId: "cmp-1" },
    });
    assert.equal(ack.status, 200);
    assert.equal(ack.json.held, false);

    // @item-01-005, @item-01-006, @item-01-008 Task admission & idempotency
    const badWs = await jsonReq(baseUrl, "/api/tasks", {
      method: "POST",
      headers: ALICE_AUTH,
      body: { requestId: "req-bad-ws", workspace: "ineligible", instruction: "Nope" },
    });
    assert.equal(badWs.status, 400);
    assert.equal(badWs.json.message, "Workspace ineligible is not eligible for task admission.");

    const adm = await jsonReq(baseUrl, "/api/tasks", {
      method: "POST",
      headers: ALICE_AUTH,
      body: { requestId: "req-1", workspace: "main", instruction: "Check release notes" },
    });
    assert.equal(adm.status, 201);

    const retry = await jsonReq(baseUrl, "/api/tasks", {
      method: "POST",
      headers: ALICE_AUTH,
      body: { requestId: "req-1", workspace: " main ", instruction: "  Check release notes  " },
    });
    assert.equal(retry.status, 200);
    assert.equal(retry.json.reused, true);
    assert.equal(retry.json.taskId, adm.json.taskId);

    const conflict = await jsonReq(baseUrl, "/api/tasks", {
      method: "POST",
      headers: ALICE_AUTH,
      body: { requestId: "req-1", workspace: "main", instruction: "Deploy to staging" },
    });
    assert.equal(conflict.status, 409);
    assert.equal(
      conflict.json.message,
      "Request ID req-1 was already used with different input. Submit a fresh request ID for new work."
    );

    // @item-01-007 Concurrent identical admissions (25-way race!)
    const raceResponses = await Promise.all(
      Array.from({ length: 25 }, () =>
        jsonReq(baseUrl, "/api/tasks", {
          method: "POST",
          headers: ALICE_AUTH,
          body: { requestId: "req-race", workspace: "main", instruction: "Concurrent check" },
        })
      )
    );
    const raceIds = new Set(raceResponses.map((r) => r.json.taskId));
    assert.equal(raceIds.size, 1);
    const wsAfter = await jsonReq(baseUrl, "/api/workspace", { headers: ALICE_AUTH });
    assert.equal(wsAfter.json.tasks.filter((t) => t.requestId === "req-race").length, 1);

    // Task route replacement, progress, trace, artifact + traversal block, cancel terminal protection
    const adm2 = await jsonReq(baseUrl, "/api/tasks", {
      method: "POST",
      headers: ALICE_AUTH,
      body: { requestId: "req-2", workspace: "kipina", instruction: "Second task" },
    });
    const r1 = await jsonReq(baseUrl, `/api/tasks/${adm.json.taskId}/route`, {
      method: "POST",
      headers: ALICE_AUTH,
      body: { conversationId: c1.json.conversationId },
    });
    assert.equal(r1.status, 200);
    const r2 = await jsonReq(baseUrl, `/api/tasks/${adm2.json.taskId}/route`, {
      method: "POST",
      headers: ALICE_AUTH,
      body: { conversationId: c1.json.conversationId },
    });
    assert.equal(r2.status, 200);
    assert.equal(r2.json.previousTaskId, adm.json.taskId);
    const delRoute = await jsonReq(baseUrl, `/api/tasks/${adm2.json.taskId}/route`, { method: "DELETE", headers: ALICE_AUTH });
    assert.equal(delRoute.status, 200);

    await jsonReq(baseUrl, `/api/tasks/${adm2.json.taskId}/traces`, {
      method: "POST",
      headers: ALICE_AUTH,
      body: { action: "browser.click", summary: "Opened staging UI", url: "https://example.com" },
    });
    await jsonReq(baseUrl, `/api/tasks/${adm2.json.taskId}/artifacts`, {
      method: "POST",
      headers: ALICE_AUTH,
      body: { name: "summary.txt", content: "All checks green", contentType: "text/plain" },
    });
    const artGet = await fetch(`${baseUrl}/api/tasks/${adm2.json.taskId}/artifacts/summary.txt`, { headers: ALICE_AUTH });
    assert.equal(artGet.status, 200);
    assert.equal(await artGet.text(), "All checks green");

    // Path traversal guard (NFR-01.3)
    const trav = await jsonReq(baseUrl, `/api/tasks/${adm2.json.taskId}/artifacts/..%2F..%2Fetc%2Fpasswd`, { headers: ALICE_AUTH });
    assert.equal(trav.status, 400);

    // Progress completion + terminal cancel refusal
    await jsonReq(baseUrl, `/api/tasks/${adm2.json.taskId}/progress`, {
      method: "POST",
      headers: ALICE_AUTH,
      body: { summary: "Done", percent: 100, status: "completed" },
    });
    const cancelTerminal = await jsonReq(baseUrl, `/api/tasks/${adm2.json.taskId}/cancel`, { method: "POST", headers: ALICE_AUTH });
    assert.equal(cancelTerminal.status, 409);
    assert.equal(cancelTerminal.json.error, "TaskAlreadyTerminal");

    // Non-terminal task can be canceled
    const admCancel = await jsonReq(baseUrl, "/api/tasks", {
      method: "POST",
      headers: ALICE_AUTH,
      body: { requestId: "req-cancel", workspace: "main", instruction: "Cancel me" },
    });
    const canceled = await jsonReq(baseUrl, `/api/tasks/${admCancel.json.taskId}/cancel`, { method: "POST", headers: ALICE_AUTH });
    assert.equal(canceled.status, 200);
    assert.equal(canceled.json.task.status, "canceled");
  } finally {
    await app.stop();
    rmSync(tmp, { recursive: true, force: true });
  }
});

test("Real SIGKILL durability & @earendil-works/pi-durable crash-resume + read-only audit replay (@item-01-004, @item-01-010)", async () => {
  const tmp = makeTempDir();
  const dbPath = join(tmp, "crash.db");
  const port1 = await getFreePort();
  const baseUrl1 = `http://127.0.0.1:${port1}`;

  let proc1 = spawnServer({ port: port1, dbPath, extraEnv: { KIPINA_TASK_PHASE_DELAY_MS: "800" } });
  try {
    await waitForHealth(baseUrl1);

    // Create conversation & turn before SIGKILL (@item-01-004)
    const c = await jsonReq(baseUrl1, "/api/conversations", {
      method: "POST",
      headers: ALICE_AUTH,
      body: { title: "Before SIGKILL" },
    });
    const convId = c.json.conversationId;
    await jsonReq(baseUrl1, `/api/conversations/${convId}/turns`, {
      method: "POST",
      headers: ALICE_AUTH,
      body: { message: "Persist across kill -9" },
    });

    // Admit durable task & start run with mid-execution delay
    const adm = await jsonReq(baseUrl1, "/api/tasks", {
      method: "POST",
      headers: ALICE_AUTH,
      body: { requestId: "req-sigkill", workspace: "main", instruction: "Survive abrupt SIGKILL mid-execute" },
    });
    const taskId = adm.json.taskId;

    // Fire POST /run without awaiting completion so we can SIGKILL mid-execute
    const runPromise = fetch(`${baseUrl1}/api/tasks/${taskId}/run`, {
      method: "POST",
      headers: { ...ALICE_AUTH, "Content-Type": "application/json" },
      body: JSON.stringify({ stepDelayMs: 1200 }),
    }).catch(() => null);

    // Poll read-only audit until 'plan' phase is durably committed and task is in 'execute'
    let sawPlan = false;
    for (let i = 0; i < 60; i++) {
      const a = await jsonReq(baseUrl1, `/api/tasks/${taskId}/audit`, { headers: ALICE_AUTH });
      if (a.status === 200 && Array.isArray(a.json.phases) && a.json.phases.includes("plan")) {
        sawPlan = true;
        break;
      }
      await new Promise((r) => setTimeout(r, 25));
    }
    assert.equal(sawPlan, true, "Expected 'plan' phase checkpoint to commit before SIGKILL");

    // REAL SIGKILL mid-execution!
    proc1.child.kill("SIGKILL");
    await new Promise((resolve) => proc1.child.once("exit", resolve));
    await runPromise;

    // Restart on a new port against the same SQLite DB (no delay -> resumes immediately)
    const port2 = await getFreePort();
    const baseUrl2 = `http://127.0.0.1:${port2}`;
    const proc2 = spawnServer({ port: port2, dbPath, extraEnv: { KIPINA_TASK_PHASE_DELAY_MS: "0" } });
    try {
      await waitForHealth(baseUrl2);

      // @item-01-004 Conversation + turn survived SIGKILL
      const ws2 = await jsonReq(baseUrl2, "/api/workspace", { headers: ALICE_AUTH });
      assert.equal(ws2.status, 200);
      assert.equal(ws2.json.conversations[0].conversationId, convId);
      assert.equal(ws2.json.conversations[0].turns[0].message, "Persist across kill -9");

      // @item-01-010 Task automatically resumed from checkpoint without duplicating 'plan'
      let completedTask = null;
      for (let i = 0; i < 60; i++) {
        const t = await jsonReq(baseUrl2, `/api/tasks/${taskId}`, { headers: ALICE_AUTH });
        if (t.status === 200 && t.json.status === "completed") {
          completedTask = t.json;
          break;
        }
        await new Promise((r) => setTimeout(r, 40));
      }
      assert.ok(completedTask, "Expected interrupted pi-durable task to auto-resume and complete after SIGKILL");

      // Read-only audit replay returns exact ordered phases ['plan', 'execute', 'artifact'] with zero duplicates!
      const audit2 = await jsonReq(baseUrl2, `/api/tasks/${taskId}/audit`, { headers: ALICE_AUTH });
      assert.equal(audit2.status, 200);
      assert.equal(audit2.json.readOnly, true);
      assert.deepEqual(audit2.json.phases, ["plan", "execute", "artifact"]);
      assert.ok(audit2.json.restarts >= 1, `Expected restarts >= 1, got ${audit2.json.restarts}`);
      assert.ok(audit2.json.entries.every((e) => e.kind === "kipina.durable.audit.v1"));

      // Execution artifact was produced cleanly
      const art = await jsonReq(baseUrl2, `/api/tasks/${taskId}/artifacts/execution-report.json`, { headers: ALICE_AUTH });
      assert.equal(art.status, 200);
      assert.equal(art.json.taskId, taskId);
    } finally {
      proc2.child.kill("SIGTERM");
      await new Promise((resolve) => proc2.child.once("exit", resolve));
    }
  } finally {
    try { proc1.child.kill("SIGKILL"); } catch {}
    rmSync(tmp, { recursive: true, force: true });
  }
});

test("Slice 02, Slice 03, Slice 04 (W3C Export + Oxigraph), Slice 05 & EventStore Port", async () => {
  const tmp = makeTempDir();
  const dbPath = join(tmp, "full.db");

  // Local mock Oxigraph server to verify optional KIPINA_OXIGRAPH_URL sync
  const oxPayloads = [];
  const oxServer = createServer((req, res) => {
    const chunks = [];
    req.on("data", (c) => chunks.push(c));
    req.on("end", () => {
      oxPayloads.push({ method: req.method, url: req.url, ct: req.headers["content-type"], body: Buffer.concat(chunks).toString("utf8") });
      res.writeHead(204);
      res.end();
    });
  });
  await new Promise((resolve) => oxServer.listen(0, "127.0.0.1", resolve));
  const oxUrl = `http://127.0.0.1:${oxServer.address().port}`;

  const app = await start_app({
    port: 0,
    dbPath,
    oxigraphUrl: oxUrl,
    tokenMap: load_token_map({ KIPINA_TOKENS: "alice=alice-token,bob=bob-token" }),
  });
  const baseUrl = `http://127.0.0.1:${app.port}`;

  try {
    // Slice 02 Voice + Bounded 5-session Audio Diagnostics (SR-09.1)
    const c = await jsonReq(baseUrl, "/api/conversations", { method: "POST", headers: ALICE_AUTH, body: { title: "Voice + Knowledge" } });
    const convId = c.json.conversationId;
    await jsonReq(baseUrl, `/api/conversations/${convId}/turns`, { method: "POST", headers: ALICE_AUTH, body: { message: "Typed turn first" } });

    const vs = await jsonReq(baseUrl, `/api/conversations/${convId}/voice`, { method: "POST", headers: ALICE_AUTH });
    assert.equal(vs.status, 201);
    assert.equal(vs.json.state, "listening");
    const vsId = vs.json.voiceSessionId;

    // Cross-owner refusal on voice
    assert.equal((await jsonReq(baseUrl, `/api/voice/${vsId}/turns`, { method: "POST", headers: BOB_AUTH, body: { transcript: "sneak" } })).status, 404);

    // Blank transcript refused
    const blankVoice = await jsonReq(baseUrl, `/api/voice/${vsId}/turns`, { method: "POST", headers: ALICE_AUTH, body: { transcript: "  " } });
    assert.equal(blankVoice.status, 400);
    assert.equal(blankVoice.json.message, "Speak or enter a nonempty transcript before sending.");

    // Spoken turn merges into same conversation
    const spk = await jsonReq(baseUrl, `/api/voice/${vsId}/turns`, { method: "POST", headers: ALICE_AUTH, body: { transcript: "Draft release checklist" } });
    assert.equal(spk.status, 201);
    assert.equal(spk.json.turns.length, 4);
    assert.equal(spk.json.turns[0].modality, "text");
    assert.equal(spk.json.turns[2].modality, "voice");

    // Barge-in interrupt keeps listening
    const intr = await jsonReq(baseUrl, `/api/voice/${vsId}/interrupt`, { method: "POST", headers: ALICE_AUTH });
    assert.equal(intr.status, 200);
    assert.equal(intr.json.state, "listening");

    // Explicit stop with reason 'barge-in' stops session & refuses further turns (@item-02-004)
    const stopped = await jsonReq(baseUrl, `/api/voice/${vsId}/stop`, { method: "POST", headers: ALICE_AUTH, body: { reason: "barge-in" } });
    assert.equal(stopped.status, 200);
    assert.equal(stopped.json.state, "stopped");
    const afterStop = await jsonReq(baseUrl, `/api/voice/${vsId}/turns`, { method: "POST", headers: ALICE_AUTH, body: { transcript: "Too late" } });
    assert.equal(afterStop.status, 409);
    assert.ok(afterStop.json.message.includes("Start a new voice session to continue."));

    // Audio filter + 5 more stops -> total 6 -> oldest evicted (max 5 kept)
    await jsonReq(baseUrl, "/api/diagnostics/filter", { method: "POST", headers: ALICE_AUTH, body: { filter: "rnnoise" } });
    for (let i = 0; i < 5; i++) {
      const s = await jsonReq(baseUrl, `/api/conversations/${convId}/voice`, { method: "POST", headers: ALICE_AUTH });
      await jsonReq(baseUrl, `/api/voice/${s.json.voiceSessionId}/stop`, { method: "POST", headers: ALICE_AUTH, body: { reason: "done" } });
    }
    const diagRes = await jsonReq(baseUrl, "/api/diagnostics", { headers: ALICE_AUTH });
    assert.equal(diagRes.status, 200);
    assert.equal(diagRes.json.filter, "rnnoise");
    assert.equal(diagRes.json.diagnostics.length, 5);
    const evts = await jsonReq(baseUrl, "/api/events?eventType=AudioDiagnosticEvicted", { headers: ALICE_AUTH });
    assert.equal(evts.json.events.length, 1);

    // Slice 03 Knowledge Capture, Review, Evidence Edit & Search
    const badNote = await jsonReq(baseUrl, "/api/knowledge", { method: "POST", headers: ALICE_AUTH, body: { title: " ", summary: "x" } });
    assert.equal(badNote.status, 400);

    const n1 = await jsonReq(baseUrl, "/api/knowledge", {
      method: "POST",
      headers: ALICE_AUTH,
      body: { title: "Barge-in stops voice", summary: "Initial rule", topics: "Architecture, Voice", conversationId: convId, evidenceQuote: "Initial quote" },
    });
    assert.equal(n1.status, 201);
    assert.equal(n1.json.note.status, "proposed");
    const n1Id = n1.json.noteId;

    // Evidence edit while proposed
    const evEdit = await jsonReq(baseUrl, `/api/knowledge/${n1Id}/evidence`, {
      method: "POST",
      headers: ALICE_AUTH,
      body: { quote: "Corrected quote", start: 0, end: 15 },
    });
    assert.equal(evEdit.status, 200);

    // Cross-owner approve refused
    assert.equal((await jsonReq(baseUrl, `/api/knowledge/${n1Id}/approve`, { method: "POST", headers: BOB_AUTH })).status, 404);

    // Cannot supersede a proposed note (@item-04-004)
    const supProposed = await jsonReq(baseUrl, `/api/knowledge/${n1Id}/supersede`, {
      method: "POST",
      headers: ALICE_AUTH,
      body: { title: "Nope", summary: "Still proposed" },
    });
    assert.equal(supProposed.status, 409);
    assert.equal(supProposed.json.message, "Only confirmed notes can be superseded.");

    // Approve n1 -> confirmed; re-review refused
    const appN1 = await jsonReq(baseUrl, `/api/knowledge/${n1Id}/approve`, { method: "POST", headers: ALICE_AUTH });
    assert.equal(appN1.status, 200);
    assert.equal(appN1.json.note.status, "confirmed");
    const reReview = await jsonReq(baseUrl, `/api/knowledge/${n1Id}/reject`, { method: "POST", headers: ALICE_AUTH });
    assert.equal(reReview.status, 409);

    // Reject second proposed note
    const nReject = await jsonReq(baseUrl, "/api/knowledge", {
      method: "POST",
      headers: ALICE_AUTH,
      body: { title: "Rejected idea", summary: "Not true", topics: "Misc" },
    });
    const rejRes = await jsonReq(baseUrl, `/api/knowledge/${nReject.json.noteId}/reject`, { method: "POST", headers: ALICE_AUTH });
    assert.equal(rejRes.status, 200);
    assert.equal(rejRes.json.note.status, "rejected");

    // Slice 04: Supersede n1 -> n2, attribute Chad Fowler, Briefing, W3C Export
    const sup = await jsonReq(baseUrl, `/api/knowledge/${n1Id}/supersede`, {
      method: "POST",
      headers: ALICE_AUTH,
      body: { title: "Barge-in keeps voice listening", summary: "Resolved Q1: barge-in preserves listening" },
    });
    assert.equal(sup.status, 201);
    const n2Id = sup.json.newNoteId;
    await jsonReq(baseUrl, `/api/knowledge/${n2Id}/approve`, { method: "POST", headers: ALICE_AUTH });

    // Default active search excludes superseded n1; history & includeSuperseded=true return n1
    const defSearch = await jsonReq(baseUrl, "/api/knowledge", { headers: ALICE_AUTH });
    assert.ok(!defSearch.json.notes.some((n) => n.noteId === n1Id));
    assert.ok(defSearch.json.notes.some((n) => n.noteId === n2Id && n.supersedesNoteId === n1Id));
    const hist = await jsonReq(baseUrl, `/api/knowledge/${n2Id}/history`, { headers: ALICE_AUTH });
    assert.equal(hist.json.history.length, 2);

    // Attribute n2 to Chad Fowler
    const badAttr = await jsonReq(baseUrl, `/api/knowledge/${n2Id}/attributions`, {
      method: "POST",
      headers: ALICE_AUTH,
      body: { person: "Chad Fowler", source: "Talk", url: "not-a-url" },
    });
    assert.equal(badAttr.status, 400);

    const attr = await jsonReq(baseUrl, `/api/knowledge/${n2Id}/attributions`, {
      method: "POST",
      headers: ALICE_AUTH,
      body: {
        person: "Chad Fowler",
        avatarUrl: "https://example.com/chad.jpg",
        source: "Ep. #11: Durable Systems, Disposable Code",
        conference: "Phoenix",
        url: "https://www.youtube.com/watch?v=3SxrSf3W0XQ",
      },
    });
    assert.equal(attr.status, 201);

    // @item-03-004 ?q= matches attributed person name AND ?person= filters cleanly
    const qPerson = await jsonReq(baseUrl, "/api/knowledge?q=Chad", { headers: ALICE_AUTH });
    assert.equal(qPerson.json.notes.length, 1);
    assert.equal(qPerson.json.notes[0].noteId, n2Id);

    const pFilter = await jsonReq(baseUrl, "/api/knowledge?person=Chad%20Fowler", { headers: ALICE_AUTH });
    assert.equal(pFilter.json.notes.length, 1);

    // Bob creates private note -> Alice must NEVER see Bob's note in search or W3C export
    const bobNote = await jsonReq(baseUrl, "/api/knowledge", {
      method: "POST",
      headers: BOB_AUTH,
      body: { title: "Bob Private Top Secret", summary: "Never leak to Alice", topics: "Secret" },
    });
    assert.equal(bobNote.status, 201);

    // Briefing is strictly read-only (zero domain_events added)
    const evBeforeBrief = (await jsonReq(baseUrl, "/api/events", { headers: ALICE_AUTH })).json.events.length;
    const brief = await jsonReq(baseUrl, "/api/briefing?since=2025-01-01", { headers: ALICE_AUTH });
    assert.equal(brief.status, 200);
    assert.equal(brief.json.readOnly, true);
    assert.ok(brief.json.attributedSources.some((a) => a.person === "Chad Fowler"));
    const evAfterBrief = (await jsonReq(baseUrl, "/api/events", { headers: ALICE_AUTH })).json.events.length;
    assert.equal(evAfterBrief, evBeforeBrief);

    // @item-04-006 W3C Export (JSON-LD & N-Quads, zero custom predicates, strict owner isolation)
    const expBad = await jsonReq(baseUrl, "/api/knowledge/export?format=yaml", { headers: ALICE_AUTH });
    assert.equal(expBad.status, 400);
    assert.equal(expBad.json.message, "Supported export formats are 'jsonld' and 'nquads'.");

    const expJsonLd = await jsonReq(baseUrl, "/api/knowledge/export?format=jsonld", { headers: ALICE_AUTH });
    assert.equal(expJsonLd.status, 200);
    assert.ok(!expJsonLd.text.includes("Bob Private Top Secret"));
    const ctxKeys = new Set(Object.keys(expJsonLd.json["@context"]));
    const allowedPrefixes = ["prov:", "schema:", "skos:", "dcterms:"];
    for (const node of expJsonLd.json["@graph"]) {
      for (const k of Object.keys(node)) {
        if (k === "@id" || k === "@type") continue;
        assert.ok(
          ctxKeys.has(k) || allowedPrefixes.some((p) => k.startsWith(p)),
          `Forbidden custom JSON-LD predicate key: ${k}`
        );
      }
    }

    const expNq = await jsonReq(baseUrl, "/api/knowledge/export?format=nquads", { headers: ALICE_AUTH });
    assert.equal(expNq.status, 200);
    assert.ok(!expNq.text.includes("Bob Private Top Secret"));
    const allowedNs = [
      "http://www.w3.org/ns/prov#",
      "https://schema.org/",
      "http://www.w3.org/2004/02/skos/core#",
      "http://purl.org/dc/terms/",
      "http://www.w3.org/1999/02/22-rdf-syntax-ns#",
    ];
    const nqLines = expNq.text.trim().split("\n");
    assert.ok(nqLines.length > 5);
    for (const line of nqLines) {
      const m = line.match(/^<[^>]+>\s+<([^>]+)>\s+/);
      assert.ok(m, `Invalid N-Quad line: ${line}`);
      const pred = m[1];
      assert.ok(
        allowedNs.some((ns) => pred.startsWith(ns)),
        `Forbidden custom predicate IRI in N-Quads: ${pred}`
      );
    }

    // Verify optional Oxigraph sync fired
    assert.ok(oxPayloads.length > 0, "Expected KIPINA_OXIGRAPH_URL to receive N-Quads posts");
    assert.equal(oxPayloads[0].ct, "application/n-quads");

    // Slice 05 Multimodal Canvas
    const badMod = await jsonReq(baseUrl, "/api/canvas", {
      method: "POST",
      headers: ALICE_AUTH,
      body: { conversationId: convId, modality: "hologram", title: "Bad", content: "x" },
    });
    assert.equal(badMod.status, 400);
    assert.equal(badMod.json.message, "Supported modalities are diagram, slides, canvas, and audio_transform.");

    for (const mod of ["diagram", "slides", "canvas", "audio_transform"]) {
      const created = await jsonReq(baseUrl, "/api/canvas", {
        method: "POST",
        headers: ALICE_AUTH,
        body: { conversationId: convId, modality: mod, title: `View ${mod}`, content: `Initial ${mod}` },
      });
      assert.equal(created.status, 201);
      assert.equal(created.json.version, 1);
    }
    const listCanv = await jsonReq(baseUrl, "/api/canvas", { headers: ALICE_AUTH });
    const cId = listCanv.json.canvases[0].canvasId;

    // Cross-owner canvas isolation
    assert.equal((await jsonReq(baseUrl, `/api/canvas/${cId}`, { headers: BOB_AUTH })).status, 404);

    // Append-only edit v2 without overwriting v1
    const ed = await jsonReq(baseUrl, `/api/canvas/${cId}/edits`, {
      method: "POST",
      headers: ALICE_AUTH,
      body: { content: "Version 2 payload", summary: "Refined boundaries" },
    });
    assert.equal(ed.status, 201);
    assert.equal(ed.json.version, 2);
    const getC = await jsonReq(baseUrl, `/api/canvas/${cId}`, { headers: ALICE_AUTH });
    assert.equal(getC.json.versions.length, 2);
    assert.equal(getC.json.versions[0].version, 1);
    assert.equal(getC.json.versions[1].version, 2);

    // Promote insight from canvas -> proposed note linked back to canvas & conversation
    const prom = await jsonReq(baseUrl, `/api/canvas/${cId}/promote`, {
      method: "POST",
      headers: ALICE_AUTH,
      body: { title: "Insight from canvas", summary: "Bounded context insight" },
    });
    assert.equal(prom.status, 201);
    const promNote = await jsonReq(baseUrl, `/api/knowledge/${prom.json.noteId}`, { headers: ALICE_AUTH });
    assert.equal(promNote.json.status, "proposed");
    assert.equal(promNote.json.sourceCanvasId, cId);
    assert.equal(promNote.json.sourceConversationId, convId);

    // NFR-06.1 & ADR-008: EventStore Port Conformance + Cold-Cache Deterministic Rebuild
    const memStore = create_memory_store();
    assert.equal(memStore.storeKind, "sqlite-wal");
    assert.throws(() => memStore.appendEvent("", "s", "a", "E", {}), /SchemaError/);
    memStore.close();

    const preRebuild = await jsonReq(baseUrl, "/api/knowledge?status=all", { headers: ALICE_AUTH });
    const rebuiltCount = app.store.rebuildProjections("alice");
    assert.ok(rebuiltCount > 0);
    const postRebuild = await jsonReq(baseUrl, "/api/knowledge?status=all", { headers: ALICE_AUTH });
    assert.equal(postRebuild.json.notes.length, preRebuild.json.notes.length);
  } finally {
    await app.stop();
    await new Promise((resolve) => oxServer.close(resolve));
    rmSync(tmp, { recursive: true, force: true });
  }
});

test("Live @earendil-works/pi-ai LLM wiring (text + voice turns via faux provider & /health status)", async () => {
  const tmp = makeTempDir();
  const dbPath = join(tmp, "llm.db");
  const prevProvider = process.env.KIPINA_LLM_PROVIDER;
  const prevModel = process.env.KIPINA_LLM_MODEL;
  process.env.KIPINA_LLM_PROVIDER = "faux";
  process.env.KIPINA_LLM_MODEL = "faux-kipina";

  const app = await start_app({
    port: 0,
    dbPath,
    tokenMap: load_token_map({ KIPINA_TOKENS: "alice=alice-token" }),
  });
  const baseUrl = `http://127.0.0.1:${app.port}`;
  try {
    const h = await jsonReq(baseUrl, "/api/llm/status");
    assert.equal(h.status, 200);
    assert.equal(h.json.configured, true);
    assert.equal(h.json.mode, "pi-ai");
    assert.equal(h.json.provider, "faux");

    const c = await jsonReq(baseUrl, "/api/conversations", {
      method: "POST",
      headers: ALICE_AUTH,
      body: { title: "Live pi-ai test" },
    });
    const convId = c.json.conversationId;

    const t = await jsonReq(baseUrl, `/api/conversations/${convId}/turns`, {
      method: "POST",
      headers: ALICE_AUTH,
      body: { message: "Summarize bi-temporal twin" },
    });
    assert.equal(t.status, 201);
    assert.ok(t.json.assistantTurn.message.startsWith("[pi-ai:faux] Reply: Summarize bi-temporal twin"),
      `Unexpected pi-ai text reply: ${t.json.assistantTurn.message}`);
    assert.ok(t.json.assistantTurn.toolActivity.some((a) => a.tool === "pi-ai:faux"));

    const vs = await jsonReq(baseUrl, `/api/conversations/${convId}/voice`, {
      method: "POST",
      headers: ALICE_AUTH,
    });
    const spk = await jsonReq(baseUrl, `/api/voice/${vs.json.voiceSessionId}/turns`, {
      method: "POST",
      headers: ALICE_AUTH,
      body: { transcript: "Check audio diagnostics" },
    });
    assert.equal(spk.status, 201);
    assert.ok(spk.json.assistantTurn.message.startsWith("[pi-ai:faux] Heard spoken turn: Check audio diagnostics"),
      `Unexpected pi-ai voice reply: ${spk.json.assistantTurn.message}`);
  } finally {
    if (prevProvider === undefined) delete process.env.KIPINA_LLM_PROVIDER;
    else process.env.KIPINA_LLM_PROVIDER = prevProvider;
    if (prevModel === undefined) delete process.env.KIPINA_LLM_MODEL;
    else process.env.KIPINA_LLM_MODEL = prevModel;
    await app.stop();
    rmSync(tmp, { recursive: true, force: true });
  }
});

test("Agent Client Protocol (ACP) JSON-RPC 2.0 delegation in Bounded Context #4 (@earendil-works/pi-durable + KIPINA_ACP_CMD)", async () => {
  const tmp = makeTempDir();
  const dbPath = join(tmp, "acp.db");
  const prevAcp = process.env.KIPINA_ACP_CMD;
  process.env.KIPINA_ACP_CMD = `${process.execPath} test/mock-acp-agent.mjs`;

  const app = await start_app({
    port: 0,
    dbPath,
    tokenMap: load_token_map({ KIPINA_TOKENS: "alice=alice-token" }),
  });
  const baseUrl = `http://127.0.0.1:${app.port}`;
  try {
    const adm = await jsonReq(baseUrl, "/api/tasks", {
      method: "POST",
      headers: ALICE_AUTH,
      body: { requestId: "req-acp-1", workspace: "main", instruction: "Audit bounded context #4 via ACP" },
    });
    assert.equal(adm.status, 201);
    const taskId = adm.json.taskId;

    const runRes = await jsonReq(baseUrl, `/api/tasks/${taskId}/run`, {
      method: "POST",
      headers: ALICE_AUTH,
      body: {},
    });
    assert.equal(runRes.status, 200);
    assert.equal(runRes.json.task.status, "completed");

    // Verify streamed ACP tool_call trace was persisted durably
    assert.ok(
      runRes.json.task.traces.some((tr) => tr.summary.includes("[acp:tool_call] inspect_workspace (completed)")),
      `Expected ACP tool_call trace in ${JSON.stringify(runRes.json.task.traces)}`
    );

    // Verify execution artifact captured the ACP agent summary
    const art = await jsonReq(baseUrl, `/api/tasks/${taskId}/artifacts/execution-report.json`, { headers: ALICE_AUTH });
    assert.equal(art.status, 200);
    assert.equal(art.json.executionSummary, "[acp:mock-pi-acp] Executed: Audit bounded context #4 via ACP");

    // Verify read-only pi-durable audit replay recorded acpAgent
    const audit = await jsonReq(baseUrl, `/api/tasks/${taskId}/audit`, { headers: ALICE_AUTH });
    assert.equal(audit.status, 200);
    assert.deepEqual(audit.json.phases, ["plan", "execute", "artifact"]);
    assert.ok(audit.json.entries.some((e) => e.data.phase === "execute" && e.data.acpAgent === "mock-pi-acp"));
  } finally {
    if (prevAcp === undefined) delete process.env.KIPINA_ACP_CMD;
    else process.env.KIPINA_ACP_CMD = prevAcp;
    await app.stop();
    rmSync(tmp, { recursive: true, force: true });
  }
});

test("Repo-agnostic Raw Discovery Export (GET /api/raw/export + bin/kipina-pull-raw)", async () => {
  const tmp = makeTempDir();
  const dbPath = join(tmp, "raw-export.db");
  const targetRawDir = join(tmp, "external-repo", "raw");
  const app = await start_app({
    port: 0,
    dbPath,
    tokenMap: load_token_map({ KIPINA_TOKENS: "alice=alice-token,bob=bob-token" }),
  });
  const baseUrl = `http://127.0.0.1:${app.port}`;
  try {
    // 401 when unauthenticated, 400 when topic missing
    const unauth = await jsonReq(baseUrl, "/api/raw/export?topic=my-new-repo");
    assert.equal(unauth.status, 401);
    const missing = await jsonReq(baseUrl, "/api/raw/export", { headers: ALICE_AUTH });
    assert.equal(missing.status, 400);

    // 1. Capture a tagged discovery conversation + voice turn
    const conv = await jsonReq(baseUrl, "/api/conversations", {
      method: "POST",
      headers: ALICE_AUTH,
      body: { title: "Discovery Interview #my-new-repo" },
    });
    assert.equal(conv.status, 201);
    const convId = conv.json.conversationId;

    const vs = await jsonReq(baseUrl, `/api/conversations/${convId}/voice`, {
      method: "POST",
      headers: ALICE_AUTH,
      body: {},
    });
    assert.equal(vs.status, 201);
    const spoken = await jsonReq(baseUrl, `/api/voice/${vs.json.voiceSessionId}/turns`, {
      method: "POST",
      headers: ALICE_AUTH,
      body: { transcript: "We want immutable raw capture from Kipina into any repo." },
    });
    assert.equal(spoken.status, 201);

    // 2. Capture a tagged Digital Twin note + attribution
    const note = await jsonReq(baseUrl, "/api/knowledge", {
      method: "POST",
      headers: ALICE_AUTH,
      body: {
        title: "Universal Raw Inbox",
        summary: "Tag voice/chat turns by project slug and pull into any repo raw/.",
        topics: ["my-new-repo", "discovery"],
        conversationId: convId,
        evidenceQuote: "immutable raw capture from Kipina into any repo",
      },
    });
    assert.equal(note.status, 201);
    const attr = await jsonReq(baseUrl, `/api/knowledge/${note.json.noteId}/attributions`, {
      method: "POST",
      headers: ALICE_AUTH,
      body: {
        person: "Alberto Brandolini",
        source: "Event Storming",
        conference: "DDD Europe 2019",
        url: "https://www.youtube.com/watch?v=mLXQIYEwK24",
      },
    });
    assert.equal(attr.status, 201);

    // 3. Export bundle via HTTP and verify schema + owner isolation
    const bundle = await jsonReq(baseUrl, "/api/raw/export?topic=my-new-repo", { headers: ALICE_AUTH });
    assert.equal(bundle.status, 200);
    assert.equal(bundle.json.schema, "kipina.raw-bundle.v1");
    assert.equal(bundle.json.noteCount, 1);
    assert.equal(bundle.json.conversationCount, 1);
    assert.ok(bundle.json.files.some((f) => f.path.startsWith("interviews/")));
    assert.ok(bundle.json.files.some((f) => f.path.startsWith("notes/")));
    assert.ok(bundle.json.files.some((f) => f.path.startsWith("sources/")));
    assert.ok(bundle.json.files.some((f) => f.path === "provenance.jsonld"));

    const bobBundle = await jsonReq(baseUrl, "/api/raw/export?topic=my-new-repo", { headers: BOB_AUTH });
    assert.equal(bobBundle.status, 200);
    assert.equal(bobBundle.json.noteCount, 0);
    assert.equal(bobBundle.json.conversationCount, 0);

    // 4. Pull into an arbitrary external repo directory via bin/kipina-pull-raw (async execFile so server event loop stays free)
    const cliPath = join(process.cwd(), "..", "bin", "kipina-pull-raw");
    const runCli = (args) =>
      new Promise((resolve) => {
        execFile(process.execPath, [cliPath, ...args], { encoding: "utf8" }, (err, stdout, stderr) => {
          resolve({ status: err ? err.code || 1 : 0, stdout: stdout || "", stderr: stderr || "" });
        });
      });

    const pull1 = await runCli(["--url", baseUrl, "--token", "alice-token", "--topic", "my-new-repo", "--out", targetRawDir]);
    assert.equal(pull1.status, 0, pull1.stderr);
    const res1 = JSON.parse(pull1.stdout);
    assert.equal(res1.ok, true);
    assert.equal(res1.written.length, 4);
    assert.equal(res1.totalFiles, 4);

    // Verify SHA256SUMS passes standard sha256sum -c
    const chk = spawnSync("sha256sum", ["-c", "SHA256SUMS"], { cwd: targetRawDir, encoding: "utf8" });
    assert.equal(chk.status, 0, chk.stderr + chk.stdout);

    // 5. Idempotent re-pull -> 0 written, 4 unchanged
    const pull2 = await runCli(["--url", baseUrl, "--token", "alice-token", "--topic", "my-new-repo", "--out", targetRawDir]);
    assert.equal(pull2.status, 0, pull2.stderr);
    const res2 = JSON.parse(pull2.stdout);
    assert.equal(res2.written.length, 0);
    assert.equal(res2.unchanged.length, 4);

    // 6. Tamper an immutable raw file -> CLI MUST refuse to overwrite
    const firstInterview = res1.written.find((p) => p.startsWith("interviews/"));
    writeFileSync(join(targetRawDir, firstInterview), "TAMPERED\n", "utf8");
    const pull3 = await runCli(["--url", baseUrl, "--token", "alice-token", "--topic", "my-new-repo", "--out", targetRawDir]);
    assert.notEqual(pull3.status, 0);
    assert.match(pull3.stderr, /Refusing to overwrite immutable raw file/);
  } finally {
    await app.stop();
    rmSync(tmp, { recursive: true, force: true });
  }
});

test("Mattermost Team Edition bridge adapter (ADR-011) verified offline against mattermost-sim.mjs", async () => {
  const tmp = makeTempDir();
  const dbPath = join(tmp, "mm-bridge.db");
  const mmPort = 19103;
  const simPath = join(process.cwd(), "..", "harness", "simulators", "mattermost-sim.mjs");
  const mmProc = spawn(process.execPath, [simPath], {
    env: { ...process.env, PORT: String(mmPort), HOST: "127.0.0.1" },
    stdio: ["ignore", "pipe", "pipe"],
  });

  const prevUrl = process.env.KIPINA_MATTERMOST_URL;
  const prevTok = process.env.KIPINA_MATTERMOST_BOT_TOKEN;
  process.env.KIPINA_MATTERMOST_URL = `http://127.0.0.1:${mmPort}`;
  process.env.KIPINA_MATTERMOST_BOT_TOKEN = "sim-bot-token";

  // Wait for mattermost-sim ping
  for (let i = 0; i < 40; i++) {
    try {
      const r = await fetch(`http://127.0.0.1:${mmPort}/api/v4/system/ping`);
      if (r.ok) break;
    } catch {}
    await new Promise((r) => setTimeout(r, 50));
  }

  const app = await start_app({
    port: 0,
    dbPath,
    tokenMap: load_token_map({ KIPINA_TOKENS: "alice=alice-token" }),
  });
  const baseUrl = `http://127.0.0.1:${app.port}`;
  try {
    // 1. Bridge status reports configured
    const st = await jsonReq(baseUrl, "/api/bridges/mattermost/status", { headers: ALICE_AUTH });
    assert.equal(st.status, 200);
    assert.equal(st.json.configured, true);
    assert.equal(st.json.bridge, "mattermost");

    // 2. Capture proposed note in Kipinä + post interactive Approve/Reject card via bridge
    const noteRes = await jsonReq(baseUrl, "/api/knowledge", {
      method: "POST",
      headers: ALICE_AUTH,
      body: { title: "ADR-011 Mattermost", summary: "Use Mattermost for async chat.", topics: ["chat"] },
    });
    assert.equal(noteRes.status, 201);
    const noteId = noteRes.json.noteId;

    const { post_note_proposal_BANG_, mirror_voice_turn_BANG_ } = await import("../dist/kipina/bridge/mattermost.mjs");
    const posted = await post_note_proposal_BANG_("chan-discovery", "root-1", baseUrl, noteRes.json.note);
    assert.equal(posted.ok, true);
    assert.equal(posted.status, 201);
    const postId = posted.data.id;
    assert.equal(posted.data.props.attachments[0].actions.length, 2);

    // 3. Click Approve Note button callback -> confirms note in Kipinä AND edits Mattermost post in-place!
    const act = await jsonReq(baseUrl, "/api/bridges/mattermost/action", {
      method: "POST",
      headers: ALICE_AUTH,
      body: { post_id: postId, context: { noteId, action: "approve" } },
    });
    assert.equal(act.status, 200);
    assert.equal(act.json.note.status, "confirmed");

    const mmPost = await fetch(`http://127.0.0.1:${mmPort}/api/v4/posts/${postId}`).then((r) => r.json());
    assert.match(mmPost.message, /confirmed/);
    assert.ok(mmPost.edit_at > 0);

    // 4. Mirror a voice turn into Mattermost channel
    const mirrored = await mirror_voice_turn_BANG_("chan-discovery", "root-1", "chat", "Spoken note from Kipina Voice.");
    assert.equal(mirrored.ok, true);
    assert.match(mirrored.data.message, /Voice turn mirrored/);
  } finally {
    if (prevUrl === undefined) delete process.env.KIPINA_MATTERMOST_URL;
    else process.env.KIPINA_MATTERMOST_URL = prevUrl;
    if (prevTok === undefined) delete process.env.KIPINA_MATTERMOST_BOT_TOKEN;
    else process.env.KIPINA_MATTERMOST_BOT_TOKEN = prevTok;
    mmProc.kill("SIGTERM");
    await app.stop();
    rmSync(tmp, { recursive: true, force: true });
  }
});




