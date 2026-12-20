# Kipinä Cycle 27 Independent Evidence Audit

**Verdict:** `CLEAN`

**Cycle:** 27 (`C2-slice-02-pi-runtime-agent-bridge`, ratification scope `slices-01-02-03-05`)  
**Candidate Tarball SHA-256:** `687b227c4237d3312bdf0b6d33c5dcc4a06c520f2b0174bc53aa7e2fd99b4570` (verified identical to `candidate.sha256` and `work/impl/`)  
**Contract / Checklist / Score Alignment:** `35` items (`12` Slice 01 + `13` Slice 02 + `4` Slice 03 + `6` Slice 05); `34` PASS, `1` FAIL (`03-004`), `97.14%`.

---

## 1. Independent Test & Probe Execution

All automated test suites and harness probes were re-executed directly against `/tmp/kipina-cycle-27/grade-app/`:

- **Clojure unit & integration suite (`impl/test.sh`):** **PASS** — `Ran 16 tests containing 224 assertions. 0 failures, 0 errors.` (`kipina.core-test`, `kipina.canvas-test`, `kipina.agent-test`).
- **Python sidecar suite (`python3 -m unittest discover -s sidecar -p 'test_*.py'`):** **PASS** — `Ran 19 tests ... OK`.
- **Sequential harness slice probes:**
  - `harness/probe-slice01.mjs`: **PASS**
  - `harness/probe-slice02.mjs`: **PASS**
  - `harness/probe-slice03.mjs`: **PASS**
  - `harness/probe-slice05.mjs`: **PASS**
- **Live `@item-02-013` & `@item-03-004` HTTP check (`impl/start.sh` + `harness/simulators/pi-agent-sim.mjs`):** **PASS** (`INDEPENDENT_AUDIT_LIVE_CHECKS_OK`).

---

## 2. Audit of `@item-02-013` & `ADR-017` (Pi Runtime Agent Bridge)

Verified against `docs/plan/02-live-voice-turn/spec.feature` (`@item-02-013`) and `docs/architecture/decisions.md` (`ADR-017`):

1. **Status reporting & secret/path redaction (`GET /api/agent/status`):**
   - `kipina.server/route` enforces `auth/owner` before dispatching `agent-route`, returning `401` when unauthenticated.
   - `kipina.agent/status` returns `{configured: false, runtime: "pi", ready: false, model: nil}` when `KIPINA_PI_AGENT_URL` is unset, and `{configured: true, runtime: "pi", ready: true, model: "pi-sim/gpt-5.6-terra"}` when connected to `pi-agent-sim` with `X-Pi-Agent-Token`.
   - `safe-model` rejects leading `/`, `\`, `^[A-Za-z]:` paths, and strings containing the configured token; no tokens, API keys, URLs, or host paths are disclosed.
2. **Real multi-turn history forwarding & context grounding:**
   - `kipina.server/record-turn-with-agent!` and `kipina.voice/spoken-with-agent!` both load up to 16 chronological turns via `voice/recent-turns` and forward `{conversationId, modality, history, message, contextId}` with `X-Pi-Agent-Token` to `POST <url>/api/turn`.
   - Live check confirmed typed turn -> `POST /api/conversations/:id/voice` -> spoken turn increased `pi-agent-sim` `/_sim/requests` `historyCount` from `0` to `2`, recorded `provider: "pi"` and `model: "pi-sim/gpt-5.6-terra"`, and returned relative `filesUsed` (`["spec.md"]`) for bound `contextId: "loyly"`.
   - `voice_routes/start-session` rejects caller `:repoRoot`, `:repo_root`, `:cwd`, and `:tools` overrides with `400`.
3. **Zero silent echo fallbacks on Pi outage:**
   - When `(agent/configured?)` is true, both `record-turn-with-agent!` (`server.clj`) and `spoken-with-agent!` (`voice.clj`) fail closed with HTTP `503`, `runtime: "pi"`, and actionable `guidance`, without calling `insert-text-turns!` or `persist-spoken-turns!`.
   - Confirmed live against `pi-agent-sim` fail mode: both `POST /api/conversations/:id/turns` and `POST /api/voice/:id/turns` returned `503` with `runtime: "pi"` and conversation turn count remained unchanged (`4 -> 4`).
   - Deterministic offline replies (`record-turn-offline!` / `spoken-offline!`) execute only when `KIPINA_PI_AGENT_URL` is unset/blank, matching `ADR-017`.
   - `voice.js` (`formatTurnError`, `handleStreamTranscript`, `submitSpokenTurn`) surfaces the `503` error + guidance in `#voiceAlert` / form alert and returns cleanly from `THINKING` to `LISTENING` via `returnToIdleOrListening`.

---

## 3. Verification of `03-004` FAIL Diagnosis (`knowledge.clj` / `knowledge.js` / `server.clj`)

The `FAIL` verdict on `@item-03-004` in `verdicts.json` and `surprises.md` is accurately diagnosed:

- `impl/resources/public/knowledge.js` (`searchForm.onsubmit`, lines 93–98) constructs `Object.fromEntries(new FormData(searchForm))` and passes all 4 form fields (`q`, `topic`, `person`, `status`) to `URLSearchParams`, sending empty strings for unused inputs (e.g., `?q=&topic=UX&person=&status=`). Clicking `#topics` rail buttons calls `searchForm.requestSubmit()`, triggering the same handler.
- `impl/src/kipina/server.clj` (`query-filters`, lines 65–74) preserves empty-string query values (`""`) instead of omitting or converting them to `nil`.
- `impl/src/kipina/knowledge.clj` (`matches-filters?`, lines 38–44) treats only `nil` as "filter unset" (`(nil? topic)`, `(nil? (:person filters))`, `(nil? (:status filters))`), so empty strings are evaluated as literal equality filters (`(= "" (:status candidate))` is always `false`).
- Independently reproduced live: with 1 captured note (`topics: "UX"`, `person: "Mika"`), `GET /api/knowledge` returned `1` note while `GET /api/knowledge?q=&topic=UX&person=&status=` returned `0` notes, confirming why `probe-slice03.mjs` (single-parameter queries) passed while the `/knowledge` browser UI fails all 4 filter paths.

---

## 4. Verification of Other PASS Verdicts & `blind-handoff/refusals.json`

- **Slices 01, 02 (`02-001`..`02-012`), 03 (`03-001`..`03-003`), and 05 (`05-001`..`05-006`):** Each `PASS` verdict in `verdicts.json` is corroborated by the passing Clojure (`core_test.clj`, `canvas_test.clj`), Python (`test_pipecat_voice.py`, `test_turn_stream.py`), and Node slice probes (`probe-slice01.mjs`, `probe-slice02.mjs`, `probe-slice03.mjs`, `probe-slice05.mjs`), plus inspection of `auth.clj`, `tasks.clj`, `acp.clj`, `voice_proxy.clj`, `voice_stream.clj`, `canvas.clj`, `mcp_apps.clj`, and `mcp-app-host.js`.
- **Refusals (`blind-handoff/refusals.json`):** All 18 refusal records (`401`, `404`, `409`, `400`, `503`) match the exact HTTP status codes and sanitized JSON payloads emitted by the candidate implementation, with no leaked secrets or host paths.

---

## 5. CodeScene `10.0` Verification Across Changed/Created Files

Ran `cs review --output-format json` on all 6 changed/created files:

| File | CodeScene Score | Review Findings |
| --- | --- | --- |
| `impl/src/kipina/agent.clj` | `10.0` | `[]` |
| `impl/src/kipina/voice.clj` | `10.0` | `[]` |
| `impl/src/kipina/voice_routes.clj` | `10.0` | `[]` |
| `impl/src/kipina/server.clj` | `10.0` | `[]` |
| `impl/resources/public/voice.js` | `10.0` | `[]` |
| `impl/test/kipina/agent_test.clj` | `10.0` | `[]` |

All 6 files meet the `ADR-012` CodeScene `10.00` requirement.

---

## 6. Harness Route Mismatch Note (`harness/probe-pi-agent.mjs`)

- `harness/probe-pi-agent.mjs` lines 67 and 89 call `POST /api/voice/start`, which returns `404` against the candidate.
- `docs/plan/02-live-voice-turn/affordances.yaml` (`StartVoiceSession`, line 24) and `harness/probe-slice02.mjs` (lines 105, 108, 114, 156) specify `POST /api/conversations/:id/voice`, which the candidate implements (`kipina.voice_routes/handle`, line 100).
- This is a harness-script defect in `probe-pi-agent.mjs`, not a candidate spec failure, and is transparently documented in `verdicts.json` and `surprises.md`.
