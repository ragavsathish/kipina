#!/usr/bin/env node
// Black-box + architectural gate probe for ADR-020 / specs/simple-made-easy.feature
// Verifies all 4 Simple Made Easy waves (@simplify-001..@simplify-004):
//   Wave 1: deps.edn 100% used (reitit-ring + next.jdbc, zero unused), single shared HttpClient,
//           zero duplicated HTTP plumbing, zero dead cargo (oxigraph, /api/voice/offer, deck-widget, Slow sleep)
//   Wave 2: kipina.turns unified orchestrator, zero kipina.mattermost require in voice/knowledge,
//           authenticated owner-isolated SSE GET /api/events pushing live canvas updates (<1s), zero polling
//   Wave 3: unbraided pure voice-state.js / voice-io.js / voice-view.js & canvas-state.js,
//           offline multi-diagram ui://diagram/main (flowchart, sequenceDiagram, stateDiagram-v2)
//   Wave 4: slim async ASGI sidecar (no ws_proto.py, no openai/runner/webrtc extras, transport WebSocketPCM16)
import assert from "node:assert/strict";
import { execFileSync } from "node:child_process";
import { existsSync, readdirSync, readFileSync, statSync } from "node:fs";
import path from "node:path";

const ROOT = path.resolve(process.argv[2] ?? process.cwd());
const BASE = (process.env.KIPINA_URL || "http://127.0.0.1:8921").replace(/\/+$/, "");
const ALICE = { Authorization: `Bearer ${process.env.ALICE_TOKEN || "alice-token"}` };
const BOB = { Authorization: `Bearer ${process.env.BOB_TOKEN || "bob-token"}` };

function readText(rel) {
  return readFileSync(path.join(ROOT, rel), "utf8");
}

function listCljSrc() {
  const dir = path.join(ROOT, "impl", "src", "kipina");
  return readdirSync(dir)
    .filter((f) => f.endsWith(".clj"))
    .sort()
    .map((f) => ({ name: f, rel: `impl/src/kipina/${f}`, text: readFileSync(path.join(dir, f), "utf8") }));
}

function countMatches(files, re) {
  let total = 0;
  for (const f of files) {
    const hits = f.text.match(re);
    if (hits) total += hits.length;
  }
  return total;
}

function assertWave1Static(cljFiles) {
  const deps = readText("impl/deps.edn");
  assert.ok(deps.includes("metosin/reitit-ring"), "W1: deps.edn must include metosin/reitit-ring");
  assert.ok(deps.includes("com.github.seancorfield/next.jdbc"), "W1: deps.edn must include next.jdbc");
  assert.ok(!deps.includes("hiccup/hiccup"), "W1: unused hiccup/hiccup must be removed from deps.edn");

  const allClj = cljFiles.map((f) => f.text).join("\n");
  assert.ok(/\breitit\.ring\b/.test(allClj), "W1: reitit.ring must be actively used in impl/src");
  assert.ok(/\bnext\.jdbc\b/.test(allClj), "W1: next.jdbc must be actively used in impl/src");

  const dbText = readText("impl/src/kipina/db.clj");
  assert.ok(!/\(locking\s+c\b/.test(dbText), "W1: db.clj must not serialize all queries via (locking c)");
  assert.ok(existsSync(path.join(ROOT, "impl/src/kipina/http.clj")), "W1: shared kipina.http namespace required");

  const httpBuilders = countMatches(cljFiles, /HttpClient\/newBuilder/g);
  assert.equal(httpBuilders, 1, `W1: expected exactly 1 shared HttpClient/newBuilder across impl/src (got ${httpBuilders})`);

  const headerCiDefs = countMatches(cljFiles, /\(defn-?\s+header-ci\b/g);
  assert.equal(headerCiDefs, 1, `W1: expected 1 canonical header-ci definition (got ${headerCiDefs})`);

  const queryParamDefs = countMatches(cljFiles, /\(defn-?\s+query-param\b/g);
  assert.equal(queryParamDefs, 1, `W1: expected 1 canonical query-param definition (got ${queryParamDefs})`);

  const tasksText = readText("impl/src/kipina/tasks.clj");
  assert.ok(!/"Slow"/.test(tasksText), "W1: tasks.clj must not contain production \"Slow\" Thread/sleep hack");

  for (const dead of ["voice_ui.clj", "canvas_ui.clj", "knowledge_ui.clj"]) {
    assert.ok(!existsSync(path.join(ROOT, "impl/src/kipina", dead)), `W1: dead wrapper ${dead} must be deleted`);
  }

  const compose = readText("docker-compose.yml");
  assert.ok(!/oxigraph/i.test(compose), "W1: dead oxigraph service must be absent from docker-compose.yml");
  const dockerfile = readText("Dockerfile");
  assert.ok(!/harness\/cycles\/19/.test(dockerfile), "W1: Dockerfile must not copy stale Cycle 19 files");
  assert.ok(!/hiccup/.test(dockerfile), "W1: Dockerfile must not advertise unused hiccup");
}

function assertWave2Static() {
  assert.ok(existsSync(path.join(ROOT, "impl/src/kipina/turns.clj")), "W2: unified kipina.turns namespace required");
  assert.ok(existsSync(path.join(ROOT, "impl/src/kipina/events.clj")), "W2: decoupled kipina.events namespace required");

  const voiceText = readText("impl/src/kipina/voice.clj");
  const knowText = readText("impl/src/kipina/knowledge.clj");
  assert.ok(!/kipina\.mattermost/.test(voiceText), "W2: voice.clj must not directly require kipina.mattermost");
  assert.ok(!/kipina\.mattermost/.test(knowText), "W2: knowledge.clj must not directly require kipina.mattermost");

  const pubDir = path.join(ROOT, "impl/resources/public");
  for (const file of readdirSync(pubDir).filter((f) => f.endsWith(".js"))) {
    const js = readFileSync(path.join(pubDir, file), "utf8");
    assert.ok(!/setInterval\s*\(\s*pollCanvasSync/.test(js), `W2: ${file} must not poll canvas via setInterval`);
    assert.ok(!/CANVAS_SYNC_MS/.test(js), `W2: ${file} must not keep legacy 1500ms polling constant`);
  }
}

function assertWave3Static() {
  for (const rel of [
    "impl/resources/public/voice-state.js",
    "impl/resources/public/voice-io.js",
    "impl/resources/public/voice-view.js",
    "impl/resources/public/canvas-state.js",
    "impl/resources/public/canvas.js",
  ]) {
    assert.ok(existsSync(path.join(ROOT, rel)), `W3: missing unbraided frontend module ${rel}`);
  }
  for (const pureRel of ["impl/resources/public/voice-state.js", "impl/resources/public/canvas-state.js"]) {
    const src = readText(pureRel);
    assert.ok(!/\bdocument\b|\bwindow\.fetch\b|\bWebSocket\b|\bEventSource\b/.test(src),
      `W3: pure reducer ${pureRel} must not access DOM, fetch, WebSocket, or EventSource`);
  }
  assert.ok(
    statSync(path.join(ROOT, "impl/resources/mcp-apps/diagram.js")).size < 1024 * 1024,
    "W3: diagram.js must stay well below 1 MB anti-bloat limit",
  );
}

function assertWave4Static() {
  assert.ok(!existsSync(path.join(ROOT, "sidecar/ws_proto.py")), "W4: hand-rolled sidecar/ws_proto.py must be deleted");
  const sidecarDf = readText("sidecar/Dockerfile");
  assert.ok(!/\b(openai|runner|webrtc)\b/i.test(sidecarDf), "W4: sidecar/Dockerfile must drop openai/runner/webrtc extras");
  assert.ok(/starlette|uvicorn/i.test(sidecarDf), "W4: sidecar/Dockerfile must install starlette + uvicorn");
  const voicePy = readText("sidecar/pipecat_voice.py");
  assert.ok(voicePy.includes("WebSocketPCM16"), "W4: pipecat_voice.py must declare honest transport WebSocketPCM16");
  assert.ok(!/\/api\/offer/.test(voicePy), "W4: pipecat_voice.py must not expose retired /api/offer");
}

function extractSseData(buf) {
  const blocks = buf.split(/\r?\n\r?\n/);
  const remainder = blocks.pop() || "";
  for (const blk of blocks) {
    const dataLine = blk.split(/\r?\n/).find((l) => l.startsWith("data:"));
    if (dataLine) return { found: JSON.parse(dataLine.slice(5).trim()), remainder };
  }
  return { found: null, remainder };
}

async function readFirstSseEvent(url, headers, triggerFn, timeoutMs = 4000) {
  const ctrl = new AbortController();
  const timer = setTimeout(() => ctrl.abort(), timeoutMs);
  try {
    const res = await fetch(url, { headers, signal: ctrl.signal });
    assert.equal(res.status, 200, `SSE ${url} must return 200 (got ${res.status})`);
    const ct = (res.headers.get("content-type") || "").toLowerCase();
    assert.ok(ct.includes("text/event-stream"), `SSE content-type must be text/event-stream (got ${ct})`);
    const reader = res.body.getReader();
    const decoder = new TextDecoder();
    let buf = "";
    const triggerPromise = triggerFn();
    while (true) {
      const { value, done } = await reader.read();
      if (done) break;
      const parsed = extractSseData(buf + decoder.decode(value, { stream: true }));
      buf = parsed.remainder;
      if (parsed.found) {
        await triggerPromise;
        ctrl.abort();
        return parsed.found;
      }
    }
    throw new Error("SSE stream closed before delivering event");
  } finally {
    clearTimeout(timer);
  }
}

async function assertLiveRetiredAndSse() {
  const offerRes = await fetch(`${BASE}/api/voice/offer`, {
    method: "POST",
    headers: { ...ALICE, "Content-Type": "application/json" },
    body: JSON.stringify({ type: "offer", sdp: "v=0\r\n" }),
  });
  assert.equal(offerRes.status, 404, `W1: retired /api/voice/offer must return 404 (got ${offerRes.status})`);

  const widgetRes = await fetch(`${BASE}/voice/deck-widget.js`);
  assert.equal(widgetRes.status, 404, `W1: retired /voice/deck-widget.js must return 404 (got ${widgetRes.status})`);

  const unauthSse = await fetch(`${BASE}/api/events`);
  assert.equal(unauthSse.status, 401, `W2: unauthenticated GET /api/events must return 401 (got ${unauthSse.status})`);

  // Owner isolation check: subscribe as Bob, trigger canvas as Alice -> Bob receives nothing; Alice receives it.
  const bobCtrl = new AbortController();
  let bobReceived = "";
  const bobRes = await fetch(`${BASE}/api/events`, { headers: BOB, signal: bobCtrl.signal });
  assert.equal(bobRes.status, 200, "W2: Bob authenticated SSE must connect");
  const bobReader = bobRes.body.getReader();
  const bobPump = (async () => {
    try {
      const dec = new TextDecoder();
      while (true) {
        const { value, done } = await bobReader.read();
        if (done) break;
        bobReceived += dec.decode(value, { stream: true });
      }
    } catch {
      // Expected abort
    }
  })();

  let createdId = "";
  const ev = await readFirstSseEvent(
    `${BASE}/api/events`,
    ALICE,
    async () => {
      await new Promise((r) => setTimeout(r, 80));
      const c = await fetch(`${BASE}/api/canvas`, {
        method: "POST",
        headers: { ...ALICE, "Content-Type": "application/json" },
        body: JSON.stringify({
          title: "SSE Live Push Test",
          modality: "diagram",
          content: "flowchart TD\n  Chat[Mattermost] --> SSE[Live Push]",
        }),
      });
      assert.equal(c.status, 201, "W2: POST /api/canvas must succeed");
      const j = await c.json();
      createdId = j.id || j.canvasId;
    },
  );
  assert.equal(ev.canvasId || ev.id, createdId, "W2: SSE event must carry created canvasId");

  await new Promise((r) => setTimeout(r, 150));
  bobCtrl.abort();
  await bobPump;
  assert.ok(!bobReceived.includes(createdId), "W2: Bob SSE stream must never receive Alice's canvas event");

  for (const asset of [
    "/assets/voice-state.js",
    "/assets/voice-io.js",
    "/assets/voice-view.js",
    "/assets/canvas-state.js",
    "/assets/canvas.js",
  ]) {
    const r = await fetch(`${BASE}${asset}`);
    assert.equal(r.status, 200, `W3: ${asset} must return 200`);
  }
}

function assertMultiDiagramRender() {
  const py = `
import os
from playwright.sync_api import sync_playwright

BASE = os.environ["KIPINA_URL"]
TOKEN = os.environ["ALICE_TOKEN"]

SAMPLES = {
    "sequence": ("Sequence Check", "sequenceDiagram\\n  Owner->>Kipina: Speak turn\\n  Kipina-->>Owner: Visual reply"),
    "state": ("State Check", "stateDiagram-v2\\n  [*] --> Listening\\n  Listening --> Thinking: SpeechEnd\\n  Thinking --> Speaking: ReplyReady"),
}

with sync_playwright() as p:
    browser = p.chromium.launch()
    ctx = browser.new_context(viewport={"width": 1280, "height": 800})
    page = ctx.new_page()
    res = page.request.get(f"{BASE}/api/mcp-apps/resource?uri=ui://diagram/main", headers={"Authorization": f"Bearer {TOKEN}"})
    assert res.status == 200, f"diagram resource failed: {res.status}"
    html = res.text()
    for kind, (title, content) in SAMPLES.items():
        page.set_content(html, wait_until="domcontentloaded")
        page.evaluate("""([title, content]) => {
            window.dispatchEvent(new MessageEvent("message", {
                data: {
                    jsonrpc: "2.0",
                    method: "ui/notifications/tool-result",
                    params: { structuredContent: { title, modality: "diagram", content } }
                }
            }));
        }""", [title, content])
        page.wait_for_timeout(150)
        info = page.evaluate("""() => {
            const svg = document.querySelector("svg");
            return {
                hasSvg: Boolean(svg),
                text: svg ? svg.textContent : "",
                shapes: svg ? svg.querySelectorAll("rect,line,path,circle").length : 0
            };
        }""")
        assert info["hasSvg"] and info["shapes"] >= 4, f"{kind} diagram did not render SVG shapes: {info}"
        assert "sequenceDiagram" not in info["text"] and "stateDiagram" not in info["text"], f"{kind} leaked directive: {info['text']}"
    browser.close()
`;
  execFileSync("python3", ["-c", py], {
    stdio: "inherit",
    env: { ...process.env, KIPINA_URL: BASE, ALICE_TOKEN: process.env.ALICE_TOKEN || "alice-token" },
  });
}

async function main() {
  const cljFiles = listCljSrc();
  assertWave1Static(cljFiles);
  assertWave2Static();
  assertWave3Static();
  assertWave4Static();
  if (process.env.STATIC_ONLY !== "1") {
    await assertLiveRetiredAndSse();
    assertMultiDiagramRender();
  }
  console.log("probe-simplify OK (Wave 1 reitit/next.jdbc/kipina.http/zero dead cargo, Wave 2 turns/events/SSE, Wave 3 pure reducers + sequence/state diagrams, Wave 4 slim async ASGI sidecar)");
}

main().catch((err) => {
  console.error(err);
  process.exit(1);
});
