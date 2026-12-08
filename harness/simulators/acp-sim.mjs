#!/usr/bin/env node
/**
 * acp-sim.mjs — Zero-dependency Agent Client Protocol (ACP) JSON-RPC 2.0 stdio simulator.
 * Supports:
 *   - initialize -> session/new -> session/prompt (multi-step session/update) -> session/cancel
 *   - Env controls: ACP_SIM_MODE=ok|slow|fail|crash and ACP_SIM_DELAY_MS=<ms>
 */

import { createInterface } from "node:readline";

const MODE = (process.env.ACP_SIM_MODE || "ok").trim().toLowerCase();
const parsedDelay = Number(process.env.ACP_SIM_DELAY_MS);
const DELAY_MS = Number.isFinite(parsedDelay) && parsedDelay >= 0
  ? parsedDelay
  : MODE === "slow"
    ? 2500
    : 0;

let sessionSeq = 0;
let toolCallSeq = 0;
let stdinClosed = false;

const sessions = new Map();
const inFlightBySession = new Map();
const activeTasks = new Set();

function send(obj) {
  process.stdout.write(`${JSON.stringify(obj)}\n`);
}

function sendResult(id, result) {
  if (id === undefined || id === null) return;
  send({ jsonrpc: "2.0", id, result });
}

function sendError(id, code, message, data) {
  if (id === undefined || id === null) return;
  const err = { code, message };
  if (data !== undefined) err.data = data;
  send({ jsonrpc: "2.0", id, error: err });
}

function sendUpdate(sessionId, update) {
  send({
    jsonrpc: "2.0",
    method: "session/update",
    params: { sessionId, update },
  });
}

function extractPromptText(prompt) {
  if (typeof prompt === "string") return prompt.trim();
  if (Array.isArray(prompt)) {
    return prompt
      .map((item) => {
        if (typeof item === "string") return item;
        if (item && typeof item === "object" && typeof item.text === "string") return item.text;
        return "";
      })
      .filter(Boolean)
      .join(" ")
      .trim();
  }
  return "";
}

function waitInterruptible(ms) {
  let timer = null;
  let settled = false;
  let cancelFn = null;
  const promise = new Promise((resolve) => {
    const finish = (cancelled) => {
      if (settled) return;
      settled = true;
      if (timer) clearTimeout(timer);
      resolve(cancelled);
    };
    cancelFn = () => finish(true);
    if (ms <= 0) {
      queueMicrotask(() => finish(false));
    } else {
      timer = setTimeout(() => finish(false), ms);
    }
  });
  return { promise, cancel: cancelFn };
}

function maybeExit() {
  if (stdinClosed && activeTasks.size === 0) {
    process.exit(0);
  }
}

async function handlePrompt(msg) {
  const sessionId = msg.params?.sessionId || "acp-sess-1";
  const promptText = extractPromptText(msg.params?.prompt);

  if (MODE === "crash") {
    process.stderr.write("[acp-sim] Simulated crash (ACP_SIM_MODE=crash)\n");
    process.exit(137);
  }

  if (MODE === "fail") {
    sendError(
      msg.id,
      -32000,
      "Simulated ACP execution failure (ACP_SIM_MODE=fail)",
      { mode: MODE, sessionId },
    );
    return;
  }

  toolCallSeq += 1;
  const toolCallId = `tc-${toolCallSeq}`;
  const waiter = waitInterruptible(DELAY_MS);
  const flight = {
    sessionId,
    requestId: msg.id,
    toolCallId,
    cancelled: false,
    cancel() {
      this.cancelled = true;
      waiter.cancel();
    },
  };
  inFlightBySession.set(sessionId, flight);

  try {
    sendUpdate(sessionId, {
      sessionUpdate: "tool_call",
      toolCallId,
      title: "sim_tool(ok)",
      kind: "execute",
      status: "in_progress",
      rawInput: { prompt: promptText, mode: MODE },
    });

    const wasCancelled = await waiter.promise;
    if (wasCancelled || flight.cancelled) {
      sendUpdate(sessionId, {
        sessionUpdate: "tool_call",
        toolCallId,
        title: "sim_tool(ok)",
        kind: "execute",
        status: "cancelled",
      });
      sendResult(msg.id, { stopReason: "cancelled" });
      return;
    }

    sendUpdate(sessionId, {
      sessionUpdate: "tool_call",
      toolCallId,
      title: "sim_tool(ok)",
      kind: "execute",
      status: "completed",
      rawOutput: { ok: true, summary: "Simulated workspace inspection complete" },
    });

    sendUpdate(sessionId, {
      sessionUpdate: "agent_message_chunk",
      content: {
        type: "text",
        text: "[acp:kipina-acp-sim] ",
      },
    });

    sendUpdate(sessionId, {
      sessionUpdate: "agent_message_chunk",
      content: {
        type: "text",
        text: `Executed: ${promptText || "(empty)"}`,
      },
    });

    sendResult(msg.id, { stopReason: "end_turn" });
  } finally {
    if (inFlightBySession.get(sessionId) === flight) {
      inFlightBySession.delete(sessionId);
    }
  }
}

function handleCancel(msg) {
  const sessionId = msg.params?.sessionId;
  let cancelledCount = 0;

  if (sessionId && inFlightBySession.has(sessionId)) {
    inFlightBySession.get(sessionId).cancel();
    cancelledCount += 1;
  } else if (!sessionId) {
    for (const flight of inFlightBySession.values()) {
      flight.cancel();
      cancelledCount += 1;
    }
  }

  if (msg.id !== undefined && msg.id !== null) {
    sendResult(msg.id, { ok: true, cancelled: cancelledCount > 0 });
  }
}

function dispatch(msg) {
  if (!msg || typeof msg !== "object" || msg.jsonrpc !== "2.0") {
    if (msg && msg.id !== undefined) {
      sendError(msg.id, -32600, "Invalid Request");
    }
    return;
  }

  switch (msg.method) {
    case "initialize": {
      sendResult(msg.id, {
        protocolVersion: 1,
        agentInfo: { name: "kipina-acp-sim", version: "0.1.0" },
        agentCapabilities: {
          loadSession: false,
          promptCapabilities: { embeddedContext: true, image: false },
        },
      });
      break;
    }
    case "session/new": {
      sessionSeq += 1;
      const sessionId = `acp-sess-${sessionSeq}`;
      sessions.set(sessionId, {
        sessionId,
        cwd: msg.params?.cwd || process.cwd(),
        createdAt: new Date().toISOString(),
      });
      sendResult(msg.id, { sessionId });
      break;
    }
    case "session/prompt": {
      const task = handlePrompt(msg).finally(() => {
        activeTasks.delete(task);
        maybeExit();
      });
      activeTasks.add(task);
      break;
    }
    case "session/cancel": {
      handleCancel(msg);
      break;
    }
    default: {
      if (msg.id !== undefined && msg.id !== null) {
        sendError(msg.id, -32601, `Method not found: ${msg.method}`);
      }
      break;
    }
  }
}

const rl = createInterface({ input: process.stdin, crlfDelay: Infinity });

rl.on("line", (line) => {
  const trimmed = line.trim();
  if (!trimmed) return;
  let parsed;
  try {
    parsed = JSON.parse(trimmed);
  } catch {
    sendError(null, -32700, "Parse error");
    return;
  }
  dispatch(parsed);
});

rl.on("close", () => {
  stdinClosed = true;
  maybeExit();
});
