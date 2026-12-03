# Kipinä Agent Instructions

1. **Default to the Lean Daily Loop (Modules A + B + D):**
   - Keep `docs/wiki/` stack-free (no framework, language, database, or infrastructure names).
   - Every slice in `docs/plan/` must be indexed in `docs/wiki/index.md` and pass `./harness/check-docs.sh`.
   - Iterate incrementally under `impl/` and run `./harness/verify.sh` on every change (~60s).
2. **Respect the WIP limit:**
   - Do not create Slice `02` or `03` until the active slice (`01-owner-session-task-core`) is built, verified, and accepted by the operator.
   - Defer out-of-scope ideas to `PARKING_LOT.md`.
3. **Zero vendored build bloat:**
   - Never commit compiled HTML/JS bundles >1 MB into `impl/`.
4. **Side-repo Löyly harness:**
   - Use `../loyly/bin/loyly-clj` (when present) for `affordances check`, `gen-checklist`, and `measure` probes — do not vendor the full `loyly` harness into `kipina`.
