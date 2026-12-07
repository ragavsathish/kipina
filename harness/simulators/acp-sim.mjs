#!/usr/bin/env node
/**
 * acp-sim — Deterministic Agent Client Protocol (ACP) JSON-RPC 2.0 stdio simulator.
 *
 * Controlled via env vars:
 *   ACP_SIM_MODE=ok|slow|fail|crash   (default: ok)
 *   ACP_SIM_DELAY_MS=0                (optional delay before completing prompt)
 *   ACP_SIM_NAME=kipina-acp-sim       (agent name reported in initialize)
 */

import readline from "node:readline";

const MODE = process.env.ACP_SIM_MODE || "ok";
const DELAY_MS = Number(process.env.ACP_SIM_DELAY_MS || 0);
const AGENT_NAME = process.env.ACP_SIM_NAME || "kipina-acp-sim";

function send(msg) {
  process.stdout.write(JSON.stringify(msg) + "\n");
}

const rl = readline.createInterface({ input: process.stdin, terminal: false });

rl.on("line", async (line) => {
  const trimmed = line.trim();
  if (!trimmed) return;
  let req;
  try {
    req = JSON.parse(trimmed);
  } catch {
    return;
  }

  const { id, method, params } = req;

  if (method === "initialize") {
    send({
      jsonrpc: "2.0",
      id,
      result: {
        protocolVersion: 1,
        agentInfo: { name: AGENT_NAME, version: "1.0.0" },
        agentCapabilities: { loadSession: false },
      },
    });
    return;
  }

  if (method === "session/new") {
    send({
      jsonrpc: "2.0",
      id,
      result: { sessionId: `sim-sess-${Date.now()}` },
    });
    return;
  }

  if (method === "session/prompt") {
    const promptBlocks = Array.isArray(params?.prompt) ? params.prompt : [];
    const text = promptBlocks.map((b) => b?.text || "").join(" ").trim();

    send({
      jsonrpc: "2.0",
      method: "session/update",
      params: {
        sessionId: params?.sessionId || "sim-sess",
        update: {
          sessionUpdate: "tool_call",
          toolCallId: "sim-tc-1",
          title: `sim_tool(${MODE})`,
          status: "completed",
        },
      },
    });

    if (DELAY_MS > 0) {
      await new Promise((r) => setTimeout(r, DELAY_MS));
    }

    if (MODE === "crash") {
      process.exit(137);
    }

    if (MODE === "fail") {
      send({
        jsonrpc: "2.0",
        id,
        error: { code: -32000, message: `Simulated ACP failure (${AGENT_NAME})` },
      });
      return;
    }

    send({
      jsonrpc: "2.0",
      method: "session/update",
      params: {
        sessionId: params?.sessionId || "sim-sess",
        update: {
          sessionUpdate: "agent_message_chunk",
          content: { type: "text", text: `[acp:${AGENT_NAME}] Executed: ${text}` },
        },
      },
    });

    send({
      jsonrpc: "2.0",
      id,
      result: { stopReason: "end_turn" },
    });
    return;
  }

  if (id !== undefined) {
    send({ jsonrpc: "2.0", id, error: { code: -32601, message: `Method not found: ${method}` } });
  }
});
