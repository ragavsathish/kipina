#!/usr/bin/env node
/**
 * llm-sim — Deterministic OpenAI & Anthropic-compatible HTTP LLM Simulator.
 *
 * Endpoints:
 *   GET  /health               -> {"ok":true,"simulator":"llm-sim",...}
 *   GET  /v1/models            -> OpenAI model list
 *   POST /v1/chat/completions  -> OpenAI Chat Completions API
 *   POST /v1/messages          -> Anthropic Messages API
 *   GET  /_sim/state           -> Current fault mode & recorded request log
 *   POST /_sim/control         -> {"mode":"ok|rate_limit_429|error_503|malformed","delayMs":0,"replyPrefix":"...","reset":true}
 */

import http from "node:http";

const PORT = Number(process.env.PORT || 9101);
const HOST = process.env.HOST || "0.0.0.0";

const state = {
  mode: process.env.LLM_SIM_MODE || "ok",
  delayMs: Number(process.env.LLM_SIM_DELAY_MS || 0),
  replyPrefix: process.env.LLM_SIM_PREFIX || "[llm-sim]",
  requests: [],
};

function readBody(req) {
  return new Promise((resolve, reject) => {
    const chunks = [];
    req.on("data", (c) => chunks.push(c));
    req.on("end", () => resolve(Buffer.concat(chunks).toString("utf8")));
    req.on("error", reject);
  });
}

function sendJson(res, status, obj) {
  const body = JSON.stringify(obj);
  res.writeHead(status, {
    "Content-Type": "application/json; charset=utf-8",
    "Content-Length": Buffer.byteLength(body),
  });
  res.end(body);
}

function extractUserPrompt(body) {
  const msgs = Array.isArray(body?.messages) ? body.messages : [];
  for (let i = msgs.length - 1; i >= 0; i--) {
    const m = msgs[i];
    if (m?.role === "user") {
      if (typeof m.content === "string") return m.content;
      if (Array.isArray(m.content)) {
        return m.content.map((p) => (typeof p === "string" ? p : p?.text || "")).join(" ").trim();
      }
    }
  }
  return "";
}

const server = http.createServer(async (req, res) => {
  try {
    const url = new URL(req.url || "/", `http://${req.headers.host || "127.0.0.1"}`);
    const pathname = url.pathname;

    if (req.method === "GET" && pathname === "/health") {
      return sendJson(res, 200, { ok: true, simulator: "llm-sim", mode: state.mode, requestCount: state.requests.length });
    }

    if (req.method === "GET" && pathname === "/_sim/state") {
      return sendJson(res, 200, { ok: true, ...state });
    }

    if (req.method === "POST" && pathname === "/_sim/control") {
      const raw = await readBody(req);
      const patch = raw ? JSON.parse(raw) : {};
      if (patch.reset) state.requests = [];
      if (typeof patch.mode === "string") state.mode = patch.mode;
      if (typeof patch.delayMs === "number") state.delayMs = Math.max(0, patch.delayMs);
      if (typeof patch.replyPrefix === "string") state.replyPrefix = patch.replyPrefix;
      return sendJson(res, 200, { ok: true, mode: state.mode, delayMs: state.delayMs, replyPrefix: state.replyPrefix, requestCount: state.requests.length });
    }

    if (req.method === "GET" && pathname === "/v1/models") {
      return sendJson(res, 200, {
        object: "list",
        data: [
          { id: "sim-gpt-4o", object: "model", owned_by: "llm-sim" },
          { id: "sim-claude-sonnet", object: "model", owned_by: "llm-sim" },
        ],
      });
    }

    if (req.method === "POST" && (pathname === "/v1/chat/completions" || pathname === "/v1/messages")) {
      const raw = await readBody(req);
      const body = raw ? JSON.parse(raw) : {};
      const prompt = extractUserPrompt(body);
      state.requests.push({ ts: new Date().toISOString(), path: pathname, model: body.model || "sim-default", prompt });

      if (state.delayMs > 0) {
        await new Promise((r) => setTimeout(r, state.delayMs));
      }

      if (state.mode === "rate_limit_429") {
        return sendJson(res, 429, { error: { type: "rate_limit_error", message: "Simulated 429 rate limit" } });
      }
      if (state.mode === "error_503") {
        return sendJson(res, 503, { error: { type: "overloaded_error", message: "Simulated 503 upstream outage" } });
      }
      if (state.mode === "malformed") {
        res.writeHead(200, { "Content-Type": "application/json" });
        res.end("{not-valid-json");
        return;
      }

      const replyText = `${state.replyPrefix} Deterministic reply for: ${prompt || "(empty)"}`;
      if (pathname === "/v1/messages") {
        return sendJson(res, 200, {
          id: `msg_sim_${state.requests.length}`,
          type: "message",
          role: "assistant",
          model: body.model || "sim-claude-sonnet",
          content: [{ type: "text", text: replyText }],
          stop_reason: "end_turn",
          usage: { input_tokens: Math.max(1, prompt.length), output_tokens: replyText.length },
        });
      }
      return sendJson(res, 200, {
        id: `chatcmpl_sim_${state.requests.length}`,
        object: "chat.completion",
        created: Math.floor(Date.now() / 1000),
        model: body.model || "sim-gpt-4o",
        choices: [{ index: 0, message: { role: "assistant", content: replyText }, finish_reason: "stop" }],
        usage: { prompt_tokens: Math.max(1, prompt.length), completion_tokens: replyText.length, total_tokens: prompt.length + replyText.length },
      });
    }

    return sendJson(res, 404, { ok: false, error: "NotFound", path: pathname });
  } catch (err) {
    return sendJson(res, 500, { ok: false, error: "SimulatorError", message: String(err?.message || err) });
  }
});

server.listen(PORT, HOST, () => {
  console.log(JSON.stringify({ ok: true, simulator: "llm-sim", host: HOST, port: PORT, mode: state.mode }));
});
