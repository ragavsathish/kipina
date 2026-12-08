#!/usr/bin/env node
/**
 * mattermost-sim — Deterministic zero-dependency Mattermost REST API v4 simulator (ADR-011).
 *
 * Allows 100% offline testing & clean-room grading of Kipinä's Mattermost bridge
 * without booting Postgres or Mattermost containers.
 *
 * Endpoints:
 *   GET  /api/v4/system/ping     -> {"status":"OK"}
 *   POST /api/v4/posts           -> Records post (including props.attachments.actions)
 *   PUT  /api/v4/posts/:id       -> Updates post in-place (marks edited)
 *   GET  /api/v4/posts/:id       -> Reads post
 *   GET  /_sim/state             -> Full post store & request log
 *   POST /_sim/control           -> {"reset":true,"failStatus":null}
 */

import http from "node:http";
import crypto from "node:crypto";

const PORT = Number(process.env.PORT || 9103);
const HOST = process.env.HOST || "0.0.0.0";

const state = {
  failStatus: null,
  posts: new Map(),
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

const server = http.createServer(async (req, res) => {
  try {
    const url = new URL(req.url || "/", `http://${req.headers.host || "127.0.0.1"}`);
    const pathname = url.pathname;

    if (req.method === "GET" && (pathname === "/health" || pathname === "/api/v4/system/ping")) {
      return sendJson(res, 200, { status: "OK", ok: true, simulator: "mattermost-sim", postCount: state.posts.size });
    }

    if (req.method === "GET" && pathname === "/_sim/state") {
      return sendJson(res, 200, {
        ok: true,
        failStatus: state.failStatus,
        posts: Array.from(state.posts.values()),
        requests: state.requests,
      });
    }

    if (req.method === "POST" && pathname === "/_sim/control") {
      const raw = await readBody(req);
      const patch = raw ? JSON.parse(raw) : {};
      if (patch.reset) {
        state.posts.clear();
        state.requests = [];
      }
      if ("failStatus" in patch) state.failStatus = patch.failStatus;
      return sendJson(res, 200, { ok: true, failStatus: state.failStatus, postCount: state.posts.size });
    }

    if (state.failStatus) {
      return sendJson(res, state.failStatus, { id: "sim.error", message: `Simulated Mattermost HTTP ${state.failStatus}`, status_code: state.failStatus });
    }

    if (req.method === "POST" && pathname === "/api/v4/posts") {
      const raw = await readBody(req);
      const body = raw ? JSON.parse(raw) : {};
      const id = `mm-post-${crypto.randomBytes(6).toString("hex")}`;
      const now = Date.now();
      const post = {
        id,
        create_at: now,
        update_at: now,
        edit_at: 0,
        channel_id: body.channel_id || "chan-default",
        root_id: body.root_id || "",
        message: body.message || "",
        props: body.props || {},
      };
      state.posts.set(id, post);
      state.requests.push({ ts: new Date().toISOString(), method: "POST", path: pathname, postId: id });
      return sendJson(res, 201, post);
    }

    const postMatch = pathname.match(/^\/api\/v4\/posts\/([^/]+)$/);
    if (postMatch) {
      const postId = postMatch[1];
      const existing = state.posts.get(postId);
      if (!existing) {
        return sendJson(res, 404, { id: "app.post.get.app_error", message: `Post ${postId} not found`, status_code: 404 });
      }
      if (req.method === "GET") {
        return sendJson(res, 200, existing);
      }
      if (req.method === "PUT") {
        const raw = await readBody(req);
        const patch = raw ? JSON.parse(raw) : {};
        const now = Date.now();
        const updated = {
          ...existing,
          message: typeof patch.message === "string" ? patch.message : existing.message,
          props: patch.props ? patch.props : existing.props,
          update_at: now,
          edit_at: now,
        };
        state.posts.set(postId, updated);
        state.requests.push({ ts: new Date().toISOString(), method: "PUT", path: pathname, postId });
        return sendJson(res, 200, updated);
      }
    }

    return sendJson(res, 404, { ok: false, error: "NotFound", path: pathname });
  } catch (err) {
    return sendJson(res, 500, { ok: false, error: "SimulatorError", message: String(err?.message || err) });
  }
});

server.listen(PORT, HOST, () => {
  console.log(JSON.stringify({ ok: true, simulator: "mattermost-sim", host: HOST, port: PORT }));
});
