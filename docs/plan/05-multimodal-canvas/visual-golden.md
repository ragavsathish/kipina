# AWP Voice Screen with MCP App — Visual Golden Contract (`@item-05-008`)

> **Immutable Reference Goldens:**
> - Desktop (`1280×800`): `raw/ux-goldens/awp-v2-client-desktop.png`
> - Mobile (`390×844`): `raw/ux-goldens/awp-v2-client-mobile.png`

This document defines the **normative visual golden contract** for Kipinä's main `/` (Voice + MCP App) screen. Every clean-room cycle and black-box grader treats these invariants as pass/fail acceptance criteria alongside functional tests.

## 1. Above-the-Fold Single-Viewport Fit
- At both **`1280×800`** (desktop) and **`390×844`** (mobile), the full primary stage — **Header + Interactive Canvas + Voice Dock** — MUST fit cleanly inside the initial viewport (`dock.bottom <= viewport.height`) with **`0px` horizontal overflow** and **`0` clipped header controls**.
- All secondary technical panels (Audio diagnostics & input filter selector, Replays, Manual session & WebMCP forms) live inside collapsible `<details>` drawers **below the fold** so the idle screen stays calm and uncluttered.

## 2. Single-Row Header Rhythm
- **Height:** `64px` desktop (`<= 68px`), `56px` mobile (`<= 60px`), strictly single row (`flex-wrap: nowrap`).
- **Left:** Square emerald-bordered mark (`K`) + `Kipinä Voice` (with subtitle `Private coding workspace` hidden on mobile).
- **Right:** `● READY` status dot, icon-only Dark/Light theme toggle, and strictly **4** bordered nav buttons (`Voice · Canvas · Knowledge · Chat`) collapsing cleanly to 4 square icon buttons on mobile (`<= 780px`). Zero `Workspace` tab.

## 3. Seamless Borderless MCP App Stage (Idle vs Saved)
- The main card header displays strictly one clean row: `LIVE RESPONSE` / `Interactive canvas` (or active visual title) on the left and a subtle `MCP APP` pill badge on the right.
- **Idle default state (before any saved visual or voice turn):**
  - Mounts `ui://diagram/main` (`sandbox="allow-scripts"`, opaque origin `"null"`, `0` `getUserMedia` calls) rendering the centered `Voice → Kipinä → Waiting for response` SVG flow.
  - **Matches AWP whitespace serenity:** On an unsaved idle placeholder (no `id`/`canvasId`), the inner `.util-bar` (`Ready`), inner framed `.box` border, and `▸ SOURCE` disclosure are **hidden**, and the idle `#voiceActivity` meter is **hidden** until voice listening starts — so the diagram floats cleanly in pure open whitespace inside the card.
- **Saved / Live Pi visual state (`diagram`, `slides`, `canvas`, `audio_transform`):**
  - Displays the compact single-header utility strip (`vN`, `Promote insight`) and collapsed `▸ SOURCE` toggle.
  - Diagrams strip `flowchart TD|LR`, unwrap `id[Label]` brackets, honor `TD` vertical vs `LR` horizontal layout, render edge labels cleanly, and auto-fit `viewBox` with zero clipping at `390px` and `1280px`.
  - Slides render formatted 16:9 HTML (`<h1>`, `<ul><li>`, `<strong>`, `<code>`, embedded Mermaid `<svg>`) with `Prev`/`Next`, progress dots, and `ArrowLeft`/`ArrowRight` navigation.

## 4. Calm Single-Tier Bottom Voice Dock
- Single horizontal tier (stacked cleanly on `390px` mobile): 16-ray sunburst orb (`K`), `Start when you are ready` / `Audio stays on this machine`, primary emerald `Start voice`, and outlined danger `Stop voice`.
- Zero second-tier filter footer attached to the dock; `#inputFilterSelect` and `#filterReadinessBadge` live inside the collapsible **Audio diagnostics & input filter** drawer below the fold (preserving all Slice 02 filter & diagnostics capabilities while keeping the idle screen visually faithful to `awp-v2-client-desktop.png` and `awp-v2-client-mobile.png`).
