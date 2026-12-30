@slice-05 @multimodal-canvas
Feature: Multi-Modality Understanding & Collaborative Canvas
  As the authenticated workspace owner (UR-03),
  I want to transform any conversation reply into a diagram, interactive slides,
  an editable collaborative canvas, or an audio transform inside an isolated view,
  edit it with version history, and capture insights or delegate tasks from it.

  @item-05-001
  Scenario: Transforming a conversation reply into a requested understanding modality
    Given an authenticated owner with an existing conversation and assistant reply
    When the owner requests a modality transform of type "diagram", "slides", "canvas", or "audio_transform"
    Then the system persists an owner-scoped canvas artifact at version 1 linked to the source conversation
    And records a durable "CanvasCreated" domain event visible on canvas readback ("GET /api/canvas/:id") and reflected in owner "eventCount" ("GET /api/canvas")

  @item-05-002
  Scenario: Collaborative canvas edits preserve append-only version lineage
    Given an authenticated owner with an existing canvas artifact at version 1
    When the owner saves an updated canvas content payload
    Then the system persists version 2 without overwriting version 1
    And reading the canvas history returns both version 1 and version 2 in chronological order

  @item-05-003
  Scenario: Canvas views enforce owner isolation and sandboxed command boundaries
    Given a canvas artifact owned by alice
    When an unauthenticated caller or bob attempts to read or edit alice's canvas
    Then unauthenticated callers receive HTTP 401 and bob receives HTTP 404 without leaking existence

  @item-05-004
  Scenario: Promoting a canvas insight into personal knowledge or a delegated task
    Given an authenticated owner viewing a saved canvas artifact
    When the owner promotes a summary insight from the canvas into personal knowledge
    Then the system captures a proposed knowledge note linked back to both "sourceCanvasId" and "sourceConversationId" on creation and on subsequent "GET /api/knowledge" and "GET /api/knowledge/:id" readback

  @item-05-005
  Scenario: Unsupported modality or blank canvas content is refused cleanly
    Given an authenticated owner
    When the owner submits an unsupported modality name or blank canvas content
    Then the system refuses the request with an actionable domain error naming the supported modalities
    And appends zero canvas records or domain events (leaving both canvas count and owner "eventCount" unchanged)

  @item-05-006
  Scenario: First-party MCP Apps render canvas artifacts in a sandboxed host with JSON-RPC 2.0 postMessage lifecycle and theme sync
    Given an authenticated owner with a saved canvas artifact of modality "diagram", "slides", "canvas", or "audio_transform"
    When the owner lists "GET /api/mcp-apps" and fetches the matching "ui://" app resource via "GET /api/mcp-apps/resource"
    Then Kipinä returns the first-party MCP App catalog ("ui://diagram/main", "ui://slides/main", "ui://canvas/main", "ui://audio-transform/main") and serves sandboxable HTML with a strict Content-Security-Policy while refusing unauthenticated callers (401) and unknown or non-ui URIs (400 guiding callers to "GET /api/mcp-apps", 404 unknown)
    When the owner renders the artifact inside "/canvas" or "/voice"'s interactive canvas
    Then the browser mounts the MCP App inside an opaque-origin sandboxed iframe ("sandbox=allow-scripts" without "allow-same-origin"), completes the MCP Apps JSON-RPC 2.0 handshake ("ui/initialize" and single "ui/notifications/tool-result" delivery per mount), syncs Dark/Light theme updates ("ui/notifications/host-context-changed"), and routes only declared owner canvas commands ("saveCanvasEdit", "promoteCanvasInsight") through authenticated Kipinä Core APIs while refusing undeclared tool calls

  @item-05-007
  Scenario: Main voice screen renders an AWP-grade live MCP App from load, cleans up diagram and slide renderers, and auto-presents Pi voice visuals
    Given an authenticated owner opens "/" or "/voice" with strict CSP first-party MCP Apps enabled
    When the page loads before any microphone capture is requested
    Then the main "Interactive canvas" mounts a live sandboxed MCP App iframe ("sandbox=allow-scripts", "MCP APP" badge, zero duplicate outer/inner title headers, and audio filter selector tucked out of the canvas header) rendering the clean default "Voice -> Kipinä -> Waiting for response" flow via "ui://diagram/main" and offering a subtle "Last visual" button whenever saved visuals exist (plus "Reset" to return to the clean idle canvas)
    When "ui://diagram/main" renders a Mermaid flowchart ("flowchart TD" or "flowchart LR" with "id[Label]" nodes and edge labels), a "sequenceDiagram", a "stateDiagram-v2", or plain-text prose
    Then the SVG strips the diagram directive, renders clear structured shapes/arrows (honoring TD vertical vs LR horizontal flowcharts, participant lifelines/messages for sequence diagrams, and state nodes/transitions for state diagrams) without mid-sentence truncation or right-edge clipping across desktop and 390px mobile, and keeps raw source collapsed behind a "Source" toggle
    When "ui://slides/main" renders a multi-slide Markdown deck separated by "---"
    Then the slide stage renders formatted 16:9 HTML headings, bullet lists, inline code/bold, and embedded mermaid blocks (never printing raw "#" or "-" Markdown syntax verbatim) with Prev/Next controls and keyboard ArrowLeft/ArrowRight navigation
    When the owner speaks a voice turn that asks Pi to visualize, diagram, or present slides and the Pi agent bridge returns a structured "presentation" alongside the spoken reply
    Then Kipinä persists the presentation as a durable owner canvas artifact linked to the conversation, returns both the concise spoken "reply" and the created "canvas"/"presentation" on "POST /api/voice/:voiceSessionId/turns", and "/voice" mounts that MCP App directly onto the main screen while Kokoro speaks
    When a new visual canvas is created or updated after "/" has loaded (for example from Mattermost chat)
    Then Kipinä pushes the owner-scoped canvas event in real time over the authenticated Server-Sent Events stream ("GET /api/events", refusing unauthenticated callers with 401 and never delivering one owner's events to another owner) and the open "/" screen mounts the newer visual live inside "#voiceMcpHost" without polling or losing clean idle startup on fresh page loads

  @item-05-008
  Scenario: Main voice screen with MCP App adheres closely to the AWP visual golden contract across desktop and mobile
    Given an authenticated owner opens "/" at desktop (1280x800) and mobile (390x844) viewports (both with empty history and when prior saved canvases exist)
    When the voice screen renders against "docs/plan/05-multimodal-canvas/visual-golden.md" and "raw/ux-goldens/awp-v2-client-*.png"
    Then the single-row header, 18px-radius gradient Interactive canvas (max-width 1180px), and single-tier Voice dock all fit cleanly above the fold within the initial viewport with 0px horizontal overflow and 0 clipped navigation controls
    And "/" starts cleanly on the borderless idle "ui://diagram/main" MCP App ("Voice -> Kipinä -> Waiting for response" in AWP neutral surface/border styling, hidden utility bar and Source disclosure, hidden idle stream meter, and "#inputFilterSelect"/"#filterReadinessBadge" inside a collapsible drawer below the fold) while offering a quiet "Last visual" control when saved visuals exist
    And ".live-canvas" on "/" stays 100% dedicated to the live MCP App with zero inline "HEARD" or "REPLY" chat transcript boxes inside the canvas (written chat lives in Mattermost, replies are spoken aloud, and requested visuals mount directly in the MCP App)
    And the bottom Voice dock replicates Original AWP v2 "_ConversationDock": while idle ("READY"), only the single primary "Start voice" button is visible ("#muteVoiceBtn" and "#stopVoiceBtn" are hidden); once streaming connects over the continuous Pipecat WebSocket stream, "Start voice" hides and "Mute"/"Unmute" ("#muteVoiceBtn") plus "Stop voice" ("#stopVoiceBtn") appear side-by-side with zero "Send turn now" button, muting pauses mic PCM transmission ("MUTED" phase, "Microphone muted") while keeping the stream open, and "Stop voice" returns cleanly to idle
    When the owner opens "Last visual" or mounts a saved diagram or slide visual on "/"
    Then the visual renders borderlessly without a nested inner card box or giant vertical dead gap, shows compact bottom-edge utility controls ("vN", "Promote insight", collapsed "Source"), offers a "Reset" control to return to the clean idle canvas, and causes zero horizontal clipping across desktop and 390px mobile

  @item-05-009
  Scenario: Canvas screen serves as a full-screen calm Visuals Library gallery without raw ID inputs or domain-event clutter
    Given an authenticated owner has saved diagrams, slides, or canvases created from Pi voice turns or manual creation
    When the owner opens "/canvas" at wide desktop (1440x900), standard desktop (1280x800), and mobile (390x844) viewports
    Then "/canvas" uses the full viewport width and height with a clean "Visuals library" header (single "Visuals" count card and "+ New visual" button, zero "Events" counter or "Domain events" log panel), modality filter pills ("All", "Diagrams", "Slides", "Canvas", "Audio"), live search filter, zero visible raw "Canvas ID" or "Conversation ID" text inputs, and zero inline CRUD form cards sitting permanently below the stage
    And displays an independently scrollable saved-visuals sidebar alongside a full-height borderless AWP-styled sandboxed MCP App viewer ("sandbox=allow-scripts", opaque origin "null", zero nested inner ".box" border) whose iframe stretches cleanly to fill the viewer stage
    When the owner clicks "Expand" ("#toggleExpandVisualBtn") in the viewer header
    Then the viewer expands to occupy the full viewport width and height (hiding the hero, filter bar, and sidebar), and clicking "Exit fullscreen" or pressing Escape restores the gallery split
    When the owner clicks a visual card in the gallery, opens "Edit" or "Promote to Knowledge", or clicks "+ New visual"
    Then "Edit" and "Promote to Knowledge" open clean "<dialog>" modals pre-bound to the active visual (without exposing a raw Canvas ID field), "+ New visual" opens a clean "<dialog>" modal with modality selection and optional human-friendly conversation picker, and a collapsible "Version history" drawer ("<details>") displays chronological "v1..vN" snapshots
    And every declared WebMCP action ("readCanvas", "transformReply", "saveCanvasEdit", "promoteCanvasInsight") and Slice 05 REST API remains intact with 0px horizontal overflow across desktop and 390px mobile

