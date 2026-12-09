# Kipinä Cycle 08 — Black-Box Grading Surprises & Observations

1. **Auth environment variable divergence (`KIPINA_TOKENS` vs `KIPINA_TOKENS_PATH` / `KIPINA_TOKEN`):**
   - `docker-compose.yml` configures `KIPINA_TOKENS="alice=alice-token,bob=bob-token"`, which the candidate `start.sh` server ignores (returning `401` on all requests).
   - Multi-owner auth works via `KIPINA_TOKENS_PATH` pointing to a JSON file mapping `{"alice": "alice-token", "bob": "bob-token"}`, and single-owner auth works via `KIPINA_TOKEN` (default owner `"owner"`), matching the `builder-instruction.md` entrypoint note.

2. **Trusted proxy authentication unreachable via `start.sh` (`@item-01-009` FAIL):**
   - Although the candidate's own `impl/test.sh` reported `ok 9 - @item-01-009 verified trusted proxy accepted; spoofed header rejected`, live black-box requests through `harness/simulators/tailscale-sim.mjs` (sending `Tailscale-User-Login`, `Tailscale-User-Name`, `Via: 1.1 tailscale-serve`, `X-Forwarded-Proto: https`, `X-Forwarded-For: 127.0.0.1`) and direct requests with `X-Proxy-Secret` / `KIPINA_TRUST_PROXY=true` / `KIPINA_TRUSTED_PROXY=true` / `KIPINA_PROXY_SECRET` all returned `401`. No documented or standard env var enabled trusted-proxy auth on the live `start.sh` server.

3. **ACP stdio agent delegation not wired in `start.sh` (`@item-01-011` FAIL):**
   - Offline task execution succeeds cleanly with ordered durable audit entries (`admitted` → `running` → `completed`).
   - Configuring `KIPINA_ACP_CMD` (and fallback `ACP_CMD` / `KIPINA_AGENT_CMD`) to an executable wrapper around `harness/simulators/acp-sim.mjs` never spawned the ACP process (`traces: []`, zero ACP handshake or agent identity in `GET /api/tasks/:id/audit`). Notably, `impl/test.sh` test #11 is titled `@item-01-011 offline task finishes with durable trace/audit surface` and does not exercise a live ACP stdio agent.

4. **Synchronous task completion limits HTTP-level mid-execution crash observation (`@item-01-010`):**
   - `POST /api/tasks` completes offline tasks synchronously (`status: "completed"`) before returning HTTP `201`, so a black-box HTTP client cannot interrupt a task mid-flight before completion. Durable phase entries (`admitted`, `running`, `completed`) and read-only audit replay (`GET /api/tasks/:id/audit`) do persist across `SIGKILL` restarts.

5. **UI / Affordances (`GET /`) observations:**
   - All 4 declared `<form toolname="...">` forms (`startConversation`, `submitTurn`, `admitTask`, `readWorkspace`), `<h1>Kipinä</h1>`, buttons, accessible `<label>` / `aria-label` attributes, `role="alert"` containers, responsive breakpoints (`1080px` / `600px`), and all 25 hex colors strictly match `docs/plan/01-owner-session-task-core/affordances.yaml` and `docs/plan/tokens.json` (0 non-token hex values).
   - **Minor JS bug in `GET /`:** The inline `onsubmit` handler calls `fetch('/api/workspace', { method: 'GET', headers: {'Content-Type': 'application/x-www-form-urlencoded'}, body: new URLSearchParams(body) })` when clicking Refresh; in standard Fetch implementations, `GET` with a `body` throws a `TypeError`.
   - **Minor affordance gaps:** `<input name="requestId">` does not auto-generate a fresh default `requestId` in the UI, and `409 ConflictingRequestId` omits the `offers: ["AdmitTask"]` JSON field (though `404 UnknownConversation` includes `offers: ["StartConversation"]`).
