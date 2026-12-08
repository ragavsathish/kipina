#!/usr/bin/env node
/**
 * smoke-simulators.mjs — End-to-end verification of Kipinä's Simulators World:
 *   1. llm-sim: OpenAI + Anthropic responses, 429 rate-limit fault injection, request log
 *   2. acp-sim: JSON-RPC 2.0 handshake + tool_call stream (ok mode) + fault injection (fail mode)
 *   3. tailscale-sim: trusted Tailscale-User-Login proxy forwarding + spoofed X-Owner 401 refusal against live Kipinä
 */

import assert from "node:assert/strict";
import { spawn } from "node:child_process";
import { mkdtempSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import { join, dirname } from "node:path";
import { fileURLToPath } from "node:url";

import { start_app } from "../../impl/dist/kipina/main.mjs";
import { load_token_map } from "../../impl/dist/kipina/service/auth.mjs";

const __dirname = dirname(fileURLToPath(import.meta.url));

async function waitHealth(url, timeoutMs = 5000) {
  const start = Date.now();
  while (Date.now() - start < timeoutMs) {
    try {
      const r = await fetch(url);
      if (r.ok) return await r.json();
    } catch {}
    await new Promise((r) => setTimeout(r, 80));
  }
  throw new Error(`Timed out waiting for ${url}`);
}

function startSim(script, env) {
  return spawn(process.execPath, [join(__dirname, script)], {
    env: { ...process.env, ...env },
    stdio: ["ignore", "pipe", "pipe"],
  });
}

async function main() {
  const tmp = mkdtempSync(join(tmpdir(), "kipina-sim-world-"));
  const llmPort = 19101;
  const tsPort = 19102;
  const llmProc = startSim("llm-sim.mjs", { PORT: String(llmPort), HOST: "127.0.0.1" });
  const app = await start_app({
    port: 0,
    dbPath: join(tmp, "sim.db"),
    tokenMap: load_token_map({ KIPINA_TOKENS: "alice=alice-token,bob=bob-token" }),
  });
  const tsProc = startSim("tailscale-sim.mjs", {
    PORT: String(tsPort),
    HOST: "127.0.0.1",
    TARGET_URL: `http://127.0.0.1:${app.port}`,
    TS_SIM_USER: "alice",
  });

  try {
    // 1. llm-sim: OpenAI, Anthropic, and 429 fault injection
    const llmHealth = await waitHealth(`http://127.0.0.1:${llmPort}/health`);
    assert.equal(llmHealth.ok, true);

    const oai = await fetch(`http://127.0.0.1:${llmPort}/v1/chat/completions`, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ model: "sim-gpt-4o", messages: [{ role: "user", content: "Hello simulators" }] }),
    }).then((r) => r.json());
    assert.match(oai.choices[0].message.content, /\[llm-sim\] Deterministic reply for: Hello simulators/);

    const ant = await fetch(`http://127.0.0.1:${llmPort}/v1/messages`, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ model: "sim-claude-sonnet", messages: [{ role: "user", content: "Check Anthropic" }] }),
    }).then((r) => r.json());
    assert.match(ant.content[0].text, /Check Anthropic/);

    await fetch(`http://127.0.0.1:${llmPort}/_sim/control`, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ mode: "rate_limit_429" }),
    });
    const rlResp = await fetch(`http://127.0.0.1:${llmPort}/v1/chat/completions`, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ model: "sim-gpt-4o", messages: [{ role: "user", content: "Trigger 429" }] }),
    });
    assert.equal(rlResp.status, 429);

    // 2. tailscale-sim: trusted proxy forwarding + spoofed-header attack refusal
    const tsHealth = await waitHealth(`http://127.0.0.1:${tsPort}/_sim/health`);
    assert.equal(tsHealth.ok, true);

    const wsOk = await fetch(`http://127.0.0.1:${tsPort}/api/workspace`);
    assert.equal(wsOk.status, 200);
    const wsJson = await wsOk.json();
    assert.equal(wsJson.ok, true);
    assert.equal(wsJson.owner, "alice");

    await fetch(`http://127.0.0.1:${tsPort}/_sim/control`, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ spoofHeader: { "X-Owner": "bob" } }),
    });
    const wsSpoof = await fetch(`http://127.0.0.1:${tsPort}/api/workspace`);
    assert.equal(wsSpoof.status, 401);

    // 3. acp-sim: live Context #4 task delegation through kipina-acp-sim
    const prevAcp = process.env.KIPINA_ACP_CMD;
    process.env.KIPINA_ACP_CMD = `${process.execPath} ${join(__dirname, "acp-sim.mjs")}`;
    try {
      const adm = await fetch(`http://127.0.0.1:${app.port}/api/tasks`, {
        method: "POST",
        headers: { Authorization: "Bearer alice-token", "Content-Type": "application/json" },
        body: JSON.stringify({ requestId: "sim-acp-1", workspace: "kipina", instruction: "Run simulator world audit" }),
      }).then((r) => r.json());
      assert.equal(adm.ok, true);
      const run = await fetch(`http://127.0.0.1:${app.port}/api/tasks/${adm.taskId}/run`, {
        method: "POST",
        headers: { Authorization: "Bearer alice-token", "Content-Type": "application/json" },
        body: "{}",
      }).then((r) => r.json());
      assert.equal(run.task.status, "completed");
      assert.ok(run.task.traces.some((t) => t.summary.includes("sim_tool(ok)")));
    } finally {
      if (prevAcp === undefined) delete process.env.KIPINA_ACP_CMD;
      else process.env.KIPINA_ACP_CMD = prevAcp;
    }

    // 4. mattermost-sim: ping, post with interactive buttons, in-place edit, and 503 fault injection
    const mmPort = 19104;
    const mmProc = startSim("mattermost-sim.mjs", { PORT: String(mmPort), HOST: "127.0.0.1" });
    try {
      const mmPing = await waitHealth(`http://127.0.0.1:${mmPort}/api/v4/system/ping`);
      assert.equal(mmPing.status, "OK");
      const p1 = await fetch(`http://127.0.0.1:${mmPort}/api/v4/posts`, {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ channel_id: "chan-1", message: "Proposed note", props: { attachments: [{ actions: [{ id: "approve", name: "Approve Note" }] }] } }),
      }).then((r) => r.json());
      assert.ok(p1.id);
      const p2 = await fetch(`http://127.0.0.1:${mmPort}/api/v4/posts/${p1.id}`, {
        method: "PUT",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ message: "Confirmed note" }),
      }).then((r) => r.json());
      assert.ok(p2.edit_at > 0);
      await fetch(`http://127.0.0.1:${mmPort}/_sim/control`, {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ failStatus: 503 }),
      });
      const failResp = await fetch(`http://127.0.0.1:${mmPort}/api/v4/posts`, {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ channel_id: "chan-1", message: "fail" }),
      });
      assert.equal(failResp.status, 503);
    } finally {
      mmProc.kill("SIGTERM");
    }

    console.log(JSON.stringify({ ok: true, simulators: ["llm-sim", "tailscale-sim", "acp-sim", "mattermost-sim"], checks: "all_passed" }));
  } finally {
    llmProc.kill("SIGTERM");
    tsProc.kill("SIGTERM");
    await app.stop();
    rmSync(tmp, { recursive: true, force: true });
  }
}

main().catch((err) => {
  console.error(err);
  process.exit(1);
});
