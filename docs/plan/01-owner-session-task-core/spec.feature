Feature: Owner session and task core
  An authenticated owner holds durable conversations and submits idempotent
  bounded tasks in a private workspace without leaking another owner's state.

  Rule: Owner authority and isolation govern every workspace action

    @item-01-001
    Scenario: Unauthenticated request is refused without exposing owner state
      Given a workspace with an existing conversation and task for owner "alice"
      When an unauthenticated caller requests the workspace or submits a task
      Then the request is refused as unauthenticated
      And no conversation or task data is disclosed

    @item-01-002
    Scenario: Owners cannot cross session or task boundaries
      Given owner "alice" has an accepted task and a saved conversation
      When authenticated owner "bob" attempts to read "alice"'s task or conversation
      Then the request is refused
      And "alice"'s records remain unchanged and undisclosed

    @item-01-009
    Scenario: Trusted private-network proxy identity authenticates without accepting spoofed owner headers
      Given the workspace trusts local loopback proxy requests carrying the "Tailscale-User-Login" header (and multi-owner bearer tokens via "KIPINA_TOKENS" or "KIPINA_TOKEN")
      When a loopback request arrives with the "Tailscale-User-Login" header set to "alice"
      Then the workspace authenticates "alice" without requiring a separate sign-in form
      When a request arrives with only spoofed caller-supplied headers ("X-Owner", "X-Forwarded-User", or "X-Tailscale-User")
      Then the request is refused as unauthenticated

  Rule: Conversations persist ordered turns across switches and restarts

    @item-01-003
    Scenario: Owner starts a conversation, submits a turn, and reads it back
      Given authenticated owner "alice" has opened the workspace
      When "alice" starts a fresh conversation and submits the turn "Summarize today's open tasks"
      Then the conversation holds the owner turn and a bounded assistant reply
      And switching to a new conversation preserves the previous conversation's history

    @item-01-004
    Scenario: Committed conversations and tasks survive abrupt restart
      Given authenticated owner "alice" has a saved turn and an accepted task
      When the service restarts abruptly
      Then reading the workspace still returns the same conversation identity, turn, and task identity

  Rule: Task admission is idempotent by stable request identity

    @item-01-005
    Scenario: Eligible task request is accepted with one durable task identity
      Given authenticated owner "alice" has an eligible workspace "main"
      When "alice" submits request "req-1" with instruction "Check release notes" for workspace "main"
      Then the request is accepted with a stable task identity
      And querying the task returns the same instruction and workspace

    @item-01-006
    Scenario: Repeating the same request identity with identical canonical input reuses the task
      Given owner "alice" has already admitted request "req-1" with instruction "Check release notes" for workspace "main"
      When "alice" retries request "req-1" with instruction "  Check release notes  " for workspace "main"
      Then the existing task identity is returned
      And no duplicate task is created

    @item-01-007
    Scenario: Concurrent identical task admissions create exactly one task
      Given authenticated owner "alice" has an eligible workspace "main"
      When two overlapping requests submit "req-race" with the same instruction and workspace at once
      Then both resolve to the exact same single task identity
      And only one task record exists

    @item-01-008
    Scenario: Reusing a request identity with different input produces a usable refusal
      Given owner "alice" has already admitted request "req-1" with instruction "Check release notes" for workspace "main"
      When "alice" submits request "req-1" with instruction "Deploy to staging" for workspace "main"
      Then the request is refused as a conflicting request identity
      And the refusal explains the conflict, includes the "AdmitTask" next-action offer, and tells the owner to use a fresh request identity

    @item-01-010
    Scenario: Admitted tasks advance through atomic durable phase checkpoints and resume safely after abrupt crash
      Given authenticated owner "alice" has admitted a durable task
      When the task commits durable phase checkpoints and audit entries and the process abruptly restarts mid-execution
      Then the task resumes from its last committed checkpoint without duplicating completed phases
      And a read-only audit replay returns the exact ordered sequence of committed task phases

    @item-01-011
    Scenario: Durable tasks delegate execution to a configured Agent Client Protocol (ACP) agent and persist streamed traces
      Given authenticated owner "alice" has admitted a durable task and "KIPINA_ACP_CMD" is set to an executable ACP JSON-RPC 2.0 stdio agent command
      When the task executes its durable run
      Then it spawns the "KIPINA_ACP_CMD" stdio agent, completes the newline-delimited JSON-RPC 2.0 "initialize", "session/new", and "session/prompt" handshake, persists streamed "session/update" tool traces durably, and records the ACP agent identity in the read-only audit replay
      And when "KIPINA_ACP_CMD" is not set the task still completes cleanly offline


