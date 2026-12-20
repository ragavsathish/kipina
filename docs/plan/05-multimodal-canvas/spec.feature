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

