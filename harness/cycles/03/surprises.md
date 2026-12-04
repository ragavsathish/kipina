# Kipinä Cycle 01 — Black-Box Grading Observations & Surprises

## Overall Summary
- All 23 checklist items (`01-001`..`04-005`) passed live HTTP, concurrency, `kill -9` restart durability, and Playwright Chromium verification across `/`, `/voice`, `/knowledge`, and `/briefing`.
- Every `affordances.yaml` WebMCP `toolname`, accessible input label, `role="alert"` outcome/refusal placement, responsive layout rule (desktop 3-pane `280px 576px 360px`, tablet 2-column, mobile `56px` header with `Active Transcript` ordered first and `0px` overflow), Dark/Light persisted theme toggle, and `tokens.json` color-only constraint (`0` non-token hex colors computed across all 4 routes) held cleanly.

## Surprises, Edge Cases & UX Roughness Observed

1. **Person filtering on `/knowledge` is API-only (`?person=...`) and not matched by `?q=...` or exposed in the UI form**
   - `GET /api/knowledge?person=Chad%20Fowler` accurately filters notes attributed to `"Chad Fowler"` (`04-002`), whereas `GET /api/knowledge?q=Chad%20Fowler` returns `0` notes (since `q` searches note title/summary/topics rather than attribution person names).
   - Because `affordances.yaml` (`SearchKnowledge`) only specifies inputs `q`, `topic`, and `status`, the `/knowledge` UI search bar has no `Person` input or clickable person filter chip, making person filtering undiscoverable in the UI alone.

2. **Ineligible workspace list (`IneligibleWorkspace`) uses a fixed deny-list rather than an allow-list**
   - `POST /api/tasks` rejects `""`, whitespace, `"blocked"`, `"ineligible"`, and `"forbidden"` with `422 IneligibleWorkspace`, while arbitrary workspace strings such as `"unknown-ws"`, `"invalid"`, `"restricted"`, or `"admin"` are accepted (`201`).
   - `spec.feature` (`01-005`) and `affordances.yaml` do not enumerate which workspaces are eligible beyond `"main"`, so this is a spec ambiguity rather than a failure, though an allow-list or clearer workspace registry would be less surprising.

3. **Strict rejection of `X-Owner` even when paired with valid credentials**
   - Sending `X-Owner: bob` alongside a valid `Authorization: Bearer alice-token` or `Tailscale-User-Login: alice` returns `401 Unauthenticated` (`"Spoofed X-Owner header is not accepted."`) rather than silently ignoring `X-Owner`. This is a strong security posture against header-spoofing middleware bugs, though worth noting for any caller/proxy test expecting valid Bearer auth to simply override `X-Owner`.

4. **Knowledge action cards require manual Note ID entry for Approve/Reject/Supersede/Credit unless populated**
   - On `/knowledge`, `approveNote`, `rejectNote`, `supersedeNote`, and `attributeNoteSource` render clean WebMCP forms with `Note` / `Prior note` textboxes, while the note list cards themselves do not offer one-click inline `Approve` / `Reject` buttons that auto-fill or trigger those forms. Everything works via form submission and matches `affordances.yaml` (`every action a screen offers is a form whose toolname is the action's tool name`), though clicking a note to pre-populate the action IDs would smooth the human UX.

5. **Notable Strengths**
   - **Zero `getUserMedia` on `/voice` load**: Opening `/voice` never touches `navigator.mediaDevices.getUserMedia` or starts a voice session automatically; phase orb transitions cleanly `READY` → `LISTENING` → `STOPPED` with `Stop voice` styled in `color.danger` (`#FF6B78`).
   - **Concurrency & durability**: 8-way simultaneous `POST /api/tasks` barrier race resolved cleanly without SQLite lock errors (`[201, 200*7]`, 1 durable task), and 4 separate `kill -9` restarts preserved conversations, ordered TEXT+VOICE turns, tasks, bi-temporal note lineage (`validTo`, `supersededBy`, `supersedesNoteId`), attributions, and `/api/events` atomic audit records.
