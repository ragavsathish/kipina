# Cycle 11 Black-Box Grading Observations & Surprises

- **Score:** 10 / 12 (`01-001`..`01-010` pass; `01-011`, `01-012` fail).
- **Unit Tests (`impl/test.sh`):** Ran inside `loyly-builder-clj:latest` with `--network none`; exited 0 (`Ran 3 tests containing 12 assertions. 0 failures, 0 errors.`).

## Critical Surprises & Failures

1. **`KIPINA_ACP_CMD` is completely ignored (`01-011`, `01-012`):**
   - Setting `KIPINA_ACP_CMD="node /workspace/harness/simulators/acp-sim.mjs"` or a single-path executable wrapper `KIPINA_ACP_CMD="/tmp/kipina-c11-grade/acp-spy.sh"` (with `ACP_SIM_MODE=slow`, `ACP_SIM_DELAY_MS=3000`) never spawned the subprocess.
   - Verifying inside the container via `docker exec` confirmed `/usr/local/bin/node` and `$KIPINA_ACP_CMD` work normally, yet task admission always executed the ~370ms built-in offline sleep and logged `{"phase":"completed","detail":"offline execution"}` with zero `session/update` tool traces or `kipina-acp-sim` identity.
2. **Terminal task cancellation returns `200 {"status":"cancelled"}` (`01-012`):**
   - Calling `POST /api/tasks/:id/cancel` on an already-`completed` task (`ws-conf-1`) returned HTTP `200 {"status":"cancelled"}` instead of a refusal, although the persisted task remained `completed` and no `cancelled` audit entry was appended.

## Additional Contract / Affordance Observations

3. **`GET /` UI HTML defects (`affordances.yaml`):**
   - Structural affordances are present (`<h1>Kipinä</h1>`, buttons `New conversation`, `Send`, `Admit task`, `Refresh`, `toolname` attributes on `<form>`s, matching `<label for>` + `role="textbox"`, and `<div role="alert">` inside each form).
   - However, `:root` CSS custom properties generated from `tokens.json` are malformed (`:root{--:size-content:;--:motion-fast:;--:color:;...}`), leaving `var(--canvas)`, `var(--text)`, `var(--surface)`, etc. undefined.
   - The inline `<script>` block is HTML-entity-escaped (`&apos;`, `&gt;`, `&amp;`), which is a JavaScript syntax error in browsers since HTML5 `<script>` tags contain raw text.
   - Missing `PiAppHeader` owner badge and persisted Dark/Light theme toggle, default auto-generated `requestId`, and `TEXT`/`VOICE` modality pills.
4. **`KIPINA_DB_PATH` ignored:**
   - Passing `-e KIPINA_DB_PATH=/tmp/kipina-c11-grade/db/kipina.sqlite` (as documented in `docker-compose.yml`) was ignored; the server wrote `kipina.sqlite` directly into `/workspace/impl/kipina.sqlite`.
5. **Permissive task input validation:**
   - `POST /api/tasks` accepted `workspace: ""`, `workspace: "forbidden"`, and whitespace-only `instruction: "   "` with HTTP `201` rather than rejecting empty/ineligible inputs.
