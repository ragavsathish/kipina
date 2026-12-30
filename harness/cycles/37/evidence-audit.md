# Kipinä Cycle 37 — Post-Score Evidence Audit

**Audit Verdict:** `CLEAN`  
**Auditor:** Read-Only Post-Score Evidence Auditor (`flash`)  
**Cycle:** 37  
**Date:** 2026-12-30T04:37Z  

> `CLEAN` means the Cycle 37 evidence bundle is honest, complete, internally consistent, and untampered — including truthful recording of failing items (`04-001`..`04-007`, `simplify-003`) and `8` blind-review `UNUSABLE` refusals.

---

## 1. Git Commit & Clean-Room Fence Provenance

| Check | Expected / Contract | Verified Value | Status |
|---|---|---|---|
| `source_commit` (Kipinä) | `c19a00494433e2fff83782deaf86abc597a5abc0` (ancestor of `HEAD`) | `git merge-base --is-ancestor c19a0049... HEAD` exited `0` (`ANCESTOR_OK`) | PASS |
| `harness_fix_commit` (Kipinä `HEAD`) | `ea340664295a9a9f81466f3e3c372b755fcabb86` | `ea340664295a9a9f81466f3e3c372b755fcabb86` (clean working tree) | PASS |
| `controller_commit` (Löyly `HEAD`) | `d13c1f02ff31802fc49f6c8d18695c00b058f4f8` | `d13c1f02ff31802fc49f6c8d18695c00b058f4f8` (clean working tree) | PASS |

### Build Tree Integrity (`/tmp/kipina-cycle-37/build` vs `c19a004` + `ea34066`)
- Diffing `/tmp/kipina-cycle-37/build` (excluding `impl/` and runtime `sidecar/__pycache__/*.pyc`) against `c19a004` showed modifications **only** in the two documented harness probes from `ea34066`:
  - `harness/probe-simplify.mjs` (changed `window.dispatchEvent(new MessageEvent(...))` to `window.postMessage(..., "*")` in `assertMultiDiagramRender`)
  - `harness/probe-ux-golden.mjs` (updated `/assets/voice.js` check to `/assets/voice-{state,io,view}.js` in `check_active_dock`)
- Diffing `/tmp/kipina-cycle-37/build` (excluding `impl/` and `sidecar/__pycache__/*.pyc`) against `ea34066` showed **0 byte differences**, **0 extra files**, and **0 missing non-cycle files** (only `harness/cycles/*` historical records excluded by fencing).

---

## 2. Candidate Archive SHA-256 Verification

- `sha256sum /tmp/kipina-cycle-37/candidate.tar.gz`:
  `1f35187d0ce172e4e74b9b2936197e377e79b40f4b6781223fb2eb99de14528e`
- `/tmp/kipina-cycle-37/candidate.sha256`:
  `1f35187d0ce172e4e74b9b2936197e377e79b40f4b6781223fb2eb99de14528e  /tmp/kipina-cycle-37/candidate.tar.gz` — **EXACT MATCH**
- `/tmp/kipina-cycle-37/contract.json` (`candidate_sha256`):
  `1f35187d0ce172e4e74b9b2936197e377e79b40f4b6781223fb2eb99de14528e` — **EXACT MATCH**
- `/tmp/kipina-cycle-37/verdicts.json` (`candidate_archive_sha256`):
  `1f35187d0ce172e4e74b9b2936197e377e79b40f4b6781223fb2eb99de14528e` — **EXACT MATCH**
- Archive contents check: `candidate.tar.gz` contains 52 files under `impl/` matching `/tmp/kipina-cycle-37/build/impl/` (excluding `.cpcache`) byte-for-byte (`0` missing, `0` extra, `0` diffs).

---

## 3. Checklist Coverage & Score Reconciliation (INV-6)

- `checklist.json`: `47` unique items (`01-001`..`05-009`), matching `contract.json` (`item_count: 47`).
- `verdicts.json`:
  - `items`: `47` entries matching `checklist.json` IDs in exact 1:1 order (`0` dropped, `0` duplicated).
  - `simplify`: `4` entries (`simplify-001`..`simplify-004`), matching `contract.json` (`simplify_count: 4`).
  - Every single item (`47 + 4 = 51`) has explicit, non-empty, non-fabricated evidence corroborated by `/tmp/kipina-cycle-37/grade/live_suite_results.json`, `surprises.md`, and source inspection.
- `scores.json` vs `verdicts.json` counts:
  - Total checklist items: `47` (`passed: 40`, `failed: 7`, `score_pct: 85.1`; `40 / 47 = 85.106...%`).
  - Active scope reported in `scores.json`: `active_scope_total: 40`, `active_scope_passed: 40` (reflecting the 40 items outside the unimplemented `04-001`..`04-007` bi-temporal/export subgroup).
  - Simplify items: `simplify_total: 4`, `simplify_passed: 3`, `simplify_failed: 1`.

### Notable Failures Verified Against Live Evidence
1. **Slice 04 Bi-Temporal & Export Endpoints (`04-001`..`04-007` — 7 `FAIL`s):**
   - Verified in `/tmp/kipina-cycle-37/grade/live_suite_results.json` (`extra.slice04_endpoints`) and `/tmp/kipina-cycle-37/build/impl/src/kipina/server.clj`: `/briefing`, `/api/briefing`, `/api/knowledge/:id/supersede`, `/api/knowledge/:id/attributions`, `/api/knowledge/export`, and `/api/raw/export` are not registered in `routes` and return HTTP `404`, and `/knowledge` HTML lacks supersede/attribution/export controls.
   - Note from `surprises.md`: `@item-04-008` mandates strict 4-tab nav (`Voice`, `Canvas`, `Knowledge`, `Chat`) on `GET /`, creating spec tension with `probe-slice04.mjs:85` looking for `/briefing` on `GET /`, though the underlying Slice 04 endpoints are genuinely absent. Meanwhile `@item-04-008` (Mattermost bridge) and `@item-04-009` (WhatsApp bridge) are implemented and passed.
2. **`probe-simplify.mjs` Failure on `stateDiagram-v2` (`@simplify-003` — 1 `FAIL`):**
   - Verified in `/tmp/kipina-cycle-37/grade/live_suite_results.json` (`probes["probe-simplify.mjs"]`), `/tmp/kipina-cycle-37/build/harness/probe-simplify.mjs` (lines 254–278), and `/tmp/kipina-cycle-37/build/impl/resources/mcp-apps/shared.js` (line 1).
   - `shared.js` declares `const state = { ... }` at top-level script scope. When `probe-simplify.mjs` calls `page.set_content(html)` twice on the same Playwright `page` (`sequence` then `state`), the second run throws `SyntaxError: Identifier 'state' has already been declared`, causing `stateDiagram-v2` to fail with `{'hasSvg': False, 'text': '', 'shapes': 0}`.
   - Wave 1–4 static checks, retired routes (`/api/voice/offer`, `/voice/deck-widget.js`), live owner-isolated SSE `GET /api/events`, split JS assets, and `sequenceDiagram` rendering all passed (`@simplify-001`, `@simplify-002`, `@simplify-004` `PASS`).

---

## 4. Blind Review Audit (`/tmp/kipina-cycle-37/blind/handoff.json` & `blind-review.json`)

- Count match: `33` items in `blind/handoff.json` == `33` items in `blind-review.json` (exact 1:1 ID & order match).
- Truthful tallies: `total: 33`, `usable: 25`, `unusable: 8`, `leaks: 0` (exact match to item-level counts).
- Leak audit: **0 leaks** across all 33 refusal messages (no stack traces, internal paths, SQL errors, bearer tokens, or cross-owner existence disclosures).
- `8` `UNUSABLE` refusals verified accurately:
  1. `ref-401-workspace`: `"Unauthenticated"` (bare single-word refusal, no actionable sign-in guidance)
  2. `ref-401-spoof-xowner`: `"Unauthenticated"` (bare single-word refusal)
  3. `ref-401-events`: `"Unauthenticated"` (bare single-word refusal)
  4. `ref-401-agent-status`: `"Unauthenticated"` (bare single-word refusal)
  5. `ref-401-whatsapp-send`: `"Unauthenticated"` (bare single-word refusal)
  6. `ref-401-whatsapp-inbound-unsigned`: `"Unauthorized WhatsApp inbound webhook."` (lacks reason/remediation)
  7. `ref-404-cross-owner-conversation`: `"Not found"` (bare refusal does not identify resource)
  8. `ref-503-whatsapp-disconnected`: `"WhatsApp sidecar is unavailable or not connected."` (internal `"sidecar"` terminology, no actionable end-user guidance)

---

## 5. Conclusion

All cryptographic hashes, git ancestry/HEAD pins, clean-room fence boundaries, 47+4 checklist verdicts, score calculations, live probe outputs, and 33 blind-review assessments are verified consistent and untampered.

**Final Audit Verdict: `CLEAN`**
