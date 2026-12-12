# Kipinä Cycle 19 Black-Box Grading Observations (`surprises.md`)

**Candidate:** `/tmp/kipina-cycle-19/candidate.tar.gz` (`sha256: 9d4254765bc5f0903dcba30a2533b8542d34d3f9f9231c5379fd0a779fe1f6ce`)  
**Scope:** Slices 01 + 02 + 03 (24/24 items verified live in isolated `--network none` `loyly-builder-clj:latest` containers)

## Summary
- **Overall Result:** 24/24 PASS.
- **Boot & Latency:** JVM Clojure 1.12 (`impl/start.sh`) reached `/health` 200 in ~3.75s inside `--network none` containers; post-spawn ACP cancellation completed in 31ms (`<300ms`), and Pipecat sidecar barge-in completed in 15ms (`<300ms`).
- **Crash & Cancellation Durability:** Mid-flight `SIGKILL` during slow ACP execution (`accepted -> running`) resumed cleanly without duplicating `accepted` or `completed` phases. All 10 cancelled tasks (1 post-spawn + 9 concurrent `0/10/50ms` pre-spawn) terminated with 0 orphan `acp-sim` PIDs and persisted as `cancelled` across `SIGKILL`.

## Non-Blocking Edge Cases & Observations
1. **Turns lack per-turn `modality` field in JSON (`02-003`):** `GET /api/conversations/:id` returns turns as `{"role":"owner"|"assistant","content":"..."}` without a `modality` (`"text"` vs `"voice"`) property, even though `GET /` includes static `TEXT` / `VOICE` pill labels in the transcript section. Ordered persistence across `SIGKILL` passes all `02-003` spec clauses, and a future polish could persist `modality` per turn.
2. **Strict header rejection on combined proxy + spoof header (`01-009`):** When `tailscale-sim` sends *both* `Tailscale-User-Login: alice` and a spoofed `X-Owner: bob` header, Kipinä refuses the entire request with `401` rather than merely ignoring `X-Owner`, which is stronger defense-in-depth against header-smuggling proxies.
3. **Minor CSS token & unit polish (`02-008`):**
   - `GET /voice` defines `--color-primary` in `:root` (resolving the Cycle 16 undefined-var issue), though `.primary` still uses literal `color:white` instead of `var(--color-accent-text)`.
   - `:root` in `GET /`, `GET /voice`, and `GET /knowledge` serializes `--motion-fast:120px;--motion-standard:180px` with `px` instead of `ms` (unused in active rules).
4. **Widget `POST /api/voice/offer` payload (`02-008`):** `GET /voice/deck-widget.js` executes cleanly with zero calls on load and triggers `getUserMedia` + `RTCPeerConnection` + `POST /api/voice/offer` on click; its `fetch` body sends `{type, sdp}` without an `Authorization`/`X-Voice-Token` header or `voiceSessionId` (relying on loopback/Tailscale proxy auth or host-page session context when embedded).
5. **Knowledge capture form inputs (`03-004`):** `GET /knowledge` `captureNote` form exposes the 4 `affordances.yaml` fields (`title`, `summary`, `topics`, `conversationId`) while `POST /api/knowledge` additionally accepts `person` for attribution, and `searchKnowledge` exposes all 4 filter fields (`q`, `topic`, `person`, `status`).
