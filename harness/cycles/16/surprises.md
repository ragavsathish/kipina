# Kipinä Cycle 16 — Black-Box Grading Observations & Surprises

Candidate SHA-256: `2616e8d4e9219d79aa5e1cd85b85d3483b2904f71bd8c39efdb151a48f6219c7`  
Runtime: `loyly-builder-clj:latest` (`--network none`), OpenJDK 17, Clojure 1.12.7.1681, Node v22.24.0  
Result: **20/20 PASS** across Slice 01 (`01-001`..`01-012`) and Slice 02 (`02-001`..`02-008`).

## Key Observations (100% Consistent with `verdicts.json`)

1. **Zero `run!` Warning & Offline `KIPINA_ACP_CMD` Handling (`01-011`)**:
   - Server startup and execution emitted **zero** `WARNING: run! already refers to` lines on stderr across all runs.
   - `KIPINA_ACP_CMD` unset, `""`, and `"   "` all fell back cleanly to offline execution and reached `"completed"`.
   - With `KIPINA_ACP_CMD` pointing to a thin stdio logging wrapper around `/sim/acp-sim.mjs`, all 10 newline-delimited JSON-RPC 2.0 frames (`initialize`, `session/new`, `session/prompt`, and 4 `session/update` notifications) were observed directly on stdio. Note that `GET /api/tasks/:id/audit` records `"agent":"ACP"` on trace and completed entries while the streamed `agent_message_chunk` payload carries `"[acp:kipina-acp-sim] "`.

2. **Pre-Spawn & Post-Spawn Cancellation Race Resilience (`01-012`)**:
   - Post-spawn cancel terminated the running `acp-sim.mjs` subprocess tree in `59ms`, leaving `0` child processes, transitioned to `"cancelled"` with a `"cancelled"` audit entry, and stayed `"cancelled"` across a `SIGKILL` restart.
   - Across 3 separate concurrent stress rounds (3 slow `acp-sim.mjs` tasks per round cancelled at `0ms`, `10ms`, and `50ms`), **9/9** tasks reached `"cancelled"` with `"cancelled"` in `/api/tasks/:id/audit`, `0` orphan `acp-sim.mjs` processes remained, and **9/9** persisted as `"cancelled"` after `SIGKILL` restart. Terminal re-cancellation on both `"completed"` and `"cancelled"` tasks returned `409`.

3. **JSON API Field Naming & Turn Readback Shape (`01-003`, `01-005`..`01-007`, `02-003`)**:
   - Task payloads accept camelCase `requestId` on `POST /api/tasks` and serialize `request_id` in snake_case in `GET /api/tasks/:id` and `GET /api/workspace`.
   - Conversation turns in `GET /api/conversations/:id` and `GET /api/workspace` serialize as `{"role":"owner"|"assistant","content":"..."}` (without an explicit `modality` field on turn objects in `GET /api/conversations/:id`, though spoken turns submitted via `POST /api/voice/:id/turns` persist durably in order alongside typed turns across `SIGKILL` restarts).

4. **Slice 02 Context Safety & Low-Latency Barge-In (`02-006`, `02-007`)**:
   - Context `"loyly"` answered read-only with real cited paths under `/repos/loyly`, left the repository SHA-256 manifest 100% unchanged, exposed `allowedTools: ["read","grep","find","ls"]` across session creation, `GET /api/voice/:id`, and spoken turn responses, omitted `offerToken`/`offer_token` on `GET /api/voice/:id`, and refused unknown `contextId` plus `repoRoot`/`repo_root`/`cwd`/`tools` overrides with `400` without disclosing host paths.
   - Single-use `X-Voice-Token` worked once on `POST /api/voice/offer` (`200` local SDP answer) and failed on replay (`401`); `POST /api/voice/:id/barge-in` completed in `16ms` (`< 300ms`) with `ttsCancelled: true`, incremented sidecar `bargeInCount`, and left the session `"listening"` for follow-up turns.

5. **Minor HTML/CSS Quirks Observed (`02-008`, Non-Blocking)**:
   - `GET /` renders `<a href='/voice'>Voice</a>` cleanly, but the HTML response ends with a stray trailing double-quote character right after `</html>` (`</body></html>"`).
   - `GET /voice` and `GET /voice/deck-widget.js` style the filled mic button with `background:var(--color-primary)`, while the `:root` CSS block populated from `tokens.json` defines `--color-accent` (`#56E39F`) rather than `--color-primary` (so `--color-primary` is unset unless provided by a host stylesheet). All structural, ARIA/form, privacy notice, cited-files, outlined `"Stop voice"`, and zero auto-`getUserMedia` behaviors passed cleanly in HTTP and Node `vm` checks.
