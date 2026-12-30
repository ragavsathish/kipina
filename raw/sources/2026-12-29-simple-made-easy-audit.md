# Source Record — Rich Hickey *Simple Made Easy* Audit of Kipinä (2026-12-29)

- **Source talk:** Rich Hickey, *Simple Made Easy* (Strange Loop, Sept 2011) — transcript at `https://github.com/matthiasn/talk-transcripts/blob/master/Hickey_Rich/SimpleMadeEasy.md`
- **Audited baseline:** `ragavsathish/kipina` `main` @ `0f51cf73b0a3d36e3a5dc8588edbb74dd50d76bd` (Cycle 35 promoted in `impl/`, Cycle 36 WhatsApp bridge filed & awaiting promotion)
- **Baseline footprint:** `11,621` app LOC (`impl/src` 2,272, `impl/resources/public` 4,475, `impl/resources/mcp-apps` 1,247, `sidecar/*.py` 2,489, `sidecar/pi_agent_bridge.mjs` 379, `sidecar/whatsapp/*.go` 544) + `538` LOC Cycle 36 (`whatsapp*.clj`) + `4,668` LOC `harness/`

## Core Principles Applied
1. **Simple (*sim-plex*) vs. Easy (*adjacent*):** Simplicity means unentangled / one braid (objective); easiness means nearby or familiar (subjective). Evaluate running **artifacts**, not authoring convenience.
2. **Guardrails do not yield simplicity:** Passing `40/40` probes and CodeScene `10.00 / 10.00` did not prevent structural complecting across modules.
3. **De-complect Who, What, When, Where, Why, and How:** Prefer immutable values, pure functions, plain data, declarative routing/policies, queues/event streams over direct synchronous coupling, and minimal honest runtimes.

## Baseline Complections Identified (10 Findings → 4 Waves)
1. **Imperative mutable-state frontend (`voice.js` 979 LOC / 18 `let` vars, `canvas.js` 529 LOC / 9 `let` vars):** Braids state, time, DOM handles, WebSockets, PCM audio, TTS echo guard, `1500ms` polling, SVG fallback, and WebMCP forms in one closure.
2. **Unused `impl/deps.edn` libraries + hand-rolled infrastructure:** `metosin/reitit-ring`, `com.github.seancorfield/next.jdbc`, and `hiccup/hiccup` (3 of 7 deps) are 0% required, while `server.clj` hand-rolls a 223-LOC `or`/`cond` router, `db.clj` serializes all reads/writes through `(locking c)` on a global `defonce conn` atom, and `ui.clj`/`auth.clj` `slurp` files from disk on every request.
3. **Direct "When/Where" braiding in orchestrators:** `voice.clj` and `knowledge.clj` import and call `mattermost.clj` directly; `voice.clj` and `mattermost_routes.clj` duplicate turn execution and `maybe-create-presentation-canvas!`.
4. **Per-request `HttpClient` allocation & 3–5× copy-pasted HTTP plumbing:** 6 namespaces call `(HttpClient/newBuilder)` per request; `header-ci`, `json-response`, `parse-json-map`, and `query-param` are duplicated 3–5 times.
5. **Dead cargo:** Unused `oxigraph` Compose service (`--profile kg`, 0 refs in `impl/src`), fake WebRTC `/api/voice/offer` SDP echo + `offer_token`/`tokens` atom + `GET /voice/deck-widget.js`, `"Slow"` `Thread/sleep 1000` test hack in `tasks.clj`, 5-line `*_ui.clj` wrappers, stale Cycle 19 `Dockerfile`, and unused `pipecat-ai[openai,runner,webrtc]` pip extras.
6. **Hand-rolled 231-LOC RFC 6455 WebSocket server (`sidecar/ws_proto.py`):** Bolted onto `ThreadingHTTPServer` with a manual `asyncio` bridge while claiming `"transport": "SmallWebRTCTransport"`.
7. **Hand-rolled regex Mermaid parser (`diagram.js` 470 LOC):** Silently ignores `sequenceDiagram` and `stateDiagram-v2` and braids parsing, layout, and SVG DOM emission.
8. **`1500ms` canvas polling in `voice.js`:** ~2,400 requests/hour per open tab instead of pushing owner-isolated Server-Sent Events (`GET /api/events`).
9. **Scattered auth/policy conditionals across 5 namespaces:** Instead of declarative route-level auth policy metadata enforced in one middleware.
10. **Operator directive (2026-12-29):** Execute all 4 simplification waves via Löyly spec-first workflow before mutating `impl/`.
