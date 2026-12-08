@simulators-world
Feature: Kipinä Simulators World (Realistic Offline External-System Twins)
  As the Löyly verification harness and independent black-box grader
  I want realistic, protocol-faithful, fault-injectable offline twins for every external system Kipinä talks to (OpenAI/Anthropic LLM APIs with SSE streaming & tool calls, ACP JSON-RPC 2.0 coding agents with multi-step progress & cancellation, Tailscale Serve identity proxy, and real Oxigraph SPARQL sidecar)
  So that clean-room builds, black-box grading, and chaos/hardening probes run 100% offline with zero API keys, zero internet egress, and production-realistic wire behavior.

  @item-sim-001
  Scenario: LLM simulator serves realistic OpenAI and Anthropic responses including SSE streaming, tool calls, and rate-limit headers
    Given the LLM simulator is running on an ephemeral local port in default "ok" mode
    When a caller queries health and lists models
    Then health reports ok with simulator "llm-sim" and model list returns realistic OpenAI and Anthropic model objects
    When a caller sends non-streaming OpenAI chat completion and Anthropic messages requests
    Then each returns realistic protocol headers ("x-request-id", "x-ratelimit-remaining-requests"), token usage counts, and a grounded deterministic reply
    When a caller sends an OpenAI chat completion request with stream true
    Then the simulator responds with "text/event-stream" SSE chunks ending in "data: [DONE]"
    When a caller sends an OpenAI chat completion request declaring tools
    Then the simulator responds with a valid protocol-conformant "tool_calls" payload referencing the declared tool
    And reading simulator state reports all recorded requests in order

  @item-sim-002
  Scenario: LLM simulator injects realistic upstream faults and latency via its control plane
    Given the LLM simulator is running
    When the grader switches the simulator control plane to "rate_limit_429"
    Then subsequent completion requests return HTTP 429 with a "retry-after" header and a rate_limit_error payload
    When the grader switches the simulator control plane to "error_503"
    Then subsequent completion requests return HTTP 503 with an overloaded_error payload
    When the grader switches the simulator control plane to "malformed"
    Then subsequent completion requests return HTTP 200 with invalid truncated JSON
    When the grader resets the control plane back to "ok" with reset true
    Then recorded requests are cleared and completions succeed deterministically again

  @item-sim-003
  Scenario: ACP JSON-RPC 2.0 simulator models realistic multi-step tool execution, cancellation, failure, and crash modes
    Given the ACP simulator is launched over stdio
    When a caller sends JSON-RPC 2.0 "initialize", "session/new", and "session/prompt" in default "ok" mode
    Then the simulator streams realistic "session/update" notifications including "tool_call" ("in_progress" then "completed") and "agent_message_chunk" before returning stopReason "end_turn"
    When the simulator is launched in slow mode and receives "session/cancel" while a prompt is in flight
    Then the in-flight prompt finishes cleanly with stopReason "cancelled"
    When the simulator is launched in "fail" mode and receives "session/prompt"
    Then it returns a JSON-RPC error object with code -32000
    When the simulator is launched in "crash" mode and receives "session/prompt"
    Then it terminates abruptly with non-zero exit code 137

  @item-sim-004
  Scenario: Tailscale Serve proxy simulator forwards realistic Tailscale identity headers and supports spoof-header attack injection
    Given a live Kipinä server and the Tailscale proxy simulator targeting it with userLogin "alice"
    When a caller requests "/api/workspace" through the proxy simulator
    Then the proxy forwards realistic Tailscale Serve headers ("Tailscale-User-Login", "Tailscale-User-Name", "Tailscale-User-Profile-Pic", "X-Forwarded-Proto") and Kipinä authenticates owner "alice" with HTTP 200
    When the grader configures the proxy simulator control plane to inject spoofHeader "X-Owner: bob"
    Then requesting "/api/workspace" through the proxy simulator is refused by Kipinä with HTTP 401

  @item-sim-005
  Scenario: Air-gapped Compose topology passes Löyly sandbox validation with zero internet egress
    Given the Simulators World Compose manifest
    When validated with Löyly's sandbox compose validator for service "app"
    Then validation succeeds with an internal-only default network, read-only containers, cap_drop ALL, no host port bindings, and no host bind mounts
    And service "app" uses the sealed Kipinä cycle image ("kipina:cycle-06" or current cycle tag, never a placeholder command like "node --version") wired to "KIPINA_OXIGRAPH_URL" and "KIPINA_LLM_BASE_URL"
    And service "oxigraph" uses the pinned Oxigraph image ("ghcr.io/oxigraph/oxigraph:v0.5.13")

  @item-sim-006
  Scenario: Simulators World is zero-dependency, self-contained, and strictly under anti-bloat limits
    Given all simulator files under the simulators directory
    Then every simulator runs on stock Node 22 built-ins with zero external npm dependencies, zero files exceed 1 MB, and the end-to-end simulator smoke test passes cleanly offline

  @item-sim-007
  Scenario: Mattermost REST API v4 simulator records interactive posts, edits posts in place, and supports fault injection
    Given the Mattermost simulator is running on an ephemeral local port
    When a caller queries "/api/v4/system/ping"
    Then it returns HTTP 200 with status "OK"
    When Kipinä posts a proposed note card with Approve and Reject actions to "/api/v4/posts"
    Then the simulator persists the post and returns HTTP 201 with a generated post ID
    When Kipinä updates that post in place via "PUT /api/v4/posts/<id>"
    Then the simulator updates the post message and sets a non-zero edit_at timestamp
    When the grader configures "/_sim/control" with failStatus 503 and then resets it
    Then requests return HTTP 503 while faulted and succeed again after reset

