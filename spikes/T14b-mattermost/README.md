# Spike `T14b`: Mattermost Team Edition ↔ Kipinä Core Live Bridge Proof

**Status:** **PASSED** (2026-12-08)  
**Images (digest-pinned):**
- `mattermost/mattermost-team-edition:10.5.2@sha256:1281839ccf836dfb2338b0efc9fb3214978d6a786c53ad1d61709e91c37dd090`
- `postgres:16-alpine@sha256:5f667e716d3899b935aa34bea216fafc64aab6aa26636dae2db76881b526e614`

## Measured Results (2 vCPU, 7.8 GB RAM Ubuntu 24.04 VM)

| Metric | Measured Value |
| :--- | :--- |
| **Cold boot + initial schema migration** | `30.3 s` (`30,312 ms`) |
| **Mattermost Team Edition idle RAM** | **`151.8 MiB`** (`0.23%` CPU) |
| **Postgres 16 Alpine idle RAM** | **`64.25 MiB`** |
| **Total 2-container chat stack RAM** | **`216.1 MiB`** |
| **Mattermost WS → Kipinä Core → Threaded Reply + Buttons** | **`138 ms`** |
| **Interactive Approve/Reject Buttons (`props.attachments.actions`)** | Verified (`Approve Note`, `Reject Note`) + in-place post update (`PUT /api/v4/posts/:id`) |
| **Voice turn mirrored to Mattermost thread + `bin/kipina-pull-raw`** | Verified (`interviews/*.md`, `notes/*.md`, `provenance.jsonld`, `sha256sum -c` OK) |

## Re-run

```bash
docker compose -f spikes/T14b-mattermost/docker-compose.yml -p kipina-t14b up -d
node spikes/T14b-mattermost/run-spike.mjs
docker compose -f spikes/T14b-mattermost/docker-compose.yml -p kipina-t14b down -v
```
