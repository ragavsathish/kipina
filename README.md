# Kipinä

**Kipinä** (*Finnish: "spark"*) is a compact, 3-slice rewrite of the personal agent workspace — built with [Löyly's Lean Daily Loop](https://github.com/ragavsathish/loyly/blob/main/docs/wow/adopt.md) (Module A Discovery + Modules B/D Specs, Affordances & Fast Senses).

## Why 3 Slices (Anti-Explosion Rules)

1. **One stack first:** Single web workspace (PWA) + single backend runtime + single `docker-compose.yml` deploy.
2. **WIP limit = 1:** Do not open Slice `N+1` until Slice `N` is running live and passes its gate.
3. **Discovery before specs:** Every slice under `docs/plan/` must be grounded in `docs/wiki/index.md` with zero implementation vocabulary in `docs/wiki/`.
4. **Zero vendored bundles in git:** Never commit multi-MB HTML/JS bundles (`excalidraw`, `mermaid`, `marp`) into `impl/`.
5. **Lean Daily Loop (~60s):** Iterate incrementally day-to-day using `harness/verify.sh`; reserve full clean-room regeneration for release milestones.

## 3-Slice Roadmap to Retire v1

| Slice | Context | Goal | Status |
| :--- | :---: | :--- | :---: |
| **01 — Owner Session & Task Core** | `core` | Authenticated owner opens workspace, submits durable turns & idempotent tasks, survives restart | **Active** |
| **02 — Live Voice Turn** | `voice` | Explicit browser mic button starts a spoken turn and records it in Slice 01's durable history | Parked until 01 is live |
| **03 — Personal Knowledge Capture** | `knowledge` | Completed turns are extracted, searchable, and reviewable by the owner — retire v1 here | Parked until 02 is live |

Everything outside these 3 slices lives in [`PARKING_LOT.md`](PARKING_LOT.md).

## Read Order

1. **Discovery (stack-free):** [`docs/wiki/index.md`](docs/wiki/index.md)
2. **User journey & invariants (Allium 3):** [`specs/owner-workspace.allium`](specs/owner-workspace.allium)
3. **Slice 01 contract:** [`docs/plan/01-owner-session-task-core/spec.feature`](docs/plan/01-owner-session-task-core/spec.feature) + [`affordances.yaml`](docs/plan/01-owner-session-task-core/affordances.yaml)
4. **Architecture, OSS eval & ADRs (Clojure accepted):** [`docs/architecture/c4-architecture.md`](docs/architecture/c4-architecture.md), [`stack-and-oss-eval.md`](docs/architecture/stack-and-oss-eval.md), [`decisions.md`](docs/architecture/decisions.md)
5. **Voice Compose & Apple Silicon MLX broker:** [`docs/voice-compose.md`](docs/voice-compose.md)

## Quick Verification

```sh
./harness/verify.sh
```
