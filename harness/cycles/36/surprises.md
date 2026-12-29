# Kipinä Cycle 36 — Black-Box Grader Observations & Surprises

## Summary
- **Overall Result:** **40 / 40 PASS** across all active Slice 01–05 checklist items (`01-001..01-012`, `02-001..02-013`, `03-001..03-004`, `04-008`, `04-009`, `05-001..05-009`).
- **Automated Suites Executed inside `/tmp/kipina-cycle-36/grade/`:**
  - `./impl/test.sh`: **33 tests, 534 assertions, 0 failures, 0 errors** (including `kipina.core-test`, `kipina.canvas-test`, `kipina.agent-test`, `kipina.mattermost-test`, and `kipina.whatsapp-test`).
  - `python3 -m unittest discover -s sidecar -p 'test_*.py'`: **19 tests, 0 failures**.
  - `go -C sidecar/whatsapp test -v ./...`: **2 tests, 0 failures** (`TestSidecarAuthStatusAndSend`, `TestForwardInboundSignsHMAC`).
  - **All 9 active black-box harness probes passed with exit code 0:**
    1. `node harness/probe-slice01.mjs /tmp/kipina-cycle-36/grade` — OK
    2. `node harness/probe-slice02.mjs /tmp/kipina-cycle-36/grade` — OK
    3. `node harness/probe-slice03.mjs /tmp/kipina-cycle-36/grade` — OK
    4. `node harness/probe-slice05.mjs /tmp/kipina-cycle-36/grade` — OK
    5. `node harness/probe-pi-agent.mjs` — OK (`@item-02-013`)
    6. `node harness/probe-mattermost.mjs` — OK (`@item-04-008 + ADR-011`)
    7. `node harness/probe-whatsapp.mjs` — OK (`@item-04-009 + ADR-019`)
    8. `node harness/probe-visual-mcp.mjs` — OK (`@item-05-007`)
    9. `node harness/probe-ux-golden.mjs` (fresh empty DB + `pipecat-sim.mjs`) — OK (`@item-05-007 live sync + @item-05-008 + @item-05-009`)
  - **83 live HTTP/WebSocket/UI refusal scenarios** verified across Slices 01–05 (including 13 new `@item-04-009` WhatsApp bridge refusals) and recorded in `/tmp/kipina-cycle-36/blind-handoff/refusals.json` with zero source code or secret leaks.

## Notable Observations & Surprises

1. **WhatsApp <-> Mattermost Bridge & SIGKILL Durability (`@item-04-009`, ADR-019):**
   - Verified `probe-whatsapp.mjs` end-to-end against live Kipinä Core + `whatsapp-sim.mjs` + `mattermost-sim.mjs`:
     - Unauthenticated requests to `/api/bridge/whatsapp/status`, `/routes`, `/drafts`, `/send`, and `/action` all fail closed with HTTP `401` and never leak `KIPINA_WHATSAPP_BRIDGE_SECRET`.
     - Unsigned and bad-HMAC `POST /api/bridge/whatsapp/inbound` payloads are rejected with HTTP `401`.
     - Non-allowlisted inbound JIDs are silently dropped (`200 {"action":"dropped"}`) with zero Mattermost posts, while allowlisted `inbound: true` messages forward to their mapped Mattermost channel.
     - Non-allowlisted outbound JIDs are refused with HTTP `403` and zero sidecar delivery; `approval_required` routes persist a `pending` draft (`202 pending_approval`) and post an interactive Mattermost approval card; `send` delivers once, updates the Mattermost post in place, and refuses replay with HTTP `409`; `cancel` marks `cancelled` with zero sidecar calls; `direct` routes deliver immediately and fail closed with HTTP `503` when the sidecar is disconnected.
     - **SIGKILL Durability Check:** Created a new `approval_required` route (`358405556677@s.whatsapp.net`) and pending outbound draft (`"Durable draft before SIGKILL"`), killed Kipinä Core's process group with `SIGKILL` (`kill -9`), and restarted Core against the same SQLite DB. Both the route and the `pending` draft survived intact; approving the surviving draft post-restart delivered once (`status: "sent"`) and replaying `send` returned `409`.

2. **First-Boot `.cpcache` Warmup vs Parallel JVM Probes:**
   - Launching `probe-slice01..03` concurrently while `./impl/test.sh` was warming Clojure's `.cpcache` for the first time inside `/tmp/kipina-cycle-36/grade/impl/` caused the initial 15s `/health` check in `probe-slice01..03` to time out. Once `.cpcache` was populated and probes ran sequentially, all 4 standalone slice probes passed cleanly on first attempt.

3. **Playwright Visual & Theme Sync Verification (`@item-05-006`, `@item-05-008`, `@item-05-009`):**
   - Verified Dark -> Light live `ui/notifications/host-context-changed` sync inside `#voiceMcpHost` opaque-origin iframe (`origin: "null"`), `ArrowRight` slide navigation in `/canvas`, and `#editVisualModal` blank-edit `400` UI alert (`Provide nonempty canvas content to save a new version.`).
   - Visual inspection of `/tmp/kipina-cycle-36/shots/c36_voice_light_desktop.png` and `/tmp/kipina-cycle-36/shots/c36_canvas_library_desktop.png` confirms clean AWP Light/Dark rendering, zero `#liveExchange` clutter, single-tier bottom Voice dock above the 800px fold, and full-screen Visuals library layout without Domain events or raw ID input clutter.
