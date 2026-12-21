# Kipinä Cycle 31 Black-Box Grading Surprises & Environment Notes

## 1. Unit Tests, Sidecar Tests & Sequential Slice Probes Passed
- `cd /tmp/kipina-cycle-31/grade-app/impl && ./test.sh` **PASSED** (`exit 0`): `Ran 27 tests containing 434 assertions. 0 failures, 0 errors.`
- `PYTHONDONTWRITEBYTECODE=1 python3 -m unittest discover -s /tmp/kipina-cycle-31/grade-app/sidecar -p 'test_*.py'` **PASSED** (`exit 0`): `Ran 19 tests in 17.170s OK`.
- Sequential slice probes from `/tmp/kipina-cycle-31/grade-app/` all **PASSED** (`exit 0`):
  - `harness/probe-slice01.mjs`
  - `harness/probe-slice02.mjs`
  - `harness/probe-slice03.mjs`
  - `harness/probe-slice05.mjs`

## 2. Live Simulator Probes (`pi-agent-sim.mjs` + `mattermost-sim.mjs` + `pipecat-sim.mjs`)
- On a **fresh empty DB (zero canvases)**, `harness/probe-ux-golden.mjs` **PASSED** (`exit 0`, `"probe-ux-golden OK (@item-05-008)"`).
- `harness/probe-pi-agent.mjs` **PASSED** (`exit 0`, `"probe-pi-agent OK (@item-02-013)"`).
- `harness/probe-mattermost.mjs` **PASSED** (`exit 0`, `"probe-mattermost OK (@item-04-008 + ADR-011)"`).
- `harness/probe-visual-mcp.mjs` **PASSED** (`exit 0`, `"probe-visual-mcp OK (@item-05-007)"`). (Cycle 30's `sourceConversationId` vs `conversationId` field mismatch in `probe-visual-mcp.mjs:45` is resolved in Cycle 31.)

## 3. Playwright Visual Golden (`@item-05-008`), Theme Sync & Live Audio Checks
- **Fresh `/` load (empty canvases)** at `1280x800` & `390x844` in **both Light and Dark** themes:
  - `dock.bottom <= viewport.height` (`776 <= 800` on desktop, `832 <= 844` on mobile).
  - `0px` horizontal overflow (`scrollWidth - innerWidth === 0`) and `0` clipped header nav items across `1280x800` & `390x844` (strictly 4 nav links: `Voice`, `Canvas`, `Knowledge`, `Chat`; zero `Workspace` tab or `workspace.js`).
  - `0` `getUserMedia` calls on page load.
  - `#voiceActivity` hidden while idle.
  - `#inputFilterSelect` & `#filterReadinessBadge` located inside `<details id="diagnosticsDrawer">` (neither in `.voice-dock` nor in `.canvas-head`).
  - Idle MCP App inside `#voiceMcpHost iframe[sandbox="allow-scripts"]` (`window.origin === "null"`) has `data-idle="true"`, `.box` border `"none"`, `.util-bar` hidden, `.source-toggle` hidden, and centered default SVG (`"Voice -> Kipinä -> Waiting for response"`).
- **Voice Activity Toggle (`Start voice` / `Stop voice`)**:
  - Clicking `Start voice` in `.voice-dock` (with fake media stream flags) unhides `#voiceActivity` during active listening/streaming; clicking `#stopVoiceBtn` (`Stop voice`) hides `#voiceActivity` again.
- **Saved Diagram & 16:9 Slides MCP Apps**:
  - Saved 5-node `flowchart TD` diagram and 16:9 Markdown Slides deck both cleared `data-idle`, surfaced compact `.util-bar` (`v1`, `Promote insight`) & collapsed `.source-toggle`, and rendered with zero raw syntax (`flowchart`, `[`/`]`, `# `, `- `) and zero clipping at both `390x844` and `1280x800`.
  - `flowchart TD` (vertical spread `dy > 20`) vs `flowchart LR` (horizontal spread `dx > dy`) layout verified; Slides `Prev`/`Next` & `ArrowLeft`/`ArrowRight` navigation plus embedded Mermaid `<svg>` verified.
  - Theme toggle delivered `ui/notifications/host-context-changed`; JSON-RPC 2.0 `tools/call` `saveCanvasEdit` succeeded while undeclared `execShell` returned `-32601`.
  - Submitting `"Draw a diagram of the voice to Pi architecture"` in `/voice` updated `#voiceMcpHost` immediately and persisted across `/` reload.
  - `/voice`, `/canvas`, and `/knowledge` all had `0px` horizontal overflow across `1280x800`, `768x1024`, and `390x844`.
- **Voice Audio Filter, Diagnostics & Streaming (`@item-02-009`..`@item-02-012`)**:
  - `POST /api/voice/transcribe?inputFilter=rnnoise` returned 200 `provider: "parakeet"` with `filterMetrics`; unready `voxlock` returned 503 with `readyAlternatives: ["rnnoise"]`; stopped sidecar returned 503 with no Whisper fallback; `POST /api/voice/speech` returned RIFF WAV.
  - `GET /api/voice/diagnostics` bounded to 5 most recent entries for `alice` and empty for `bob`.
  - `WS /api/voice/stream` enforced 401/404/400 handshake refusals and emitted `ready` (`DiagnosticSileroVADAnalyzer` `stopSecs: 0.2`, `LocalSmartTurnAnalyzerV3`) and `vad` (`speaking`) events.

## 4. Refusal Samples & Process Cleanup
- Captured `29` verbatim refusal payloads across Slices 01, 02, 03, `04-008`, and 05 in `/tmp/kipina-cycle-31/blind-handoff/refusals.json`.
- Confirmed zero remaining background simulator or candidate server processes after grading.
