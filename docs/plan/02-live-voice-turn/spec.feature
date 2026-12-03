@slice-02
Feature: Live voice turn and explicit microphone lifecycle
  As the authenticated workspace owner
  I want to explicitly start a voice session on an active conversation, speak turns into the same durable history, and interrupt or stop listening on demand
  So that spoken interaction stays private, predictable, and never activates the microphone silently.

  @item-02-001
  Scenario: Voice listening starts only after an explicit owner action
    Given an authenticated owner "alice" with an active conversation
    When "alice" opens the workspace or voice screen without clicking start
    Then no microphone capture is requested and no voice session is started
    When "alice" explicitly starts a voice session on that conversation
    Then a listening voice session is created for that conversation

  @item-02-002
  Scenario: Voice sessions enforce authentication and strict owner isolation
    Given an authenticated owner "alice" with a listening voice session
    When an unauthenticated caller attempts to start, speak into, or stop a voice session
    Then the workspace refuses the request without disclosing session state
    When another authenticated owner "bob" attempts to speak into or stop "alice"'s voice session
    Then the workspace refuses "bob" and leaves "alice"'s session intact

  @item-02-003
  Scenario: Spoken turns persist in the same active conversation as typed turns
    Given an authenticated owner "alice" with a conversation containing a typed turn
    And an active listening voice session on that conversation
    When "alice" submits a spoken transcript turn
    Then the spoken turn and its bounded reply are recorded in order in the same conversation
    And the spoken turn survives a server restart

  @item-02-004
  Scenario: Explicit stop or barge-in ends the voice session and refuses further spoken turns
    Given an authenticated owner "alice" with an active voice session
    When "alice" stops the voice session with reason "barge-in"
    Then the voice session transitions to stopped
    When "alice" attempts to submit another spoken turn to the stopped session
    Then the workspace refuses the turn and guides "alice" to start a new voice session

  @item-02-005
  Scenario: Blank spoken transcripts are refused without polluting conversation history
    Given an authenticated owner "alice" with an active voice session
    When "alice" submits a blank spoken transcript
    Then the workspace refuses the turn with a clear message and records no turn
