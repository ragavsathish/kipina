# Kipinä Cycle 09 Grading Observations & Surprises

- **Offline test suite (`impl/test.sh`)**: Passed inside `loyly-builder-clj:latest --network none` (`11 tests, 11 assertions, 0 failures, 0 errors`).
- **Pre-existing database artifact in tarball**: `candidate.tar.gz` included `impl/kipina.sqlite` (40 KiB). All live black-box grading used isolated fresh database paths via `KIPINA_DB_PATH` under `/tmp/kipina-c09-grade/db/`.
- **Mid-flight SIGKILL crash-recovery failure (`01-010`)**:
  - Task execution (`POST /api/tasks`) runs ACP synchronously on the HTTP request thread and commits `accepted`, `running`, and `completed` audit phases only *after* ACP finishes (so `/api/tasks/:id/audit` shows `acp-update` and `acp-agent` events before `accepted`/`running`/`completed`).
  - When `docker kill -s KILL` interrupted a 4s slow ACP task 1s into execution, restarting the service on the same SQLite database did **not** resume the interrupted task: the task stayed permanently in `status: "accepted"` with only one `acp-update` event in `/api/tasks/:id/audit`.
- **ACP failure mode (`ACP_SIM_MODE=fail`)**: When `acp-sim.mjs` returned JSON-RPC error `-32000` (`Simulated ACP execution failure`), `POST /api/tasks` still recorded `status: "completed"` (201) rather than marking the task failed.
- **`GET /` UI & Affordance gaps against `docs/plan/01-owner-session-task-core/affordances.yaml`**:
  - Only 3 `<form toolname="...">` forms are present (`startConversation`, `submitTurn`, `admitTask`); `ReadWorkspace` is rendered as a standalone `<button id='refresh'>Refresh</button>` without `<form toolname='readWorkspace'>`.
  - Heading `Kipinä` is inside `<b>✦ Kipinä</b>` rather than an `<h1>` element (while CSS defines `h1{color:var(--accent)}`).
  - `admitTask` `<input name='requestId' required>` does not auto-generate a fresh `requestId` by default.
  - Theme toggle applies `document.body.style.filter = 'invert(1)'` instead of switching to `light-*` tokens from `docs/plan/tokens.json` (all 7 hex colors declared in `:root` — `#080B0E`, `#10151A`, `#151B20`, `#E7EDF2`, `#9BA8B2`, `#283038`, `#56E39F` — do match `tokens.json`).
- **Workspace validation**: Blank `workspace: "   "` returned `400 InvalidRequest`, while arbitrary workspace `"restricted"` was accepted (`201`) rather than returning `400`/`422 IneligibleWorkspace`.
