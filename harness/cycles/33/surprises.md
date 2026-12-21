# Kipinä Cycle 33 Black-Box Grading Observations & Surprises

- **Test Suite & Sidecar Baseline:**
  - `./impl/test.sh`: Passed (`Ran 27 tests containing 441 assertions. 0 failures, 0 errors.`).
  - `python3 -m unittest discover -s sidecar -p 'test_*.py'`: Passed (`Ran 19 tests in 17.245s. OK`).

- **Harness Probe Results (All 8 Probes Executed):**
  1. `probe-slice01.mjs`: **PASS** (`probe-slice01 OK`)
  2. `probe-slice02.mjs`: **PASS** (`probe-slice02 OK`)
  3. `probe-slice03.mjs`: **PASS** (`probe-slice03 OK`)
  4. `probe-slice04.mjs`: **FAIL (exit 1)** — `AssertionError [ERR_ASSERTION]: 04-ui: GET / missing /briefing link`.
     - Follow-up black-box checks revealed why: Slice 04 items `@item-04-001` through `@item-04-007` (and `bin/kipina-pull-raw`) are not present in this candidate cut (only `@item-04-008` Mattermost bridge is in the 39-item Cycle 33 checklist). Specifically:
       - `GET /briefing` -> `404 {"error":"Not found"}`
       - `GET /api/briefing` -> `404 {"error":"Not found"}`
       - `GET /api/events` -> `404 {"error":"Not found"}`
       - `POST /api/knowledge/:id/supersede` -> `404 {"error":"Not found"}`
       - `POST /api/knowledge/:id/attributions` -> `404 {"error":"Not found"}`
       - `GET /api/knowledge/export?format=jsonld` / `nquads` -> `404 {"error":"Knowledge note was not found for this owner."}`
       - `GET /api/raw/export?topic=...` -> `404 {"error":"Not found"}`
       - `/knowledge` HTML omits `supersedeNote`, `attributeNoteSource`, `exportKnowledge`, and `/briefing`.
       - `bin/kipina-pull-raw` is absent from both `candidate.tar.gz` and `/tmp/kipina-cycle-33/grade/`.
  5. `probe-slice05.mjs`: **PASS** (`probe-slice05 OK`)
  6. `probe-pi-agent.mjs`: **PASS** (`probe-pi-agent OK (@item-02-013)`)
  7. `probe-mattermost.mjs`: **PASS** (`probe-mattermost OK (@item-04-008 + ADR-011)`)
  8. `probe-visual-mcp.mjs`: **PASS** (`probe-visual-mcp OK (@item-05-007)`)
  9. `probe-ux-golden.mjs` (with `KIPINA_VOICE_SIDECAR_URL` wired to `pipecat-sim.mjs`): **PASS** (`probe-ux-golden OK (@item-05-008 + @item-05-009)`)

- **Hardening Probe (`harness/probes/run-probes.py`) Observations:**
  - `property-based` (32-thread race + 12-thread multi-owner): **PASS**
  - `chaos` (3x `SIGKILL`, `PRAGMA integrity_check=ok`, 0/3 notes lost): **PASS**
  - `workload-health`: **PASS**
  - `network-isolation` flagged `paired-spoof X-Owner`: pairing a valid `Authorization: Bearer alice-token` with `X-Owner: bob` returned HTTP `200` (authenticated as `alice`, ignoring `X-Owner` without escalating to `bob`) instead of `401`. Note that `@item-01-009` in `docs/plan/01-owner-session-task-core/spec.feature` specifies requests arriving with *only* spoofed caller-supplied headers (`X-Owner: alice` alone returned `401`).
  - `fuzz` flagged `broken-json -> 500`: malformed JSON payloads (e.g. `"{broken"`, `""`, `"null"`) on `POST /api/knowledge` returned HTTP `500` instead of `400`.
  - `restore-verification` reported `0 events` because `GET /api/events` and `GET /api/briefing` return `404` in this cut.
  - `load` reported `50/200` errors under burst concurrency (210.1 req/s, p50=43.1ms, p95=82.2ms, p99=112.1ms).

- **UI / Playwright Observations (`/` and `/canvas`):**
  - **Voice screen (`/`):** Matches AWP v2 golden cleanly across `1280x800` and `390x844` in Light & Dark themes (`0px` overflow, `0` `getUserMedia` calls on load, single `Start voice` button when idle, live `Start voice` -> `Mute` (`MUTED`, `"Microphone muted"`) -> `Unmute` -> `Stop voice` transitions over Pipecat WS stream, borderless MCP App interior).
  - **Canvas Visuals Library (`/canvas`):** Clean `Visuals library` gallery with single `VISUALS` count card, `+ New visual`, modality filter pills (`All`, `Diagrams`, `Slides`, `Canvas`, `Audio`), live search, clickable cards, borderless opaque-origin MCP App viewer (`sandbox="allow-scripts"`, `window.origin === "null"`), Light/Dark theme sync (`ui/notifications/host-context-changed`), `<dialog>` modals (`Edit`, `Promote to Knowledge`, `+ New visual`), collapsible `Version history` (`v1`, `v2`), all 4 WebMCP forms, and `0px` overflow on desktop and mobile.
  - **5-node `flowchart LR` wrapping:** On a 1280px viewport, a 5-node `flowchart LR` lays out 4 nodes horizontally (`x=150, 348, 546, 744` at `y=40`) and wraps the 5th node cleanly onto row 2 (`x=150, y=146`) to avoid horizontal clipping.
  - **Slides keyboard navigation:** `ArrowRight` inside `ui://slides/main` requires focus inside the iframe (clicking the iframe body first then pressing `ArrowRight` advances cleanly from slide 1 to slide 2 with embedded Mermaid SVG rendered).
  - **No `probe-ux-golden.mjs` DB interference:** Note that `probe-ux-golden.mjs` must run against a fresh empty SQLite DB (it asserts `slides` filter count == 1 after seeding 1 slide deck).
