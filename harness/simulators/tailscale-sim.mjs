#!/usr/bin/env node
/**
 * tailscale-sim.mjs — Zero-dependency Tailscale Serve identity reverse-proxy twin.
 *
 * Control plane:
 *   GET  /_sim/health   Proxy status & current identity/spoof configuration
 *   GET  /_sim/state    Recorded forwarded requests & injected headers
 *   POST /_sim/control  Update { userLogin, userName, userProfilePic, spoofHeader, targetUrl, reset }
 *
 * All other paths are reverse-proxied to TARGET_URL with Tailscale Serve identity headers:
 *   Tailscale-User-Login
 *   Tailscale-User-Name
 *   Tailscale-User-Profile-Pic
 *   X-Forwarded-Proto: https
 *   Via: 1.1 tailscale-serve
 * plus any configured spoofHeader overrides for negative security verification.
 */

import http from "node:http";
import https from "node:https";

const HOST = process.env.HOST || "127.0.0.1";
const PORT = process.env.PORT !== undefined ? Number(process.env.PORT) : 19102;
const INITIAL_TARGET_URL = process.env.TARGET_URL || "http://127.0.0.1:8921";
const INITIAL_USER_LOGIN = process.env.TS_SIM_USER !== undefined
  ? process.env.TS_SIM_USER
  : "alice";

function defaultUserName(login) {
  if (!login) return "";
  return `${login.charAt(0).toUpperCase()}${login.slice(1)} Tailscale`;
}

function defaultProfilePic(login) {
  if (!login) return "";
  return `https://tailscale.example.test/avatars/${encodeURIComponent(login)}.png`;
}

const state = {
  targetUrl: INITIAL_TARGET_URL,
  userLogin: INITIAL_USER_LOGIN,
  userName: process.env.TS_SIM_USER_NAME || defaultUserName(INITIAL_USER_LOGIN),
  userProfilePic: process.env.TS_SIM_USER_PIC || defaultProfilePic(INITIAL_USER_LOGIN),
  spoofHeaders: {},
  requests: [],
};

const HOP_BY_HOP = new Set([
  "connection",
  "keep-alive",
  "proxy-authenticate",
  "proxy-authorization",
  "proxy-connection",
  "te",
  "trailer",
  "transfer-encoding",
  "upgrade",
  "host",
]);

function sendJson(res, status, payload) {
  res.writeHead(status, {
    "Content-Type": "application/json; charset=utf-8",
    "Cache-Control": "no-store",
  });
  res.end(JSON.stringify(payload));
}

function readRawBody(req) {
  return new Promise((resolve, reject) => {
    const chunks = [];
    let total = 0;
    req.on("data", (chunk) => {
      total += chunk.length;
      if (total > 8 * 1024 * 1024) {
        reject(new Error("PayloadTooLarge"));
        return;
      }
      chunks.push(chunk);
    });
    req.on("end", () => resolve(Buffer.concat(chunks)));
    req.on("error", reject);
  });
}

async function readJsonBody(req) {
  const buf = await readRawBody(req);
  const raw = buf.toString("utf8").trim();
  if (!raw) return {};
  return JSON.parse(raw);
}

function parseSpoofHeaderInput(input) {
  if (input === null || input === false || input === "") {
    return {};
  }
  if (typeof input === "string") {
    const idx = input.indexOf(":");
    if (idx <= 0) {
      throw new Error("spoofHeader string must be formatted as 'Header-Name: value'");
    }
    const name = input.slice(0, idx).trim();
    const val = input.slice(idx + 1).trim();
    return name ? { [name]: val } : {};
  }
  if (typeof input === "object" && !Array.isArray(input)) {
    const out = {};
    for (const [k, v] of Object.entries(input)) {
      if (k && v !== undefined && v !== null) {
        out[String(k).trim()] = String(v);
      }
    }
    return out;
  }
  throw new Error("spoofHeader must be a 'Name: value' string, header map object, or null");
}

function buildForwardHeaders(req) {
  const headers = {};
  for (const [k, v] of Object.entries(req.headers)) {
    const lower = k.toLowerCase();
    if (HOP_BY_HOP.has(lower)) continue;
    // Strip client-supplied Tailscale identity headers just like real Tailscale Serve
    if (lower.startsWith("tailscale-user-")) continue;
    if (v !== undefined) {
      headers[k] = v;
    }
  }

  const injected = {};
  if (state.userLogin) {
    injected["Tailscale-User-Login"] = state.userLogin;
    injected["Tailscale-User-Name"] = state.userName || defaultUserName(state.userLogin);
    injected["Tailscale-User-Profile-Pic"] =
      state.userProfilePic || defaultProfilePic(state.userLogin);
  }
  injected["X-Forwarded-Proto"] = "https";
  injected["X-Forwarded-For"] = req.socket?.remoteAddress || "127.0.0.1";
  if (req.headers.host) {
    injected["X-Forwarded-Host"] = req.headers.host;
  }
  injected["Via"] = req.headers.via
    ? `${req.headers.via}, 1.1 tailscale-serve`
    : "1.1 tailscale-serve";

  Object.assign(headers, injected);

  // Apply explicit spoof headers (e.g. X-Owner: bob) for negative auth testing
  for (const [k, v] of Object.entries(state.spoofHeaders)) {
    headers[k] = v;
  }

  return { headers, injected };
}

async function proxyRequest(req, res) {
  const reqBody = await readRawBody(req);
  const targetBase = new URL(state.targetUrl);
  const targetUrl = new URL(req.url || "/", targetBase);
  const transport = targetUrl.protocol === "https:" ? https : http;
  const { headers, injected } = buildForwardHeaders(req);

  const record = {
    seq: state.requests.length + 1,
    timestamp: new Date().toISOString(),
    method: req.method || "GET",
    path: `${targetUrl.pathname}${targetUrl.search}`,
    target: targetUrl.origin,
    injectedHeaders: injected,
    spoofHeaders: { ...state.spoofHeaders },
    status: null,
  };
  state.requests.push(record);

  await new Promise((resolve) => {
    const proxyReq = transport.request(
      targetUrl,
      {
        method: req.method,
        headers,
      },
      (proxyRes) => {
        record.status = proxyRes.statusCode || 502;
        const respHeaders = { ...proxyRes.headers };
        res.writeHead(record.status, respHeaders);
        proxyRes.pipe(res);
        proxyRes.on("end", resolve);
      },
    );

    proxyReq.on("error", (err) => {
      record.status = 502;
      if (!res.headersSent) {
        sendJson(res, 502, {
          ok: false,
          error: "UpstreamUnavailable",
          message: err?.message || "Upstream target unavailable",
        });
      } else {
        res.end();
      }
      resolve();
    });

    if (reqBody.length > 0) {
      proxyReq.write(reqBody);
    }
    proxyReq.end();
  });
}

const server = http.createServer(async (req, res) => {
  const method = (req.method || "GET").toUpperCase();
  const url = new URL(req.url || "/", "http://127.0.0.1");
  const pathname = url.pathname;

  try {
    if (method === "GET" && pathname === "/_sim/health") {
      sendJson(res, 200, {
        ok: true,
        simulator: "tailscale-sim",
        targetUrl: state.targetUrl,
        userLogin: state.userLogin,
        userName: state.userName,
        userProfilePic: state.userProfilePic,
        spoofHeaders: state.spoofHeaders,
      });
      return;
    }

    if (method === "GET" && pathname === "/_sim/state") {
      sendJson(res, 200, {
        ok: true,
        simulator: "tailscale-sim",
        targetUrl: state.targetUrl,
        userLogin: state.userLogin,
        userName: state.userName,
        userProfilePic: state.userProfilePic,
        spoofHeaders: state.spoofHeaders,
        count: state.requests.length,
        requests: state.requests,
      });
      return;
    }

    if (method === "POST" && pathname === "/_sim/control") {
      let body;
      try {
        body = await readJsonBody(req);
      } catch {
        sendJson(res, 400, {
          ok: false,
          error: "InvalidJSON",
          message: "Control payload must be valid JSON.",
        });
        return;
      }

      if (body.reset === true) {
        state.targetUrl = INITIAL_TARGET_URL;
        state.userLogin = INITIAL_USER_LOGIN;
        state.userName = process.env.TS_SIM_USER_NAME || defaultUserName(INITIAL_USER_LOGIN);
        state.userProfilePic =
          process.env.TS_SIM_USER_PIC || defaultProfilePic(INITIAL_USER_LOGIN);
        state.spoofHeaders = {};
        state.requests = [];
      }

      if (body.targetUrl !== undefined) {
        state.targetUrl = String(body.targetUrl);
      }

      if (body.userLogin !== undefined) {
        state.userLogin = body.userLogin === null ? "" : String(body.userLogin).trim();
        if (body.userName === undefined) {
          state.userName = defaultUserName(state.userLogin);
        }
        if (body.userProfilePic === undefined) {
          state.userProfilePic = defaultProfilePic(state.userLogin);
        }
      }

      if (body.userName !== undefined) {
        state.userName = body.userName === null ? "" : String(body.userName);
      }

      if (body.userProfilePic !== undefined) {
        state.userProfilePic =
          body.userProfilePic === null ? "" : String(body.userProfilePic);
      }

      const rawSpoof =
        body.spoofHeader !== undefined ? body.spoofHeader : body.spoofHeaders;
      if (rawSpoof !== undefined) {
        try {
          state.spoofHeaders = parseSpoofHeaderInput(rawSpoof);
        } catch (err) {
          sendJson(res, 400, {
            ok: false,
            error: "InvalidSpoofHeader",
            message: err.message,
          });
          return;
        }
      }

      sendJson(res, 200, {
        ok: true,
        simulator: "tailscale-sim",
        targetUrl: state.targetUrl,
        userLogin: state.userLogin,
        userName: state.userName,
        userProfilePic: state.userProfilePic,
        spoofHeaders: state.spoofHeaders,
      });
      return;
    }

    await proxyRequest(req, res);
  } catch (err) {
    if (!res.headersSent) {
      sendJson(res, 500, {
        ok: false,
        error: "ProxyError",
        message: err?.message || "Internal proxy error",
      });
    } else {
      res.end();
    }
  }
});

server.listen(PORT, HOST, () => {
  const addr = server.address();
  const actualPort = typeof addr === "object" && addr ? addr.port : PORT;
  if (process.env.TS_SIM_QUIET !== "1") {
    process.stderr.write(
      `[tailscale-sim] listening on http://${HOST}:${actualPort} -> ${state.targetUrl} (user=${state.userLogin})\n`,
    );
  }
});

for (const sig of ["SIGTERM", "SIGINT"]) {
  process.on(sig, () => {
    server.close(() => process.exit(0));
  });
}
