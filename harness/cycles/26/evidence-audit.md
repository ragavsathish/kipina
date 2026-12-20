# Kipinä Cycle 26 — Independent Evidence Audit Report
**Overall Audit Verdict:** `NEEDS_ATTENTION`

## 1. Cross-Artifact Consistency & Contract Alignment
- **Contract & Scope:** `harness/cycles/26/contract.json` pins cycle `26` (`approved: true`, `item_count: 34`, slices `01`, `02`, `03`, `05`, `source_commit: ff33efd7...`, `controller_commit: 609846c5...`).
- **Counts & Verdicts:** `checklist.json` (34 items), `scores.json` (`34/34`, `passRate: 1`, 12/12 + 12/12 + 4/4 + 6/6), and `verdicts.json` (34 `pass` verdicts) are 100% consistent.
- **Blind Review:** `blind-review.json` rates all 10 refusal payloads `USABLE` with accurate inferred next actions (`item-01-008`, `item-02-005`, `item-02-004`, `item-02-010-unsupported`, `item-02-012-stopped-stream`, `item-02-010-unready`, `item-03-003`, `item-05-005-modality`, `item-05-005-blank`, `item-05-006-uri`).

## 2. Cycle 25 Findings Verification
1. **`@item-05-001` — RESOLVED:** Initial owner `eventCount=0`. All 4 modalities (`diagram`, `slides`, `canvas`, `audio_transform`) returned HTTP `201`, persisted verbatim `CanvasCreated` domain events in `GET /api/canvas/:id` `events`, and incremented `eventCount` on `GET /api/canvas` strictly by `+1` per creation (`0 -> 1 -> 2 -> 3 -> 4`).
2. **`@item-05-004` — NEEDS_ATTENTION (Field-Name Mismatch on Readback):**
   - `POST /api/canvas/:id/promote` (`201`) preserves both `"sourceCanvasId"` and `"sourceConversationId"`.
   - Subsequent `GET /api/knowledge` (`200`) and `GET /api/knowledge/:id` (`200`) preserve `"sourceCanvasId"`, **but emit `"conversationId"` instead of `"sourceConversationId"`** (also noted in `surprises.md` #3 alongside duplicate `"topics":["canvas","canvas"]`).
3. **`@item-05-005` — RESOLVED:** Pre-refusal state `canvases.length=4, eventCount=6`. Unsupported modality `'hologram'` (`400`, lists all 4 valid modalities) and blank content (`400`) both left `canvases.length=4` and `eventCount=6` unchanged.
4. **`@item-05-006` — RESOLVED:**
   - `GET /api/mcp-apps` (`200`) returns all 4 `ui://*/main` apps (`text/html;profile=mcp-app`); `GET /api/mcp-apps/resource` serves `CSP: default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; img-src data:;`, returns `401` unauthenticated, `400` on non-`ui://` URI guiding to `GET /api/mcp-apps`, and `404` on unknown `ui://`.
   - Playwright `/canvas` & `/voice`: opaque-origin `<iframe sandbox="allow-scripts">` (no `allow-same-origin`, `window.origin === "null"`), `ui/initialize`, single `ui/notifications/tool-result` per mount (`1`), `ui/notifications/host-context-changed` (`{"theme":"light"}`) verified; `tools/call` executes `saveCanvasEdit` (v3 persisted) and `promoteCanvasInsight` (note persisted) while refusing undeclared `execShell` with `-32601`.
   - `/voice` idle (`micCalls=0`, `audioCtxCalls=0`, `voiceMcpHostVisible=false`, `iframeCount=0`) -> mounted (`visible=true`, `sandbox="allow-scripts"`, `iframeOrigin="null"`, `toolResultCount=1`) -> closed (`visible=false`, `iframeCount=0`).
   - All 12 viewport checks (`390x844`, `768x1024`, `1280x800` × `/`, `/voice`, `/knowledge`, `/canvas`) report `overflowPx: 0`, `clippedItems: 0`, `navRows: 1`.

## 3. Non-Blocking Observations
- `@item-05-004`: Promoted note duplicates `"topics": ["canvas", "canvas"]` when modality is `"canvas"`.
