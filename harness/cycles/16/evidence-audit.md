## Cycle 16 Evidence Audit Report

**Overall Audit Verdict:** `NEEDS_ATTENTION`

Functional behavior across all 20 items (`01-001`..`01-012`, `02-001`..`02-008`) has strong black-box evidence in `verdicts.json`, corroborated by `surprises.md` and `3/3 USABLE` verdicts in `blind-review.json`. An adversarial clause-by-clause audit flags **1 concrete UI/CSS defect in `02-008`** (`surprises.md` #5: `background:var(--color-primary)` where `:root` defines `--color-accent`, plus a stray trailing `"` on `GET /`) and **4 minor non-blocking evidence-recording notes** (`02-007`, `02-006`, `01-010`, `01-011`).

### 20-Item Clause-Coverage Table

| Item | Grader | Evidence Audit | Gap / Note |
| :--- | :--- | :--- | :--- |
| `01-001` | `pass` | Covered | Seeded Alice conv/task UUIDs; 8 unauth endpoints + 2 invalid Bearer calls -> `401`, `leakFound=false`. |
| `01-002` | `pass` | Covered | Bob cross-owner calls on 5 endpoints -> `404`; Bob `GET /api/workspace` -> `200` (`excludesAlice=true`); Alice records unchanged. |
| `01-009` | `pass` | Covered | Loopback `Tailscale-User-Login: alice` -> `200`; Bearer `alice`/`bob` -> `200`; spoofed headers -> `401`. |
| `01-003` | `pass` | Covered | `conv1` submitted `"Summarize today's open tasks"`, bounded reply (`replyLen=53`), `orderedTurns=2` on conv & workspace, switched to `conv2`, `conv1` preserved (`turns=2`). |
| `01-004` | `pass` | Covered | `SIGKILL` + restart; workspace, `GET /api/conversations/:id`, and `GET /api/tasks/:id` preserve `conv1` and `task1`. |
| `01-005` | `pass` | Covered | `req-1` -> `201`; `GET /api/tasks/:id` returns identical fields; ineligible `"../etc"` -> `400`. |
| `01-006` | `pass` | Covered | Retry `req-1` with `"  Check release notes  "` -> `200`, identical `taskId`, count=`1`. |
| `01-007` | `pass` | Covered | 5 concurrent `req-race` calls -> single `uniqueTaskId`, persisted count=`1`. |
| `01-008` | `pass` (blind: `USABLE`) | Covered | Conflicting `req-1` (`"Deploy to staging"`) -> `409` with `AdmitTask` offer and fresh request guidance. |
| `01-010` | `pass` | Mostly covered | Pre-SIGKILL `status=running`; post-SIGKILL auto-resumed to `completed` with 7 ordered audit entries, zero duplicates. (Minor: crash tested from `running` only, not `accepted`.) |
| `01-011` | `pass` | Covered | 10 stdio JSON-RPC 2.0 frames (`initialize`, `session/new`, `session/prompt`, 4 `session/update`); audit=`7` entries; offline `[unset, empty, whitespace]` -> `completed`; `stderrRunWarnings=0`. |
| `01-012` | `pass` | Covered | Post-spawn cancel (`59ms`, `postPIDs=0`, `cancelled`, audit entry, persisted post-SIGKILL); 3x3 concurrent race (`0ms/10ms/50ms`) `9/9` `cancelled`, `0` orphans, `9/9` persisted post-SIGKILL; re-cancel `completed`/`cancelled` -> `409`. |
| `02-001` | `pass` | Covered | `GET /` & `GET /voice` -> `200` (`voiceSessions=0`, `autoGetUserMediaInHtml=false`); explicit `POST /api/conversations/:id/voice` -> `201` (`state=listening`). |
| `02-002` | `pass` | Covered | Unauth on 5 voice endpoints -> `401`; Bob cross-owner on 5 endpoints -> `404`; Alice session intact. |
| `02-003` | `pass` | Covered | Spoken turn -> `201` (`replyLen=47`); 4 ordered turns survive `SIGKILL` restart. |
| `02-004` | `pass` (blind: `USABLE`) | Covered | `POST /api/voice/:id/stop` (`reason="barge-in"`) -> `200` (`state=stopped`); subsequent turn -> `409` (`StartVoiceSession`). |
| `02-005` | `pass` (blind: `USABLE`) | Covered | Blank inputs `["", "   ", "\n\t"]` -> `[400,400,400]`, turns unchanged. |
| `02-006` | `pass` | Mostly covered | `contextId="loyly"` cites 3 repo files (`filesUsed`), `repoSHA256Unchanged=true`, `allowedTools` on create/`GET`/turn, `offerToken` omitted on `GET`, overrides -> `400` without path disclosure. (Minor: answer text snippet omitted.) |
| `02-007` | `pass` | Mostly covered | Unauth offer -> `401`; `X-Voice-Token` -> `200` & replay -> `401`; Bearer -> `200`; `/barge-in` -> `200` (`16ms <300ms`, `ttsCancelled=true`, `state=listening`, `bargeInCount=1`). |
| `02-008` | `pass` | **Weak / Minor UI Defect** | `GET /` links `/voice`; `GET /voice` & `deck-widget.js` VM check (`gum=0,rtc=0,fetch=0` on load; click triggers offer). **Defects:** (1) `surprises.md` #5 notes filled mic uses `background:var(--color-primary)` while `:root` defines `--color-accent` (`#56E39F`) and omits `--color-primary`; (2) `GET /` ends with a stray `"` after `</html>`. |

### Summary of Findings
1. **UI/CSS Defect in `02-008` (`surprises.md` #5):** `--color-primary` referenced on mic button without `:root` definition (uses `--color-accent` instead) + stray trailing `"` on `GET /`.
2. **Minor Evidence Notes (Non-Blocking):** `02-007` speaking state before barge-in, `02-006` answer text snippet, `01-010` crash from `accepted`, and `01-011` audit `"agent":"ACP"` vs streamed `"kipina-acp-sim"`.
