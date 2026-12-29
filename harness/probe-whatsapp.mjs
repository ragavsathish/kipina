#!/usr/bin/env node
// Black-box gate probe for ADR-019 / @item-04-009 (Personal WhatsApp <-> Mattermost Share & Listen Bridge).
import assert from "node:assert/strict";

const BASE = (process.env.KIPINA_URL || "http://127.0.0.1:8921").replace(/\/+$/, "");
const WA_URL = (process.env.WA_SIM_URL || "http://127.0.0.1:18950").replace(/\/+$/, "");
const MM_URL = (process.env.MM_SIM_URL || "http://127.0.0.1:18948").replace(/\/+$/, "");
const ALICE = { Authorization: `Bearer ${process.env.ALICE_TOKEN || "alice-token"}` };
const BOB = { Authorization: `Bearer ${process.env.BOB_TOKEN || "bob-token"}` };
const BRIDGE = { Authorization: `Bearer ${process.env.BRIDGE_TOKEN || "mm-bot-secret"}` };
const SECRET = process.env.KIPINA_WHATSAPP_BRIDGE_SECRET || "wa-bridge-secret";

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

async function simJson(base, method, urlPath, body) {
  const init = { method, headers: {} };
  if (body !== undefined) {
    init.headers["Content-Type"] = "application/json";
    init.body = JSON.stringify(body);
  }
  const res = await fetch(`${base}${urlPath}`, init);
  return res.json();
}

async function checkAuthAndStatus() {
  for (const [m, p] of [
    ["GET", "/api/bridge/whatsapp/status"],
    ["GET", "/api/bridge/whatsapp/routes"],
    ["GET", "/api/bridge/whatsapp/drafts"],
    ["POST", "/api/bridge/whatsapp/send"],
    ["POST", "/api/bridge/whatsapp/action"]
  ]) {
    const r = await req(m, p, {}, m === "POST" ? {} : undefined);
    assert.equal(r.status, 401, `unauth ${m} ${p} must return 401, got ${r.status}`);
  }
  const st = await req("GET", "/api/bridge/whatsapp/status", ALICE);
  assert.equal(st.status, 200, "authenticated status must return 200");
  assert.equal(st.json?.configured, true, "whatsapp must be configured");
  assert.equal(st.json?.connected, true, "whatsapp must be connected");
  assert.ok(!st.text.includes(SECRET), "status must never leak bridge secret");
}

async function checkRouteAllowlistAndIsolation() {
  const badJid = await req("POST", "/api/bridge/whatsapp/routes", ALICE, {
    jid: "not-a-jid",
    mattermostChannelId: "chan-wa-bad",
    outboundMode: "approval_required"
  });
  assert.equal(badJid.status, 400, "invalid JID must return 400");

  const badMode = await req("POST", "/api/bridge/whatsapp/routes", ALICE, {
    jid: "358401111111@s.whatsapp.net",
    mattermostChannelId: "chan-wa-bad",
    outboundMode: "wildcard"
  });
  assert.equal(badMode.status, 400, "invalid outboundMode must return 400");

  const approvalRoute = await req("POST", "/api/bridge/whatsapp/routes", ALICE, {
    jid: "358401111111@s.whatsapp.net",
    mattermostChannelId: "chan-wa-alex",
    channelSlug: "wa-alex",
    inbound: true,
    outboundMode: "approval_required"
  });
  assert.equal(approvalRoute.status, 201, `create approval route failed: ${approvalRoute.text}`);

  const directRoute = await req("POST", "/api/bridge/whatsapp/routes", ALICE, {
    jid: "120363000000000000@g.us",
    mattermostChannelId: "chan-wa-family",
    channelSlug: "wa-family",
    inbound: true,
    outboundMode: "direct"
  });
  assert.equal(directRoute.status, 201, `create direct route failed: ${directRoute.text}`);

  const bobList = await req("GET", "/api/bridge/whatsapp/routes", BOB);
  assert.equal(bobList.status, 200);
  assert.equal((bobList.json?.routes ?? []).length, 0, "bob must not see alice routes");

  const bobDel = await req("DELETE", `/api/bridge/whatsapp/routes/${approvalRoute.json.id}`, BOB);
  assert.equal(bobDel.status, 404, "bob deleting alice route must return 404");
}

async function checkInboundFirewall() {
  const targetUrl = `${BASE}/api/bridge/whatsapp/inbound`;
  const unsigned = await simJson(WA_URL, "POST", "/_sim/inject-inbound", {
    targetUrl,
    omitSignature: true,
    event: { message_id: "m0", chat_jid: "358401111111@s.whatsapp.net", text: "hi" }
  });
  assert.equal(unsigned.status, 401, "unsigned inbound webhook must return 401");

  const badSig = await simJson(WA_URL, "POST", "/_sim/inject-inbound", {
    targetUrl,
    invalidSignature: true,
    event: { message_id: "m1", chat_jid: "358401111111@s.whatsapp.net", text: "hi" }
  });
  assert.equal(badSig.status, 401, "invalid HMAC inbound webhook must return 401");

  const beforePosts = (await simJson(MM_URL, "GET", "/_sim/state")).posts.length;
  const dropped = await simJson(WA_URL, "POST", "/_sim/inject-inbound", {
    targetUrl,
    event: {
      message_id: "m2",
      chat_jid: "358409999999@s.whatsapp.net",
      sender_name: "Stranger",
      text: "Should never appear in Mattermost"
    }
  });
  assert.equal(dropped.status, 200);
  assert.equal(dropped.json?.action, "dropped", "non-allowlisted JID must be silently dropped");
  const midPosts = (await simJson(MM_URL, "GET", "/_sim/state")).posts.length;
  assert.equal(midPosts, beforePosts, "dropped WhatsApp chat must create zero Mattermost posts");

  const allowed = await simJson(WA_URL, "POST", "/_sim/inject-inbound", {
    targetUrl,
    event: {
      message_id: "m3",
      chat_jid: "358401111111@s.whatsapp.net",
      sender_name: "Alex",
      text: "Meet at 5pm for sauna?"
    }
  });
  assert.equal(allowed.status, 200, `allowlisted inbound failed: ${allowed.text}`);
  assert.equal(allowed.json?.action, "forwarded", "allowlisted inbound must be forwarded");
  const posts = (await simJson(MM_URL, "GET", "/_sim/state")).posts;
  const forwarded = posts.find((p) => p.channel_id === "chan-wa-alex" && p.message.includes("Meet at 5pm for sauna?"));
  assert.ok(forwarded, "allowlisted WhatsApp message must appear in mapped Mattermost channel");
}

async function checkOutboundApprovalAndDirect() {
  const unallowed = await req("POST", "/api/bridge/whatsapp/send", ALICE, {
    jid: "358409999999@s.whatsapp.net",
    text: "Never leak"
  });
  assert.equal(unallowed.status, 403, "non-allowlisted outbound JID must return 403");
  assert.equal((await simJson(WA_URL, "GET", "/_sim/state")).sent.length, 0, "403 must send zero WA messages");

  const pending = await req("POST", "/api/bridge/whatsapp/send", ALICE, {
    jid: "358401111111@s.whatsapp.net",
    text: "Yes, 5pm works great!"
  });
  assert.equal(pending.status, 202, `approval_required send must return 202, got ${pending.status} ${pending.text}`);
  assert.equal(pending.json?.status, "pending_approval");
  const draftId = pending.json?.draftId;
  assert.ok(draftId, "pending draftId missing");
  assert.equal((await simJson(WA_URL, "GET", "/_sim/state")).sent.length, 0, "draft must not deliver before approval");

  const mmPosts = (await simJson(MM_URL, "GET", "/_sim/state")).posts;
  const card = mmPosts.find((p) => p.message.includes("Yes, 5pm works great!"));
  assert.ok(card, "pending draft must post interactive approval card in Mattermost");

  const approved = await req("POST", "/api/bridge/whatsapp/action", BRIDGE, {
    action: "send",
    draftId,
    postId: card.id
  });
  assert.equal(approved.status, 200, `approve send failed: ${approved.status} ${approved.text}`);
  assert.equal(approved.json?.status, "sent");
  assert.equal((await simJson(WA_URL, "GET", "/_sim/state")).sent.length, 1, "approved draft must send once");

  const replay = await req("POST", "/api/bridge/whatsapp/action", BRIDGE, {
    action: "send",
    draftId,
    postId: card.id
  });
  assert.equal(replay.status, 409, "replaying already-sent draft must return 409");
  assert.equal((await simJson(WA_URL, "GET", "/_sim/state")).sent.length, 1, "replay must not double-send");

  const cancelDraft = await req("POST", "/api/bridge/whatsapp/send", ALICE, {
    jid: "358401111111@s.whatsapp.net",
    text: "Actually never mind"
  });
  assert.equal(cancelDraft.status, 202);
  const cancelled = await req("POST", "/api/bridge/whatsapp/action", BRIDGE, {
    action: "cancel",
    draftId: cancelDraft.json.draftId
  });
  assert.equal(cancelled.status, 200);
  assert.equal(cancelled.json?.status, "cancelled");
  assert.equal((await simJson(WA_URL, "GET", "/_sim/state")).sent.length, 1, "cancel must not send");

  const direct = await req("POST", "/api/bridge/whatsapp/send", ALICE, {
    jid: "120363000000000000@g.us",
    text: "On my way home"
  });
  assert.equal(direct.status, 200, `direct route send failed: ${direct.status} ${direct.text}`);
  assert.equal(direct.json?.status, "sent");
  assert.equal((await simJson(WA_URL, "GET", "/_sim/state")).sent.length, 2, "direct route must deliver immediately");
}

async function checkFailClosedWhenDisconnected() {
  await simJson(WA_URL, "POST", "/_sim/fail", { disconnected: true });
  try {
    const res = await req("POST", "/api/bridge/whatsapp/send", ALICE, {
      jid: "120363000000000000@g.us",
      text: "Should fail closed"
    });
    assert.equal(res.status, 503, `disconnected sidecar must fail closed 503, got ${res.status}`);
  } finally {
    await simJson(WA_URL, "POST", "/_sim/fail", { disconnected: false });
  }
}

async function main() {
  await simJson(WA_URL, "POST", "/_sim/reset", {});
  await checkAuthAndStatus();
  await checkRouteAllowlistAndIsolation();
  await checkInboundFirewall();
  await checkOutboundApprovalAndDirect();
  await checkFailClosedWhenDisconnected();
  console.log("probe-whatsapp OK (@item-04-009 + ADR-019)");
}

main().catch((err) => {
  console.error("probe-whatsapp FAILED:", err);
  process.exit(1);
});
