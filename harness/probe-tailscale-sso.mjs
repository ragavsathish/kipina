#!/usr/bin/env node
import assert from "node:assert/strict";
import crypto from "node:crypto";

const BASE = (process.env.KIPINA_URL || "http://127.0.0.1:8921").replace(/\/+$/, "");
const CLIENT_ID = process.env.KIPINA_OAUTH_CLIENT_ID || "kipina-tailscale";
const CLIENT_SECRET = process.env.KIPINA_OAUTH_CLIENT_SECRET || "oauth-test-secret";
const REDIRECT_URI =
  process.env.KIPINA_OAUTH_REDIRECT_URI_PRIMARY ||
  "https://chat.example.ts.net:8443/signup/gitlab/complete";
const OWNER_EMAIL = "alice@example.ts.net";
const OWNER_HEADERS = {
  "Tailscale-User-Login": OWNER_EMAIL,
  "Tailscale-User-Name": "Alice Example",
};

function expectedUid(email) {
  const hash = crypto.createHash("sha256").update(email.toLowerCase()).digest();
  let val = 0;
  for (let i = 0; i < 6; i += 1) val = val * 256 + hash[i];
  return val || 1;
}

async function rawReq(method, path, headers = {}, body = undefined) {
  const res = await fetch(`${BASE}${path}`, {
    method,
    headers,
    body,
    redirect: "manual",
  });
  const text = await res.text();
  let json = null;
  try {
    json = JSON.parse(text);
  } catch {
    /* non-json */
  }
  return { status: res.status, headers: res.headers, text, json };
}

function authorizeUrl(params) {
  return `/oauth/authorize?${new URLSearchParams(params).toString()}`;
}

async function checkRefusals() {
  const unauth = await rawReq("GET", authorizeUrl({
    response_type: "code",
    client_id: CLIENT_ID,
    redirect_uri: REDIRECT_URI,
    state: "st-unauth",
  }));
  assert.equal(unauth.status, 401, "unauthenticated /oauth/authorize must return 401");
  assert.ok(!unauth.text.includes(CLIENT_SECRET), "must never leak client secret");

  const unauthUser = await rawReq("GET", "/api/v4/user");
  assert.equal(unauthUser.status, 401, "unauthenticated /api/v4/user must return 401");

  const spoofUser = await rawReq("GET", "/api/v4/user", OWNER_HEADERS);
  assert.equal(spoofUser.status, 401, "/api/v4/user must require OAuth access token, not Tailscale headers");

  const badRedirect = await rawReq("GET", authorizeUrl({
    response_type: "code",
    client_id: CLIENT_ID,
    redirect_uri: "https://evil.example/cb",
    state: "st-evil",
  }), OWNER_HEADERS);
  assert.equal(badRedirect.status, 400, "untrusted redirect_uri must be refused with 400");
  assert.equal(badRedirect.headers.get("location"), null, "must never redirect to untrusted URI");

  const badClient = await rawReq("GET", authorizeUrl({
    response_type: "code",
    client_id: "wrong-client",
    redirect_uri: REDIRECT_URI,
    state: "st-bad-client",
  }), OWNER_HEADERS);
  assert.equal(badClient.status, 400, "wrong client_id must return 400");
}

async function issueCode(stateVal) {
  const res = await rawReq("GET", authorizeUrl({
    response_type: "code",
    client_id: CLIENT_ID,
    redirect_uri: REDIRECT_URI,
    state: stateVal,
    scope: "read_user",
  }), OWNER_HEADERS);
  assert.equal(res.status, 302, `expected 302 authorize redirect, got ${res.status}: ${res.text}`);
  assert.ok((res.headers.get("cache-control") || "").includes("no-store"), "authorize must set Cache-Control: no-store");
  const loc = new URL(res.headers.get("location"));
  assert.equal(`${loc.origin}${loc.pathname}`, REDIRECT_URI, "redirect origin+path must match");
  assert.equal(loc.searchParams.get("state"), stateVal, "state must round-trip verbatim");
  const code = loc.searchParams.get("code");
  assert.ok(code && code.length >= 16, "authorization code must be non-trivial");
  return code;
}

async function exchangeToken(formFields, extraHeaders = {}) {
  return rawReq(
    "POST",
    "/oauth/token",
    { "Content-Type": "application/x-www-form-urlencoded", ...extraHeaders },
    new URLSearchParams(formFields).toString()
  );
}

async function checkTokenAndUserFlow() {
  const code1 = await issueCode("mm-state-1");

  const badSecret = await exchangeToken({
    grant_type: "authorization_code",
    code: code1,
    redirect_uri: REDIRECT_URI,
    client_id: CLIENT_ID,
    client_secret: "wrong-secret",
  });
  assert.equal(badSecret.status, 401, "invalid client_secret must return 401");

  const badUri = await exchangeToken({
    grant_type: "authorization_code",
    code: code1,
    redirect_uri: "https://chat.example.ts.net:8443/login/gitlab/complete",
    client_id: CLIENT_ID,
    client_secret: CLIENT_SECRET,
  });
  assert.equal(badUri.status, 400, "mismatched redirect_uri on token exchange must return 400");

  const code2 = await issueCode("mm-state-2");
  const basic = Buffer.from(`${CLIENT_ID}:${CLIENT_SECRET}`).toString("base64");
  const okTok = await exchangeToken(
    { grant_type: "authorization_code", code: code2, redirect_uri: REDIRECT_URI },
    { Authorization: `Basic ${basic}` }
  );
  assert.equal(okTok.status, 200, `token exchange failed: ${okTok.status} ${okTok.text}`);
  assert.ok((okTok.headers.get("cache-control") || "").includes("no-store"), "token must set Cache-Control: no-store");
  assert.equal(okTok.json?.token_type?.toLowerCase(), "bearer");
  const accessToken = okTok.json?.access_token;
  assert.ok(accessToken && accessToken.length >= 16, "access_token required");

  const replay = await exchangeToken(
    { grant_type: "authorization_code", code: code2, redirect_uri: REDIRECT_URI },
    { Authorization: `Basic ${basic}` }
  );
  assert.equal(replay.status, 400, "replaying a single-use code must be refused with 400");

  const userRes = await rawReq("GET", "/api/v4/user", { Authorization: `Bearer ${accessToken}` });
  assert.equal(userRes.status, 200, `GET /api/v4/user failed: ${userRes.status} ${userRes.text}`);
  assert.equal(typeof userRes.json?.id, "number", "GitLab user id must be a positive integer");
  assert.equal(userRes.json.id, expectedUid(OWNER_EMAIL), "user id must match deterministic 48-bit SHA-256 prefix");
  assert.equal(userRes.json.username, "alice");
  assert.equal(userRes.json.email, OWNER_EMAIL);
  assert.equal(userRes.json.name, "Alice Example");
  assert.equal(userRes.json.state, "active");
}

await checkRefusals();
await checkTokenAndUserFlow();
console.log(JSON.stringify({ ok: true, probe: "probe-tailscale-sso", item: "item-04-010" }));
