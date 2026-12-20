#!/usr/bin/env node
import http from "node:http";
import crypto from "node:crypto";
import fs from "node:fs";
import path from "node:path";

const HOST = process.env.PI_SIM_HOST || "127.0.0.1";
const PORT = Number(process.env.PI_SIM_PORT || 18788);
const TOKEN = (process.env.KIPINA_PI_AGENT_TOKEN || "").trim();
const MODEL = process.env.PI_SIM_MODEL || "pi-sim/gpt-5.6-terra";
const MAX_BODY = 131072;

let failMode = false;
const requests = [];

function parseContextEntry(entry) {
  const idx = entry.indexOf("=");
  if (idx <= 0) return null;
  const key = entry.slice(0, idx).trim();
  const dir = entry.slice(idx + 1).trim();
  return fs.existsSync(dir) ? [key, path.resolve(dir)] : null;
}

function parseContexts(raw) {
  const out = new Map();
  for (const entry of String(raw).split(",")) {
    const pair = parseContextEntry(entry);
    if (pair) out.set(pair[0], pair[1]);
  }
  return out;
}

const CONTEXTS = parseContexts(
  process.env.KIPINA_PI_CONTEXTS || process.env.KIPINA_VOICE_CONTEXTS || ""
);

function safeTokenEqual(provided) {
  if (!TOKEN) return true;
  const a = Buffer.from(String(provided || ""), "utf8");
  const b = Buffer.from(TOKEN, "utf8");
  if (a.length !== b.length) return false;
  return crypto.timingSafeEqual(a, b);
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

function parseRawBody(chunks) {
  const raw = Buffer.concat(chunks).toString("utf8");
  return raw ? JSON.parse(raw) : {};
}

function readJsonBody(req) {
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
        resolve(parseRawBody(chunks));
      } catch {
        reject(new Error("Invalid JSON"));
      }
    });
    req.on("error", reject);
  });
}

function fileContainsNeedle(fullPath, needle) {
  if (!needle) return false;
  return fs.readFileSync(fullPath, "utf8").toLowerCase().includes(needle);
}

function findContextFiles(contextId, message) {
  const root = CONTEXTS.get(contextId);
  if (!root) return [];
  const match = String(message).toLowerCase().match(/[a-z0-9]{3,}/);
  const needle = match ? match[0] : "";
  const names = fs.readdirSync(root, { withFileTypes: true })
    .filter((d) => d.isFile())
    .map((d) => d.name);
  const matched = names.filter((n) => fileContainsNeedle(path.join(root, n), needle)).slice(0, 3);
  return matched.length ? matched : names.slice(0, 2);
}

function isOwnerTurn(turn) {
  return turn.role === "owner" || turn.role === "user";
}

function buildSimulatedReply(payload, filesUsed) {
  const history = Array.isArray(payload.history) ? payload.history : [];
  const priorOwner = history.filter(isOwnerTurn);
  const tag = payload.modality === "voice" ? "Spoken answer" : "Workspace answer";
  if (filesUsed.length) {
    return `${tag} from Pi using ${filesUsed.join(", ")} (history turns: ${history.length}).`;
  }
  if (priorOwner.length) {
    const prev = String(priorOwner[priorOwner.length - 1].content || "").slice(0, 40);
    return `${tag} from Pi continuing from earlier context "${prev}" (${history.length} prior turns).`;
  }
  return `${tag} from Pi ready to help with your request.`;
}

function buildSimulatedPresentation(message) {
  const lower = String(message || "").toLowerCase();
  if (/slide|deck|present/.test(lower)) {
    return {
      modality: "slides",
      title: "Voice Architecture Deck",
      content: "# Voice Architecture\n- Browser streams 16kHz PCM\n- VoxLock isolates owner voice\n---\n# Pi & MCP Apps\n- Pi answers concisely\n- Visual renders on main canvas"
    };
  }
  if (/diagram|flowchart|architecture|visual/.test(lower)) {
    return {
      modality: "diagram",
      title: "Voice to Pi Flow",
      content: "flowchart TD\n  Voice[Browser Voice] --> Filter[VoxLock Filter]\n  Filter --> Pi[Pi Agent]\n  Pi --> Canvas[MCP App Canvas]"
    };
  }
  return null;
}

function respondWithTurn(res, payload, message) {
  const historyCount = Array.isArray(payload.history) ? payload.history.length : 0;
  requests.push({
    modality: payload.modality || "text",
    historyCount,
    contextId: payload.contextId || null
  });
  const filesUsed = payload.contextId ? findContextFiles(payload.contextId, message) : [];
  const presentation = payload.modality === "voice" ? buildSimulatedPresentation(message) : null;
  sendJson(res, 200, {
    reply: buildSimulatedReply(payload, filesUsed),
    provider: "pi",
    model: MODEL,
    filesUsed,
    toolCalls: filesUsed.length ? ["read"] : [],
    ...(presentation ? { presentation } : {})
  });
}

async function handleTurn(req, res) {
  if (failMode) {
    sendJson(res, 503, { error: "Simulated Pi outage", runtime: "pi" });
    return;
  }
  let payload;
  try {
    payload = await readJsonBody(req);
  } catch (err) {
    sendJson(res, 400, { error: err.message });
    return;
  }
  const message = String(payload.message || "").trim();
  if (!message) {
    sendJson(res, 400, { error: "Blank message" });
    return;
  }
  respondWithTurn(res, payload, message);
}

async function handleSimControl(req, res, pathname) {
  if (req.method === "POST" && pathname === "/_sim/fail") {
    const body = await readJsonBody(req).catch(() => ({}));
    failMode = Boolean(body.fail);
    sendJson(res, 200, { ok: true, failMode });
    return;
  }
  if (req.method === "GET" && pathname === "/_sim/requests") {
    sendJson(res, 200, { count: requests.length, requests });
    return;
  }
  sendJson(res, 404, { error: "Not found" });
}

function handleHealth(res) {
  sendJson(res, failMode ? 503 : 200, {
    ok: !failMode,
    runtime: "pi",
    ready: !failMode,
    model: MODEL
  });
}

function routeRequest(req, res) {
  const url = new URL(req.url || "/", `http://${HOST}:${PORT}`);
  if (req.method === "GET" && url.pathname === "/health") {
    handleHealth(res);
    return;
  }
  if (url.pathname.startsWith("/_sim/")) {
    handleSimControl(req, res, url.pathname);
    return;
  }
  if (!safeTokenEqual(req.headers["x-pi-agent-token"])) {
    sendJson(res, 401, { error: "Unauthorized" });
    return;
  }
  if (req.method === "POST" && url.pathname === "/api/turn") {
    handleTurn(req, res);
    return;
  }
  sendJson(res, 404, { error: "Not found" });
}

const server = http.createServer(routeRequest);

server.listen(PORT, HOST, () => {
  process.stdout.write(`pi-agent-sim listening on http://${HOST}:${PORT}\n`);
});
