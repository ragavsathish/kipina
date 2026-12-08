#!/usr/bin/env node
/**
 * llm-sim.mjs — Zero-dependency OpenAI + Anthropic HTTP/SSE simulator with
 * deterministic replies, tool_calls, rate-limit headers, latency, and fault injection.
 */

import { createServer } from "node:http";
import { randomUUID } from "node:crypto";

const HOST = process.env.HOST || process.env.LLM_SIM_HOST || "127.0.0.1";
const PORT = process.env.PORT !== undefined && process.env.PORT !== ""
  ? Number(process.env.PORT)
  : 19101;

const VALID_MODES = new Set(["ok", "rate_limit_429", "error_503", "malformed"]);

const MODELS = [
  {
    id: "sim-gpt-4o",
    object: "model",
    created: 1700000000,
    owned_by: "openai-sim",
    provider: "openai",
  },
  {
    id: "gpt-4o",
    object: "model",
    created: 1700000000,
    owned_by: "openai",
    provider: "openai",
  },
  {
    id: "gpt-4o-mini",
    object: "model",
    created: 1700000000,
    owned_by: "openai",
    provider: "openai",
  },
  {
    id: "sim-claude-sonnet",
    object: "model",
    created: 1700000000,
    owned_by: "anthropic-sim",
    provider: "anthropic",
  },
  {
    id: "claude-3-5-sonnet-20241022",
    object: "model",
    created: 1700000000,
    owned_by: "anthropic",
    provider: "anthropic",
  },
  {
    id: "claude-3-7-sonnet-20250219",
    object: "model",
    created: 1700000000,
    owned_by: "anthropic",
    provider: "anthropic",
  },
];

const initialMode = VALID_MODES.has(process.env.LLM_SIM_MODE) ? process.env.LLM_SIM_MODE : "ok";
const initialDelay = Number.isFinite(Number(process.env.LLM_SIM_DELAY_MS)) && Number(process.env.LLM_SIM_DELAY_MS) >= 0
  ? Number(process.env.LLM_SIM_DELAY_MS)
  : 0;

const state = {
  mode: initialMode,
  delayMs: initialDelay,
  remainingRequests: 100,
  seq: 0,
  requests: [],
};

const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

function makeId(prefix) {
  return `${prefix}_${randomUUID().replace(/-/g, "").slice(0, 24)}`;
}

function sendJson(res, status, payload, extraHeaders = {}) {
  const body = JSON.stringify(payload);
  res.writeHead(status, {
    "Content-Type": "application/json; charset=utf-8",
    "Cache-Control": "no-store",
    ...extraHeaders,
  });
  res.end(body);
}

function readJsonBody(req) {
  return new Promise((resolve, reject) => {
    const chunks = [];
    let total = 0;
    req.on("data", (chunk) => {
      total += chunk.length;
      if (total > 4 * 1024 * 1024) {
        reject(new Error("PayloadTooLarge"));
        return;
      }
      chunks.push(chunk);
    });
    req.on("end", () => {
      const raw = Buffer.concat(chunks).toString("utf8").trim();
      if (!raw) {
        resolve({});
        return;
      }
      try {
        const parsed = JSON.parse(raw);
        if (parsed && typeof parsed === "object" && !Array.isArray(parsed)) {
          resolve(parsed);
        } else {
          reject(new Error("InvalidJSON"));
        }
      } catch {
        reject(new Error("InvalidJSON"));
      }
    });
    req.on("error", reject);
  });
}

function extractTextFromContent(content) {
  if (typeof content === "string") return content.trim();
  if (Array.isArray(content)) {
    return content
      .map((part) => {
        if (typeof part === "string") return part;
        if (part && typeof part === "object") {
          if (typeof part.text === "string") return part.text;
          if (typeof part.content === "string") return part.content;
        }
        return "";
      })
      .filter(Boolean)
      .join(" ")
      .trim();
  }
  return "";
}

function extractUserText(messages) {
  if (!Array.isArray(messages) || messages.length === 0) return "";
  for (let i = messages.length - 1; i >= 0; i -= 1) {
    const m = messages[i];
    if (m && m.role === "user") {
      const txt = extractTextFromContent(m.content);
      if (txt) return txt;
    }
  }
  const last = messages[messages.length - 1];
  return last ? extractTextFromContent(last.content) : "";
}

function lastMessageIsToolResult(messages) {
  if (!Array.isArray(messages) || messages.length === 0) return false;
  const last = messages[messages.length - 1];
  if (!last) return false;
  if (last.role === "tool") return true;
  if (Array.isArray(last.content)) {
    return last.content.some((block) => block && block.type === "tool_result");
  }
  return false;
}

function synthesizeToolArgs(schema, userText) {
  const props = schema && typeof schema === "object" ? schema.properties : null;
  if (!props || typeof props !== "object" || Object.keys(props).length === 0) {
    return { query: userText || "kipina" };
  }
  const out = {};
  for (const [key, def] of Object.entries(props)) {
    if (def && Array.isArray(def.enum) && def.enum.length > 0) {
      out[key] = def.enum[0];
    } else if (def?.type === "number" || def?.type === "integer") {
      out[key] = 1;
    } else if (def?.type === "boolean") {
      out[key] = true;
    } else if (def?.type === "array") {
      out[key] = [userText || "kipina"];
    } else if (def?.type === "object") {
      out[key] = {};
    } else {
      out[key] = userText || "kipina";
    }
  }
  return out;
}

function selectOpenAITool(tools, toolChoice) {
  if (!Array.isArray(tools) || tools.length === 0) return null;
  if (toolChoice === "none") return null;
  const requestedName = typeof toolChoice === "object" && toolChoice !== null
    ? (toolChoice.function?.name || toolChoice.name)
    : null;
  if (requestedName) {
    const match = tools.find((t) => (t?.function?.name || t?.name) === requestedName);
    if (match) return match;
  }
  return tools[0];
}

function selectAnthropicTool(tools, toolChoice) {
  if (!Array.isArray(tools) || tools.length === 0) return null;
  if (toolChoice && typeof toolChoice === "object" && toolChoice.type === "none") return null;
  const requestedName = typeof toolChoice === "object" && toolChoice !== null ? toolChoice.name : null;
  if (requestedName) {
    const match = tools.find((t) => t?.name === requestedName);
    if (match) return match;
  }
  return tools[0];
}

function splitChunks(text, size = 14) {
  if (!text) return [""];
  const chunks = [];
  for (let i = 0; i < text.length; i += size) {
    chunks.push(text.slice(i, i + size));
  }
  return chunks;
}

function estimateTokens(payload, replyText) {
  const inputStr = JSON.stringify({
    system: payload.system || "",
    messages: payload.messages || [],
    tools: payload.tools || [],
  });
  const inputTokens = Math.max(4, Math.ceil(inputStr.length / 4));
  const outputTokens = Math.max(4, Math.ceil((replyText || "").length / 4));
  return {
    inputTokens,
    outputTokens,
    totalTokens: inputTokens + outputTokens,
  };
}

function protocolHeaders(reqId, remaining) {
  return {
    "x-request-id": reqId,
    "x-ratelimit-limit-requests": "100",
    "x-ratelimit-remaining-requests": String(remaining),
    "x-ratelimit-reset-requests": "60s",
  };
}

function recordRequest(reqId, method, path, provider, body, mode, status) {
  state.seq += 1;
  state.requests.push({
    seq: state.seq,
    requestId: reqId,
    timestamp: new Date().toISOString(),
    method,
    path,
    provider,
    model: body.model || (provider === "anthropic" ? "sim-claude-sonnet" : "sim-gpt-4o"),
    stream: Boolean(body.stream),
    tools: Array.isArray(body.tools) ? body.tools.map((t) => t?.function?.name || t?.name || "unknown") : [],
    lastUserMessage: extractUserText(body.messages),
    mode,
    status,
    body,
  });
}

async function handleFaultMode(res, provider, reqId) {
  if (state.mode === "rate_limit_429") {
    const headers = {
      ...protocolHeaders(reqId, 0),
      "retry-after": "2",
    };
    if (provider === "anthropic") {
      sendJson(
        res,
        429,
        {
          type: "error",
          error: {
            type: "rate_limit_error",
            message: "Rate limit exceeded for simulated Anthropic requests (llm-sim injected 429)",
          },
        },
        headers,
      );
    } else {
      sendJson(
        res,
        429,
        {
          error: {
            message: "Rate limit reached for simulated OpenAI requests (llm-sim injected 429)",
            type: "rate_limit_error",
            param: null,
            code: "rate_limit_exceeded",
          },
        },
        headers,
      );
    }
    return true;
  }

  if (state.mode === "error_503") {
    const headers = {
      ...protocolHeaders(reqId, state.remainingRequests),
      "retry-after": "5",
    };
    if (provider === "anthropic") {
      sendJson(
        res,
        503,
        {
          type: "error",
          error: {
            type: "overloaded_error",
            message: "Anthropic simulator upstream temporarily overloaded (llm-sim injected 503)",
          },
        },
        headers,
      );
    } else {
      sendJson(
        res,
        503,
        {
          error: {
            message: "Upstream model server overloaded (llm-sim injected 503)",
            type: "overloaded_error",
            param: null,
            code: "service_unavailable",
          },
        },
        headers,
      );
    }
    return true;
  }

  if (state.mode === "malformed") {
    res.writeHead(200, {
      "Content-Type": "application/json; charset=utf-8",
      "Cache-Control": "no-store",
      ...protocolHeaders(reqId, state.remainingRequests),
    });
    if (provider === "anthropic") {
      res.end('{"id":"msg_malformed","type":"message","content":[{"type":"text","text":"truncated');
    } else {
      res.end('{"id":"chatcmpl-malformed","object":"chat.completion","choices":[{"index":0,"message":{"role":"assistant","content":"truncated');
    }
    return true;
  }

  return false;
}

async function handleOpenAIChat(req, res, pathname) {
  const body = await readJsonBody(req);
  const reqId = makeId("req");
  const modeAtStart = state.mode;
  const intendedStatus = modeAtStart === "rate_limit_429" ? 429 : modeAtStart === "error_503" ? 503 : 200;
  recordRequest(reqId, "POST", pathname, "openai", body, modeAtStart, intendedStatus);

  if (state.delayMs > 0) {
    await sleep(state.delayMs);
  }
  if (await handleFaultMode(res, "openai", reqId)) return;

  state.remainingRequests = Math.max(0, state.remainingRequests - 1);
  const headers = protocolHeaders(reqId, state.remainingRequests);

  const model = body.model || "sim-gpt-4o";
  const userText = extractUserText(body.messages);
  const replyText = `[llm-sim] Deterministic reply for: ${userText || "empty"}`;
  const completionId = `chatcmpl-${randomUUID().replace(/-/g, "").slice(0, 24)}`;
  const created = Math.floor(Date.now() / 1000);

  const shouldCallTool = Array.isArray(body.tools)
    && body.tools.length > 0
    && body.tool_choice !== "none"
    && (!lastMessageIsToolResult(body.messages) || body.tool_choice === "required" || typeof body.tool_choice === "object");

  const selectedTool = shouldCallTool ? selectOpenAITool(body.tools, body.tool_choice) : null;
  const toolName = selectedTool ? (selectedTool.function?.name || selectedTool.name || "sim_tool") : null;
  const toolArgs = selectedTool ? JSON.stringify(synthesizeToolArgs(selectedTool.function?.parameters, userText)) : null;
  const toolCallId = selectedTool ? makeId("call") : null;

  const usageTokens = estimateTokens(body, selectedTool ? toolArgs : replyText);
  const usage = {
    prompt_tokens: usageTokens.inputTokens,
    completion_tokens: usageTokens.outputTokens,
    total_tokens: usageTokens.totalTokens,
  };

  if (body.stream === true) {
    res.writeHead(200, {
      "Content-Type": "text/event-stream; charset=utf-8",
      "Cache-Control": "no-cache, no-transform",
      Connection: "keep-alive",
      ...headers,
    });

    const writeChunk = (delta, finishReason = null, extra = {}) => {
      const frame = {
        id: completionId,
        object: "chat.completion.chunk",
        created,
        model,
        choices: [
          {
            index: 0,
            delta,
            finish_reason: finishReason,
          },
        ],
        ...extra,
      };
      res.write(`data: ${JSON.stringify(frame)}\n\n`);
    };

    if (selectedTool) {
      writeChunk({
        role: "assistant",
        content: null,
        tool_calls: [
          {
            index: 0,
            id: toolCallId,
            type: "function",
            function: { name: toolName, arguments: "" },
          },
        ],
      });
      for (const piece of splitChunks(toolArgs, 16)) {
        writeChunk({
          tool_calls: [
            {
              index: 0,
              function: { arguments: piece },
            },
          ],
        });
      }
      writeChunk({}, "tool_calls", body.stream_options?.include_usage ? { usage } : {});
    } else {
      writeChunk({ role: "assistant", content: "" });
      for (const piece of splitChunks(replyText, 14)) {
        writeChunk({ content: piece });
      }
      writeChunk({}, "stop", body.stream_options?.include_usage ? { usage } : {});
    }

    res.write("data: [DONE]\n\n");
    res.end();
    return;
  }

  if (selectedTool) {
    sendJson(
      res,
      200,
      {
        id: completionId,
        object: "chat.completion",
        created,
        model,
        choices: [
          {
            index: 0,
            message: {
              role: "assistant",
              content: null,
              tool_calls: [
                {
                  id: toolCallId,
                  type: "function",
                  function: {
                    name: toolName,
                    arguments: toolArgs,
                  },
                },
              ],
            },
            finish_reason: "tool_calls",
          },
        ],
        usage,
        system_fingerprint: "fp_llmsim_01",
      },
      headers,
    );
    return;
  }

  sendJson(
    res,
    200,
    {
      id: completionId,
      object: "chat.completion",
      created,
      model,
      choices: [
        {
          index: 0,
          message: {
            role: "assistant",
            content: replyText,
          },
          finish_reason: "stop",
        },
      ],
      usage,
      system_fingerprint: "fp_llmsim_01",
    },
    headers,
  );
}

async function handleAnthropicMessages(req, res, pathname) {
  const body = await readJsonBody(req);
  const reqId = makeId("req");
  const modeAtStart = state.mode;
  const intendedStatus = modeAtStart === "rate_limit_429" ? 429 : modeAtStart === "error_503" ? 503 : 200;
  recordRequest(reqId, "POST", pathname, "anthropic", body, modeAtStart, intendedStatus);

  if (state.delayMs > 0) {
    await sleep(state.delayMs);
  }
  if (await handleFaultMode(res, "anthropic", reqId)) return;

  state.remainingRequests = Math.max(0, state.remainingRequests - 1);
  const headers = {
    ...protocolHeaders(reqId, state.remainingRequests),
    "request-id": reqId,
    "anthropic-ratelimit-requests-limit": "100",
    "anthropic-ratelimit-requests-remaining": String(state.remainingRequests),
  };

  const model = body.model || "sim-claude-sonnet";
  const userText = extractUserText(body.messages);
  const replyText = `[llm-sim] Deterministic reply for: ${userText || "empty"}`;
  const msgId = makeId("msg");

  const shouldCallTool = Array.isArray(body.tools)
    && body.tools.length > 0
    && (!lastMessageIsToolResult(body.messages) || body.tool_choice?.type === "any" || body.tool_choice?.type === "tool");

  const selectedTool = shouldCallTool ? selectAnthropicTool(body.tools, body.tool_choice) : null;
  const toolName = selectedTool ? (selectedTool.name || "sim_tool") : null;
  const toolInput = selectedTool ? synthesizeToolArgs(selectedTool.input_schema, userText) : null;
  const toolUseId = selectedTool ? makeId("toolu") : null;

  const usageTokens = estimateTokens(body, selectedTool ? JSON.stringify(toolInput) : replyText);

  if (body.stream === true) {
    res.writeHead(200, {
      "Content-Type": "text/event-stream; charset=utf-8",
      "Cache-Control": "no-cache, no-transform",
      Connection: "keep-alive",
      ...headers,
    });
    const emitEvent = (event, data) => {
      res.write(`event: ${event}\ndata: ${JSON.stringify(data)}\n\n`);
    };

    emitEvent("message_start", {
      type: "message_start",
      message: {
        id: msgId,
        type: "message",
        role: "assistant",
        model,
        content: [],
        stop_reason: null,
        stop_sequence: null,
        usage: { input_tokens: usageTokens.inputTokens, output_tokens: 1 },
      },
    });

    if (selectedTool) {
      emitEvent("content_block_start", {
        type: "content_block_start",
        index: 0,
        content_block: { type: "tool_use", id: toolUseId, name: toolName, input: {} },
      });
      for (const piece of splitChunks(JSON.stringify(toolInput), 16)) {
        emitEvent("content_block_delta", {
          type: "content_block_delta",
          index: 0,
          delta: { type: "input_json_delta", partial_json: piece },
        });
      }
      emitEvent("content_block_stop", { type: "content_block_stop", index: 0 });
      emitEvent("message_delta", {
        type: "message_delta",
        delta: { stop_reason: "tool_use", stop_sequence: null },
        usage: { output_tokens: usageTokens.outputTokens },
      });
    } else {
      emitEvent("content_block_start", {
        type: "content_block_start",
        index: 0,
        content_block: { type: "text", text: "" },
      });
      for (const piece of splitChunks(replyText, 14)) {
        emitEvent("content_block_delta", {
          type: "content_block_delta",
          index: 0,
          delta: { type: "text_delta", text: piece },
        });
      }
      emitEvent("content_block_stop", { type: "content_block_stop", index: 0 });
      emitEvent("message_delta", {
        type: "message_delta",
        delta: { stop_reason: "end_turn", stop_sequence: null },
        usage: { output_tokens: usageTokens.outputTokens },
      });
    }

    emitEvent("message_stop", { type: "message_stop" });
    res.end();
    return;
  }

  const content = selectedTool
    ? [{ type: "tool_use", id: toolUseId, name: toolName, input: toolInput }]
    : [{ type: "text", text: replyText }];

  sendJson(
    res,
    200,
    {
      id: msgId,
      type: "message",
      role: "assistant",
      model,
      content,
      stop_reason: selectedTool ? "tool_use" : "end_turn",
      stop_sequence: null,
      usage: {
        input_tokens: usageTokens.inputTokens,
        output_tokens: usageTokens.outputTokens,
      },
    },
    headers,
  );
}

async function handleRequest(req, res) {
  const method = (req.method || "GET").toUpperCase();
  const url = new URL(req.url || "/", "http://127.0.0.1");
  const pathname = url.pathname;

  try {
    if (method === "GET" && (pathname === "/health" || pathname === "/_sim/health")) {
      sendJson(res, 200, {
        ok: true,
        simulator: "llm-sim",
        mode: state.mode,
        delayMs: state.delayMs,
        requestsRecorded: state.requests.length,
      });
      return;
    }

    if (method === "GET" && pathname === "/_sim/state") {
      sendJson(res, 200, {
        ok: true,
        simulator: "llm-sim",
        mode: state.mode,
        delayMs: state.delayMs,
        remainingRequests: state.remainingRequests,
        requestCount: state.requests.length,
        requests: state.requests,
      });
      return;
    }

    if (method === "POST" && pathname === "/_sim/control") {
      const body = await readJsonBody(req);
      if (body.mode !== undefined && !VALID_MODES.has(body.mode)) {
        sendJson(res, 400, {
          ok: false,
          error: "InvalidMode",
          message: `Unsupported mode '${body.mode}'. Expected one of: ${Array.from(VALID_MODES).join(", ")}`,
        });
        return;
      }
      if (body.delayMs !== undefined) {
        const d = Number(body.delayMs);
        if (!Number.isFinite(d) || d < 0) {
          sendJson(res, 400, {
            ok: false,
            error: "InvalidDelay",
            message: "delayMs must be a non-negative finite number.",
          });
          return;
        }
      }
      if (body.reset === true) {
        state.requests = [];
        state.seq = 0;
        state.remainingRequests = 100;
        if (body.mode === undefined) state.mode = "ok";
        if (body.delayMs === undefined) state.delayMs = 0;
      }
      if (body.mode !== undefined) state.mode = body.mode;
      if (body.delayMs !== undefined) state.delayMs = Number(body.delayMs);

      sendJson(res, 200, {
        ok: true,
        simulator: "llm-sim",
        mode: state.mode,
        delayMs: state.delayMs,
        remainingRequests: state.remainingRequests,
        requestCount: state.requests.length,
      });
      return;
    }

    if (method === "GET" && (pathname === "/v1/models" || pathname === "/models")) {
      sendJson(
        res,
        200,
        { object: "list", data: MODELS },
        { "x-request-id": makeId("req") },
      );
      return;
    }

    if (method === "GET" && (pathname.startsWith("/v1/models/") || pathname.startsWith("/models/"))) {
      const modelId = decodeURIComponent(pathname.split("/").pop() || "");
      const found = MODELS.find((m) => m.id === modelId);
      if (found) {
        sendJson(res, 200, found, { "x-request-id": makeId("req") });
      } else {
        sendJson(res, 404, {
          error: { message: `Model '${modelId}' not found`, type: "invalid_request_error", code: "model_not_found" },
        });
      }
      return;
    }

    if (method === "POST" && (pathname === "/v1/chat/completions" || pathname === "/chat/completions")) {
      await handleOpenAIChat(req, res, pathname);
      return;
    }

    if (method === "POST" && (pathname === "/v1/messages" || pathname === "/messages")) {
      await handleAnthropicMessages(req, res, pathname);
      return;
    }

    sendJson(res, 404, {
      ok: false,
      error: "NotFound",
      message: `Route not found: ${method} ${pathname}`,
    });
  } catch (err) {
    if (err.message === "InvalidJSON") {
      sendJson(res, 400, { ok: false, error: "InvalidJSON", message: "Request body must be valid JSON." });
      return;
    }
    if (err.message === "PayloadTooLarge") {
      sendJson(res, 413, { ok: false, error: "PayloadTooLarge", message: "Request body exceeds 4 MB limit." });
      return;
    }
    sendJson(res, 500, { ok: false, error: "InternalError", message: err.message || "Simulator error" });
  }
}

const server = createServer((req, res) => {
  handleRequest(req, res);
});

server.listen(PORT, HOST, () => {
  const addr = server.address();
  const actualPort = typeof addr === "object" && addr ? addr.port : PORT;
  process.stderr.write(`[llm-sim] listening on http://${HOST}:${actualPort} mode=${state.mode}\n`);
});

function shutdown() {
  server.close(() => process.exit(0));
  setTimeout(() => process.exit(0), 1000).unref();
}

process.on("SIGINT", shutdown);
process.on("SIGTERM", shutdown);
