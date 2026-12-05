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
    And records a durable domain event for the modality transform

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
    Then the system captures a proposed knowledge note linked back to the canvas artifact and its source conversation

  @item-05-005
  Scenario: Unsupported modality or blank canvas content is refused cleanly
    Given an authenticated owner
    When the owner submits an unsupported modality name or blank canvas content
    Then the system refuses the request with an actionable domain error naming the supported modalities
    And appends zero canvas records or domain events
