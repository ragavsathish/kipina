#!/usr/bin/env node
/**
 * tailscale-sim — Deterministic Tailscale Serve reverse-proxy simulator.
 *
 * Forwards requests to TARGET_URL (default http://127.0.0.1:8921), injecting
 * `Tailscale-User-Login` (or optional spoofed headers for negative testing).
 *
 * Endpoints:
 *   GET  /_sim/health   -> {"ok":true,"simulator":"tailscale-sim",...}
 *   POST /_sim/control  -> {"userLogin":"alice@example.ts.net","spoofHeader":null,"reset":true}
 *   *    /*             -> Proxied to TARGET_URL
 */

import http from "node:http";

const PORT = Number(process.env.PORT || 9102);
const HOST = process.env.HOST || "0.0.0.0";
const TARGET_URL = (process.env.TARGET_URL || "http://127.0.0.1:8921").replace(/\/+$/, "");

const state = {
  userLogin: process.env.TS_SIM_USER || "alice",
  spoofHeader: null,
  proxiedCount: 0,
};

function readBody(req) {
  return new Promise((resolve, reject) => {
    const chunks = [];
    req.on("data", (c) => chunks.push(c));
    req.on("end", () => resolve(Buffer.concat(chunks)));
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
    const reqUrl = req.url || "/";
    if (req.method === "GET" && reqUrl === "/_sim/health") {
      return sendJson(res, 200, { ok: true, simulator: "tailscale-sim", target: TARGET_URL, ...state });
    }
    if (req.method === "POST" && reqUrl === "/_sim/control") {
      const raw = (await readBody(req)).toString("utf8");
      const patch = raw ? JSON.parse(raw) : {};
      if (patch.reset) state.proxiedCount = 0;
      if ("userLogin" in patch) state.userLogin = patch.userLogin;
      if ("spoofHeader" in patch) state.spoofHeader = patch.spoofHeader;
      return sendJson(res, 200, { ok: true, ...state });
    }

    const bodyBuf = await readBody(req);
    const fwdHeaders = { ...req.headers };
    delete fwdHeaders.host;
    if (state.userLogin) fwdHeaders["tailscale-user-login"] = state.userLogin;
    if (state.spoofHeader && typeof state.spoofHeader === "object") {
      for (const [k, v] of Object.entries(state.spoofHeader)) {
        fwdHeaders[k.toLowerCase()] = String(v);
      }
    }

    state.proxiedCount += 1;
    const upstream = await fetch(`${TARGET_URL}${reqUrl}`, {
      method: req.method,
      headers: fwdHeaders,
      body: req.method === "GET" || req.method === "HEAD" ? undefined : bodyBuf,
    });

    const respBuf = Buffer.from(await upstream.arrayBuffer());
    const respHeaders = {};
    upstream.headers.forEach((v, k) => {
      if (k.toLowerCase() !== "transfer-encoding") respHeaders[k] = v;
    });
    res.writeHead(upstream.status, respHeaders);
    res.end(respBuf);
  } catch (err) {
    return sendJson(res, 502, { ok: false, error: "ProxyError", message: String(err?.message || err) });
  }
});

server.listen(PORT, HOST, () => {
  console.log(JSON.stringify({ ok: true, simulator: "tailscale-sim", host: HOST, port: PORT, target: TARGET_URL }));
});
