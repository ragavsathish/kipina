# Simulators World Cycle `sim-02` — Grader Surprises & Observations

1. **Checksum file format**: `/tmp/kipina-cycle-sim-02/candidate.sha256` contains only the bare 64-character hex digest (`b0ba43b1e0fc4504e847dd7cfeae7d3bbc141c2bd8663d0360b322c88fd4e1d0`) without a filename column, so `sha256sum -c` cannot parse it directly; manual comparison confirmed an exact SHA-256 match against `candidate.tar.gz`.
2. **`compose.yml` `app` command**: The `app` service in `harness/simulators/compose.yml` uses `command: ["node", "--version"]` as a minimal placeholder entry while satisfying all air-gapped sandbox invariants (`internal: true`, `read_only: true`, `cap_drop: [ALL]`, pinned digest, no host ports/bind mounts) validated by `loyly-clj sandbox validate-compose`.
3. **No runtime surprises or failures**: All 6 checklist items (`@item-sim-001`..`@item-sim-006`) passed strictly black-box on the first run with zero lingering processes or dependency issues.
