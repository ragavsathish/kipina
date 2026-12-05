# Kipinä Core (Clean-Room Modular Monolith)

Kipinä is a private, voice-first thinking companion, bi-temporal digital twin with `UR-07` human attribution, and durable task workspace implemented in Clojure (`ADR-001`–`ADR-007`).

## Architecture (ObneyAI Grain Modular Monolith)

- `kipina.grain`: Malli command/event schema validation (`NFR-06.3`) and Event Modeling primitives.
- `kipina.decider`: Pure zero-I/O Given-When-Then decider & state evolution.
- `kipina.db`: Embedded SQLite WAL event store (`journal_mode=WAL`, `synchronous=FULL`) committing `domain_events` and normalized projections in a single transaction, plus cold-cache replay (`NFR-06.1`) and FTS5 knowledge indexing (`NFR-05.2`).
- C3 Bounded Context Components (`kipina.service.*`):
  - `auth`: `Authorization: Bearer ...` + trusted `Tailscale-User-Login` proxy auth, rejecting unauthenticated callers and spoofed `X-Owner` headers with HTTP `401`.
  - `conversation`: Durable conversations, ordered `TEXT` + `VOICE` turns, uncertain-turn recovery gate, and context compaction holds.
  - `voice`: Explicit voice opt-in, spoken turns, barge-in (`POST /api/voice/{id}/interrupt`) keeping `:listening` open, explicit stop (`POST /api/voice/{id}/stop`) + bounded 5-session diagnostics.
  - `tasks`: Idempotent task admission (`UNIQUE(owner_id, request_id)`), canonical input reuse, conflict refusals, atomic single-route attachment, traces, and path-safe private artifacts.
  - `digital-twin`: Proposed-note review queue, evidence span editing, approve/reject finality, fast keyword/topic/person search, bi-temporal superseding (`valid_to` + `supersedes_note_id`), `UR-07` human attribution, and read-only Catch-Me-Up briefings.
  - `diagnostics`: Server-side input filter preference (`raw` / `voxlock` / `rnnoise`) and 5-session FIFO retention.
- `kipina.ui` & `kipina.tokens`: Hiccup2 SSR + progressive WebMCP client (`form[toolname]` + `navigator.modelContext`) styled exclusively from `tokens.json`.

## Running

```bash
PORT=8901 KIPINA_DB_PATH=/tmp/kipina.db ./start.sh
```

### Authentication Configuration

- `KIPINA_TOKENS`: optional comma-separated `owner=token` pairs (e.g., `alice=secret1,bob=secret2`). Defaults in dev/test mode: `alice-token` -> `alice`, `bob-token` -> `bob`, `owner-token` -> `owner`.
- `Tailscale-User-Login`: accepted when originating from loopback or when `KIPINA_TRUST_TAILSCALE_PROXY=true` (and optional `KIPINA_PROXY_SECRET` matches `X-Tailscale-Proxy-Secret`). Set `KIPINA_TRUST_TAILSCALE_PROXY=false` to disable.
- `X-Owner`: never accepted as authentication; mismatched or unauthenticated `X-Owner` headers return HTTP `401`.

## Verification

```bash
./test.sh
```
