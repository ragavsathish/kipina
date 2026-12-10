# Kipinä Agent Instructions

1. **Default to the Lean Daily Loop (Modules A + B + D):**
   - Keep `docs/wiki/` stack-free (no framework, language, database, or infrastructure names).
   - Every slice in `docs/plan/` must be indexed in `docs/wiki/index.md` and pass `./harness/check-docs.sh`.
   - Iterate incrementally under `impl/` and run `./harness/verify.sh` on every change (~60s).
2. **Respect the WIP limit:**
   - Slice `01-owner-session-task-core` is accepted and live on `main` (Cycle `13`, JVM Clojure 1.12, 8/8 CodeScene `10`).
   - Slice `02-live-voice-turn` (Issue `#1`: live Pipecat voice sidecar + Ask the Deck) is the active slice; do not open Slice `03+` until Slice `02` is built, verified, and accepted.
   - Defer out-of-scope ideas to `PARKING_LOT.md`.
3. **Zero vendored build bloat:**
   - Never commit compiled HTML/JS bundles >1 MB into `impl/`.
4. **Side-repo Löyly harness:**
   - Use `../loyly/bin/loyly-clj` (when present) for `affordances check`, `gen-checklist`, and `measure` probes — do not vendor the full `loyly` harness into `kipina`.
