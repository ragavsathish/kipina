# Kipinä Cycle 18 Black-Box Grading Observations

**Score:** 18 / 20 passed (Slice 01: 12/12 PASS; Slice 02: 6/8 PASS, 2 FAIL: `@item-02-007`, `@item-02-008`).

## Highlights & Passed Checks
- **Startup & Warnings (`01-011`):** `impl/start.sh` booted cleanly offline in `--network none` with `stderrRunWarnings=0` and zero Clojure startup warnings.
- **ACP Delegation & Crash Recovery (`01-010`, `01-011`, `01-012`):**
  - Live ACP stdio handshake (`initialize`, `session/new`, `session/prompt`, `session/update`) completed cleanly and recorded `"agent":"kipina-acp-sim"` in `/api/tasks/:id/audit`. Offline fallback succeeded for unset, `""`, and `"   "`.
  - Mid-flight `SIGKILL` during `"running"` auto-resumed cleanly on restart to `"completed"` with strict phase ordering (`accepted -> running -> 4x trace -> completed`, zero duplicates).
  - Post-spawn cancel completed in `37ms` (`0` orphan PIDs); 3x3 concurrent pre-spawn cancel (`0/10/50ms`) achieved `9/9` `"cancelled"`, `0` orphan PIDs, `9/9` `SIGKILL` persistence, and `409` on re-cancelling `completed` or `cancelled` tasks.
- **Context-Bound Read-Only Q&A (`02-006`):** `contextId="loyly"` returned grounded excerpts and 5 real `filesUsed` paths with repository SHA-256 unchanged (`ca62c825e065298289277b37c07b42712fea1c4ad61c18419e29532120e01cc7`), fixed `allowedTools` on create/readback/turns, no `offerToken` leak on `GET /api/voice/:id`, and `400` without path leakage on unknown contexts or `repoRoot`/`repo_root`/`cwd`/`tools` overrides.

## Failures & Edge Cases Found
1. **`@item-02-007` — Empty body sent to sidecar `/api/barge-in`:**
   - Core returned `200 {ok: true, state: "listening", ttsCancelled: true}` in `16ms` and allowed follow-up spoken turns (`200`), and `POST /api/voice/offer` properly enforced `401` unauth + single-use `X-Voice-Token` (`200` then `401` replay) + Bearer (`200`).
   - However, a logging HTTP proxy between Core and `pipecat-sim.mjs` proved Core sent `POST /api/barge-in` with an empty body (`""`) omitting `voiceSessionId`. As a result, `pipecat-sim.mjs` fell back to `"default"` (`bargeInCount: 1`) while the actual WebRTC session created by `/api/voice/offer` remained at `bargeInCount: 0`.
2. **`@item-02-008` — Incomplete `/voice` HTML & non-rendering standalone `deck-widget.js`:**
   - `GET /` passed (`200`, ends cleanly with `</html>`, all CSS `var(--...)` defined in `:root`, links `/voice`).
   - `GET /voice` only renders `READY` in HTML (missing `LISTENING`, `THINKING`, `SPEAKING`), defines non-token hexes (`#d9534f`, `#fff`, `#222`, `#bbb`, `#f7f7f7`) in `:root` instead of `tokens.json` values, and places empty button-only `<form toolname="...">` stubs separate from the actual inputs/buttons without `[role=alert]` containers.
   - `GET /voice/deck-widget.js` correctly makes `0` `getUserMedia`/`RTCPeerConnection`/`fetch` calls on load and triggers them on explicit `#voice-start` click when `/voice` DOM elements already exist, **but** when loaded standalone in Node `vm` (like an HTML slide deck), it creates `0` DOM elements (`elementsCreatedCount=0`) and renders nothing (its phase/privacy/cited-files strings are unused local JS variables). Also, its click handler sends `/api/voice/offer` without `Authorization` or `X-Voice-Token`.
