# Kipinä Cycle 21 — Independent Evidence Audit Report
**Overall Audit Verdict:** `NEEDS_ATTENTION`

**Candidate SHA-256:** `d5f21cf9662da0b5c930155a4e098ffb185eff78b915b60d79a659d323417891` · **Contract Scope:** `C2-slice-02-voxlock-pipecat-on-promoted-clj` (`slices-01-02-03-04`)

---

## 1. Checklist Integrity & Score Breakdown
- **Zero dropped items:** All 35 items in `checklist.json` appear in exact order in `verdicts.json`.
- **Honest 27/35 (`77.14%`) scoring** in `scores.json` & `surprises.md`:
  - `01-owner-session-task-core`: **12/12 pass** (auth/Tailscale/spoof-header isolation, idempotency/race/409, ACP stdio + SIGKILL resume, cancel + 0 orphans).
  - `02-live-voice-turn`: **11/11 pass** (explicit mic start, context-bound `filesUsed`, 44 ms barge-in, WebRTC offer, VoxLock/RNNoise readiness & fail-closed 400/503, 5-session bounded diagnostics, real sidecar + mock MLX).
  - `03-personal-knowledge-capture`: **4/4 pass** (source-linked capture, isolation, approve/reject, keyword/topic/person/status search + SIGKILL persistence).
  - `04-digital-twin-and-attribution`: **0/8 pass (8 fail)** — honestly graded against real HTTP/UI endpoints (unimplemented in Cycle 19 promoted baseline).

## 2. Clause-by-Clause Audit: New Slice 02 Items (`@item-02-009`, `@item-02-010`, `@item-02-011`)
- **`@item-02-009` (Partial Live Gap):** Unauth `401`, Core -> real `pipecat_voice.py --serve` -> mock MLX `/api/voice/speech` `200` valid WAV (`4844` B) & stopped `503`, and zero SQLite/log leakage verified. Live host Python lacked Docker-packaged `rnnoise`/`voxlock` (so host sidecar honestly failed closed `503`), relying on `pipecat-sim` (`200`, `provider="parakeet"`) + `sidecar/test_pipecat_voice.py` (`11/11`) rather than a live Docker Compose container run.
- **`@item-02-010` (Verified via Simulator):** Unauth `/api/voice/features` -> `401`; ready payload leaks no paths/embeddings; `bogus` -> `400`; unready `voxlock` -> `503` without silent bypass while `rnnoise` succeeds (`201`/`200`). Live containerized `voxlock`/`rnnoise` verification deferred to Compose deploy/verification.
- **`@item-02-011` (Verified):** Unauth -> `401`; Bob -> `200 diagnostics=[]`; Alice after 6+ stopped sessions -> `count=5` newest-first with oldest evicted; payload-free summary quoted with zero raw audio/transcripts/embeddings.

## 3. Blind Review Findings (`blind-review.json`)
- **Result:** **5/6 `USABLE`**, **1/6 `UNUSABLE`** (`item-02-010-unready`).
- **`item-02-010-unready` (`UNUSABLE`):** `503 {"error": "Selected input filter voxlock is not ready on this host.", "provider": "parakeet"}` names the unready filter but omits a safe path-free readiness cause (e.g., missing enrollment sample or model) and gives no actionable next step (e.g., switch to ready filter `rnnoise` or inspect `GET /api/voice/features`).

## 4. Operator Decision Recommendation
- **Option A (Recommended by Auditor):** Refine `FilterNotReady` (`503`) refusal wording in `affordances.yaml` / `spec.feature` to include a path-free cause + ready alternative (`rnnoise`) and next action, re-run Cycle 22 (with containerized `kipina-voice` Docker verification + blind review), then promote and deploy live to `sathishs-mac-mini`.
- **Option B (Promote Cycle 21 now & deploy live):** Explicitly accept Cycle 21 (`27/27` across Slices `01`–`03`, `11/11` on Slice `02`, `14/14` CodeScene `10.00`), promote `/tmp/kipina-cycle-21/fenced` onto `main`, deploy live with real `voxlock[pipecat]==1.1.0` + your enrolled sample on `sathishs-mac-mini`, and track the `FilterNotReady` wording polish as a follow-up.
