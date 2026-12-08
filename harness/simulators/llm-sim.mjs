#!/usr/bin/env node
/**
 * llm-sim.mjs — Deterministic, zero-dependency OpenAI + Anthropic HTTP/SSE twin.
 *
 * Endpoints:
 *   GET  /health              Health status & active fault mode
 *   GET  /v1/models           Realistic OpenAI & Anthropic model catalog
 *   GET  /_sim/state          Ordered log of recorded completion requests
 *   POST /_sim/control        Control plane ({ mode, delayMs, reset })
 *   POST /v1/chat/completions OpenAI Chat Completions (JSON, SSE stream, tool_calls)
 *   POST /v1/messages         Anthropic Messages (JSON, SSE stream, tool_use)
 */

import http from "node:http";

const HOST = process.env.HOST || "127.0.0.1";
const PORT = process.env.PORT !== undefined ? Number(process.env.PORT) : 19101;
const VALID_MODES = new Set(["ok", "rate_limit_429", "error_503", "malformed"]);

const initialMode = VALID_MODES.has(process.env.LLM_SIM_MODE)
  ? process.env.LLM_SIM_MODE
  : "ok";
const initialDelay = Number.isFinite(Number(process.env.LLM_SIM_DELAY_MS))
  ? Math.max(0, Number(process.env.LLM_SIM_DELAY_MS))
  : 0;

const state = {
  mode: initialMode,
  delayMs: initialDelay,
  seq: 0,
  remainingRequests: 1000,
  requests: [],
};

const MODELS = [
  {
    id: "sim-gpt-4o",
    object: "model",
    created: 1715367049,
    owned_by: "openai",
  },
  {
    id: "gpt-4o",
    object: "model",
    created: 1715367049,
    owned_by: "openai",
  },
  {
    id: "gpt-4o-mini",
    object: "model",
    created: 1721172741,
    owned_by: "openai",
  },
  {
    id: "sim-claude-sonnet",
    object: "model",
    created: 1747872000,
    owned_by: "anthropic",
    type: "model",
    display_name: "Sim Claude Sonnet",
  },
  {
    id: "claude-sonnet-4-20250514",
    object: "model",
    created: 1747872000,
    owned_by: "anthropic",
    type: "model",
    display_name: "Claude Sonnet 4",
  },
];

function sleep(ms) {
  return ms > 0 ? new Promise((resolve) => setTimeout(resolve, ms)) : Promise.resolve();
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
        resolve(JSON.parse(raw));
      } catch {
        reject(new Error("InvalidJSON"));
      }
    });
    req.on("error", reject);
  });
}

function extractTextFromContent(content) {
  if (typeof content === "string") return content;
  if (Array.isArray(content)) {
    return content
      .map((block) => {
        if (typeof block === "string") return block;
        if (block && typeof block.text === "string") return block.text;
        if (block && block.type === "tool_result") {
          return typeof block.content === "string"
            ? block.content
            : JSON.stringify(block.content ?? "");
        }
        return "";
      })
      .filter(Boolean)
      .join("\n");
  }
  return "";
}

function extractLastUserText(body) {
  const messages = Array.isArray(body?.messages) ? body.messages : [];
  for (let i = messages.length - 1; i >= 0; i -= 1) {
    if (messages[i]?.role === "user") {
      const txt = extractTextFromContent(messages[i].content).trim();
      if (txt) return txt;
    }
  }
  if (messages.length > 0) {
    const txt = extractTextFromContent(messages[messages.length - 1].content).trim();
    if (txt) return txt;
  }
  if (typeof body?.prompt === "string" && body.prompt.trim()) {
    return body.prompt.trim();
  }
  return "(empty prompt)";
}

function hasTrailingToolResult(body) {
  const messages = Array.isArray(body?.messages) ? body.messages : [];
  if (messages.length === 0) return false;
  const last = messages[messages.length - 1];
  if (last?.role === "tool") return true;
  if (Array.isArray(last?.content)) {
    return last.content.some((b) => b && b.type === "tool_result");
  }
  return false;
}

function pickDeclaredTool(body) {
  const tools = Array.isArray(body?.tools) ? body.tools : [];
  if (tools.length === 0) return null;
  if (body?.tool_choice === "none") return null;
  if (typeof body?.tool_choice === "object" && body.tool_choice !== null) {
    const targetName =
      body.tool_choice.function?.name || body.tool_choice.name || null;
    if (targetName) {
      const match = tools.find(
        (t) => (t?.function?.name || t?.name) === targetName,
      );
      if (match) return match;
    }
  }
  return tools[0];
}

function buildToolArguments(toolDef, userText) {
  const fn = toolDef?.function || toolDef || {};
  const schema = fn.parameters || fn.input_schema || {};
  const props = schema.properties && typeof schema.properties === "object"
    ? schema.properties
    : null;
  if (!props || Object.keys(props).length === 0) {
    return { input: userText };
  }
  const args = {};
  for (const [key, prop] of Object.entries(props)) {
    const t = prop?.type;
    if (Array.isArray(prop?.enum) && prop.enum.length > 0) {
      args[key] = prop.enum[0];
    } else if (t === "number" || t === "integer") {
      args[key] = 1;
    } else if (t === "boolean") {
      args[key] = true;
    } else if (t === "array") {
      args[key] = [];
    } else if (t === "object") {
      args[key] = {};
    } else {
      args[key] = userText;
    }
  }
  return args;
}

function computeUsage(body, outputText) {
  const sys = extractTextFromContent(body?.system);
  const msgs = Array.isArray(body?.messages)
    ? body.messages.map((m) => extractTextFromContent(m?.content)).join("\n")
    : "";
  const promptChars = sys.length + msgs.length;
  const promptTokens = Math.max(1, Math.ceil(promptChars / 4));
  const completionTokens = Math.max(1, Math.ceil((outputText || "").length / 4));
  return {
    promptTokens,
    completionTokens,
    totalTokens: promptTokens + completionTokens,
  };
}

function splitChunks(text, chunkSize = 18) {
  if (!text) return [""];
  const out = [];
  for (let i = 0; i < text.length; i += chunkSize) {
    out.push(text.slice(i, i + chunkSize));
  }
  return out;
}

function writeSseEvent(res, eventName, dataObj) {
  if (eventName) {
    res.write(`event: ${eventName}\n`);
  }
  res.write(`data: ${typeof dataObj === "string" ? dataObj : JSON.stringify(dataObj)}\n\n`);
}

function buildProtocolHeaders(reqId, isAnthropic, faultMode) {
  const remaining = faultMode === "rate_limit_429"
    ? 0
    : state.remainingRequests;
  const headers = {
    "x-request-id": reqId,
    "x-ratelimit-limit-requests": "1000",
    "x-ratelimit-remaining-requests": String(remaining),
    "x-ratelimit-reset-requests": "1s",
  };
  if (isAnthropic) {
    headers["request-id"] = reqId;
    headers["anthropic-ratelimit-requests-limit"] = "1000";
    headers["anthropic-ratelimit-requests-remaining"] = String(remaining);
  }
  if (faultMode === "rate_limit_429" || faultMode === "error_503") {
    headers["retry-after"] = "1";
  }
  return headers;
}

async function handleCompletion(req, res, pathname, isAnthropic) {
  let body;
  try {
    body = await readJsonBody(req);
  } catch (err) {
    const status = err.message === "PayloadTooLarge" ? 413 : 400;
    sendJson(res, status, { error: { type: "invalid_request_error", message: err.message } });
    return;
  }

  state.seq += 1;
  const seq = state.seq;
  const reqId = `req_sim_${seq}`;
  const model = typeof body?.model === "string" && body.model.trim()
    ? body.model.trim()
    : isAnthropic
      ? "sim-claude-sonnet"
      : "sim-gpt-4o";
  const userText = extractLastUserText(body);

  state.requests.push({
    seq,
    requestId: reqId,
    timestamp: new Date().toISOString(),
    method: req.method,
    path: pathname,
    provider: isAnthropic ? "anthropic" : "openai",
    model,
    stream: Boolean(body?.stream),
    mode: state.mode,
    prompt: userText,
    body,
  });

  if (state.delayMs > 0) {
    await sleep(state.delayMs);
  }

  const activeMode = state.mode;
  if (activeMode === "ok") {
    state.remainingRequests = Math.max(1, state.remainingRequests - 1);
  }
  const protoHeaders = buildProtocolHeaders(reqId, isAnthropic, activeMode);

  if (activeMode === "rate_limit_429") {
    const payload = isAnthropic
      ? {
          type: "error",
          error: {
            type: "rate_limit_error",
            message: "Simulated 429 rate limit exceeded by llm-sim.",
          },
        }
      : {
          error: {
            message: "Simulated 429 rate limit exceeded by llm-sim.",
            type: "rate_limit_error",
            param: null,
            code: "rate_limit_exceeded",
          },
        };
    sendJson(res, 429, payload, protoHeaders);
    return;
  }

  if (activeMode === "error_503") {
    const payload = isAnthropic
      ? {
          type: "error",
          error: {
            type: "overloaded_error",
            message: "Simulated 503 upstream overloaded by llm-sim.",
          },
        }
      : {
          error: {
            message: "Simulated 503 upstream overloaded by llm-sim.",
            type: "overloaded_error",
            param: null,
            code: "service_unavailable",
          },
        };
    sendJson(res, 503, payload, protoHeaders);
    return;
  }

  if (activeMode === "malformed") {
    res.writeHead(200, {
      "Content-Type": "application/json; charset=utf-8",
      "Cache-Control": "no-store",
      ...protoHeaders,
    });
    res.end('{"id":"sim-malformed","choices":[{"message":{"role":"assistant","content":"truncated');
    return;
  }

  const declaredTool = !hasTrailingToolResult(body) ? pickDeclaredTool(body) : null;
  const toolName = declaredTool
    ? declaredTool.function?.name || declaredTool.name || "sim_tool"
    : null;
  const toolArgs = declaredTool ? buildToolArguments(declaredTool, userText) : null;
  const toolArgsJson = toolArgs ? JSON.stringify(toolArgs) : "";
  const replyText = `[llm-sim] Deterministic reply for: ${userText}`;
  const usage = computeUsage(body, declaredTool ? toolArgsJson : replyText);
  const created = Math.floor(Date.now() / 1000);

  if (body?.stream === true) {
    res.writeHead(200, {
      "Content-Type": "text/event-stream; charset=utf-8",
      "Cache-Control": "no-cache",
      Connection: "keep-alive",
      ...protoHeaders,
    });

    if (isAnthropic) {
      const msgId = `msg_sim_${seq}`;
      writeSseEvent(res, "message_start", {
        type: "message_start",
        message: {
          id: msgId,
          type: "message",
          role: "assistant",
          model,
          content: [],
          stop_reason: null,
          stop_sequence: null,
          usage: { input_tokens: usage.promptTokens, output_tokens: 0 },
        },
      });
      if (declaredTool) {
        const toolCallId = `toolu_sim_${seq}`;
        writeSseEvent(res, "content_block_start", {
          type: "content_block_start",
          index: 0,
          content_block: {
            type: "tool_use",
            id: toolCallId,
            name: toolName,
            input: {},
          },
        });
        for (const part of splitChunks(toolArgsJson)) {
          writeSseEvent(res, "content_block_delta", {
            type: "content_block_delta",
            index: 0,
            delta: { type: "input_json_delta", partial_json: part },
          });
        }
        writeSseEvent(res, "content_block_stop", {
          type: "content_block_stop",
          index: 0,
        });
        writeSseEvent(res, "message_delta", {
          type: "message_delta",
          delta: { stop_reason: "tool_use", stop_sequence: null },
          usage: { output_tokens: usage.completionTokens },
        });
      } else {
        writeSseEvent(res, "content_block_start", {
          type: "content_block_start",
          index: 0,
          content_block: { type: "text", text: "" },
        });
        for (const part of splitChunks(replyText)) {
          writeSseEvent(res, "content_block_delta", {
            type: "content_block_delta",
            index: 0,
            delta: { type: "text_delta", text: part },
          });
        }
        writeSseEvent(res, "content_block_stop", {
          type: "content_block_stop",
          index: 0,
        });
        writeSseEvent(res, "message_delta", {
          type: "message_delta",
          delta: { stop_reason: "end_turn", stop_sequence: null },
          usage: { output_tokens: usage.completionTokens },
        });
      }
      writeSseEvent(res, "message_stop", { type: "message_stop" });
      res.end();
      return;
    }

    // OpenAI SSE streaming
    const compId = `chatcmpl-sim-${seq}`;
    if (declaredTool) {
      const callId = `call_sim_${seq}`;
      writeSseEvent(res, null, {
        id: compId,
        object: "chat.completion.chunk",
        created,
        model,
        choices: [
          {
            index: 0,
            delta: {
              role: "assistant",
              content: null,
              tool_calls: [
                {
                  index: 0,
                  id: callId,
                  type: "function",
                  function: { name: toolName, arguments: "" },
                },
              ],
            },
            logprobs: null,
            finish_reason: null,
          },
        ],
      });
      for (const part of splitChunks(toolArgsJson)) {
        writeSseEvent(res, null, {
          id: compId,
          object: "chat.completion.chunk",
          created,
          model,
          choices: [
            {
              index: 0,
              delta: {
                tool_calls: [{ index: 0, function: { arguments: part } }],
              },
              logprobs: null,
              finish_reason: null,
            },
          ],
        });
      }
      writeSseEvent(res, null, {
        id: compId,
        object: "chat.completion.chunk",
        created,
        model,
        choices: [{ index: 0, delta: {}, logprobs: null, finish_reason: "tool_calls" }],
      });
    } else {
      writeSseEvent(res, null, {
        id: compId,
        object: "chat.completion.chunk",
        created,
        model,
        choices: [
          {
            index: 0,
            delta: { role: "assistant", content: "" },
            logprobs: null,
            finish_reason: null,
          },
        ],
      });
      for (const part of splitChunks(replyText)) {
        writeSseEvent(res, null, {
          id: compId,
          object: "chat.completion.chunk",
          created,
          model,
          choices: [
            {
              index: 0,
              delta: { content: part },
              logprobs: null,
              finish_reason: null,
            },
          ],
        });
      }
      writeSseEvent(res, null, {
        id: compId,
        object: "chat.completion.chunk",
        created,
        model,
        choices: [{ index: 0, delta: {}, logprobs: null, finish_reason: "stop" }],
      });
    }
    if (body?.stream_options?.include_usage) {
      writeSseEvent(res, null, {
        id: compId,
        object: "chat.completion.chunk",
        created,
        model,
        choices: [],
        usage: {
          prompt_tokens: usage.promptTokens,
          completion_tokens: usage.completionTokens,
          total_tokens: usage.totalTokens,
        },
      });
    }
    writeSseEvent(res, null, "[DONE]");
    res.end();
    return;
  }

  // Non-streaming JSON responses
  if (isAnthropic) {
    const content = declaredTool
      ? [
          {
            type: "tool_use",
            id: `toolu_sim_${seq}`,
            name: toolName,
            input: toolArgs,
          },
        ]
      : [{ type: "text", text: replyText }];
    sendJson(
      res,
      200,
      {
        id: `msg_sim_${seq}`,
        type: "message",
        role: "assistant",
        model,
        content,
        stop_reason: declaredTool ? "tool_use" : "end_turn",
        stop_sequence: null,
        usage: {
          input_tokens: usage.promptTokens,
          output_tokens: usage.completionTokens,
        },
      },
      protoHeaders,
    );
    return;
  }

  const message = declaredTool
    ? {
        role: "assistant",
        content: null,
        tool_calls: [
          {
            id: `call_sim_${seq}`,
            type: "function",
            function: {
              name: toolName,
              arguments: toolArgsJson,
            },
          },
        ],
      }
    : {
        role: "assistant",
        content: replyText,
      };

  sendJson(
    res,
    200,
    {
      id: `chatcmpl-sim-${seq}`,
      object: "chat.completion",
      created,
      model,
      choices: [
        {
          index: 0,
          message,
          logprobs: null,
          finish_reason: declaredTool ? "tool_calls" : "stop",
        },
      ],
      usage: {
        prompt_tokens: usage.promptTokens,
        completion_tokens: usage.completionTokens,
        total_tokens: usage.totalTokens,
      },
    },
    protoHeaders,
  );
}

const server = http.createServer(async (req, res) => {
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
        requestsCount: state.requests.length,
      });
      return;
    }

    if (method === "GET" && (pathname === "/v1/models" || pathname === "/models")) {
      sendJson(res, 200, {
        object: "list",
        data: MODELS,
        has_more: false,
        first_id: MODELS[0].id,
        last_id: MODELS[MODELS.length - 1].id,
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
        count: state.requests.length,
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
          message: `Unsupported mode '${body.mode}'. Expected one of: ${Array.from(VALID_MODES).join(", ")}.`,
        });
        return;
      }
      if (body.reset === true) {
        state.requests = [];
        state.seq = 0;
        state.remainingRequests = 1000;
        if (body.mode === undefined) state.mode = "ok";
        if (body.delayMs === undefined) state.delayMs = 0;
      }
      if (body.mode !== undefined) {
        state.mode = body.mode;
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
        state.delayMs = d;
      }
      sendJson(res, 200, {
        ok: true,
        simulator: "llm-sim",
        mode: state.mode,
        delayMs: state.delayMs,
        requestsCount: state.requests.length,
      });
      return;
    }

    if (
      method === "POST" &&
      (pathname === "/v1/chat/completions" || pathname === "/chat/completions")
    ) {
      await handleCompletion(req, res, pathname, false);
      return;
    }

    if (method === "POST" && (pathname === "/v1/messages" || pathname === "/messages")) {
      await handleCompletion(req, res, pathname, true);
      return;
    }

    sendJson(res, 404, {
      error: {
        type: "not_found_error",
        message: `Unknown route: ${method} ${pathname}`,
      },
    });
  } catch (err) {
    if (!res.headersSent) {
      sendJson(res, 500, {
        error: {
          type: "internal_error",
          message: err?.message || "Internal error",
        },
      });
    } else {
      res.end();
    }
  }
});

server.listen(PORT, HOST, () => {
  const addr = server.address();
  const actualPort = typeof addr === "object" && addr ? addr.port : PORT;
  if (process.env.LLM_SIM_QUIET !== "1") {
    process.stderr.write(`[llm-sim] listening on http://${HOST}:${actualPort} (mode=${state.mode})\n`);
  }
});

for (const sig of ["SIGTERM", "SIGINT"]) {
  process.on(sig, () => {
    server.close(() => process.exit(0));
  });
}
