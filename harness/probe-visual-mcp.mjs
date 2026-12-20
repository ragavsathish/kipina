#!/usr/bin/env node
import assert from "node:assert/strict";

const BASE = (process.env.KIPINA_URL || "http://127.0.0.1:8921").replace(/\/+$/, "");
const ALICE = { Authorization: `Bearer ${process.env.ALICE_TOKEN || "alice-token"}` };

async function req(method, urlPath, headers = {}, body) {
  const h = { ...headers };
  const init = { method, headers: h };
  if (body !== undefined) {
    h["Content-Type"] = "application/json";
    init.body = JSON.stringify(body);
  }
  const res = await fetch(`${BASE}${urlPath}`, init);
  const text = await res.text();
  let json = null;
  try { json = JSON.parse(text); } catch { /* non-json */ }
  return { status: res.status, text, json };
}

async function checkLandingAndApps() {
  const home = await req("GET", "/");
  assert.equal(home.status, 200, "GET / must return 200");
  assert.ok(home.text.includes("MCP APP"), "GET / must display MCP APP badge in interactive canvas");
  assert.ok(home.text.includes("voiceMcpHost"), "GET / must include main #voiceMcpHost container");

  const diagApp = await req("GET", "/api/mcp-apps/resource?uri=ui%3A%2F%2Fdiagram%2Fmain", ALICE);
  assert.equal(diagApp.status, 200, "diagram MCP App HTML must load");
  assert.ok(diagApp.text.includes("details") || diagApp.text.includes("Source"),
    "diagram MCP App must provide collapsible Source toggle");

  const slidesApp = await req("GET", "/api/mcp-apps/resource?uri=ui%3A%2F%2Fslides%2Fmain", ALICE);
  assert.equal(slidesApp.status, 200, "slides MCP App HTML must load");
  assert.ok(slidesApp.text.includes("ArrowRight"), "slides MCP App must support keyboard ArrowRight nav");
}

async function assertCanvasTurn(vsId, convId, transcript, expectedModality) {
  const turn = await req("POST", `/api/voice/${vsId}/turns`, ALICE, { transcript });
  assert.equal(turn.status, 201, `${expectedModality} voice turn failed: ${turn.status} ${turn.text}`);
  assert.equal(turn.json?.provider, "pi", "voice turn provider must be pi");
  assert.equal(turn.json?.canvas?.modality, expectedModality, `must auto-create ${expectedModality} canvas`);
  assert.equal(turn.json?.presentation?.modality, expectedModality, `must return ${expectedModality} presentation`);
  const persisted = await req("GET", `/api/canvas/${turn.json.canvas.id}`, ALICE);
  assert.equal(persisted.status, 200, "auto-created canvas must persist in SQLite");
  assert.equal(persisted.json?.sourceConversationId, convId, "canvas must link sourceConversationId");
}

async function checkVoiceAutoPresentation() {
  const conv = await req("POST", "/api/conversations", ALICE, { title: "Visual Voice" });
  assert.ok(conv.status === 200 || conv.status === 201, "create conversation");
  const convId = conv.json.id;

  const vs = await req("POST", `/api/conversations/${convId}/voice`, ALICE, {});
  assert.equal(vs.status, 201, "start voice session");
  const vsId = vs.json.voiceSessionId;

  await assertCanvasTurn(vsId, convId, "Draw a diagram of the voice to Pi architecture", "diagram");
  await assertCanvasTurn(vsId, convId, "Present slides on Kipina voice architecture", "slides");
}

async function main() {
  await checkLandingAndApps();
  await checkVoiceAutoPresentation();
  console.log("probe-visual-mcp OK (@item-05-007)");
}

main().catch((err) => {
  console.error("probe-visual-mcp FAILED:", err);
  process.exit(1);
});
