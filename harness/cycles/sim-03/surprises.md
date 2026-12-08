# Black-Box Grading Surprises — Kipinä Simulators World `sim-03`

- **Candidate checksum**: Verified `c05c2a598b4103f035a683f0eac90fcdb76553bf2998b6580e4cdb0dc42b5cd6` matched `/tmp/kipina-cycle-sim-03/candidate.sha256`.
- **No surprises / anomalies observed**:
  - All 6 items (`@item-sim-001`..`@item-sim-006`) passed live black-box verification with zero candidate source inspection.
  - `@item-sim-005` tightened checks: `compose.yml` passes `loyly-clj sandbox validate-compose`, uses `kipina:cycle-06` with `command: ["node", "dist/kipina/main.mjs"]` wired to `KIPINA_OXIGRAPH_URL` and `KIPINA_LLM_BASE_URL`, and `oxigraph` uses `ghcr.io/oxigraph/oxigraph:v0.5.13`.
  - Minor note on `smoke-simulators.mjs`: `smoke-simulators.mjs` resides in the fenced harness (not inside `candidate.tar.gz`) and resolves `../../impl/dist/kipina/main.mjs` relative to itself, so running it against the extracted candidate was executed in an isolated temp harness directory containing copies of the extracted candidate files plus a symlink to `fenced/impl`.
