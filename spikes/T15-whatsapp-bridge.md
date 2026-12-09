# Technical Discovery `T15`: Personal WhatsApp ↔ Mattermost Share & Listen Bridge for Kipinä

**Date:** 2026-12-09  
**Status:** Discovery memo — awaiting operator pick before Spike `T15b` (live QR-paired bridge prototype)  
**Firewall:** Technical Discovery (`spikes/`, outside stack-free `docs/wiki/`).  
**Product Goal:** Preserve the clean mental split — **Mattermost (`ADR-011`) is the private cockpit for you** (Kipinä voice/text thinking, drafts, approvals, private channels), while **WhatsApp is how you share with and listen to specific external people/groups** — without ever leaking private Mattermost channels to WhatsApp and without forcing a heavy Matrix homeserver in the middle.

---

## 1. Core Design Principles & Trust Boundary

1. **Private-by-Default Firewall:** Mattermost channels are strictly private unless explicitly bound to an allowlisted WhatsApp JID (`<phone>@s.whatsapp.net` or `<group>@g.us`). No wildcard bridging.
2. **Two Explicit Outbound Modes (Share):**
   - **Direct Bridged Channel (`#wa-<slug>`):** Posting directly in an explicitly mapped `#wa-*` channel relays to that WhatsApp chat.
   - **Draft → Approve → Send (Recommended from Private Channels / Voice):** Ask Kipinä (by voice or private Mattermost channel) to draft a message for a contact/group → Kipinä posts an interactive preview card in Mattermost with **`[Send to WhatsApp]`** and **`[Cancel]`** buttons (reusing the Mattermost Action Button flow verified in `T14b`) → outbound delivery happens *only* upon explicit click.
3. **Selective Inbound Listening:** Only allowlisted WhatsApp chats/groups forward into their dedicated `#wa-*` Mattermost channels (with sender display name, timestamp, reply context, and optional media/voice-note transcription) and can optionally append to Kipinä's `raw/` capture stream.
4. **Loopback-Only Gateway & Offline Testability:** The WhatsApp gateway binds strictly to `127.0.0.1` / Docker internal network (`--profile whatsapp`). During Löyly clean-room cycles, a zero-dependency `harness/simulators/whatsapp-sim.mjs` twin replaces the live gateway so CI and grading stay 100% air-gapped.

---

## 2. Head-to-Head Comparison (2026 State)

| Option | Protocol & Maintenance | Runtime Footprint | Personal Account Support | Direct to Mattermost? | Fit with Kipinä |
| :--- | :--- | :--- | :---: | :---: | :--- |
| **1. Thin `whatsmeow` Go Sidecar (Recommended)** | Official-grade Go WhatsApp Web multi-device library (`go.mau.fi/whatsmeow`, actively maintained by Tulir / Beeper / Mautrix) | Single Go binary + SQLite auth store (`~25–40 MiB RAM`) | **Yes** (Linked Device QR scan) | **Yes** — thin local REST + Webhook directly to Kipinä / Mattermost | **Best fit:** Minimal RAM, zero extra brokers, actively tracks WhatsApp protocol updates, trivial to pin & simulate |
| **2. WAHA (WhatsApp HTTP API, Docker)** | Dockerized self-hosted REST + Webhook gateway (`NOWEB` / `WEBJS` / `GOWS` engines) | 1 Docker container (`~80–150 MiB RAM` with `GOWS`/`NOWEB`) | **Yes** (QR endpoint + dashboard) | **Yes** — webhook on `message` → Kipinä bridge → Mattermost | **Best fastest prototype:** Zero Go code to write for Spike `T15b`; swap-compatible REST/Webhook contract with a custom `whatsmeow` sidecar |
| **3. `mautrix-whatsapp` (Matrix Bridge)** | Actively maintained Go bridge (`whatsmeow` under the hood) | Requires Matrix homeserver (`Tuwunel`/`Synapse`) + bridge (`~200+ MiB` + extra hops) | **Yes** | **No** — requires Matrix in the middle + second hop to Mattermost | **Overkill:** Adds a whole Matrix stack when Mattermost is already the chosen cockpit (`ADR-011`) |
| **4. `42wim/matterbridge`** | Go multi-bridge with built-in `whatsmeow` | 1 Go binary (`~30 MiB`) | **Yes** | **Yes** | **Avoid:** No upstream release since Jan 2024; bundled `whatsmeow` regularly hits *"WhatsApp version out of date"* (`#2233`) unless self-forked and rebuilt |
| **5. Meta WhatsApp Business Cloud API** | Official Graph API + Webhook (ToS-compliant) | Cloud webhook (0 local WA runtime) | **No** (dedicated business number only; no personal chats/groups) | **Yes** | **Wrong fit** for personal sharing/listening; only relevant if Kipinä ever needs an official business bot number |

> **Operational Risk Note (Personal Linked-Device Protocol):** `whatsmeow` / WAHA pair as a standard WhatsApp **Linked Device** (same mechanism as WhatsApp Web). Keep usage strictly personal, low-volume, and human-initiated (no bulk messaging or automated spam) to avoid WhatsApp account flags.

---

## 3. Proposed Kipinä Integration Architecture (`ADR-012` Candidate)

```text
  Personal WhatsApp (Phone / Contacts / Groups)
         │  (Linked Device E2EE session)
         ▼
  ┌──────────────────────────────────────────────────────────┐
  │  whatsapp-sidecar  (--profile whatsapp, loopback-only)   │
  │  whatsmeow Go binary (or WAHA GOWS) + SQLite device store│
  │  POST /v1/send   ◄───────────────────────────┐           │
  │  Webhook: POST /bridge/whatsapp/inbound ───┐ │           │
  └────────────────────────────────────────────┼─┼───────────┘
                                               ▼ │
  ┌──────────────────────────────────────────────────────────┐
  │  Kipinä Bridge (impl/cljs/kipina/bridge/whatsapp.cljs)   │
  │  • Strict JID ↔ Mattermost Channel allowlist             │
  │  • Private → Share Approval Gate ([Send] / [Cancel])     │
  │  • Optional raw/ capture hook for allowlisted chats      │
  └────────────────────────────────────────────┬─────────────┘
                                               ▼
  ┌──────────────────────────────────────────────────────────┐
  │  Mattermost Team Edition (--profile chat, ADR-011)       │
  │  • Private channels: #thinking, #voice, #approvals       │
  │  • Bridged channels: #wa-family, #wa-friends, ...        │
  └──────────────────────────────────────────────────────────┘
```

### Allowlist Config Shape (`~/.kipina/whatsapp-routes.json`, ignored in git)

```json
{
  "routes": [
    {
      "jid": "120363000000000000@g.us",
      "mattermost_channel": "wa-family",
      "inbound": true,
      "outbound_mode": "direct",
      "capture_to_raw": false
    },
    {
      "jid": "15551234567@s.whatsapp.net",
      "mattermost_channel": "wa-alex",
      "inbound": true,
      "outbound_mode": "approval_required",
      "capture_to_raw": true
    }
  ]
}
```

### Minimal Local Gateway Contract (Shared by `whatsmeow` Sidecar, WAHA Adapter & `whatsapp-sim.mjs`)

- **Outbound:** `POST /v1/messages/send` `{ "to": "<jid>", "text": "...", "reply_to_id": "..." }` → `200 { "message_id": "...", "status": "sent" }`
- **Inbound Webhook:** `POST /bridge/whatsapp/inbound` `{ "message_id": "...", "chat_jid": "...", "sender_jid": "...", "sender_name": "...", "text": "...", "timestamp": "..." }` (HMAC-SHA256 signed with shared local secret)
- **Health / Pairing:** `GET /v1/status` → `{ "connected": true|false, "device_jid": "...", "qr_pending": false }`

---

## 4. Recommended Next Step — Spike `T15b` (Live Prototype)

1. Stand up a 1-file **thin `whatsmeow` Go sidecar** (or `WAHA` container) under `spikes/T15b-whatsapp/` bound strictly to `127.0.0.1`.
2. Pair via terminal QR code once and verify session persistence across container/process restarts.
3. Verify end-to-end flow against a single personal test chat (e.g., WhatsApp "Message Yourself" JID):
   - Inbound WhatsApp message → appears in `#wa-self` in Mattermost within `< 500 ms`.
   - Private Mattermost channel draft → **`[Send to WhatsApp]`** button click → delivers to WhatsApp.
   - Non-allowlisted WhatsApp chat → silently dropped by Kipinä bridge (zero Mattermost noise).
4. Graduate to `ADR-012`, add `--profile whatsapp` to `docker-compose.yml`, add `harness/simulators/whatsapp-sim.mjs` (`@item-sim-008`), and add `@item-04-009` to `docs/plan/spec.feature` before running the next Kipinä cycle.
