# Kipinä Cycle 25 — Black-Box Grader Observations & Surprises

1. **All 34 checklist items passed** across sequential controller probes (`probe-slice01.mjs`, `probe-slice02.mjs`, `probe-slice03.mjs`, `probe-slice05.mjs`), `python3 -m unittest discover -s sidecar -v` (19/19 tests in 17.167s), independent HTTP/WebSocket/SIGKILL checks, and headless Chromium Playwright verification.

2. **Working directory assumption for relative `KIPINA_ACP_CMD` paths (`item-01-010`, `item-01-011`, `item-01-012`):**
   - `impl/start.sh` executes the JVM inside `impl/` (consistent with `WORKDIR /app/impl` in `Dockerfile`), so setting `KIPINA_ACP_CMD="node harness/simulators/acp-sim.mjs"` (relative to the repository root) fails at spawn with `{"error":"Stream closed"}`.
   - Using an absolute path (`node /tmp/kipina-cycle-25/grading-room/harness/simulators/acp-sim.mjs`) runs the full JSON-RPC 2.0 `initialize` -> `session/new` -> `session/prompt` -> `session/update` tool trace flow, mid-flight `SIGKILL` resume without duplicate `accepted`/`running` phases, and immediate process-tree termination on `POST /api/tasks/:id/cancel` with zero orphan `acp-sim.mjs` processes.

3. **`GET /api/knowledge` omits `sourceCanvasId` on promoted note summaries (`item-05-004`):**
   - `POST /api/canvas/:id/promote` returns both `sourceCanvasId` and `sourceConversationId` in its `201` response payload (and `tools/call` `promoteCanvasInsight` returns the same `structuredContent`).
   - Subsequent `GET /api/knowledge` returns the persisted proposed note with `conversationId`, `topics: ["diagram", "canvas"]`, `title`, `summary`, and `status: "proposed"`, but does not include `sourceCanvasId` in the list serialization.

4. **Text-only voice turns record `null` audio filter metrics in diagnostics (`item-02-011`):**
   - Sessions that complete audio streaming via `GET /api/voice/stream` record concrete numeric filter metrics (e.g., `latencyMs: 4.2`, `suppressionDb: 6.5`, `droppedChunks: 0`).
   - Sessions that only submit typed/simulated text transcripts via `POST /api/voice/:id/turns` record `latencyMs: null` and `suppressionDb: null` on stop, while still respecting the 5-session newest-first per-owner eviction cap.

5. **Duplicate `ui/notifications/tool-input` + `ui/notifications/tool-result` delivery on `/canvas` selection (`item-05-006`):**
   - When selecting a canvas artifact on `/canvas`, the iframe received `ui/notifications/tool-input` and `ui/notifications/tool-result` twice during initial mount/selection synchronization, though rendering, `ui/initialize` (`protocolVersion: "2025-06-18"`), theme sync (`ui/notifications/host-context-changed`), and gated `tools/call` (`saveCanvasEdit`, `promoteCanvasInsight`, `-32601` refusal on `execShell`) all functioned cleanly.

6. **`/voice` clean idle stage & responsive layout (`item-02-008`, `item-02-012`):**
   - On `/voice`, manual session/WebMCP forms are cleanly tucked behind the collapsible `Manual session & WebMCP voice tools` `<details>` drawer so the idle stage remains minimal (`READY` pill, `VOXLOCK · READY` selector, `Audio stays on this machine`, `Start voice`, `Stop voice`, `#voiceActivity` meter).
   - Across all 12 `(viewport x route)` checks (`390x844`, `768x1024`, `1280x800` × `/`, `/voice`, `/knowledge`, `/canvas`), Playwright measured `0px` horizontal overflow, `1` nav row, `0` clipped nav items, and `0` console/page errors (`56px` mobile header at `390x844`, `64px` header at `768x1024` and `1280x800`).
