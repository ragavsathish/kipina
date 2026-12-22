#!/usr/bin/env node
import assert from "node:assert/strict";

const BASE = (process.env.KIPINA_URL || "http://127.0.0.1:8921").replace(/\/+$/, "");
const MM_URL = (process.env.MM_SIM_URL || "http://127.0.0.1:18948").replace(/\/+$/, "");
const ALICE = { Authorization: `Bearer ${process.env.ALICE_TOKEN || "alice-token"}` };
const BRIDGE = { Authorization: `Bearer ${process.env.BRIDGE_TOKEN || "mm-bot-secret"}` };
const PUBLIC_CHAT = process.env.MATTERMOST_PUBLIC_URL || "https://chat.example.ts.net";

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

async function mmState() {
  const res = await fetch(`${MM_URL}/_sim/state`);
  assert.equal(res.status, 200, "mattermost-sim /_sim/state failed");
  return res.json();
}

async function checkLandingAndStatus() {
  for (const route of ["/", "/voice", "/canvas", "/knowledge"]) {
    const page = await req("GET", route);
    assert.equal(page.status, 200, `GET ${route} must return 200`);
    assert.ok(!page.text.includes("/assets/workspace.js"), `${route} must not load retired workspace.js`);
    assert.ok(!page.text.includes(">Workspace<"), `${route} must not show retired Workspace nav tab`);
    assert.ok(page.text.includes(PUBLIC_CHAT), `${route} must link Chat to configured Mattermost public URL`);
  }
  const unauth = await req("GET", "/api/bridge/mattermost/status");
  assert.equal(unauth.status, 401, "status requires auth");

  const status = await req("GET", "/api/bridge/mattermost/status", ALICE);
  assert.equal(status.status, 200, "status returns 200");
  assert.equal(status.json?.configured, true, "configured must be true");
  assert.equal(status.json?.connected, true, "connected must be true");
  assert.equal(status.json?.chatUrl, PUBLIC_CHAT, "chatUrl must match public Mattermost URL");
  assert.ok(!status.text.includes("mm-bot-secret"), "status must never leak bot token");
}

async function checkProposalAndAction() {
  const created = await req("POST", "/api/knowledge", ALICE, {
    title: "Sauna chat retirement note",
    summary: "Approve this note from Mattermost",
    topics: "Chat"
  });
  assert.equal(created.status, 201, "create proposed note");
  const noteId = created.json.id;

  const state = await mmState();
  const post = state.posts.find((p) => p.message.includes("Sauna chat retirement note"));
  assert.ok(post, "proposed note must be posted to Mattermost");

  const unauthAct = await req("POST", "/api/bridge/mattermost/action", {}, {
    action: "approve", noteId, postId: post.id
  });
  assert.equal(unauthAct.status, 401, "unauth bridge action must return 401");

  const badAct = await req("POST", "/api/bridge/mattermost/action", BRIDGE, {
    action: "bogus", noteId, postId: post.id
  });
  assert.equal(badAct.status, 400, "invalid bridge action must return 400");

  const okAct = await req("POST", "/api/bridge/mattermost/action", BRIDGE, {
    action: "approve", noteId, postId: post.id
  });
  assert.equal(okAct.status, 200, `approve action failed: ${okAct.status} ${okAct.text}`);

  const noteAfter = await req("GET", `/api/knowledge/${noteId}`, ALICE);
  assert.equal(noteAfter.json?.status, "confirmed", "approved note must be confirmed");

  const postAfter = await (await fetch(`${MM_URL}/api/v4/posts/${post.id}`)).json();
  assert.ok(postAfter.edit_at > 0, "Mattermost post must be edited in place");
}

async function checkVoiceMirrorAndInboundChat() {
  const conv = await req("POST", "/api/conversations", ALICE, { title: "Voice Mirror Check" });
  const convId = conv.json.id;
  const vs = await req("POST", `/api/conversations/${convId}/voice`, ALICE, {});
  assert.equal(vs.status, 201, "start voice session");

  const spoken = await req("POST", `/api/voice/${vs.json.voiceSessionId}/turns`, ALICE, {
    transcript: "Mirror this spoken check into Mattermost"
  });
  assert.equal(spoken.status, 201, `voice turn failed: ${spoken.status} ${spoken.text}`);

  const state = await mmState();
  assert.ok(
    state.posts.some((p) => p.message.includes("Mirror this spoken check into Mattermost")),
    "spoken turn must mirror to Mattermost"
  );

  const unauthMsg = await req("POST", "/api/bridge/mattermost/message", {}, { text: "Hello" });
  assert.equal(unauthMsg.status, 401, "unauth inbound Mattermost message must return 401");

  const inbound = await req("POST", "/api/bridge/mattermost/message", BRIDGE, {
    text: "Hello from Mattermost chat",
    user_name: "alice",
    channel_id: "chan-default"
  });
  assert.equal(inbound.status, 200, `inbound message failed: ${inbound.status} ${inbound.text}`);
  assert.ok(typeof inbound.json?.text === "string" && inbound.json.text.length > 0, "inbound reply text required");
  assert.ok(typeof inbound.json?.conversationId === "string", "inbound conversationId required");
}

async function checkFormEncodedChatVisual() {
  const token = process.env.BRIDGE_TOKEN || "mm-bot-secret";
  const form = new URLSearchParams({
    token,
    user_name: "alice",
    channel_id: "chan-default",
    text: "Draw a diagram of the Mattermost chat to MCP App flow"
  });
  const res = await fetch(`${BASE}/api/bridge/mattermost/message`, {
    method: "POST",
    headers: { "Content-Type": "application/x-www-form-urlencoded" },
    body: form.toString()
  });
  const text = await res.text();
  let json = null;
  try { json = JSON.parse(text); } catch { /* non-json */ }
  assert.equal(res.status, 200, `form-encoded chat visual failed: ${res.status} ${text}`);
  assert.ok(typeof json?.text === "string" && json.text.length > 0, "chat visual reply text required");
  if (json?.provider === "pi") {
    assert.equal(json?.canvas?.modality, "diagram", "chat diagram request must persist diagram canvas");
    const persisted = await req("GET", `/api/canvas/${json.canvas.id}`, ALICE);
    assert.equal(persisted.status, 200, "chat-created canvas must be readable by owner");
    assert.equal(persisted.json?.modality, "diagram", "persisted chat canvas must be diagram");
  }
}

async function main() {
  await checkLandingAndStatus();
  await checkProposalAndAction();
  await checkVoiceMirrorAndInboundChat();
  await checkFormEncodedChatVisual();
  console.log("probe-mattermost OK (@item-04-008 + ADR-011)");
}

main().catch((err) => {
  console.error("probe-mattermost FAILED:", err);
  process.exit(1);
});
