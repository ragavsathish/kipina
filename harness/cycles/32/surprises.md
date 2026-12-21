# Kipinä Cycle 32 Black-Box Grading Surprises & Environment Notes

## 1. Unit Tests, Sidecar Tests & Sequential Slice Probes Passed
- `cd /tmp/kipina-cycle-32/grade-app/impl && ./test.sh` **PASSED** (`exit 0`): `Ran 27 tests containing 441 assertions. 0 failures, 0 errors.`
  - Note: `clojure -M -e` waits ~60s after printing the test summary before exiting because `test.sh` does not call `(shutdown-agents)` / `(System/exit 0)` on success.
- `PYTHONDONTWRITEBYTECODE=1 python3 -m unittest discover -s /tmp/kipina-cycle-32/grade-app/sidecar -p 'test_*.py'` **PASSED** (`exit 0`): `Ran 19 tests in 17.226s OK`.
- Sequential slice probes from `/tmp/kipina-cycle-32/grade-app/` all **PASSED** (`exit 0`):
  - `harness/probe-slice01.mjs`
  - `harness/probe-slice02.mjs`
  - `harness/probe-slice03.mjs`
  - `harness/probe-slice05.mjs`

## 2. Live Simulator Probes (`pi-agent-sim.mjs` + `mattermost-sim.mjs` + `pipecat-sim.mjs`)
- On a **fresh empty DB (zero canvases)**, `harness/probe-ux-golden.mjs` **PASSED** (`exit 0`, `"probe-ux-golden OK (@item-05-008)"`).
- `harness/probe-pi-agent.mjs` **PASSED** (`exit 0`, `"probe-pi-agent OK (@item-02-013)"`).
- `harness/probe-mattermost.mjs` **PASSED** (`exit 0`, `"probe-mattermost OK (@item-04-008 + ADR-011)"`).
- `harness/probe-visual-mcp.mjs` **PASSED** (`exit 0`, `"probe-visual-mcp OK (@item-05-007)"`).

## 3. Playwright Visual Golden (`@item-05-008`), Idle Persistence, Prose Diagrams & MCP Apps (`@item-05-006`, `@item-05-007`)
- **Clean idle `/` load EVEN AFTER saved canvases exist in SQLite** (tested across `1280x800` and `390x844` in both **Light** and **Dark** themes after saving `"It sounds like your message got cut off. Go ahead—what are you working on?"`):
  - `/` always opened cleanly on the borderless AWP idle flow (`Voice -> Kipinä -> Waiting for response`) with `data-idle="true"`, `.box` border `"none"`, `.util-bar` and `.source-toggle` hidden, `#voiceActivity` hidden, and `#inputFilterSelect` / `#filterReadinessBadge` inside `<details id="diagnosticsDrawer">`.
  - Neutral AWP SVG node styling verified in both themes (`rgb(238, 242, 244)` / `rgb(130, 145, 155)` in Light; `rgb(21, 27, 32)` / `rgb(70, 83, 93)` in Dark; `strokeWidth: "1.2px"`, `rx: "4"`, connector `strokeWidth: "1.5px"`).
  - Above-the-fold fit & header rhythm verified: `0px` horizontal overflow, `0` clipped nav controls, strictly 4 nav links (`Voice`, `Canvas`, `Knowledge`, `Chat`), zero `Workspace` tab or `workspace.js`, `0` `getUserMedia` calls on load, `hdrH = 65px` desktop (`<= 68px`), `dockBottom = 777px` desktop (`<= 800px`).
- **`Last visual` (`#restoreLastVisualBtn`) & `Reset` (`#resetVisualBtn`) toggle + non-truncating prose diagram**:
  - With saved canvases present, `#restoreLastVisualBtn` (`Last visual`) appeared in the canvas header corner (`#resetVisualBtn` hidden).
  - Clicking `#restoreLastVisualBtn` mounted the saved plain-text prose diagram borderlessly (`boxBorder === "none"`, `gapTop = 10.0px` on `1280x800` and `6.0px` on `390x844`, well under `64px`), showed compact `.util-bar` + collapsed `.source-toggle`, unhid `#resetVisualBtn` (`Reset`), and rendered the entire sentence across 3 `<tspan>` lines (`"It sounds like your message got"`, `"cut off. Go ahead—what are you"`, `"working on?"`) with zero `...`/`…` truncation and `0px` horizontal overflow.
  - Clicking `#resetVisualBtn` cleanly returned `/` to the idle AWP flow (`Waiting for response`, `data-idle="true"`, `.util-bar` hidden, `#resetVisualBtn` hidden, `#restoreLastVisualBtn` visible).
- **Active voice turns, Slides 16:9, Theme Sync & JSON-RPC `-32601`**:
  - Clicking `Start voice` (`#mic`) unhid `#voiceActivity`, and clicking `#stopVoiceBtn` hid it again.
  - Submitting active voice turns in a voice session caused Pi auto-presentation (`diagram` and `slides`) to mount immediately onto `#voiceMcpHost` (`boxBorder === "none"`, `gapTop = 10px`) and unhide `#resetVisualBtn`.
  - Host Light/Dark theme toggle synced `data-theme` into the opaque-origin (`window.origin === "null"`, `sandbox="allow-scripts"`) MCP App iframe via `ui/notifications/host-context-changed`.
  - On `/canvas`: 16:9 Slides rendered `<h1>`, `<ul><li>`, `<code>`, `<strong>`, embedded Mermaid `<svg>`, and navigated cleanly on `ArrowRight` / `ArrowLeft` when focused; 5-node `flowchart TD` spread vertically (`dy = 448`, edge label `16kHz` rendered cleanly in pill without counting as a node box) vs `flowchart LR` (`dx = 396`, `dy = 0`); `saveCanvasEdit` advanced canvas version to `v2`; undeclared `tools/call` `execShell` returned JSON-RPC `-32601` (`"Tool not declared or permitted: execShell"`).
  - `/canvas`, `/knowledge`, and `/voice` all had `0px` horizontal overflow across `1280x800`, `768x1024`, and `390x844`.

## 4. Refusal Samples & Process Cleanup
- Captured `29` verbatim refusal payloads across Slices 01, 02, 03, `04-008`, and 05 in `/tmp/kipina-cycle-32/blind-handoff/refusals.json`.
- Confirmed zero remaining background simulator or candidate server processes and removed temporary `/tmp/kipina-c32-live` directory after grading.
