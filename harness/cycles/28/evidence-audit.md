# Kipinä Cycle 28 Independent Evidence Audit

**Verdict:** `CLEAN`

## 1. Artifact Integrity & Score Reconciliation

- **Contract (`contract.json`):** Cycle `28`, `approved: true`, slices `01-owner-session-task-core`, `02-live-voice-turn`, `03-personal-knowledge-capture`, `05-multimodal-canvas`, `item_count: 35`, `source_commit: e93153d61408be903c44265832fd6dfa5fc58912`, `controller_commit: 609846c5778cd6fc3034872b9c28a6f076a20c1b`.
- **Candidate Checksum:**
  - `candidate.sha256`: `d39c25333466ff59473b8d23faffff6aa2617e08f9842924e74fb97fe14a37a6`
  - `sha256sum /tmp/kipina-cycle-28/candidate.tar.gz`: `d39c25333466ff59473b8d23faffff6aa2617e08f9842924e74fb97fe14a37a6` (**MATCH**)
- **Checklist vs. Verdicts & Scores:**
  - `checklist.json` contains **35** items (`01-001`..`01-012`, `02-001`..`02-013`, `03-001`..`03-004`, `05-001`..`05-006`).
  - `verdicts.json` contains **35** matching item IDs, all `PASS`, each backed by concrete observed endpoint, simulator, test-suite, or Playwright browser evidence matching `docs/plan/*/spec.feature` and `docs/architecture/decisions.md`.
  - `scores.json` reconciles cleanly: `cycle: "28"`, `total: 35`, `passed: 35`, `failed: 0`, `score_pct: 100.0`.
  - `blind-handoff/refusals.json` contains **23** concrete negative/refusal records (`400`/`401`/`404`/`409`/`503`/JSON-RPC `-32601`) matching the candidate handlers (`auth.clj`, `tasks.clj`, `voice_routes.clj`, `voice_stream.clj`, `voice_proxy.clj`, `agent.clj`, `knowledge.clj`, `canvas.clj`, `mcp_apps.clj`, `mcp-app-host.js`). (`blind-review.json` is not yet generated in `/tmp/kipina-cycle-28/`.)

## 2. Independent Execution Verification

Re-executed directly against `/tmp/kipina-cycle-28/grade-app/`:

- **Discovery / Anti-Bloat Gate (`harness/check-docs.sh`):** Exited `0` (stack-free `docs/wiki/`, all 5 slices grounded in `docs/wiki/index.md`, zero `>1 MB` files in `impl/`).
- **Clojure Test Suite (`impl/test.sh`):** Exited `0` — `kipina.core-test`, `kipina.canvas-test`, `kipina.agent-test`: **17 tests, 255 assertions, 0 failures, 0 errors**.
- **Sidecar Python Unit Suite (`python3 -m unittest discover -s sidecar -p 'test_*.py'`):** Exited `0` — **19 tests in 17.198s OK**.
- **Slice 03 Probe (`node harness/probe-slice03.mjs`):** Exited `0` (`probe-slice03 OK`).
- **Live Pi Agent Bridge Probe (`harness/probe-pi-agent.mjs` against `impl/start.sh` + `harness/simulators/pi-agent-sim.mjs`):** Exited `0` (`probe-pi-agent OK (@item-02-013)`), with `pi-agent-sim` `/_sim/requests` confirming `[{"modality":"text","historyCount":0,"contextId":null},{"modality":"voice","historyCount":2,"contextId":"loyly"}]`.
- **Live `/api/knowledge` Blank Query Param Check:** `POST /api/knowledge` (`topics: ["UX"]`) followed by `GET /api/knowledge?q=&topic=UX&person=&status=` returned `1` matching note with matching `id`.

## 3. Spec Compliance & Security Review (`@item-02-013` / `ADR-017` & `@item-03-004`)

### `@item-02-013` / `ADR-017` (Pi Runtime Agent Bridge)
- **Pi Routing & Multi-Turn Context:** `agent.clj` routes via `KIPINA_PI_AGENT_URL` with `X-Pi-Agent-Token` (`KIPINA_PI_AGENT_TOKEN`). `db/recent-turns` (`db.clj`) retrieves up to 16 prior turns in chronological order (`ORDER BY id DESC LIMIT ?` reversed) shared across `POST /api/conversations/:id/turns` (`server.clj`) and `POST /api/voice/:id/turns` (`voice.clj`).
- **Read-Only Tool Grounding & Relative `filesUsed`:** `voice_routes.clj` rejects caller `repoRoot`/`repo_root`/`cwd`/`tools` overrides (`400`) and unknown `contextId` (`400`). `agent/sanitize-files-used` rejects empty strings, leading `/` or `\`, `~`, Windows drive prefixes, and `..` traversal before `voice/agent-spoken!` falls back to `voice/files-for` if empty.
- **Redacted `GET /api/agent/status`:** Guarded by `auth/owner` (`401` unauthenticated). `agent/sanitize-model` strips path-like values (`/`, `~`, `.`, `..`, `\`, `://`, host directory tokens including `.pi`) and secret-like values (`sk-...`, `bearer `, `api_key`, `token`, `secret`, `password`, `auth.json`, or the configured `KIPINA_PI_AGENT_TOKEN`).
- **Fail-Closed `503` (Zero Echo Fallback, Zero Fabricated Turns):** When `(agent/configured?)` is true, any upstream outage, non-2xx HTTP status, invalid JSON, or blank reply returns `503` with `{:error "Pi agent runtime is unavailable." :runtime "pi" :guidance "Check that the host Pi agent bridge is running and inspect GET /api/agent/status."}` without invoking `persist-conversation-turns!` (`server.clj`) or `persist-voice-turns!` (`voice.clj`). Deterministic local fallback runs only when `KIPINA_PI_AGENT_URL` is unset/blank.
- **Voice UI Recovery (`voice.js`):** `formatTurnError` renders error + Pi guidance in `#voiceAlert`, and `submitTranscript`/`handleStreamTranscript` cleanly return from `THINKING` back to `LISTENING`/`READY` without stalling.

### `@item-03-004` (`/knowledge` Blank Query Param Fix)
- **Backend (`knowledge.clj`):** `normalize-filter` (`(some-> value str str/trim not-empty str/lower-case)`) converts `""` and whitespace-only query parameters to `nil` so omitted/blank filters act as wildcards while preserving `q` substring search across `title`/`summary`/`person`/`topics` and case-insensitive `topic`, `person`, and `status` filters.
- **Frontend (`knowledge.js`):** `buildQueryString` trims values and only appends non-empty parameters via `URLSearchParams`, preserving `#searchKnowledge`, `#topics` rail buttons, and note card selection.

## 4. CodeScene Code Health Verification (`cs review`)

All 9 changed/created files scored **`10.0 / 10.0`**:

| File | CodeScene Score |
| --- | --- |
| `impl/src/kipina/agent.clj` | `10.0` |
| `impl/src/kipina/db.clj` | `10.0` |
| `impl/src/kipina/voice.clj` | `10.0` |
| `impl/src/kipina/voice_routes.clj` | `10.0` |
| `impl/src/kipina/server.clj` | `10.0` |
| `impl/src/kipina/knowledge.clj` | `10.0` |
| `impl/resources/public/voice.js` | `10.0` |
| `impl/resources/public/knowledge.js` | `10.0` |
| `impl/test/kipina/agent_test.clj` | `10.0` |
