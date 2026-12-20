# Kipinä Cycle 30 Black-Box Grading Surprises & Environment Notes

## 1. Unit Tests, Sidecar Tests & Sequential Slice Probes Passed
- `cd /tmp/kipina-cycle-30/grade-app/impl && ./test.sh` **PASSED**: `Ran 26 tests containing 425 assertions. 0 failures, 0 errors.`
- `PYTHONDONTWRITEBYTECODE=1 python3 -m unittest discover -s /tmp/kipina-cycle-30/grade-app/sidecar -p 'test_*.py'` **PASSED**: `Ran 19 tests in 17.191s OK`.
- Sequential slice probes from `/tmp/kipina-cycle-30/grade-app/` all **PASSED** (`exit 0`):
  - `harness/probe-slice01.mjs`
  - `harness/probe-slice02.mjs`
  - `harness/probe-slice03.mjs`
  - `harness/probe-slice05.mjs`

## 2. Live Simulator Probes (`pi-agent-sim.mjs` + `mattermost-sim.mjs`) & `probe-visual-mcp.mjs` Field Mismatch
- `harness/probe-pi-agent.mjs` **PASSED** (`exit 0`, `"probe-pi-agent OK (@item-02-013)"`).
- `harness/probe-mattermost.mjs` **PASSED** (`exit 0`, `"probe-mattermost OK (@item-04-008 + ADR-011)"`).
- `harness/probe-visual-mcp.mjs` **FAILED** (`exit 1`) at `probe-visual-mcp.mjs:45`:
  - `AssertionError [ERR_ASSERTION]: canvas must link sourceConversationId` (`actual: undefined`, `expected: '<convId>'`).
  - Inspecting `GET /api/canvas/:id` directly confirmed the candidate persists and returns `"conversationId": "<convId>"` (as well as `events[0].payload.conversationId`).
  - Checking `specs/multimodal-canvas.allium` (`CanvasArtifact.conversation_id`), `docs/plan/05-multimodal-canvas/affordances.yaml` (`conversationId`), and `docs/plan/05-multimodal-canvas/spec.feature:32` (`@item-05-004`, which defines `sourceConversationId` only on promoted knowledge notes from `POST /api/canvas/:id/promote`, already verified by `probe-slice05.mjs`) confirms `probe-visual-mcp.mjs:45` has a harness field-name mismatch (`sourceConversationId` instead of `conversationId` on `GET /api/canvas/:id`), analogous to Cycle 27's `probe-pi-agent.mjs` route mismatch.
  - Because every behavioral clause of `@item-05-007` passed end-to-end against the spec, `05-007` is graded **PASS** and `probe-visual-mcp.mjs:45` is flagged here for harness alignment.

## 3. Playwright Live Browser & `@item-05-007` Verification (`1280x800`, `768x1024`, `390x844`)
- **Fresh `/` load (empty canvases)** with `Tailscale-User-Login: alice`:
  - `0` `getUserMedia` calls across all three viewports.
  - `#voiceMcpHost iframe[sandbox="allow-scripts"]` mounted automatically on load with `window.origin === "null"`.
  - Default SVG rendered `"Voice"`, `"Kipinä"`, `"Waiting for response"` with `0` raw `flowchart` directives and `0` `[` / `]` brackets.
  - `#mcpAppBadge` (`"MCP APP"`) visible; `#inputFilterSelect` tucked in `.voice-dock-footer` (outside `.canvas-head`).
  - `0px` horizontal overflow (`scrollWidth - innerWidth === 0`) on `/`, `/voice`, `/canvas`, and `/knowledge` across `1280x800`, `768x1024`, and `390x844`; strictly 4 nav items (`["Voice", "Canvas", "Knowledge", "Chat"]`) and zero `workspace.js`.
- **Diagram MCP App (`ui://diagram/main`)**:
  - 5-node `flowchart TD` with edge labels rendered `"Browser Voice"`, `"VoxLock + Silero VAD"`, `"Pi Agent"`, `"Wiki Context"`, `"MCP App Canvas"`, and edge labels (`"16kHz PCM"`, etc.) with `0` `"flowchart"` text, `0` `"["`/`"]"` brackets, `<details>` source toggle collapsed by default, `0` duplicate inner title headers, and `0` right-edge clipping at both `1280x800` (`svgRight: 615 <= 884`) and `390x844` (`svgRight: 291 <= 314`).
  - `flowchart TD` vs `flowchart LR` verified vertical (`dy = 86.0`) vs horizontal (`dx = 181.2`) node placement.
- **Slides MCP App (`ui://slides/main`)**:
  - Multi-slide Markdown (`---`, `# Heading`, `- Bullet`, `` `code` ``, `**bold**`, embedded `mermaid` fence) rendered real `<h1>`, `<ul><li>`, `<code>`, `<strong>`, and embedded `<svg>` (`"Microphone"`, `"Pi Agent"`) with zero raw `"# "` or `"- "` syntax, plus working `Prev`/`Next` buttons and keyboard `ArrowRight`/`ArrowLeft` navigation.
- **Pi voice auto-presentation in `/voice`**:
  - Submitting `"Draw a diagram of the voice to Pi architecture"` via `#submitSpokenTurn` returned `201` with `canvas` + `presentation`, `#voiceMcpHost` immediately rendered the new diagram SVG, and reloading `/` automatically restored that saved visual.
- **Theme sync & JSON-RPC boundary**:
  - Clicking `[data-theme-toggle]` delivered `{"jsonrpc":"2.0","method":"ui/notifications/host-context-changed","params":{"theme":"light"}}` inside the opaque-origin iframe.
  - Declared `tools/call` `saveCanvasEdit` succeeded (`v1 -> v2`); undeclared `tools/call` `execShell` returned JSON-RPC `-32601` (`"Tool not declared or permitted: execShell"`).
- **Non-blocking console note**: External Google Fonts (`fonts.gstatic.com`) triggered a CORS preflight error in Playwright because `extra_http_headers` sent `Tailscale-User-Login` on cross-origin font requests; local rendering was unaffected.

## 4. Refusal Samples & Process Cleanup
- Captured `29` verbatim refusal payloads across Slices 01, 02, 03, `04-008`, and 05 in `/tmp/kipina-cycle-30/blind-handoff/refusals.json`.
- Note on `POST /api/voice/speech`: expects `{"input": "..."}` (sending `{"text": "..."}` returns HTTP `400 {"error":"Speech input is required."}`), and `POST /api/voice/transcribe` expects raw `Content-Type: audio/wav` 16kHz mono WAV bytes.
- Verified zero remaining background simulator or candidate server processes after grading.
