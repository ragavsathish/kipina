# Kipinä Cycle 05 — Independent Black-Box Grader Surprises & Observations

- Score: `31/31`
- Candidate SHA-256: `3793195b344438837d338d15d8f0f6354d0688efc97e93dfbfa5b1a428b48237`
- Scope: `C3-bounded-context` (`service/tasks.cljs` + `acp.cljs`) + whole-system ratification

## Observations

- **Task execution trigger**: `POST /api/tasks` admits the task in `accepted` state (`phases: []`), and `POST /api/tasks/:taskId/run` executes the `plan -> execute -> artifact` lifecycle (automatically resumed by `pi-durable` on startup if interrupted mid-flight by `SIGKILL`).
- **Supersede replacement status**: `POST /api/knowledge/:noteId/supersede` marks the prior note `superseded` with `validThrough` / `systemTo` and creates the replacement note in `proposed` status (requiring explicit `approve` to confirm).
- **Proxy auth header precedence**: `Tailscale-User-Login` authenticates from loopback; standalone `X-Owner` returns HTTP 401 `SpoofedOwnerHeader`.
