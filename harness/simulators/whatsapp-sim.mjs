#!/usr/bin/env node
// Deterministic offline simulator for the local whatsmeow Go sidecar (ADR-019, @item-04-009).
// Implements GET /health, GET /v1/status, POST /v1/messages/send, plus /_sim/* test hooks.
import http from "node:http";
import crypto from "node:crypto";

const HOST = process.env.WA_SIM_HOST || "127.0.0.1";
const PORT = Number(process.env.WA_SIM_PORT || 18950);
const SECRET = (process.env.KIPINA_WHATSAPP_BRIDGE_SECRET || "wa-bridge-secret").trim();
const DEVICE_JID = process.env.WA_SIM_DEVICE_JID || "358401234567:1@s.whatsapp.net";
const MAX_BODY = 131072;

let connected = true;
let seq = 0;
const sent = [];

function safeTokenEqual(provided) {
  if (!SECRET) return true;
  const a = Buffer.from(String(provided || ""), "utf8");
  const b = Buffer.from(SECRET, "utf8");
  if (a.length !== b.length) return false;
  return crypto.timingSafeEqual(a, b);
}

function signBody(raw) {
  return "sha256=" + crypto.createHmac("sha256", SECRET).update(raw, "utf8").digest("hex");
}

function sendJson(res, status, payload) {
  const body = JSON.stringify(payload);
  res.writeHead(status, {
    "Content-Type": "application/json; charset=utf-8",
    "Cache-Control": "no-store",
    "Content-Length": Buffer.byteLength(body)
  });
  res.end(body);
}

function readJson(req) {
  return new Promise((resolve, reject) => {
    const chunks = [];
    let size = 0;
    req.on("data", (c) => {
      size += c.length;
      if (size > MAX_BODY) {
        req.destroy();
        reject(new Error("Payload too large"));
      }
      chunks.push(c);
    });
    req.on("end", () => {
      try {
        const raw = Buffer.concat(chunks).toString("utf8");
        resolve(raw ? JSON.parse(raw) : {});
      } catch {
        reject(new Error("Invalid JSON"));
      }
    });
    req.on("error", reject);
  });
}

function statusPayload() {
  return {
    ok: connected,
    connected,
    deviceJid: connected ? DEVICE_JID : null,
    qrPending: !connected
  };
}

function handleSend(req, res, body) {
  if (!safeTokenEqual(req.headers["x-whatsapp-token"])) {
    sendJson(res, 401, { error: "Unauthorized WhatsApp sidecar request" });
    return;
  }
  if (!connected) {
    sendJson(res, 503, { error: "WhatsApp sidecar is not connected (QR pairing required)" });
    return;
  }
  const to = String(body.to || "").trim();
  const text = String(body.text || "").trim();
  if (!to || !text) {
    sendJson(res, 400, { error: "Both to and text are required" });
    return;
  }
  seq += 1;
  const record = {
    messageId: `wa-msg-${seq}`,
    to,
    text,
    replyToId: body.reply_to_id || null,
    status: "sent",
    sentAt: new Date().toISOString()
  };
  sent.push(record);
  sendJson(res, 200, { ok: true, messageId: record.messageId, status: "sent" });
}

async function handleInjectInbound(res, body) {
  const targetUrl = String(body.targetUrl || "").trim();
  if (!targetUrl) {
    sendJson(res, 400, { error: "targetUrl is required" });
    return;
  }
  const raw = JSON.stringify(body.event || {});
  const sig = body.invalidSignature ? "sha256=deadbeef" : signBody(raw);
  const headers = { "Content-Type": "application/json" };
  if (!body.omitSignature) headers["X-Kipina-WhatsApp-Signature"] = sig;
  const upstream = await fetch(targetUrl, { method: "POST", headers, body: raw });
  const text = await upstream.text();
  let json = null;
  try { json = JSON.parse(text); } catch { /* non-json */ }
  sendJson(res, 200, { status: upstream.status, json, text });
}

function handleSimReset(res) {
  sent.length = 0;
  connected = true;
  sendJson(res, 200, { ok: true });
}

function handleSimFail(res, body) {
  connected = !Boolean(body.disconnected ?? body.fail);
  sendJson(res, 200, statusPayload());
}

async function routePost(req, res, pathname) {
  let body;
  try {
    body = await readJson(req);
  } catch (err) {
    sendJson(res, 400, { error: err.message });
    return;
  }
  if (pathname === "/v1/messages/send") return handleSend(req, res, body);
  if (pathname === "/_sim/fail") return handleSimFail(res, body);
  if (pathname === "/_sim/reset") return handleSimReset(res);
  if (pathname === "/_sim/inject-inbound") return handleInjectInbound(res, body);
  sendJson(res, 404, { error: "Not found" });
}

function routeGet(res, pathname) {
  if (pathname === "/health" || pathname === "/v1/status") {
    sendJson(res, connected ? 200 : 503, statusPayload());
    return;
  }
  if (pathname === "/_sim/state") {
    sendJson(res, 200, { connected, deviceJid: DEVICE_JID, sent });
    return;
  }
  sendJson(res, 404, { error: "Not found" });
}

const server = http.createServer((req, res) => {
  const url = new URL(req.url || "/", `http://${HOST}:${PORT}`);
  if (req.method === "GET") return routeGet(res, url.pathname);
  if (req.method === "POST") {
    routePost(req, res, url.pathname).catch((err) => {
      sendJson(res, 500, { error: err.message || "Simulator error" });
    });
    return;
  }
  sendJson(res, 405, { error: "Method not allowed" });
});

server.listen(PORT, HOST, () => {
  process.stdout.write(`whatsapp-sim listening on http://${HOST}:${PORT}\n`);
});
