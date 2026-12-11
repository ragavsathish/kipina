# Cycle 15 Grading Evidence Audit Report

## Overall Audit Verdict: `NEEDS_ATTENTION`

Cycle 15 has **1 blocking functional failure** (`01-012` concurrent pre-spawn task cancellation, with an internal contradiction between `verdicts.json` and `surprises.md`), **1 non-blocking spec/probing note** (`01-005`), and **several weak or incomplete clause assertions** across passing items (`01-003`, `01-009`, `01-010`, `01-011`, `02-001`, `02-007`, `02-008`) that leave specific Given/When/Then/And details either unrecorded or only implicitly verified.

## 20-Item Clause-Coverage Table

| Item | Grader | Evidence Audit | Gap / Note |
| :--- | :--- | :--- | :--- |
| `01-001` | `pass` | Covers unauthenticated endpoints + invalid Bearer token returning `401` with zero leakage of Alice's data. | Summary omits exact list of 8 endpoints tested and does not explicitly confirm Alice's seeded conversation/task existed prior to probing (established in `01-003`/`01-005`). |
| `01-002` | `pass` | Covers Bob's isolated `GET /api/workspace` (`0` Alice IDs), `404` on 5 cross-owner reads, and Alice's records remaining unchanged. | Minor compression: exact 5 cross-owner endpoints (read vs mutate, task vs conversation) are not enumerated. |
| `01-003` | `pass` | **Weak evidence** — records `201` conv1, turn `200`, `2` ordered turns, conv2 switch, and workspace `200`. | Multiple clause gaps: (1) does not record turn content or verify assistant reply boundedness; (2) writes `GET /conversations/:id` instead of `GET /api/conversations/:id`; (3) `GET /api/workspace -> 200` does not assert returned ordered turns; (4) does not explicitly re-read conv1 *after* switching to conv2. |
| `01-004` | `pass` | Strong — specifies DB path, `SIGKILL` + restart, and exact conversation and task IDs plus saved turns across workspace, conversation, and task endpoints. | None. |
| `01-005` | `pass` | Strong — `POST /api/tasks` (`req-1`, `main`) -> `201`, `GET /api/tasks/:id` -> `200` returning exact `instruction="Check release notes"` and `workspace="main"`. | Cross-check `surprises.md` #4: `workspace: "nonexistent-ws"` behavior wasn't recorded. |
| `01-006` | `pass` | Strong — whitespace-padded retry of `req-1` returned `200` with identical `taskId`, and workspace had `1` task for `req-1`. | None. |
| `01-007` | `pass` | Strong — 5 concurrent `POST /api/tasks` for `req-race` all resolved to one `taskId` with `1` persisted record. | None. |
| `01-008` | `pass` | Strong — `HTTP 409` on reused `req-1` with different instruction; `blind-review.json` confirms `USABLE`. | Minor: exact conflicting instruction (`"Deploy to staging"`) not quoted in `verdicts.json`. |
| `01-009` | `pass` | Mostly covered — loopback `Tailscale-User-Login` (`alice`/`bob`) -> `200` isolated; spoofed headers -> `401`. | Does not name endpoint returning `200` or explicitly exercise `KIPINA_TOKENS`/`KIPINA_TOKEN` inside `01-009`. |
| `01-010` | `pass` | Mostly covered — task reached `"running"`, survived `SIGKILL`, resumed to `"completed"`, ordered audit without duplicate `accepted`/`completed`. | Two gaps: only `"running"` pre-crash was tested (not `"accepted"`); pre-crash vs post-restart trace count not split. |
| `01-011` | `pass` | Mostly covered — live ACP task completed with `kipina-acp-sim + sim_tool(ok)` in audit; unset, `""`, and `"   "` all completed offline. | Does not explicitly assert JSON-RPC 2.0 `initialize`/`session/new`/`session/prompt` handshake sequence or incremental `session/update` durability. |
| `01-012` | `fail` | **Genuine Failure + Contradiction** — post-spawn cancel killed `acp-sim` in 55ms (`409` on cancelled/completed), sequential pre-spawn `[0,10,50ms]` had `0` orphans, but concurrent pre-spawn `[0,10,50ms]` leaked `2` orphans (`pids=[487,488]`). | Contradiction between `verdicts.json` (`nonCancelled=[]`) and `surprises.md` #1 Run 3 (`"failed"` state); `postRestart=[]` ambiguous. |
| `02-001` | `pass` | Partially covered — `0` voice sessions before explicit action; `POST /api/conversations/:id/voice` -> `201` (`state="listening"`). | Client mic-capture suppression on `GET /` and `GET /voice` offloaded to `02-008`. |
| `02-002` | `pass` | Covers 5 unauth voice calls (`401`), 5 Bob cross-owner calls (`404`), and Alice's session remaining `"listening"`. | Minor: 5 endpoints summarized rather than enumerated. |
| `02-003` | `pass` | Covers spoken + typed turn in same conversation (`4` ordered turns), `VOICE`/`TEXT` pills on `GET /`, and survival across `SIGKILL` restart. | Minor: assistant reply boundedness not stated. |
| `02-004` | `pass` | Strong — `POST /api/voice/:id/stop` (`reason="barge-in"`) -> `200` `state="stopped"`; follow-up turn -> `409` with `StartVoiceSession` guidance (`blind-review.json`: `USABLE`). | Concrete HTTP endpoint path for `StartVoiceSession` omitted from body. |
| `02-005` | `pass` | Strong — `"   "` and `""` transcripts -> `400`; turn count stayed `4` (`blind-review.json`: `USABLE`). | Slightly UI-oriented phrasing without offers array/field name. |
| `02-006` | `pass` | Strong — context `"loyly"` answered read-only citing `["docs/sauna.md","README.md"]`; `allowedTools` verified on create, `GET`, and turn; `GET` omitted `offerToken`/`offer_token`; repo untouched; unknown `contextId` + overrides refused `400`. | None. |
| `02-007` | `pass` | Strong — unauth `/api/voice/offer` -> `401`; `X-Voice-Token` -> `200` local SDP; replay -> `401`; Bearer -> `200`; barge-in in `11.8ms` (`ttsCancelled=true`, `state=listening`); follow-up turn accepted. | Minor: pre-barge-in `"speaking"` state implied rather than asserted. |
| `02-008` | `pass` | Mostly covered — `GET /` links to `/voice`; `GET /voice` renders title, 4 phases, 3 forms, notice, cited files; `GET /voice/deck-widget.js` VM check had `0` auto-starts on load and `1` explicit flow on click. | Filled mic vs outlined Stop voice styling and `GET /voice` page script load not explicitly asserted. |

## Summary of Genuine Failures & Evidence Gaps for Cycle 16
1. **Blocking (`01-012`):** Concurrent (`Promise.all`) pre-spawn cancellation of slow `acp-sim.mjs` tasks reproducibly leaked 2 orphan processes (`sh -c node /sim/acp-sim.mjs` + `node /sim/acp-sim.mjs`) and in one run transitioned a cancelled task to `"failed"`.
2. **Grader evidence tightening:** Require explicit per-clause assertions on `01-003`, `01-010`, `01-011`, `01-012`, `02-008`, and clean up the `kipina.acp/run!` shadow warning.
