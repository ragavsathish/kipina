#!/usr/bin/env node
import assert from "node:assert/strict";

const BASE = (process.env.KIPINA_URL || "http://127.0.0.1:8921").replace(/\/+$/, "");
const SIM_URL = (process.env.PI_SIM_URL || "").replace(/\/+$/, "");
const ALICE = process.env.ALICE_TOKEN || "alice-token";
const BOB = process.env.BOB_TOKEN || "bob-token";
const CONTEXT_ID = process.env.VOICE_CONTEXT_ID || "loyly";

async function req(method, path, token, body) {
  const headers = {};
  if (token) headers.Authorization = `Bearer ${token}`;
  if (body !== undefined) headers["Content-Type"] = "application/json";
  const res = await fetch(`${BASE}${path}`, {
    method,
    headers,
    body: body === undefined ? undefined : JSON.stringify(body)
  });
  const text = await res.text();
  let json = null;
  try { json = JSON.parse(text); } catch { /* non-json */ }
  return { status: res.status, text, json };
}

async function setSimFail(fail) {
  if (!SIM_URL) return;
  const res = await fetch(`${SIM_URL}/_sim/fail`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ fail })
  });
  assert.equal(res.status, 200, "Failed to toggle pi-agent-sim fail mode");
}

function assertPiReplyMetadata(res, label) {
  assert.equal(res.json?.provider, "pi", `${label} provider must be pi`);
  const model = res.json?.model;
  assert.ok(typeof model === "string" && model.length > 0, `${label} model required`);
  const reply = String(res.json?.reply || "");
  assert.ok(reply.length > 0 && !reply.startsWith("I recorded your message:"),
    `${label} must not echo prompt`);
}

async function checkAgentStatus() {
  const unauth = await req("GET", "/api/agent/status", null);
  assert.equal(unauth.status, 401, "GET /api/agent/status must require auth");

  const status = await req("GET", "/api/agent/status", ALICE);
  assert.equal(status.status, 200, `GET /api/agent/status expected 200, got ${status.status}`);
  assert.equal(status.json?.configured, true, "configured must be true");
  assert.equal(status.json?.runtime, "pi", "runtime must be pi");
  assert.equal(status.json?.ready, true, "ready must be true");
  assert.ok(typeof status.json?.model === "string" && status.json.model.length > 0, "model required");
  assert.ok(!status.text.includes("token") && !status.text.includes("/home/") && !status.text.includes("/Users/"),
    "status must not leak tokens or host paths");
}

async function checkTypedTurn(convId) {
  const typed = await req("POST", `/api/conversations/${convId}/turns`, ALICE, {
    message: "Plan our sauna telemetry checklist."
  });
  assert.equal(typed.status, 200, `typed turn failed: ${typed.status} ${typed.text}`);
  assertPiReplyMetadata(typed, "typed turn");
}

async function checkVoiceTurn(convId) {
  const started = await req("POST", "/api/voice/start", ALICE, {
    conversationId: convId,
    contextId: CONTEXT_ID
  });
  assert.equal(started.status, 201, `voice start failed: ${started.status}`);
  const vsId = started.json.voiceSessionId;

  const spoken = await req("POST", `/api/voice/${vsId}/turns`, ALICE, {
    transcript: "What does our spec say about voice?"
  });
  assert.equal(spoken.status, 201, `voice turn failed: ${spoken.status} ${spoken.text}`);
  assertPiReplyMetadata(spoken, "voice turn");
  const files = spoken.json?.filesUsed;
  assert.ok(Array.isArray(files) && files.length > 0, "context-bound voice turn must return filesUsed");
  assert.ok(files.every((f) => !String(f).startsWith("/")), "filesUsed must be relative paths");
  return vsId;
}

async function checkIsolationAndOverrides(convId) {
  const bobRead = await req("GET", `/api/conversations/${convId}`, BOB);
  assert.equal(bobRead.status, 404, "cross-owner conversation read must be 404");

  const override = await req("POST", "/api/voice/start", ALICE, {
    conversationId: convId,
    repoRoot: "/etc"
  });
  assert.equal(override.status, 400, "caller repoRoot override must be refused with 400");
}

function assertFailClosed503(res, label) {
  assert.equal(res.status, 503, `expected 503 for ${label}, got ${res.status}`);
  assert.equal(res.json?.runtime, "pi", `${label} 503 must name runtime pi`);
  const guidance = res.json?.guidance;
  assert.ok(typeof guidance === "string" && guidance.length > 0, `${label} 503 needs guidance`);
}

async function checkFailClosed(convId, vsId) {
  if (!SIM_URL) return;
  const before = await req("GET", `/api/conversations/${convId}`, ALICE);
  const countBefore = (before.json?.turns || []).length;

  await setSimFail(true);
  try {
    const failedText = await req("POST", `/api/conversations/${convId}/turns`, ALICE, {
      message: "Should fail closed when Pi is down"
    });
    assertFailClosed503(failedText, "text turn");

    const failedVoice = await req("POST", `/api/voice/${vsId}/turns`, ALICE, {
      transcript: "Should fail closed for voice when Pi is down"
    });
    assertFailClosed503(failedVoice, "voice turn");

    const after = await req("GET", `/api/conversations/${convId}`, ALICE);
    assert.equal((after.json?.turns || []).length, countBefore,
      "failed Pi turn must not append fabricated turns");
  } finally {
    await setSimFail(false);
  }
}

async function main() {
  await checkAgentStatus();
  const created = await req("POST", "/api/conversations", ALICE, { title: "Pi Multi-Turn" });
  assert.ok(created.status === 200 || created.status === 201, "create conversation");
  const convId = created.json.id;
  await checkTypedTurn(convId);
  const vsId = await checkVoiceTurn(convId);
  await checkIsolationAndOverrides(convId);
  await checkFailClosed(convId, vsId);
  console.log("probe-pi-agent OK (@item-02-013)");
}

main().catch((err) => {
  console.error("probe-pi-agent FAILED:", err);
  process.exit(1);
});
