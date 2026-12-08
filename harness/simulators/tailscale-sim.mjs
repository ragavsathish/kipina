#!/usr/bin/env node
/**
 * tailscale-sim.mjs — Zero-dependency Tailscale Serve identity reverse proxy simulator.
 * Injects Tailscale-User-Login, Tailscale-User-Name, Tailscale-User-Profile-Pic,
 * X-Forwarded-Proto: https, Via: 1.1 tailscale-serve, and exposes /_sim/health + /_sim/control.
 */

import http from "node:http";
import https from "node:https";

const HOST = process.env.HOST || process.env.TS_SIM_HOST || "127.0.0.1";
const PORT = process.env.PORT !== undefined && process.env.PORT !== ""
  ? Number(process.env.PORT)
  : 19102;
const INITIAL_TARGET = process.env.TARGET_URL || process.env.TS_SIM_TARGET || "http://127.0.0.1:8921";
const INITIAL_USER = process.env.TS_SIM_USER !== undefined ? process.env.TS_SIM_USER : "owner";

function defaultUserName(login) {
  if (!login) return "";
  return login.charAt(0).toUpperCase() + login.slice(1);
}

function defaultProfilePic(login) {
  if (!login) return "";
  return `https://tailscale.sim/avatars/${encodeURIComponent(login)}.png`;
}

const state = {
  targetUrl: INITIAL_TARGET,
  userLogin: INITIAL_USER,
  userName: process.env.TS_SIM_USER_NAME || defaultUserName(INITIAL_USER),
  profilePic: process.env.TS_SIM_PROFILE_PIC || defaultProfilePic(INITIAL_USER),
  serverHost: process.env.TS_SIM_SERVER_HOST || "kipina.tailnet.ts.net",
  spoofHeaders: {},
  requests: [],
};

const HOP_BY_HOP = new Set([
  "connection",
  "keep-alive",
  "proxy-authenticate",
  "proxy-authorization",
  "te",
  "trailers",
  "transfer-encoding",
  "upgrade",
]);

function sendJson(res, status, payload) {
  res.writeHead(status, {
    "Content-Type": "application/json; charset=utf-8",
    "Cache-Control": "no-store",
  });
  res.end(JSON.stringify(payload));
}

function readJsonBody(req) {
  return new Promise((resolve, reject) => {
    const chunks = [];
    let total = 0;
    req.on("data", (chunk) => {
      total += chunk.length;
      if (total > 1024 * 1024) {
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

function parseSpoofHeaderInput(input) {
  if (input === null || input === false || input === "") {
    return {};
  }
  if (typeof input === "string") {
    const idx = input.indexOf(":");
    if (idx <= 0) {
      throw new Error("InvalidSpoofHeader");
    }
    const key = input.slice(0, idx).trim();
    const val = input.slice(idx + 1).trim();
    if (!key) throw new Error("InvalidSpoofHeader");
    return { [key]: val };
  }
  if (Array.isArray(input)) {
    const out = {};
    for (const item of input) {
      Object.assign(out, parseSpoofHeaderInput(item));
    }
    return out;
  }
  if (typeof input === "object") {
    const out = {};
    for (const [k, v] of Object.entries(input)) {
      const cleanKey = String(k).trim();
      if (cleanKey) out[cleanKey] = String(v);
    }
    return out;
  }
  throw new Error("InvalidSpoofHeader");
}

function setHeaderCaseInsensitive(headers, name, value) {
  const lower = name.toLowerCase();
  for (const existing of Object.keys(headers)) {
    if (existing.toLowerCase() === lower) {
      delete headers[existing];
    }
  }
  headers[name] = value;
}

function buildUpstreamHeaders(req) {
  const out = {};
  for (const [k, v] of Object.entries(req.headers || {})) {
    const lower = k.toLowerCase();
    if (HOP_BY_HOP.has(lower)) continue;
    if (lower.startsWith("tailscale-user-")) continue;
    if (lower === "host") continue;
    if (v !== undefined) out[k] = v;
  }

  const target = new URL(state.targetUrl);
  out.Host = target.host;

  if (state.userLogin) {
    setHeaderCaseInsensitive(out, "Tailscale-User-Login", state.userLogin);
    setHeaderCaseInsensitive(out, "Tailscale-User-Name", state.userName || defaultUserName(state.userLogin));
    setHeaderCaseInsensitive(out, "Tailscale-User-Profile-Pic", state.profilePic || defaultProfilePic(state.userLogin));
  }

  setHeaderCaseInsensitive(out, "X-Forwarded-Proto", "https");
  setHeaderCaseInsensitive(out, "X-Forwarded-For", req.socket?.remoteAddress || "127.0.0.1");
  setHeaderCaseInsensitive(out, "X-Forwarded-Host", req.headers.host || state.serverHost);

  const priorVia = req.headers.via;
  setHeaderCaseInsensitive(out, "Via", priorVia ? `${priorVia}, 1.1 tailscale-serve` : "1.1 tailscale-serve");

  for (const [k, v] of Object.entries(state.spoofHeaders)) {
    setHeaderCaseInsensitive(out, k, v);
  }

  return out;
}

function proxyRequest(req, res) {
  let upstreamUrl;
  try {
    upstreamUrl = new URL(req.url || "/", state.targetUrl);
  } catch (err) {
    sendJson(res, 502, { ok: false, error: "BadTargetUrl", message: err.message });
    return;
  }

  const headers = buildUpstreamHeaders(req);
  state.requests.push({
    timestamp: new Date().toISOString(),
    method: (req.method || "GET").toUpperCase(),
    path: req.url || "/",
    userLogin: state.userLogin || null,
    spoofHeaders: { ...state.spoofHeaders },
  });
  if (state.requests.length > 200) {
    state.requests.shift();
  }

  const transport = upstreamUrl.protocol === "https:" ? https : http;
  const upReq = transport.request(
    upstreamUrl,
    {
      method: req.method || "GET",
      headers,
    },
    (upRes) => {
      const respHeaders = {};
      for (const [k, v] of Object.entries(upRes.headers || {})) {
        if (HOP_BY_HOP.has(k.toLowerCase())) continue;
        if (v !== undefined) respHeaders[k] = v;
      }
      res.writeHead(upRes.statusCode || 502, respHeaders);
      upRes.pipe(res);
    },
  );

  upReq.on("error", (err) => {
    if (!res.headersSent) {
      sendJson(res, 502, {
        ok: false,
        error: "BadGateway",
        message: `Failed to reach upstream ${state.targetUrl}: ${err.message}`,
      });
    } else {
      res.destroy(err);
    }
  });

  req.pipe(upReq);
}

async function handleControlOrHealth(req, res, pathname) {
  const method = (req.method || "GET").toUpperCase();

  if (method === "GET" && pathname === "/_sim/health") {
    sendJson(res, 200, {
      ok: true,
      simulator: "tailscale-sim",
      targetUrl: state.targetUrl,
      userLogin: state.userLogin,
      userName: state.userName,
      profilePic: state.profilePic,
      spoofHeaders: state.spoofHeaders,
    });
    return true;
  }

  if (method === "GET" && pathname === "/_sim/state") {
    sendJson(res, 200, {
      ok: true,
      simulator: "tailscale-sim",
      targetUrl: state.targetUrl,
      userLogin: state.userLogin,
      userName: state.userName,
      profilePic: state.profilePic,
      spoofHeaders: state.spoofHeaders,
      requestCount: state.requests.length,
      requests: state.requests,
    });
    return true;
  }

  if (method === "POST" && pathname === "/_sim/control") {
    try {
      const body = await readJsonBody(req);
      if (body.reset === true) {
        state.targetUrl = INITIAL_TARGET;
        state.userLogin = INITIAL_USER;
        state.userName = process.env.TS_SIM_USER_NAME || defaultUserName(INITIAL_USER);
        state.profilePic = process.env.TS_SIM_PROFILE_PIC || defaultProfilePic(INITIAL_USER);
        state.spoofHeaders = {};
        state.requests = [];
      }
      if (body.targetUrl !== undefined) {
        new URL(String(body.targetUrl));
        state.targetUrl = String(body.targetUrl);
      }
      if (body.userLogin !== undefined) {
        state.userLogin = body.userLogin === null ? "" : String(body.userLogin).trim();
        if (body.userName === undefined) {
          state.userName = defaultUserName(state.userLogin);
        }
        if (body.profilePic === undefined) {
          state.profilePic = defaultProfilePic(state.userLogin);
        }
      }
      if (body.userName !== undefined) {
        state.userName = body.userName === null ? "" : String(body.userName);
      }
      if (body.profilePic !== undefined) {
        state.profilePic = body.profilePic === null ? "" : String(body.profilePic);
      }
      if (body.spoofHeader !== undefined) {
        state.spoofHeaders = parseSpoofHeaderInput(body.spoofHeader);
      }
      sendJson(res, 200, {
        ok: true,
        simulator: "tailscale-sim",
        targetUrl: state.targetUrl,
        userLogin: state.userLogin,
        userName: state.userName,
        profilePic: state.profilePic,
        spoofHeaders: state.spoofHeaders,
      });
    } catch (err) {
      const status = err.message === "PayloadTooLarge" ? 413 : 400;
      sendJson(res, status, { ok: false, error: err.message || "BadRequest" });
    }
    return true;
  }

  return false;
}

const server = http.createServer(async (req, res) => {
  const url = new URL(req.url || "/", "http://127.0.0.1");
  if (url.pathname.startsWith("/_sim/")) {
    const handled = await handleControlOrHealth(req, res, url.pathname);
    if (!handled) {
      sendJson(res, 404, { ok: false, error: "NotFound", message: `Route not found: ${req.method} ${url.pathname}` });
    }
    return;
  }
  proxyRequest(req, res);
});

server.listen(PORT, HOST, () => {
  const addr = server.address();
  const actualPort = typeof addr === "object" && addr ? addr.port : PORT;
  process.stderr.write(`[tailscale-sim] listening on http://${HOST}:${actualPort} -> ${state.targetUrl} (user=${state.userLogin})\n`);
});

function shutdown() {
  server.close(() => process.exit(0));
  setTimeout(() => process.exit(0), 1000).unref();
}

process.on("SIGINT", shutdown);
process.on("SIGTERM", shutdown);
