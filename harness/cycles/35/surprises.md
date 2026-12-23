# Kipinä Cycle 35 — Black-Box Grader Observations & Surprises

## Summary
- **Overall Result:** **39 / 39 PASS** across all active Slice 01–05 checklist items (`01-001..01-012`, `02-001..02-013`, `03-001..03-004`, `04-008`, `05-001..05-009`).
- **Automated Suites Executed inside `/tmp/kipina-cycle-35/grade/`:**
  - `./impl/test.sh`: **29 tests, 459 assertions, 0 failures, 0 errors** (including `kipina.core-test`, `kipina.canvas-test`, `kipina.agent-test`, and `kipina.mattermost-test`).
  - `python3 -m unittest discover -s sidecar -p 'test_*.py' -v`: **19 tests, 0 failures**.
  - **All 8 active black-box harness probes passed with exit code 0:**
    1. `node harness/probe-slice01.mjs /tmp/kipina-cycle-35/grade` — OK
    2. `node harness/probe-slice02.mjs /tmp/kipina-cycle-35/grade` — OK
    3. `node harness/probe-slice03.mjs /tmp/kipina-cycle-35/grade` — OK
    4. `node harness/probe-slice05.mjs /tmp/kipina-cycle-35/grade` — OK
    5. `node harness/probe-pi-agent.mjs` — OK (`@item-02-013`)
    6. `node harness/probe-mattermost.mjs` — OK (`@item-04-008 + ADR-011`)
    7. `node harness/probe-visual-mcp.mjs` — OK (`@item-05-007`)
    8. `node harness/probe-ux-golden.mjs` (fresh empty DB + `pipecat-sim.mjs`) — OK (`@item-05-007 live sync + @item-05-008 + @item-05-009`)
  - **70 HTTP/WebSocket/UI refusal scenarios** verified across Slices 01–05 (including unauth/invalid Mattermost webhook token and trigger-only blank form refusal) and recorded in `/tmp/kipina-cycle-35/blind-handoff/refusals.json`.

## Notable Observations & Surprises

1. **Live Chat-to-Voice Canvas Sync (`@item-04-008` + `@item-05-007`):**
   - Verified end-to-end with Playwright on `1280×800` Dark (`/`) while `pi-agent-sim.mjs`, `mattermost-sim.mjs`, and `pipecat-sim.mjs` were connected:
     - `/` opened cleanly on the idle AWP `Voice -> Kipinä -> Waiting for response` diagram inside the sandboxed `#voiceMcpHost` iframe.
     - Posting an `application/x-www-form-urlencoded` Mattermost webhook (`trigger_word=kipina:`, `text=kipina: Draw a diagram...`) persisted a `diagram` canvas via Pi and automatically synced it onto the open `/` `#voiceMcpHost` iframe within ~1 second without reloading the page.
     - Visual inspection of `/tmp/kipina-cycle-35/shots/c35_live_chat_sync_desktop.png` confirms borderless AWP-styled Mermaid rendering (`Browser Voice -> VoxLock Filter -> Pi Agent -> MCP App Canvas`), single-row header with strictly 4 nav links (`Voice`, `Canvas`, `Knowledge`, `Chat` — zero `Workspace` tab), compact bottom `v1 Connected` / `Promote insight` / collapsed `SOURCE` bar, `Reset` + `MCP APP` header labels, and the single-tier bottom Voice dock (`Start voice`) cleanly above the 800px fold.

2. **Transparent Borderless MCP App Theme Sync (`@item-05-006`):**
   - Inside `#voiceMcpHost`, the MCP App `<body>` intentionally keeps `background-color: rgba(0, 0, 0, 0)` so it sits borderlessly inside the outer `.live-canvas` gradient without a nested card box; toggling Dark → Light updates `html[data-theme]` and computed foreground/SVG styles inside the opaque-origin iframe via `ui/notifications/host-context-changed`.

3. **Keyboard Slides Navigation Requires Inner Iframe Focus (`@item-05-007`):**
   - In `ui://slides/main`, `ArrowLeft`/`ArrowRight` listeners operate cleanly once focus is inside the sandboxed iframe (e.g., after clicking `Next`/`Prev` or focusing the slide stage), rendering formatted HTML (`<h1>`, `<ul><li>`) with zero raw Markdown `#` or `-` leakage.

4. **Mattermost Form Webhook & Guardrail Behavior (`@item-04-008`):**
   - Delivering `application/x-www-form-urlencoded` with an invalid `token` returns HTTP `401` (`Unauthorized Mattermost bridge request.`), and delivering a trigger-only payload (`trigger_word=kipina:`, `text=kipina:   `) strips the trigger word and cleanly refuses with HTTP `400` (`Enter a nonempty message before sending.`).

5. **Proof Screenshot Verified:**
   - `/tmp/kipina-cycle-35/shots/c35_live_chat_sync_desktop.png` (1280×800 Dark) — visually inspected and verified clean.
