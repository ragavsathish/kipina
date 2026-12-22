#!/usr/bin/env node
import http from "node:http";
import { spawn, execFileSync } from "node:child_process";
import crypto from "node:crypto";
import fs from "node:fs";
import path from "node:path";

const HOST = process.env.KIPINA_PI_BRIDGE_HOST || "127.0.0.1";
const PORT = Number(process.env.KIPINA_PI_BRIDGE_PORT || 8788);
const TOKEN = (process.env.KIPINA_PI_AGENT_TOKEN || "").trim();
const PI_BIN = process.env.KIPINA_PI_BIN || "pi";
const DEFAULT_MODEL = (process.env.KIPINA_PI_MODEL || "").trim();
const ENABLE_MCP = process.env.KIPINA_PI_ENABLE_MCP === "1";
const TIMEOUT_MS = Number(process.env.KIPINA_PI_TIMEOUT_MS || 45000);
const READ_ONLY_TOOLS = "read,grep,find,ls";
const MAX_BODY = 262144;

const VISUAL_PROMPT_GUIDANCE = [
  "When the user asks to draw, diagram, flowchart, visualize, or make slides, append one fenced",
  "```kipina-visual JSON block {\"modality\":\"diagram\"|\"slides\"|\"canvas\",\"title\":\"...\",\"content\":\"...\"}```",
  "after your reply (use Mermaid flowchart TD for diagram or --- separated Markdown for slides)."
].join(" ");

const VOICE_SYSTEM_PROMPT = [
  "You are Kipina, a warm, sharp, concise personal voice assistant.",
  "Reply in 1 to 3 natural spoken sentences suitable for text-to-speech.",
  "Avoid markdown bullets or repeating the user's words back in the spoken reply.",
  VISUAL_PROMPT_GUIDANCE
].join(" ");

const TEXT_SYSTEM_PROMPT = [
  "You are Kipina, a concise, helpful personal workspace assistant.",
  "Answer clearly and directly without repeating the user's prompt.",
  VISUAL_PROMPT_GUIDANCE
].join(" ");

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

function buildChildEnv() {
  const extra = "/opt/homebrew/bin:/usr/local/bin";
  return { ...process.env, PATH: `${extra}:${process.env.PATH || "/usr/bin:/bin"}` };
}

function probePiInfo() {
  try {
    const version = execFileSync(PI_BIN, ["--version"], {
      env: buildChildEnv(),
      timeout: 5000,
      stdio: ["ignore", "pipe", "ignore"]
    }).toString("utf8").trim();
    return { ready: Boolean(version), version };
  } catch {
    return { ready: false, version: null };
  }
}

function systemPromptFor(modality) {
  return modality === "voice" ? VOICE_SYSTEM_PROMPT : TEXT_SYSTEM_PROMPT;
}

function formatTurnLine(turn) {
  const role = turn.role === "assistant" ? "Assistant" : "User";
  const text = String(turn.content || "").trim().slice(0, 800);
  return text ? `${role}: ${text}` : "";
}

function buildPrompt(history, message) {
  const turns = Array.isArray(history) ? history.slice(-16) : [];
  const lines = turns.map(formatTurnLine).filter(Boolean);
  if (!lines.length) return message;
  return `Conversation history:\n${lines.join("\n")}\n\nCurrent user message:\n${message}`;
}

function appendToolArgs(args, hasContext) {
  if (hasContext) {
    args.push("--tools", READ_ONLY_TOOLS);
    return;
  }
  if (!ENABLE_MCP) args.push("--no-tools");
}

function buildPiArgs(modality, hasContext) {
  const defaultThinking = modality === "voice" ? "off" : "low";
  const thinking = process.env.KIPINA_PI_THINKING || defaultThinking;
  const args = [
    "-p", "--mode", "json", "--no-session",
    "--no-extensions", "--no-skills", "--no-context-files",
    "--thinking", thinking,
    "--system-prompt", systemPromptFor(modality)
  ];
  if (!ENABLE_MCP) args.push("--no-mcp");
  if (DEFAULT_MODEL) args.push("--model", DEFAULT_MODEL);
  appendToolArgs(args, hasContext);
  return args;
}

function isTextBlock(block) {
  return Boolean(block) && block.type === "text" && typeof block.text === "string";
}

function extractTextFromMessage(msg) {
  const blocks = Array.isArray(msg.content) ? msg.content : [];
  return blocks.filter(isTextBlock).map((b) => b.text).join("").trim();
}

function normalizeRelativeFile(rawPath, repoRoot) {
  if (!rawPath || !repoRoot) return null;
  const rel = path.relative(repoRoot, path.resolve(repoRoot, String(rawPath)));
  const invalid = !rel || rel.startsWith("..") || path.isAbsolute(rel);
  return invalid ? null : rel;
}

function extractToolPath(args) {
  return args.path || args.file || args.filePath || null;
}

function recordToolBlock(block, repoRoot, files, tools) {
  if (!block || block.type !== "toolCall") return;
  if (block.name) tools.add(String(block.name));
  const rel = normalizeRelativeFile(extractToolPath(block.arguments || {}), repoRoot);
  if (rel) files.add(rel);
}

function collectToolInfo(msg, repoRoot, files, tools) {
  const blocks = Array.isArray(msg.content) ? msg.content : [];
  for (const block of blocks) {
    recordToolBlock(block, repoRoot, files, tools);
  }
}

function parseJsonLine(line) {
  const trimmed = line.trim();
  if (!trimmed.startsWith("{")) return null;
  try {
    return JSON.parse(trimmed);
  } catch {
    return null;
  }
}

function formatModelLabel(msg) {
  return msg.provider ? `${msg.provider}/${msg.model}` : String(msg.model);
}

function applyAssistantMessage(msg, state, repoRoot) {
  if (msg.model) state.model = formatModelLabel(msg);
  collectToolInfo(msg, repoRoot, state.files, state.tools);
  const text = extractTextFromMessage(msg);
  if (text) state.reply = text;
}

function isAssistantEvent(ev) {
  return Boolean(ev && ev.message && ev.message.role === "assistant");
}

function parsePiStream(stdout, repoRoot) {
  const state = {
    reply: "",
    model: DEFAULT_MODEL || "pi-default",
    files: new Set(),
    tools: new Set()
  };
  for (const line of stdout.split("\n")) {
    const ev = parseJsonLine(line);
    if (isAssistantEvent(ev)) applyAssistantMessage(ev.message, state, repoRoot);
  }
  return {
    reply: state.reply,
    model: state.model,
    filesUsed: [...state.files].slice(0, 8),
    toolCalls: [...state.tools]
  };
}

function spawnPiProcess(prompt, modality, repoRoot) {
  const args = [...buildPiArgs(modality, Boolean(repoRoot)), prompt];
  return spawn(PI_BIN, args, {
    cwd: repoRoot || process.cwd(),
    env: buildChildEnv(),
    stdio: ["ignore", "pipe", "pipe"]
  });
}

function invokePi(prompt, modality, repoRoot) {
  return new Promise((resolve, reject) => {
    const child = spawnPiProcess(prompt, modality, repoRoot);
    const out = [];
    let settled = false;
    const finish = (fn, value) => {
      if (settled) return;
      settled = true;
      clearTimeout(timer);
      fn(value);
    };
    const timer = setTimeout(() => {
      child.kill("SIGKILL");
      finish(reject, new Error("Pi agent turn timed out"));
    }, TIMEOUT_MS);
    child.stdout.on("data", (c) => out.push(c));
    child.on("error", (err) => finish(reject, err));
    child.on("close", (code) => {
      const parsed = parsePiStream(Buffer.concat(out).toString("utf8"), repoRoot);
      const failed = code !== 0 || !parsed.reply;
      finish(failed ? reject : resolve, failed ? new Error(`Pi exited with code ${code}`) : parsed);
    });
  });
}

const VALID_VISUAL_MODALITIES = new Set(["diagram", "slides", "canvas"]);
const VISUAL_BLOCK_RE = /```kipina-visual\s*([\s\S]*?)```/i;
const MERMAID_BLOCK_RE = /```mermaid\s*([\s\S]*?)```/i;

function parsePresentationJson(raw) {
  try {
    const obj = JSON.parse(raw.trim());
    const modality = String(obj.modality || "").trim();
    const title = String(obj.title || "").trim();
    const content = String(obj.content || "").trim();
    if (!VALID_VISUAL_MODALITIES.has(modality)) return null;
    if (!title || !content) return null;
    return { modality, title, content };
  } catch {
    return null;
  }
}

function buildMermaidFallback(rawReply) {
  const match = String(rawReply || "").match(MERMAID_BLOCK_RE);
  if (!match) return null;
  const content = String(match[1] || "").trim();
  if (!content) return null;
  const cleaned = String(rawReply).replace(MERMAID_BLOCK_RE, "").trim();
  const presentation = { modality: "diagram", title: "Live Mermaid Diagram", content };
  return { reply: cleaned || "Here is your Mermaid diagram on the canvas.", presentation };
}

function splitVisualFromReply(rawReply) {
  const match = String(rawReply || "").match(VISUAL_BLOCK_RE);
  if (!match) return buildMermaidFallback(rawReply) || { reply: rawReply, presentation: null };
  const presentation = parsePresentationJson(match[1]);
  const cleaned = String(rawReply).replace(VISUAL_BLOCK_RE, "").trim();
  const fallback = presentation ? `Here is ${presentation.title} on your canvas.` : rawReply;
  return { reply: cleaned || fallback, presentation };
}

async function executeTurn(res, payload, message) {
  const modality = payload.modality === "voice" ? "voice" : "text";
  const repoRoot = CONTEXTS.get(String(payload.contextId || "").trim()) || null;
  try {
    const result = await invokePi(buildPrompt(payload.history, message), modality, repoRoot);
    const split = splitVisualFromReply(result.reply);
    sendJson(res, 200, {
      reply: split.reply,
      provider: "pi",
      model: result.model,
      filesUsed: result.filesUsed,
      toolCalls: result.toolCalls,
      ...(split.presentation ? { presentation: split.presentation } : {})
    });
  } catch (err) {
    sendJson(res, 503, { error: "Pi agent unavailable", runtime: "pi", reason: err.message });
  }
}

async function handleTurn(req, res) {
  let payload;
  try {
    payload = await readJsonBody(req);
  } catch (err) {
    sendJson(res, 400, { error: err.message });
    return;
  }
  const message = String(payload.message || "").trim();
  if (!message) {
    sendJson(res, 400, { error: "Message must not be blank" });
    return;
  }
  await executeTurn(res, payload, message);
}

function handleHealth(res) {
  const live = probePiInfo();
  sendJson(res, live.ready ? 200 : 503, {
    ok: live.ready,
    runtime: "pi",
    ready: live.ready,
    version: live.version,
    model: DEFAULT_MODEL || "pi-configured-default"
  });
}

function routeRequest(req, res) {
  const url = new URL(req.url || "/", `http://${HOST}:${PORT}`);
  if (req.method === "GET" && url.pathname === "/health") {
    handleHealth(res);
    return;
  }
  if (!safeTokenEqual(req.headers["x-pi-agent-token"])) {
    sendJson(res, 401, { error: "Unauthorized Pi agent bridge request" });
    return;
  }
  if (req.method === "POST" && url.pathname === "/api/turn") {
    handleTurn(req, res);
    return;
  }
  sendJson(res, 404, { error: "Not found" });
}

const piInfo = probePiInfo();
const server = http.createServer(routeRequest);

server.listen(PORT, HOST, () => {
  process.stdout.write(`pi-agent-bridge listening on http://${HOST}:${PORT} (ready=${piInfo.ready})\n`);
});
