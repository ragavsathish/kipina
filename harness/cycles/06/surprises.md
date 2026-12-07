# Kipinä Cycle 06 — Black-Box Grading Observations

- **Score:** 32/32 (100.0%)
- **Candidate SHA-256:** `d64d45917cd9779a1f70b46038da4293c8df243c6b296b578c76824b2aa2d3b9`

## Observations & Edge Cases

- Cold server boot + HTTP readiness took 670.0 ms.
- `Tailscale-User-Login` is accepted on loopback (127.0.0.1) even when `KIPINA_TRUST_PROXY=0`; also any non-empty `Tailscale-User-Login` (e.g. `mallory`) authenticates into its own isolated empty tenant (`conversations=[]`, zero Alice state leaked). Spoofed headers (`X-Owner`, `X-Forwarded-User`, `X-Tailscale-User`) are strictly refused with HTTP 401 (`SpoofedOwnerHeader`).
- `@item-01-010`: On server boot after a mid-execution `SIGKILL` during `execute`, Kipinä automatically resumes the interrupted Pi durable task from the last committed checkpoint (`plan` stayed at `restarts: 0`, `execute` and `artifact` ran at `restarts: 1`) without duplicating already-committed phases.
- `@item-01-011`: ACP JSON-RPC 2.0 stdio handshake (`initialize` -> `session/new` -> `session/prompt` + streamed `session/update`) completed cleanly and persisted traces + agent identity (`grader-mock-acp`) in read-only audit replay, while offline execution also completed cleanly.
- `@item-04-006`: W3C JSON-LD and N-Quads exports emitted zero proprietary predicates (all predicates in `prov:`, `schema:`, `skos:`, `dcterms:`, `rdf:`).
- `@item-04-007`: `GET /api/raw/export?topic=my-new-repo` and `bin/kipina-pull-raw` verified end-to-end with `sha256sum -c SHA256SUMS`, idempotent re-pull (`unchanged`), and immutable file overwrite refusal on tamper.
- Note on schema naming: knowledge notes use `sourceConversationId`, `sourceCanvasId`, and `supersedesNoteId`, and `/api/briefing` uses `attributedSources`.
