## Cycle 19 Evidence Audit Report

**Overall Audit Verdict:** `ACCEPTABLE` (with minor non-blocking adversarial observations)

All 24 items in `checklist.json` (`01-001`..`01-012`, `02-001`..`02-008`, `03-001`..`03-004`) were checked clause-by-clause against `spec.feature`, `verdicts.json`, `surprises.md`, and `blind-review.json` without reading any `impl/` source code. Every item has concrete observed evidence (HTTP codes, UUIDs, counts, timings, SHA-256 hashes, `pgrep` checks, `SIGKILL` restarts, Node `vm` DOM checks, and verbatim refusal payloads), all 4 refusal items in `blind-review.json` are `USABLE`, and `surprises.md` contains no contradictions with `verdicts.json`.

### 24-Item Clause-Coverage Table

| Item | Grader | Evidence Audit | Gap / Note |
| :--- | :--- | :--- | :--- |
| `01-001` | `pass` | **Strong.** 7 unauth endpoints against Alice's seeded `conv1` & `task1` -> `401`, zero disclosure. | None. |
| `01-002` | `pass` | **Strong.** Bob's `GET /api/workspace` -> `200` (0 convs, 0 tasks); 5 cross-owner calls -> `404`; Alice unchanged. | None. |
| `01-009` | `pass` | **Strong.** Loopback `tailscale-sim.mjs` & `Tailscale-User-Login: alice` -> `200`; `KIPINA_TOKENS` verified; 5 spoofed cases -> `401`. | Minor: singular `KIPINA_TOKEN` fallback not separately mentioned. |
| `01-003` | `pass` | **Strong.** Created `conv1`, submitted `"Summarize today's open tasks"` (`201`), switched to `conv2`, re-read `conv1` & workspace (`200`) with ordered owner turn + bounded assistant reply. | None. |
| `01-004` | `pass` | **Strong.** Abrupt `SIGKILL` + restart preserved `conv1`, 2 saved turns, and `task1`. | None. |
| `01-005` | `pass` | **Strong.** `req-1` (`main`, `"Check release notes"`) -> `201`, readback identical; ineligible `../etc` -> `400`. | None. |
| `01-006` | `pass` | **Strong.** Whitespace retry of `req-1` -> `200` identical `taskId`, count=`1`. | None. |
| `01-007` | `pass` | **Strong.** 5 concurrent `req-race` calls -> `[201,200,200,200,200]`, single `taskId`, count=`1`. | None. |
| `01-008` | `pass` | **Strong.** Conflicting `req-1` (`"Deploy to staging"`) -> `409` with `AdmitTask` offer & fresh-ID guidance (`blind-review.json`: `USABLE`). | None. |
| `01-010` | `pass` | **Strong.** Slow ACP task in `running`, `SIGKILL` mid-flight, auto-resumed to `completed`; ordered 7-entry audit with `acceptedCount=1`, `completedCount=1`. | Minor: crash induced from `running`, not separately while still in `accepted`. |
| `01-011` | `pass` | **Strong.** Logging wrapper captured NDJSON `initialize`, `session/new`, `session/prompt`, `session/update`; audit persisted traces + `'kipina-acp-sim'`; unset/`""`/`"   "` completed offline; `0` warnings. | None. |
| `01-012` | `pass` | **Strong.** Post-spawn cancel killed `acp-sim` in 31ms (`0` PIDs), persisted across `SIGKILL`; 9/9 concurrent pre-spawn cancels (`0/10/50ms`) gave `0` orphans & survived `SIGKILL`; terminal re-cancel -> `409`. | None. |
| `02-001` | `pass` | **Strong.** `GET /`, `GET /voice`, `GET /api/workspace`, and `deck-widget.js` VM load created `0` sessions and `0` auto-`getUserMedia`; explicit `POST` -> `201` (`listening`). | None. |
| `02-002` | `pass` | **Strong.** 5 unauth voice calls -> `401`; 5 Bob cross-owner calls -> `404`; Alice intact. | None. |
| `02-003` | `pass` | **Strong.** Typed + spoken turns persisted in exact order across `SIGKILL` (8 turns before/after). | Non-blocking (`surprises.md` #1): turns JSON omits `modality` field. |
| `02-004` | `pass` | **Strong.** `POST .../stop` (`barge-in`) -> `200` (`stopped`); follow-up turn -> `409` with `StartVoiceSession` (`blind-review.json`: `USABLE`). | None. |
| `02-005` | `pass` | **Strong.** Blank transcripts `""`, `"   "`, `"\n\t"` -> `400`, turns unchanged (`blind-review.json`: `USABLE`). | None. |
| `02-006` | `pass` | **Strong.** `loyly` context answered read-only (repo SHA-256 unchanged), cited `filesUsed`, `allowedTools` on create/`GET`/turn, `offerToken` omitted on `GET`, unknown `contextId` & overrides -> `400` without path disclosure. | None. |
| `02-007` | `pass` | **Mostly Strong.** Unauth offer -> `401`; single-use `X-Voice-Token` -> `200` local SDP & replay -> `401`; Bearer -> `200`; `barge-in` -> `200` in 15ms (`ttsCancelled=true`, `state='listening'`, `pipecat-sim` `bargeInCount=1` on exact session); follow-up turn -> `201`. | Minor: pre-barge-in `"speaking"` state implied by `ttsCancelled=true` & `bargeInCount=1`. |
| `02-008` | `pass` | **Strong on spec clauses.** `GET /voice` & Node `vm` `deck-widget.js` verified all 4 phases, filled mic, outlined `Stop voice`, `"Audio stays on this machine"`, `filesUsed`, `0` auto-starts on load, click triggers `getUserMedia` + `RTCPeerConnection` + `POST /api/voice/offer`. | Non-blocking (`surprises.md` #3, #4): widget `fetch` relies on proxy/host auth; `.primary` uses literal `color:white`; `--motion-*` uses `px`. |
| `03-001` | `pass` | **Strong.** `POST /api/knowledge` (`201`) created durable `proposed` note linked to `conversationId`, verified on `GET /api/knowledge/:id`. | None. |
| `03-002` | `pass` | **Strong.** 5 unauth calls -> `401`; Bob search -> `0` notes; Bob `GET`/approve/reject -> `404`; Alice note unchanged. | None. |
| `03-003` | `pass` | **Strong.** Explicit approve -> `confirmed`; reject -> `rejected`; blank title/summary -> `400` (`blind-review.json`: `USABLE`). | None. |
| `03-004` | `pass` | **Strong.** `q`, `topic`, `person`, `status` filters returned strictly Alice's matching notes; `GET /knowledge` card click populates `noteId` in Node `vm`; all 4 notes survived `SIGKILL`. | Non-blocking (`surprises.md` #5): `captureNote` HTML form exposes the 4 `affordances.yaml` fields without `person` input (API supports `person`). |

### Summary of Findings
- Zero blocking gaps or contradictions; `4/4` blind refusals `USABLE`; `24/24` items verified with concrete black-box evidence.
