@slice-04
Feature: Bi-temporal digital twin, human attribution lineage, and temporal catch-up briefings
  As the authenticated workspace owner
  I want newer confirmed understanding to supersede older notes without erasing history, credit the people (with face and talk links) who inspired each idea, and request time-bounded "catch me up" briefings
  So that my personal digital twin stays temporally accurate, human-connected, and effortless to re-onboard into after days away.

  @item-04-001
  Scenario: Confirming newer understanding supersedes an earlier confirmed note without erasing history
    Given an authenticated owner "alice" with a confirmed note "Barge-in stops voice"
    When "alice" supersedes that note with "Barge-in keeps voice listening"
    Then the earlier note is marked superseded with a valid_to timestamp and excluded from default active search
    And the new replacement note retains its supersedes link to the earlier note
    And the full superseded history remains inspectable on demand

  @item-04-002
  Scenario: Owner attributes a note to a person with portrait and external source talk link
    Given an authenticated owner "alice" with a confirmed note "Frozen specs, throwaway code"
    When "alice" attributes the note to person "Chad Fowler" with portrait and source "Ep. #11: Durable Systems, Disposable Code" at "https://www.youtube.com/watch?v=3SxrSf3W0XQ"
    Then the note displays the attributed person, portrait, talk title, and clickable source link
    And "alice" can filter personal knowledge by person "Chad Fowler"

  @item-04-003
  Scenario: Owner requests a time-bounded catch-up briefing across recent work
    Given an authenticated owner "alice" with recent conversations, admitted tasks, confirmed and superseded notes, and attributed sources
    When "alice" requests a catch-up briefing for the recent time window
    Then the system returns a private summary of recent sessions, task states, decision changes, and attributed sources
    And requesting a briefing does not mutate any stored notes or domain events

  @item-04-004
  Scenario: Digital twin superseding, attribution, and briefings enforce authentication and strict owner isolation
    Given owner "alice" has a confirmed note, a proposed note, and attributed sources
    When an unauthenticated caller or owner "bob" attempts to supersede, attribute, or read "alice"'s briefing
    Then the request is refused without disclosing any private records
    When "alice" attempts to supersede a note that is still "proposed"
    Then the request is refused with a clear reason

  @item-04-005
  Scenario: Bi-temporal lineage, attributions, and atomic event audit survive abrupt restart
    Given owner "alice" has superseded a note and recorded human attribution
    When the service is abruptly restarted
    Then the active confirmed note, superseded history link, person and source attribution, and matching domain audit events all remain intact

  @item-04-006
  Scenario: Owner exports personal digital twin using open-standard W3C vocabularies
    Given owner "alice" has confirmed, superseded, and attributed knowledge notes and owner "bob" has private notes
    When "alice" exports personal knowledge in JSON-LD or N-Quads format
    Then the export contains only "alice"'s notes encoded with open-standard W3C vocabularies (PROV-O, Schema.org, SKOS, Dublin Core) and zero proprietary predicates
    And requesting an unsupported export format is refused with a clear message

  @item-04-007
  Scenario: Owner exports a topic-filtered raw discovery bundle with SHA-256 checksums and W3C provenance for any target repository
    Given owner "alice" has a voice or text conversation tagged for project topic "my-new-repo", a linked knowledge note with topic "my-new-repo", and a human source attribution
    And owner "bob" has private conversations and notes
    When "alice" exports a raw discovery bundle for topic "my-new-repo"
    Then the bundle contains only "alice"'s matching verbatim interviews, notes, attributed sources, W3C JSON-LD provenance, and matching SHA-256 checksums
    And pulling the bundle into an external repository directory writes append-only files verified by SHA256SUMS, skips identical files on repeat pull, and refuses to overwrite modified immutable raw files
    And requesting a raw discovery export without a topic or without authentication is refused

  @item-04-008
  Scenario: Owner approves or rejects proposed digital twin notes, mirrors voice turns, and chats with Pi through the Mattermost bridge while retiring the custom Workspace chat UI
    Given owner "alice" has a proposed knowledge note and a configured Mattermost chat bridge ("KIPINA_MATTERMOST_URL", "KIPINA_MATTERMOST_BOT_TOKEN", optional "KIPINA_MATTERMOST_PUBLIC_URL")
    When "alice" opens "GET /" or inspects "GET /api/bridge/mattermost/status"
    Then "GET /" opens the Voice screen directly without a custom Workspace chat composer or Workspace tab, header navigation shows strictly Voice, Canvas, Knowledge, and Chat (linking to Mattermost when configured), and "GET /api/bridge/mattermost/status" reports configured/connected/chatUrl without disclosing the bot token (and refuses unauthenticated callers with 401)
    When "alice" creates a proposed knowledge note
    Then Kipinä posts the proposal to Mattermost with Approve and Reject actions
    When the chat bridge delivers an authenticated interactive "approve" or "reject" action to "POST /api/bridge/mattermost/action"
    Then the note transitions to confirmed or rejected and the bridge updates the Mattermost post in place
    And unauthenticated (401) or invalid (400) bridge actions are refused without mutating stored notes
    When "alice" completes a spoken voice turn in an active voice session
    Then Kipinä mirrors the spoken turn to Mattermost
    When Mattermost delivers an authenticated chat message (JSON or application/x-www-form-urlencoded webhook/slash-command payload) to "POST /api/bridge/mattermost/message"
    Then Kipinä records the turn in an owner conversation, generates the reply through the configured Pi agent runtime (or offline fallback when Pi is unconfigured), persists any Pi-generated visual presentation (diagram, slides, or canvas) as a durable owner canvas artifact, and returns the reply (plus created "canvas" and "presentation" when present) for Mattermost without maintaining custom chat UI code

  @item-04-009
  Scenario: Owner bridges allowlisted WhatsApp chats with Mattermost via a private-by-default firewall and explicit Send-to-WhatsApp approval gate
    Given owner "alice" has a configured local WhatsApp sidecar ("KIPINA_WHATSAPP_URL", "KIPINA_WHATSAPP_BRIDGE_SECRET") and Mattermost bridge
    When an unauthenticated caller requests "GET /api/bridge/whatsapp/status", "GET /api/bridge/whatsapp/routes", "POST /api/bridge/whatsapp/send", or posts an unsigned or invalid-HMAC payload to "POST /api/bridge/whatsapp/inbound"
    Then Kipinä refuses with HTTP 401 without disclosing bridge secrets or mutating stored state
    When "alice" registers allowlisted WhatsApp routes ("@s.whatsapp.net" or "@g.us" JID mapped to a Mattermost channel with "outboundMode" of "approval_required" or "direct") via "POST /api/bridge/whatsapp/routes"
    Then routes persist durably in SQLite (surviving restart), isolate strictly by owner (bob receives 404 on alice's routes), and refuse invalid JIDs or unsupported modes with HTTP 400
    When the sidecar delivers an HMAC-SHA256-signed inbound WhatsApp message to "POST /api/bridge/whatsapp/inbound"
    Then messages from non-allowlisted JIDs are dropped silently ("action": "dropped") with zero Mattermost posts, while messages from allowlisted JIDs with "inbound": true are forwarded cleanly to their mapped Mattermost channel
    When "alice" submits an outbound share via "POST /api/bridge/whatsapp/send"
    Then non-allowlisted JIDs are refused with HTTP 403 and zero sidecar delivery, "direct" allowlisted routes deliver immediately via sidecar "POST /v1/messages/send" (or fail closed 503 when disconnected), and "approval_required" routes create a durable "pending" draft and post an interactive "[Send to WhatsApp]" / "[Cancel]" Mattermost approval card with zero sidecar delivery until explicit approval
    When the Mattermost bridge delivers an authenticated "send" or "cancel" action for a pending draft to "POST /api/bridge/whatsapp/action"
    Then "send" delivers once via the sidecar, marks the draft "sent", updates the Mattermost post in place, and refuses repeat "send" attempts with HTTP 409 (preventing duplicate WhatsApp messages), while "cancel" marks the draft "cancelled" and updates the post in place with zero sidecar delivery

  @item-04-010
  Scenario: Owner signs into free Mattermost Team Edition via Tailscale SSO using Kipinä Core's GitLab-compatible OAuth2 bridge
    Given Kipinä Core is configured with "KIPINA_OAUTH_CLIENT_ID", "KIPINA_OAUTH_CLIENT_SECRET", and allowlisted "KIPINA_OAUTH_REDIRECT_URI"
    When an unauthenticated caller requests "GET /oauth/authorize" or calls "GET /api/v4/user" without a valid OAuth access token
    Then Kipinä refuses with HTTP 401 and a clear user-facing error without issuing codes or disclosing secrets
    When authenticated owner "alice@example.ts.net" (with "Tailscale-User-Name: Alice Example") requests "GET /oauth/authorize" with an untrusted "redirect_uri", wrong "client_id", or unsupported "response_type"
    Then Kipinä refuses with HTTP 400 and never redirects to an untrusted URL
    When authenticated owner "alice@example.ts.net" requests "GET /oauth/authorize" with valid "response_type=code", "client_id", allowlisted "redirect_uri", and "state"
    Then Kipinä responds with HTTP 302 redirecting to "<redirect_uri>?code=<code>&state=<state>" with "Cache-Control: no-store"
    When Mattermost exchanges the code via "POST /oauth/token" using "application/x-www-form-urlencoded" (or HTTP Basic) client credentials and matching "redirect_uri"
    Then invalid client credentials are refused with HTTP 401, a mismatched "redirect_uri" is refused with HTTP 400, a valid exchange returns HTTP 200 with a bearer "access_token", and replaying the same single-use code is refused with HTTP 400
    When Mattermost fetches "GET /api/v4/user" with "Authorization: Bearer <access_token>"
    Then Kipinä returns HTTP 200 with GitLab-compatible JSON containing a deterministic positive integer "id" (48-bit big-endian prefix of SHA-256 of lowercase email), "username" ("alice"), "email" ("alice@example.ts.net"), "name" ("Alice Example"), and "state" ("active")
    And when OAuth env vars are not configured, "GET /oauth/authorize" and "POST /oauth/token" fail closed with HTTP 503



