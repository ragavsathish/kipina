# Kipinä Cycle 13 Grading Observations (`surprises.md`)

1. **Pre-existing gate scripts passed (`impl/test.sh` & `harness/probe-slice01.mjs`)**:
   - `impl/test.sh` ran `kipina.core-test` (1 test, 1 assertion, 0 failures) inside `loyly-builder-clj:latest --network none`.
   - `harness/probe-slice01.mjs` exited 0 (`probe-slice01 OK`).

2. **`01-012` HTTP 500 NullPointerException on cancelling a completed task**:
   - Calling `POST /api/tasks/:id/cancel` on an already-`completed` task returns **HTTP 500** (`Cannot invoke "java.util.concurrent.Future.get()" because "fut" is null`) both in the *same* server process and *after* a restart.
   - `harness/probe-slice01.mjs` only asserted `badCancel.status >= 400`, so the `500` NPE passed the gate probe unnoticed, whereas `01-012` requires a `4xx` refusal.

3. **Pre-spawn cancellation race window in `01-012`**:
   - When cancelling an in-flight slow ACP task ~700ms after admission (after `status` is `running` in SQLite, but before `sh -c node /workspace/harness/simulators/acp-sim.mjs` has finished spawning), `POST /api/tasks/:id/cancel` returned `200` (`status: "cancelled"`), yet the worker still spawned `acp-sim.mjs` afterward and appended a `"trace"` entry *after* `"cancelled"` in `GET /api/tasks/:id/audit`.
   - Once `acp-sim.mjs` was already running (verified via `docker exec ... ps -ef`), `POST /api/tasks/:id/cancel` terminated both `sh -c` and child `node` immediately (0 processes within 200ms) and preserved `cancelled` past the slow delay and across `SIGKILL` + restart.

4. **`GET /` UI shell observations (non-checklist check)**:
   - `GET /` returns `200` with `Kipinä`, `PiAppHeader`, all 4 `<form toolname="...">` forms (`startConversation`, `submitTurn`, `admitTask`, `readWorkspace`), required buttons, `role="alert"` regions, and responsive CSS media queries (`1080px` / `600px`).
   - Minor rough edges observed in the HTML: `--motion-fast:120px` and `--motion-standard:180px` use `px` units instead of `ms`, `<input name="requestId">` has no auto-generated default value, and the HTML ends with a stray trailing `"` (`</html>"`).
