# AWP Voice Screen with MCP App — Visual Golden Contract (`@item-05-008`)

> **Immutable Reference Goldens:**
> - Desktop (`1280×800`): `raw/ux-goldens/awp-v2-client-desktop.png`
> - Mobile (`390×844`): `raw/ux-goldens/awp-v2-client-mobile.png`
> - Source Layout Reference: `PiDesignTokens 1.2.0` (`Source Code Pro`, `maxWidth: 1180`, `headerHeight: 64 / 56`)

This document defines the **normative pixel-faithful visual golden contract** matching Original AWP v2's Voice + MCP App screen. Every clean-room cycle and black-box grader enforces these invariants automatically via `harness/probe-ux-golden.mjs`.

## 1. Page Shell & Above-the-Fold Single-Viewport Fit
- Centered stage `max-width: 1180px`, inline padding `40px` desktop (`>= 900px`), `24px` tablet (`600–899px`), `12px` mobile (`< 600px`).
- At both **`1280×800`** (desktop) and **`390×844`** (mobile), **Header + Interactive Canvas + Voice Dock** fit cleanly inside the initial viewport (`dock.bottom <= viewport.height`) with **`0px` horizontal overflow** and **`0` clipped header controls**.
- All secondary controls (Audio diagnostics & input filter selector `#inputFilterSelect` / `#filterReadinessBadge`, Manual session & WebMCP forms) live inside collapsible `<details>` drawers **below the fold**.

## 2. Single-Row Header Rhythm
- **Height:** `64px` desktop (`<= 68px`), `56px` mobile (`<= 60px`), strictly single row (`flex-wrap: nowrap`).
- **Left:** `44px` square emerald-bordered mark (`K`) + `Kipinä Voice` (subtitle `Private coding workspace` hidden on mobile `< 600px`).
- **Right:** `● READY` status indicator (dot-only on mobile), icon-only Sun/Moon theme toggle, and strictly **4** bordered nav buttons (`Voice · Canvas · Knowledge · Chat`) collapsing cleanly to 4 square icon buttons on mobile. Zero `Workspace` tab.

## 3. AWP-Faithful Interactive Canvas Card & Seamless MCP App
- **Outer card:** `border: 1px solid var(--border)`, `border-radius: 18px`, subtle vertical gradient (`linear-gradient(180deg, var(--surface) 0%, var(--bg) 100%)`), padding `20px 24px 12px` desktop / `12px 14px 8px` mobile.
- **Canvas header:**
  - Desktop: `LIVE RESPONSE` eyebrow + `Interactive canvas` (or active visual title) on left; quiet `MCP APP` mono label (plus subtle `Last visual` chip when prior saved visuals exist, or `Reset` chip when viewing a saved visual) on right.
  - Mobile (`< 600px`): compact single-line `Live response` on left and subtle `MCP APP` mono label on right.
- **Clean AWP Idle Load (never hijacked by stale saved canvases):**
  - Opening `/` ALWAYS renders the calm AWP default live MCP App (`ui://diagram/main`, `sandbox="allow-scripts"`, opaque origin `"null"`, `0` `getUserMedia` calls): centered vertical flow `Voice → Kipinä → Waiting for response`.
  - If the owner has prior saved canvases, `/` surfaces a quiet `Last visual` button in the canvas header corner so they can restore it on demand (and `Reset` returns cleanly to the idle flow). During a live voice session, any new Pi visual auto-mounts immediately onto `/`.
- **Borderless Interior for BOTH Idle AND Saved Visuals:**
  - `#voiceMcpHost` fills the full canvas body cleanly with zero giant empty gap above the iframe (`iframe` stretches to fill the stage cleanly).
  - Inside `ui://diagram/main` and `ui://slides/main`: **ZERO nested inner `.box` card border** inside the outer `.live-canvas` card!
  - On idle (`data-idle="true"`): hide `.util-bar` and `.source-toggle` completely so the diagram floats in pure open whitespace.
  - On saved visuals: render the visual cleanly at the top/center of the full borderless stage, with compact quiet `vN · Promote insight · Source` controls tucked cleanly along the bottom edge (zero heavy divider header bar above the diagram).
- **AWP `_ConversationMapPainter` Diagram Styling (`ui://diagram/main`):**
  - Neutral `1.2px` `--strong` border (`#82919B` light / `#46535D` dark), `--raised` fill (`#EEF2F4` light / `#151B20` dark), subtle `4px` corners, generous AWP box proportions (`220×60` on 3-node vertical flows), `--muted` `1.4px` vertical connectors with crisp open chevron arrowheads.
  - Strip `flowchart TD|LR` directives, unwrap `id[Label]` brackets, render edge labels cleanly, and wrap multi-line prose cleanly with **zero mid-sentence `…` truncation** and **zero horizontal clipping** at `390px` and `1280px`.
  - `ui://slides/main` renders formatted 16:9 HTML slides (`<h1>`, `<ul><li>`, `<strong>`, `<code>`, embedded Mermaid `<svg>`) with `Prev`/`Next`, progress dots, and `ArrowLeft`/`ArrowRight`.

## 4. Calm Single-Tier Bottom Voice Dock (Exact AWP `_ConversationDock` Parity)
- Mirrors Original AWP v2 `voice_view.dart` lines 721–877 (`_ConversationDock` + `_PiActivity`):
  - **Idle (`READY`, not connected):** Elevated single-tier card (`border-radius: 16px`, subtle shadow lift), 16-ray sunburst orb (`K`), **`Start when you are ready`** / `Audio stays on this machine`, vertical divider, and **ONLY** the single primary emerald **`Start voice`** button (`#mic`). Both `#muteVoiceBtn` and `#stopVoiceBtn` are **`hidden`** while idle (matching `awp-v2-client-desktop.png` and `awp-v2-client-mobile.png`).
  - **Starting (`STARTING…`):** `#mic` disabled with `Starting…`, header phase `STARTING…`, orb active/animating.
  - **Connected / Active (`LISTENING`, `MUTED`, `THINKING`, `SPEAKING`):** `#mic` hides (`hidden = true`) and **two** controls appear side-by-side in its place:
    1. Outlined **`#muteVoiceBtn`** (`Mute` with mic-off icon when live → `Unmute` with mic icon when muted, `aria-pressed="false|true"`).
    2. Soft danger-tinted **`#stopVoiceBtn`** (`Stop voice` with stop-square icon; compact label on narrow mobile).
  - **Zero `Send turn now` button anywhere:** Pipecat Silero VAD (`stop_secs=0.2`) + `LocalSmartTurnAnalyzerV3` detects end-of-turn automatically over the continuous WebSocket stream.
  - **AWP Mute semantics:** Clicking `Mute` pauses mic PCM chunk transmission (`muted = true`, mic meter drops to `0%`) while keeping the Pipecat WebSocket session connected so Kipinä can finish responding or remain ready. Clicking `Unmute` resumes PCM transmission immediately (`LISTENING`).
  - **Exact AWP phase copy:**
    - `READY`: `Start when you are ready` / `Audio stays on this machine`
    - `LISTENING`: `Conversation active` / `Mute the microphone when privacy is needed`
    - `MUTED`: `Microphone muted` / `Kipinä remains connected and can still respond`
    - `THINKING`: `Kipinä is thinking` / `Working on your request`
    - `SPEAKING`: `Kipinä is responding` / `Response audio is playing`
- `#voiceActivity` starts `hidden` while idle and appears automatically only while actively listening/streaming (`LISTENING` / `MUTED` / `THINKING` / `SPEAKING`).

## 5. Clean `/canvas` Visuals Library (`@item-05-009`)
- **Purpose:** `/canvas` is a calm gallery and archive of every diagram, slide deck, editable canvas, and audio transform Pi (or the owner) created — mirroring `/knowledge`'s clean library rhythm and AWP's quiet aesthetic.
- **Hero header:** Eyebrow `MCP APPS · LIBRARY`, heading `Visuals library`, one calm sentence, primary `+ New visual` button (`#openCreateVisualBtn`), and a single quiet `Visuals` count card (`#canvasCount`). **Zero** `Events` metric card or `Domain events` log table.
- **Filter bar:** Modality filter pills (`All`, `Diagrams`, `Slides`, `Canvas`, `Audio`) plus a live title/content search input (`form[toolname="readCanvas"]`, `#visualSearchInput`) with zero raw `Canvas ID` box.
- **Gallery + Stage layout:**
  - Left/top gallery (`#canvasList`): Clean clickable cards showing visual title, modality badge, version (`vN`), and concise preview snippet (2-column gallery on desktop, clean stacked layout on mobile with `0px` overflow).
  - Right/main stage: AWP-styled `18px`-radius gradient viewer card (`#canvasMcpStage`) mounting the borderless sandboxed MCP App iframe (`sandbox="allow-scripts"`, `window.origin === "null"`, zero nested inner `.box` border).
  - Stage header shows visual title, modality pill, version badge (`vN`), and crisp action buttons: **`Edit`** (`#openEditVisualBtn`) and **`Promote to Knowledge`** (`#openPromoteVisualBtn`).
  - Below the stage: a collapsed `<details id="versionHistoryDrawer">` (`Version history (vN)`) revealing chronological append-only snapshots on demand.
- **Clean `<dialog>` Modals (zero permanent inline CRUD cards below the stage):**
  - `#createVisualModal` (`form[toolname="transformReply"]`): modality select (`diagram`, `slides`, `canvas`, `audio_transform`), title, content textarea, and an optional human-friendly `<select name="conversationId">` populated with recent conversation titles (auto-defaults cleanly if blank or creates a default conversation if needed; zero raw ID typing required).
  - `#editVisualModal` (`form[toolname="saveCanvasEdit"]`): hidden `canvasId` auto-bound to active visual, prefilled `content` textarea, and optional `Edit note`.
  - `#promoteVisualModal` (`form[toolname="promoteCanvasInsight"]`): hidden `canvasId` auto-bound to active visual, prefilled `Insight title` & `Insight summary`.

