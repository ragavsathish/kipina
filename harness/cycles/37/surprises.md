# Kipinä Cycle 37 — Independent Black-Box Grader Surprises & Observations

## 1. Slice 04 Digital Twin Endpoints Missing (`@item-04-001`..`@item-04-007`)
- `probe-slice04.mjs` failed immediately at line 85 (`AssertionError: 04-ui: GET / missing /briefing link`).
- Note two distinct issues here:
  1. **Spec tension on header nav:** `@item-04-008` (`docs/plan/04-digital-twin-and-attribution/spec.feature:63`) explicitly mandates that `GET /` header navigation shows *"strictly Voice, Canvas, Knowledge, and Chat"*, which `impl/resources/public/voice.html` implements accurately — whereas `probe-slice04.mjs:85` still checks `GET /` for a `/briefing` link.
  2. **Missing implementation:** Independently probing the live server showed that **all** Slice 04 bi-temporal/export routes are missing from `impl/src/kipina/server.clj` and `knowledge.clj` and return HTTP `404`:
     - `GET /briefing` -> `404`
     - `GET /api/briefing` -> `404`
     - `POST /api/knowledge/:id/supersede` -> `404`
     - `POST /api/knowledge/:id/attributions` -> `404`
     - `GET /api/knowledge/export?format=jsonld` -> `404`
     - `GET /api/raw/export?topic=...` -> `404`
     - `/knowledge` HTML also lacks `supersedeNote`, `attributeNoteSource`, and `exportKnowledge` WebMCP controls.
- By contrast, Slice 04's Mattermost bridge (`@item-04-008`) and WhatsApp firewall/approval bridge (`@item-04-009`) are fully implemented and passed `probe-mattermost.mjs`, `probe-whatsapp.mjs`, and `go test ./...`.

## 2. Full Live `probe-simplify.mjs` Failure on `stateDiagram-v2` (`@simplify-003`)
- Running `probe-simplify.mjs` in full live mode passed Wave 1–4 static checks, retired `/api/voice/offer` & `/voice/deck-widget.js` 404 checks, authenticated owner-isolated SSE `GET /api/events` live `CanvasCreated` delivery, split JS assets (`/assets/voice-{state,io,view}.js`, `/assets/canvas{-state,}.js`), and `sequenceDiagram` rendering.
- However, `assertMultiDiagramRender` failed on the second sample (`stateDiagram-v2`) with:
  `AssertionError: state diagram did not render SVG shapes: {'hasSvg': False, 'text': '', 'shapes': 0}`
- **Root cause:** `impl/resources/mcp-apps/shared.js` declares `const state = { ... }` in global script scope. When `probe-simplify.mjs` calls `page.set_content(html)` twice on the **same** Playwright `page` (which uses `document.write` without resetting the global lexical environment), the second run throws `SyntaxError: Identifier 'state' has already been declared`, halting script execution before `KipinaDiagram` renders.
- On a fresh Playwright `page` (matching real opaque-origin `srcdoc` iframe mounts on `/` and `/canvas`), `stateDiagram-v2` renders cleanly (`10` SVG shapes, directive stripped). Wrapping `shared.js` in an IIFE or using a new page/reset context in `probe-simplify.mjs` would prevent this collision.

## 3. Notable Improvements & Strengths Observed
- **AWP Visual Golden & Library UX (`probe-ux-golden.mjs`, `probe-visual-mcp.mjs`):** Clean pass across `1280x800`, `1440x900`, and `390x844` mobile viewports with `0px` horizontal overflow, borderless live MCP App framing, working `Mute`/`Unmute`/`Stop voice` live WebSocket dock transitions, and SSE-driven live canvas auto-sync from Mattermost/API mutations.
- **Durability & Crash Recovery:** Abrupt `SIGKILL` (`kill -9`) preserved conversations, canvases, knowledge notes, WhatsApp routes/drafts, and cleanly resumed an in-flight slow ACP task from `running` to `completed` with zero duplicated audit phases.
- **Minor Observation on `impl/test.sh`:** Clojure unit tests (`33 tests, 509 assertions, 0 failures, 0 errors`) wait ~60s before exiting after printing results because `impl/test.sh` runs `clojure -M -e ...` without `(shutdown-agents)`.
