# Technical Discovery `T14`: Open-Source Slack-Equivalent Chat Frontend for Kipinä

**Date:** 2026-12-07  
**Status:** Research complete — awaiting operator pick before Spike `T14b` (live bridge prototype)  
**Firewall:** Technical Discovery (`spikes/`, outside stack-free `docs/wiki/`).  
**Product Goal:** Avoid building and maintaining yet another web/mobile chat UX. Keep Kipinä's simplified **Voice UX** for live spoken turns and **Kipinä Core** (`kipina:cycle-06`) as the durable brain (Digital Twin, W3C KG, ACP tasks, multimodal canvas, repo-agnostic `raw/` export), while adopting a battle-tested **open-source Slack equivalent** with first-class bot/agent/MCP integrations and native mobile + desktop apps for async text chat.

---

## 1. Evaluation Criteria (Kipinä Audience-of-One)

1. **First-class Bot / Agent / Streaming / MCP Integration:** Clean real-time event API (WebSocket or long-polling event queue), markdown/code/file attachments, message edits (for token streaming & ACP task progress updates), slash commands / `@mentions`, and MCP/agent readiness.
2. **Domain Fit with Kipinä & Löyly Discovery:** Maps cleanly to per-project discovery (`#project-slug` → `bin/kipina-pull-raw`), durable tasks, and Digital Twin note capture without drowning in flat-channel noise.
3. **Self-Hosting Footprint & Ops Simplicity:** Single-user private deployment over Tailscale (`docker-compose.yml`), backup story, RAM/CPU footprint.
4. **Native Mobile & Desktop UX:** Polished iOS, Android, macOS/Linux desktop, and web clients out of the box (including push notifications and voice-note/file attachments).
5. **License & Zero Rug-Pull Risk:** Truly open-source self-hosting without crippling paywalls on bots, history, or API access.

---

## 2. Head-to-Head Comparison (2026 State)

| Platform | License | Runtime & Footprint (1 User) | First-Class Bot / Agent / MCP Integration | Mobile & Desktop UX | Fit with Kipinä |
| :--- | :--- | :--- | :--- | :--- | :--- |
| **1. Zulip** | **Apache 2.0** (100% OSS, no enterprise feature gating on core) | Python/Django + Postgres + Redis + Memcached + RabbitMQ (`~1.5–2 GB RAM` default; tunable lower in Docker) | **Excellent:** Real-time Events Queue API (powers official clients), clean REST + outgoing webhooks, official [`zulip/zulipmcp`](https://github.com/zulip/zulipmcp) for `@mentionable` AI agents, message editing for live streaming/progress | **Excellent:** Native **Flutter** mobile app (iOS/Android), Electron desktop, fast keyboard-driven web UI | **Best domain fit:** `Channel → Topic` threading maps **1:1** to Kipinä `#project-slug` raw discovery, conversations, and durable tasks |
| **2. Mattermost (Team Edition)** | **MIT** (Team Edition core; Enterprise features commercially gated in v11+) | **Go binary + Postgres** (`~300–500 MB RAM`, 2 containers total) | **Best-in-class AI/Slack parity:** Official [`mattermost-plugin-agents`](https://github.com/mattermost/mattermost-plugin-agents) (multi-LLM + **built-in Mattermost MCP server** + streaming replies), Slack-compatible webhooks, Bot Accounts + WebSocket events, interactive buttons/dialogs | **Excellent:** Closest UX to Slack; mature native iOS, Android, Desktop, Web | **Best ops + Slack-UX fit:** Lightest full Slack clone (Go + Postgres), native interactive cards/buttons for approving Digital Twin notes (`approve`/`reject`) |
| **3. Matrix (`Tuwunel` + `Element X`)** | **Apache 2.0** (`Tuwunel` Rust homeserver) / **AGPL-3.0** (`Element X`) | **Rust single binary + embedded RocksDB** (`~50–150 MB RAM`, 1 container, zero Postgres) | **Strong protocol, higher bot friction:** Open Matrix spec, `matrix-bot-sdk` / Appservices, Simplified Sliding Sync; *caveat:* E2EE rooms add key-verification friction for bots (disable E2EE on private Tailscale rooms to keep bots simple) | **Very Good:** `Element X` (fast Rust SDK mobile), `Element Desktop`, built-in `Element Call` VoIP | **Best lightweight + open-standard fit:** Ultra-low RAM (`~100 MB`), aligns with Kipinä's open-standards ethos (`ADR-009` W3C), but weaker threading & interactive cards than Zulip/Mattermost |
| **4. Rocket.Chat** | MIT core (heavy enterprise gating) | Node + MongoDB replica set (`~1.5–2.5 GB RAM`) | Apps-Engine (TypeScript), webhooks, REST/realtime | Good, but busier UI (omnichannel/support-desk focus) | **Weakest fit:** MongoDB replica-set ops overhead + enterprise gating for a 1-user setup |

---

## 3. Deep Dive on the Top Two Picks

### Option A — **Mattermost Team Edition** (Recommended if you want classic Slack UX + lowest ops + interactive buttons)
- **Why it shines for Kipinä:**
  - **2-container stack** (`mattermost-team-edition` Go binary + `postgres:16`), ~400 MB RAM — drops straight into Kipinä's `docker-compose.yml` under `--profile chat`.
  - **Interactive message actions (buttons/menus):** When Kipinä proposes a Digital Twin note or asks for approval before an ACP task, Mattermost renders clickable **Approve / Reject / Supersede** buttons directly inside the thread — zero custom UI code!
  - **First-class AI & MCP ecosystem:** Official `mattermost-plugin-agents` supports streaming replies, tool calls, and ships a built-in MCP server, OR a tiny ~150-line **Kipinä Mattermost Bridge** (`WebSocket` + `REST` bot token) routes messages directly into `POST /api/conversations/:id/turns`, `POST /api/tasks`, and `POST /api/knowledge`.
- **Watch-outs:**
  - Mattermost has tightened Enterprise Edition gating in v10/v11 (SSO/SAML/advanced compliance are paid), though **Team Edition (MIT)** remains free and unrestricted for single-user self-hosting (unlimited history, bots, webhooks, channels, mobile apps).

### Option B — **Zulip** (Recommended if you want 100% Apache 2.0 + Topic-First Discovery Alignment)
- **Why it shines for Kipinä:**
  - **Zero licensing/rug-pull risk:** 100% Apache 2.0 across server, web, desktop, and mobile.
  - **Topics are first-class:** Every message belongs to `(Channel, Topic)` — e.g. Channel `#discovery`, Topic `my-new-repo` maps **1-to-1** to Kipinä's `GET /api/raw/export?topic=my-new-repo`! Every conversation stays cleanly separated without Slack's flat-channel chaos.
  - **Official MCP & Real-Time Events API:** `zulip/zulipmcp` + the exact long-polling event queue that powers Zulip's own apps (including message updates for streaming LLM/ACP output).
  - **Bonus:** Zulip's modern mobile app is built in **Flutter** — aligns with Kipinä's existing Flutter interest.
- **Watch-outs:**
  - Heavier multi-container stack (`zulip` + `postgres` + `redis` + `memcached` + `rabbitmq`, ~1.5–2 GB RAM).
  - No native Slack-style interactive action buttons inside messages (uses emoji reactions or `@kipina approve <id>` / slash replies instead).

### Option C — **Matrix (`Tuwunel` + `Element X`)** (Honorable Mention — Ultra-Lightweight & Open Protocol)
- Best if **<150 MB RAM** and **100% open protocol** (matching `ADR-009` W3C RDF/PROV-O) outweigh Slack-like UX and interactive bot cards. Disable E2EE on private Tailscale-only rooms so Kipinä's bot adapter stays stateless and simple.

---

## 4. Clean Architecture: Keeping Kipinä Core Decoupled (Adapter + Simulator)

Regardless of which chat platform you pick, Kipinä Core stays **100% chat-platform-agnostic** behind a thin **Chat Bridge Adapter** (`impl/cljs/kipina/bridge/<platform>.cljs`):

```text
[Mattermost / Zulip / Matrix]  <-- WebSocket / Events API -->  [Kipinä Chat Bridge]
   (Native Mobile/Desktop/Web)                                         │
                                                                       ▼
                                                            [Kipinä Core HTTP API]
                                                    /api/conversations, /api/tasks (ACP),
                                                    /api/knowledge, /api/raw/export
```

- **Simulators World (`harness/simulators/`):** We add a deterministic `chat-sim` (speaking the chosen platform's webhook/WebSocket/events wire protocol) so Kipinä's bridge is clean-room graded 100% offline with zero live chat server required during CI/cycles.
- **Voice stays pure:** Kipinä's simplified Voice UX remains dedicated to live low-latency spoken turns, and automatically mirrors transcripts into the same conversation/topic in your chosen chat app!

---

## 5. Recommended Next Step (Spike `T14b`)

Pick **Mattermost Team Edition** (Slack-identical UX + interactive Approve/Reject buttons + 2-container Go/Postgres footprint) **or** **Zulip** (100% Apache 2.0 + `Channel → Topic` discovery alignment + `zulipmcp`) **or** **Matrix/Tuwunel** (~100 MB Rust + open protocol), and we will run a disposable **Spike `T14b`** proving:
1. Live bidirectional message + streaming/edit + ACP task progress + Digital Twin capture over Docker Compose.
2. Exact idle RAM/boot measurements on this VM.
3. Mirroring a Kipinä Voice turn into the chat thread + pulling it back via `bin/kipina-pull-raw`.
