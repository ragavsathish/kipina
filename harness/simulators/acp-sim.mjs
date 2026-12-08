#!/usr/bin/env node
/**
 * acp-sim.mjs — Deterministic, zero-dependency Agent Client Protocol (ACP) JSON-RPC 2.0 stdio twin.
 *
 * Methods:
 *   initialize      -> protocolVersion 1 + agentInfo + agentCapabilities
 *   session/new     -> { sessionId }
 *   session/prompt  -> streams session/update (tool_call in_progress -> completed, agent_message_chunk)
 *                      then returns { stopReason: "end_turn" | "cancelled" }
 *   session/cancel  -> cancels active in-flight prompt cleanly with stopReason: "cancelled"
 *
 * Env controls:
 *   ACP_SIM_MODE=ok|slow|fail|crash
 *   ACP_SIM_DELAY_MS=<ms>
 */

import { createInterface } from "node:readline";

const MODE = (process.env.ACP_SIM_MODE || "ok").trim().toLowerCase();
const RAW_DELAY = process.env.ACP_SIM_DELAY_MS;
const HAS_EXPLICIT_DELAY = RAW_DELAY !== undefined && RAW_DELAY.trim() !== "";
const DEFAULT_DELAY_MS = MODE === "slow" ? 2000 : 0;
const STEP_DELAY_MS = HAS_EXPLICIT_DELAY && Number.isFinite(Number(RAW_DELAY))
  ? Math.max(0, Number(RAW_DELAY))
  : DEFAULT_DELAY_MS;

let sessionSeq = 0;
let toolSeq = 0;
let stdinClosed = false;

const activePrompts = new Map();

function send(obj) {
  process.stdout.write(`${JSON.stringify(obj)}\n`);
}

function sendNotification(method, params) {
  send({ jsonrpc: "2.0", method, params });
}

function sendResult(id, result) {
  send({ jsonrpc: "2.0", id, result });
}

function sendError(id, code, message, data) {
  const error = { code, message };
  if (data !== undefined) error.data = data;
  send({ jsonrpc: "2.0", id, error });
}

function extractPromptText(prompt) {
  if (typeof prompt === "string") return prompt;
  if (Array.isArray(prompt)) {
    return prompt
      .map((item) => {
        if (typeof item === "string") return item;
        if (item && typeof item.text === "string") return item.text;
        return "";
      })
      .filter(Boolean)
      .join("\n");
  }
  return "";
}

function maybeExitWhenIdle() {
  if (stdinClosed && activePrompts.size === 0) {
    process.exit(0);
  }
}

function cancelPrompts(sessionId) {
  let cancelledAny = false;
  for (const [promptId, entry] of activePrompts.entries()) {
    if (!sessionId || entry.sessionId === sessionId) {
      cancelledAny = true;
      entry.cancel();
      activePrompts.delete(promptId);
    }
  }
  maybeExitWhenIdle();
  return cancelledAny;
}

function handlePrompt(msg) {
  const sessionId = msg.params?.sessionId || "acp-sim-sess-1";
  const promptText = extractPromptText(msg.params?.prompt);

  if (MODE === "crash") {
    process.stderr.write("[acp-sim] simulated crash (ACP_SIM_MODE=crash)\n");
    process.exit(137);
  }

  if (MODE === "fail") {
    sendError(
      msg.id,
      -32000,
      "ACP simulator execution failure (ACP_SIM_MODE=fail)",
      { mode: MODE, sessionId },
    );
    maybeExitWhenIdle();
    return;
  }

  toolSeq += 1;
  const toolCallId = `tc-${toolSeq}`;
  let settled = false;
  let timer = null;

  const entry = {
    sessionId,
    cancel() {
      if (settled) return;
      settled = true;
      if (timer) {
        clearTimeout(timer);
        timer = null;
      }
      sendResult(msg.id, { stopReason: "cancelled" });
    },
  };
  activePrompts.set(msg.id, entry);

  // Step 1: announce in-progress tool_call
  sendNotification("session/update", {
    sessionId,
    update: {
      sessionUpdate: "tool_call",
      toolCallId,
      title: "sim_tool(ok)",
      kind: "execute",
      status: "in_progress",
      rawInput: {
        tool: "sim_tool",
        instruction: promptText,
      },
    },
  });

  const finishPrompt = () => {
    if (settled) return;
    settled = true;
    timer = null;
    activePrompts.delete(msg.id);

    // Step 2: complete tool_call
    sendNotification("session/update", {
      sessionId,
      update: {
        sessionUpdate: "tool_call",
        toolCallId,
        title: "sim_tool(ok)",
        kind: "execute",
        status: "completed",
        rawOutput: {
          ok: true,
          summary: "sim_tool(ok)",
        },
      },
    });

    // Step 3: emit agent_message_chunk
    sendNotification("session/update", {
      sessionId,
      update: {
        sessionUpdate: "agent_message_chunk",
        content: {
          type: "text",
          text: `[acp:kipina-acp-sim] Executed: ${promptText}`,
        },
      },
    });

    // Step 4: resolve prompt with end_turn
    sendResult(msg.id, { stopReason: "end_turn" });
    maybeExitWhenIdle();
  };

  if (STEP_DELAY_MS > 0) {
    timer = setTimeout(finishPrompt, STEP_DELAY_MS);
  } else {
    finishPrompt();
  }
}

const rl = createInterface({ input: process.stdin, crlfDelay: Infinity });

rl.on("line", (line) => {
  const trimmed = line.trim();
  if (!trimmed) return;

  let msg;
  try {
    msg = JSON.parse(trimmed);
  } catch {
    sendError(null, -32700, "Parse error");
    return;
  }

  const hasId = msg.id !== undefined && msg.id !== null;
  const method = msg.method;

  if (method === "initialize") {
    if (hasId) {
      sendResult(msg.id, {
        protocolVersion: 1,
        agentInfo: {
          name: "kipina-acp-sim",
          title: "Kipinä ACP Simulator",
          version: "1.0.0",
        },
        agentCapabilities: {
          loadSession: false,
          promptCapabilities: {
            embeddedContext: false,
            image: false,
          },
        },
        authMethods: [],
      });
    }
    return;
  }

  if (method === "session/new") {
    sessionSeq += 1;
    if (hasId) {
      sendResult(msg.id, {
        sessionId: `acp-sim-sess-${sessionSeq}`,
      });
    }
    return;
  }

  if (method === "session/prompt") {
    handlePrompt(msg);
    return;
  }

  if (method === "session/cancel") {
    const cancelled = cancelPrompts(msg.params?.sessionId);
    if (hasId) {
      sendResult(msg.id, { cancelled });
    }
    return;
  }

  if (hasId) {
    sendError(msg.id, -32601, `Method not found: ${String(method)}`);
  }
});

rl.on("close", () => {
  stdinClosed = true;
  maybeExitWhenIdle();
});
