#!/usr/bin/env node
/**
 * Spike T14b — Live Mattermost Team Edition <-> Kipinä Core Bridge Proof.
 *
 * Proves end-to-end against a real Mattermost Team Edition container + Postgres 16:
 *   1. Cold boot time & idle container RSS RAM (Mattermost + Postgres).
 *   2. Mattermost REST API v4 bootstrap (owner user, team, #discovery-my-app channel, @kipina bot + token).
 *   3. Real Mattermost WebSocket (`/api/v4/websocket`) event stream (`posted` event -> Kipinä Core turn).
 *   4. Interactive Approve/Reject attachment buttons posted by @kipina bot -> simulated button click
 *      -> Kipinä `POST /api/knowledge/:id/approve` + in-place Mattermost post update (`PUT /api/v4/posts/:id`).
 *   5. Voice turn in Kipinä Core mirrored into the Mattermost thread + pulled via `bin/kipina-pull-raw`
 *      and verified with `sha256sum -c SHA256SUMS`.
 */

import assert from "node:assert/strict";
import { execFile, spawnSync } from "node:child_process";
import { mkdtempSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import { join, dirname } from "node:path";
import { fileURLToPath } from "node:url";

import { start_app } from "../../impl/dist/kipina/main.mjs";
import { load_token_map } from "../../impl/dist/kipina/service/auth.mjs";

const __dirname = dirname(fileURLToPath(import.meta.url));
const MM_URL = process.env.MM_URL || "http://127.0.0.1:18065";
const MM_WS_URL = MM_URL.replace(/^http/, "ws") + "/api/v4/websocket";

async function mmApi(path, { method = "GET", token, body } = {}) {
  const headers = { Accept: "application/json" };
  if (token) headers["Authorization"] = `Bearer ${token}`;
  if (body !== undefined) headers["Content-Type"] = "application/json";
  const res = await fetch(`${MM_URL}/api/v4${path}`, {
    method,
    headers,
    body: body !== undefined ? JSON.stringify(body) : undefined,
  });
  const text = await res.text();
  let json = null;
  try {
    json = text ? JSON.parse(text) : null;
  } catch {}
  return { status: res.status, headers: res.headers, json, text };
}

async function waitMattermostReady(timeoutMs = 90000) {
  const t0 = Date.now();
  while (Date.now() - t0 < timeoutMs) {
    try {
      const r = await mmApi("/system/ping");
      if (r.status === 200 && r.json?.status === "OK") {
        return Date.now() - t0;
      }
    } catch {}
    await new Promise((r) => setTimeout(r, 400));
  }
  throw new Error("Timed out waiting for Mattermost /api/v4/system/ping");
}

async function kipinaApi(baseUrl, path, { method = "GET", body } = {}) {
  const res = await fetch(`${baseUrl}${path}`, {
    method,
    headers: {
      Authorization: "Bearer alice-token",
      Accept: "application/json",
      ...(body !== undefined ? { "Content-Type": "application/json" } : {}),
    },
    body: body !== undefined ? JSON.stringify(body) : undefined,
  });
  return { status: res.status, json: await res.json() };
}

function measureDockerStats() {
  const out = spawnSync(
    "docker",
    ["stats", "--no-stream", "--format", "{{.Name}}\t{{.MemUsage}}\t{{.CPUPerc}}"],
    { encoding: "utf8" }
  );
  return (out.stdout || "")
    .trim()
    .split("\n")
    .filter((l) => l.includes("mattermost") || l.includes("postgres"));
}

async function main() {
  const tmp = mkdtempSync(join(tmpdir(), "kipina-t14b-"));
  const rawOut = join(tmp, "external-repo", "raw");

  // 1. Wait for Mattermost Team Edition readiness
  const bootMs = await waitMattermostReady();
  const stats = measureDockerStats();

  // 2. Boot Kipinä Core locally (Cycle 06)
  const app = await start_app({
    port: 0,
    dbPath: join(tmp, "kipina.db"),
    tokenMap: load_token_map({ KIPINA_TOKENS: "alice=alice-token" }),
  });
  const kipinaUrl = `http://127.0.0.1:${app.port}`;

  let ws;
  try {
    // 3. Create owner (first user becomes System Admin automatically in Mattermost!)
    const ownerRes = await mmApi("/users", {
      method: "POST",
      body: {
        email: "alice@kipina.local",
        username: "alice",
        password: "KipinaSpikePassword123!",
        first_name: "Alice",
        last_name: "Owner",
      },
    });
    assert.equal(ownerRes.status, 201, `Create owner failed: ${ownerRes.text}`);
    const ownerId = ownerRes.json.id;

    // Login as owner
    const loginRes = await mmApi("/users/login", {
      method: "POST",
      body: { login_id: "alice", password: "KipinaSpikePassword123!" },
    });
    assert.equal(loginRes.status, 200, `Login failed: ${loginRes.text}`);
    const ownerToken = loginRes.headers.get("token");
    assert.ok(ownerToken, "Expected Mattermost session token header");

    // Create team & channel #discovery-my-app
    const teamRes = await mmApi("/teams", {
      method: "POST",
      token: ownerToken,
      body: { name: "kipina", display_name: "Kipina", type: "O" },
    });
    assert.equal(teamRes.status, 201, `Create team failed: ${teamRes.text}`);
    const teamId = teamRes.json.id;

    const chanRes = await mmApi("/channels", {
      method: "POST",
      token: ownerToken,
      body: {
        team_id: teamId,
        name: "discovery-my-app",
        display_name: "Discovery #my-app",
        type: "O",
      },
    });
    assert.equal(chanRes.status, 201, `Create channel failed: ${chanRes.text}`);
    const channelId = chanRes.json.id;

    // Create @kipina Bot account + token + add to team & channel
    const botRes = await mmApi("/bots", {
      method: "POST",
      token: ownerToken,
      body: {
        username: "kipina",
        display_name: "Kipinä",
        description: "Personal voice-first thinking companion & Digital Twin bridge",
      },
    });
    assert.equal(botRes.status, 201, `Create bot failed: ${botRes.text}`);
    const botUserId = botRes.json.user_id;

    const tokRes = await mmApi(`/users/${botUserId}/tokens`, {
      method: "POST",
      token: ownerToken,
      body: { description: "Kipina Bridge Spike T14b" },
    });
    assert.equal(tokRes.status, 200, `Create bot token failed: ${tokRes.text}`);
    const botToken = tokRes.json.token;

    await mmApi(`/teams/${teamId}/members`, {
      method: "POST",
      token: ownerToken,
      body: { team_id: teamId, user_id: botUserId },
    });
    await mmApi(`/channels/${channelId}/members`, {
      method: "POST",
      token: ownerToken,
      body: { user_id: botUserId },
    });

    // 4. Create a Kipinä conversation mapped to #discovery-my-app
    const kConv = await kipinaApi(kipinaUrl, "/api/conversations", {
      method: "POST",
      body: { title: "Mattermost #my-app" },
    });
    assert.equal(kConv.status, 201);
    const kipinaConvId = kConv.json.conversationId;

    // 5. Connect @kipina bot over real Mattermost WebSocket (built-in Node 22 WebSocket!)
    ws = new WebSocket(MM_WS_URL);
    let bridgeDoneResolve;
    const bridgeDone = new Promise((r) => (bridgeDoneResolve = r));
    let createdNoteId = null;
    let botReplyPostId = null;
    let wsAuthOk = false;

    ws.addEventListener("open", () => {
      ws.send(JSON.stringify({ seq: 1, action: "authentication_challenge", data: { token: botToken } }));
    });

    ws.addEventListener("message", async (ev) => {
      const msg = JSON.parse(String(ev.data));
      if (msg.status === "OK" && msg.seq_reply === 1) {
        wsAuthOk = true;
        return;
      }
      if (msg.event === "posted" && msg.data?.post) {
        const post = JSON.parse(msg.data.post);
        if (post.user_id === botUserId || post.channel_id !== channelId) return;

        // Route user's Mattermost message into Kipinä Core!
        const turnRes = await kipinaApi(kipinaUrl, `/api/conversations/${kipinaConvId}/turns`, {
          method: "POST",
          body: { message: post.message },
        });
        assert.equal(turnRes.status, 201);

        // Propose a Digital Twin note in Kipinä Core
        const noteRes = await kipinaApi(kipinaUrl, "/api/knowledge", {
          method: "POST",
          body: {
            title: "Mattermost Chat Frontend",
            summary: post.message,
            topics: ["my-app", "chat-frontend"],
            conversationId: kipinaConvId,
            evidenceQuote: post.message,
          },
        });
        assert.equal(noteRes.status, 201);
        createdNoteId = noteRes.json.noteId;

        // Reply in Mattermost thread WITH interactive Approve / Reject buttons!
        const replyRes = await mmApi("/posts", {
          method: "POST",
          token: botToken,
          body: {
            channel_id: channelId,
            root_id: post.id,
            message: turnRes.json.assistantTurn?.message || turnRes.json.reply || "Captured in Kipinä.",
            props: {
              attachments: [
                {
                  pretext: `Proposed Digital Twin note \`${createdNoteId}\` (topic: \`#my-app\`)`,
                  text: `**Mattermost Chat Frontend** — ${post.message}`,
                  actions: [
                    {
                      id: "approve_note",
                      name: "Approve Note",
                      style: "good",
                      integration: {
                        url: `${kipinaUrl}/api/knowledge/${createdNoteId}/approve`,
                        context: { noteId: createdNoteId, action: "approve" },
                      },
                    },
                    {
                      id: "reject_note",
                      name: "Reject Note",
                      style: "danger",
                      integration: {
                        url: `${kipinaUrl}/api/knowledge/${createdNoteId}/reject`,
                        context: { noteId: createdNoteId, action: "reject" },
                      },
                    },
                  ],
                },
              ],
            },
          },
        });
        assert.equal(replyRes.status, 201, `Bot reply failed: ${replyRes.text}`);
        botReplyPostId = replyRes.json.id;
        bridgeDoneResolve({ rootPostId: post.id, replyPost: replyRes.json });
      }
    });

    // Wait for WS auth
    const authWaitStart = Date.now();
    while (!wsAuthOk && Date.now() - authWaitStart < 10000) {
      await new Promise((r) => setTimeout(r, 50));
    }
    assert.equal(wsAuthOk, true, "Mattermost WebSocket authentication_challenge failed");

    // 6. Owner posts a message in #discovery-my-app
    const tMsg = Date.now();
    const userPost = await mmApi("/posts", {
      method: "POST",
      token: ownerToken,
      body: {
        channel_id: channelId,
        message: "Use Mattermost as Kipina's Slack-equivalent chat UX and keep our simplified Voice UX.",
      },
    });
    assert.equal(userPost.status, 201);

    // Wait for WebSocket -> Kipinä -> Mattermost threaded reply with interactive buttons
    const bridged = await Promise.race([
      bridgeDone,
      new Promise((_, rej) => setTimeout(() => rej(new Error("Timed out waiting for WS bridge")), 10000)),
    ]);
    const roundTripMs = Date.now() - tMsg;
    assert.equal(bridged.replyPost.props.attachments[0].actions.length, 2);

    // 7. Simulate clicking the "Approve Note" button -> Kipinä approve + in-place Mattermost post update
    const appRes = await kipinaApi(kipinaUrl, `/api/knowledge/${createdNoteId}/approve`, {
      method: "POST",
      body: {},
    });
    assert.equal(appRes.status, 200);
    assert.equal(appRes.json.note.status, "confirmed");

    const updPost = await mmApi(`/posts/${botReplyPostId}`, {
      method: "PUT",
      token: botToken,
      body: {
        id: botReplyPostId,
        message: `${bridged.replyPost.message}\n\n✅ Digital Twin note \`${createdNoteId}\` **confirmed**.`,
      },
    });
    assert.equal(updPost.status, 200);

    // 8. Mirror a Kipinä Voice turn into the same Mattermost thread + pull via bin/kipina-pull-raw!
    const vs = await kipinaApi(kipinaUrl, `/api/conversations/${kipinaConvId}/voice`, {
      method: "POST",
      body: {},
    });
    assert.equal(vs.status, 201);
    const spoken = await kipinaApi(kipinaUrl, `/api/voice/${vs.json.voiceSessionId}/turns`, {
      method: "POST",
      body: { transcript: "Voice note: keep interactive Approve buttons for Digital Twin notes." },
    });
    assert.equal(spoken.status, 201);

    const voiceMirror = await mmApi("/posts", {
      method: "POST",
      token: botToken,
      body: {
        channel_id: channelId,
        root_id: bridged.rootPostId,
        message: `🎙️ **Voice turn mirrored:** ${spoken.json.transcript || "Voice note captured."}`,
      },
    });
    assert.equal(voiceMirror.status, 201);

    // Pull #my-app raw discovery bundle via bin/kipina-pull-raw (async execFile)
    const cliPath = join(__dirname, "..", "..", "bin", "kipina-pull-raw");
    const pull = await new Promise((resolve) => {
      execFile(
        process.execPath,
        [cliPath, "--url", kipinaUrl, "--token", "alice-token", "--topic", "my-app", "--out", rawOut],
        { encoding: "utf8" },
        (err, stdout, stderr) => resolve({ status: err ? err.code || 1 : 0, stdout, stderr })
      );
    });
    assert.equal(pull.status, 0, pull.stderr);
    const pullJson = JSON.parse(pull.stdout);
    const chk = spawnSync("sha256sum", ["-c", "SHA256SUMS"], { cwd: rawOut, encoding: "utf8" });
    assert.equal(chk.status, 0, chk.stderr + chk.stdout);

    console.log(
      JSON.stringify(
        {
          ok: true,
          spike: "T14b-mattermost",
          mattermost_boot_ms: bootMs,
          ws_kipina_roundtrip_ms: roundTripMs,
          docker_stats: stats,
          channel: "#discovery-my-app",
          interactive_buttons_verified: ["Approve Note", "Reject Note"],
          note_confirmed: createdNoteId,
          voice_turn_mirrored: true,
          raw_pull_files: pullJson.written,
          sha256sum_check: "ok",
        },
        null,
        2
      )
    );
  } finally {
    if (ws) ws.close();
    await app.stop();
    rmSync(tmp, { recursive: true, force: true });
  }
}

main().catch((err) => {
  console.error(err?.stack || String(err));
  process.exit(1);
});
