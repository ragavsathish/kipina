# Kipinä Cycle 12 Black-Box Grading Observations & Surprises

- **Harness Gate & Unit Tests Passed**:
  - `impl/test.sh` inside `loyly-builder-clj:latest --network none` passed (1 test, 3 assertions, 0 failures/errors).
  - `node /workspace/harness/probe-slice01.mjs /workspace` inside `loyly-builder-clj:latest --network none` passed.

- **Defects Causing Failures (`10/12` passed, `2/12` failed)**:
  1. **`01-012` Missing `"cancelled"` audit entry**: Cancelling an in-flight slow ACP task (`POST /api/tasks/:id/cancel`) did immediately kill the `acp-sim.mjs` subprocess inside the container, transition the task row durably to `cancelled`, survive waiting past `ACP_SIM_DELAY_MS`, and survive `SIGKILL` + restart without resuming. However, `GET /api/tasks/:id/audit` only contained `["accepted","running","trace"]` and omitted the required `"cancelled"` audit entry (`spec.feature` line 92). Note that `probe-slice01.mjs` did not check `/audit` after cancel, so the gate probe missed this gap.
  2. **`01-002` Cross-owner cancel returns `409` instead of `404`**: `bob` calling `POST /api/tasks/:aliceTaskId/cancel` returned `409 {}` (for both completed and in-flight tasks, and also `409 {}` for a nonexistent task UUID) instead of `404`. All read/turn/audit cross-owner calls (`GET /api/conversations/:id`, `POST /api/conversations/:id/turns`, `GET /api/tasks/:id`, `GET /api/tasks/:id/audit`) correctly returned `404`.

- **Other Notable Observations / Surprises**:
  - **`GET /` UI shell is absent (`404`)**: Requesting `GET /` (with `Accept: text/html`) returned `401` unauthenticated and `404 {}` when authenticated via Bearer token or `Tailscale-User-Login: alice`. None of the HTML affordances declared in `affordances.yaml` (`Kipinä` heading, forms/buttons/toolnames, `role="alert"`, `tokens.json` styling) are served at `/`.
  - **`01-003` Empty turn rejection status**: `POST /api/conversations/:id/turns` with `{message: "   "}` returned `404` rather than `400` with the `EmptyMessage` refusal text from `affordances.yaml`.
  - **`01-008` Template interpolation**: `409` conflict refusal returned `{"error":"Request ID was already used with different input. Submit a fresh request ID for new work.","offers":["AdmitTask"]}`, omitting the `{requestId}` placeholder value from the message string.
  - **Ineligible workspace acceptance**: `POST /api/tasks` with `workspace: ""` returned `201` (`status: "accepted"`) rather than rejecting an empty/ineligible workspace.
  - **`GET /api/workspace` schema**: Returns flat top-level `{conversations, turns, tasks}` where `turns` are linked by `conversationId` and `tasks` entries omit `requestId` (while `GET /api/tasks/:id` includes `requestId`).
