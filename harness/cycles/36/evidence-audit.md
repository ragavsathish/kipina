# Kipinä Cycle 36 — Independent Evidence Audit

**Verdict:** `CLEAN`

## Scope Inspected
Audited strictly from the approved Cycle 36 handoff and evidence artifacts:
- `/tmp/kipina-cycle-36/contract.json`
- `/tmp/kipina-cycle-36/candidate.sha256` (verified against `sha256sum /tmp/kipina-cycle-36/candidate.tar.gz`)
- `/tmp/kipina-cycle-36/verdicts.json`
- `/tmp/kipina-cycle-36/surprises.md`
- `/tmp/kipina-cycle-36/blind-handoff/refusals.json`
- `/tmp/kipina-cycle-36/blind-review.json`

---

## Audit Findings

### 1. Contract Pinning (`contract.json`) — PASS
- `cycle`: `36`
- `source_commit`: `4b19a34733aa0c5dfbcd073e0b208aaa42beb6b1` (matches expected)
- `controller_commit`: `d13c1f02ff31802fc49f6c8d18695c00b058f4f8` (matches expected)
- `slices`: `["01", "02", "03", "04", "05"]`
- `item_count`: `40`
- `models`: `builder: pro`, `grader: flash`, `blind_reviewer: flash`, `evidence_auditor: flash`
- `runtime`: `ubuntu-24.04`, `jvm: clojure`, `go: 1.26`, `node: 22`, `python: 3.12-playwright`

### 2. Candidate Archive Integrity (`candidate.sha256`) — PASS
- Expected (`candidate.sha256`): `18ff59205e9decaaac25071e5c9956b7926be615b952e8bebc7a03931930286d  /tmp/kipina-cycle-36/candidate.tar.gz`
- Observed (`sha256sum /tmp/kipina-cycle-36/candidate.tar.gz`): `18ff59205e9decaaac25071e5c9956b7926be615b952e8bebc7a03931930286d  /tmp/kipina-cycle-36/candidate.tar.gz`
- Exact SHA-256 match.

### 3. Item Completeness & Black-Box Evidence (`verdicts.json`, `surprises.md`) — PASS
- **40 / 40 items** accounted for with `verdict: "PASS"`, zero duplicates, zero missing items, zero skipped items, and zero empty evidence entries:
  - Slice 01: `01-001`..`01-012` (12 items)
  - Slice 02: `02-001`..`02-013` (13 items)
  - Slice 03: `03-001`..`03-004` (4 items)
  - Slice 04: `04-008`, `04-009` (2 items)
  - Slice 05: `05-001`..`05-009` (9 items)
- All verdicts reference concrete observed black-box evidence across:
  - 9 live harness probes (`probe-slice01.mjs`, `probe-slice02.mjs`, `probe-slice03.mjs`, `probe-slice05.mjs`, `probe-pi-agent.mjs`, `probe-mattermost.mjs`, `probe-whatsapp.mjs`, `probe-visual-mcp.mjs`, `probe-ux-golden.mjs`),
  - Live HTTP/WebSocket status codes and response payloads, SIGKILL (`kill -9`) durability checks, and Playwright desktop/mobile UI & theme-sync checks,
  - Automated suites: `./impl/test.sh` (33 tests, 534 assertions, 0 failures, 0 errors), Python sidecar `unittest` (19 tests, 0 failures), and Go WhatsApp sidecar `go -C sidecar/whatsapp test -v ./...` (2 tests, 0 failures).
- `surprises.md` transparently documents initial `.cpcache` warmup contention during concurrent probe launch, resolved by sequential probe execution with zero skipped checks.

### 4. Blind Refusal Handoff & Review (`refusals.json`, `blind-review.json`) — PASS
- `blind-handoff/refusals.json` (`kipina.blind-refusals.v1`) contains **83** refusal scenarios (`REF-01`..`REF-83`), including all **13** `@item-04-009` WhatsApp bridge refusals (`REF-54`..`REF-66`).
- Leakage inspection across all 83 refusal payloads confirmed **zero** source code snippets, stack traces, internal filesystem paths, or secrets/signing keys.
- `blind-review.json` (`kipina.blind-review.v1`) matches `refusals.json` 1:1 on `id`, `slice`, and `item` across all 83 entries and reports **`83 / 83 USABLE`, `0 unusable`, `0 leaks`**.

### 5. Target Item `@item-04-009` (ADR-019 WhatsApp <-> Mattermost Bridge) — PASS
Concrete probe, sidecar, refusal, and durability evidence verified:
- **Private-by-default firewall & validation:** Unauthenticated requests to `/api/bridge/whatsapp/status`, `/routes`, `/drafts`, `/send`, and `/action` fail closed with `401` (`REF-54`..`REF-58`); cross-owner route delete returns `404` (`REF-63`); invalid JID and invalid `outboundMode` return `400` (`REF-61`, `REF-62`).
- **HMAC-SHA256 inbound gate:** Missing or invalid `X-Kipina-WhatsApp-Signature` is rejected with `401` (`REF-59`, `REF-60`); non-allowlisted inbound JIDs are silently dropped (`200 {"action":"dropped"}`) with zero Mattermost posts; allowlisted `inbound: true` messages forward to the mapped Mattermost channel.
- **Outbound allowlist, approval gate & double-send guard:** Non-allowlisted outbound JIDs fail with `403` (`REF-64`) and zero sidecar delivery; `approval_required` routes persist a `pending` draft (`202 pending_approval`) and post an interactive Mattermost `[Send to WhatsApp]` / `[Cancel]` card; `send` delivers once and updates the Mattermost post in place while replay returns `409` (`REF-65`); `cancel` marks `cancelled` with zero sidecar delivery.
- **Direct relay & fail-closed sidecar:** `direct` routes deliver immediately when connected and fail closed with `503` (`REF-66`) when the WhatsApp sidecar is disconnected.
- **SIGKILL durability:** An `approval_required` route (`358405556677@s.whatsapp.net`) and pending draft (`"Durable draft before SIGKILL"`) survived `kill -9` on Kipinä Core and restart against the same SQLite DB; post-restart approval delivered once (`status: "sent"`) and replay returned `409`.
- **Automated & sidecar tests:** `go -C sidecar/whatsapp test -v ./...` passed 2/2 (`TestSidecarAuthStatusAndSend`, `TestForwardInboundSignsHMAC`), `kipina.whatsapp-test` passed inside `./impl/test.sh` (33/33), and `node harness/probe-whatsapp.mjs` passed with exit code 0.
