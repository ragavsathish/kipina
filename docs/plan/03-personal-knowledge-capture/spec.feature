@slice-03
Feature: Personal knowledge capture, owner review, and private search
  As the authenticated workspace owner
  I want to distill completed turns into proposed knowledge notes, explicitly approve or reject them, and search my notes by topic or keyword
  So that my personal knowledge stays accurate, source-linked, and strictly private.

  @item-03-001
  Scenario: Completed turn can be distilled into a source-linked proposed knowledge note
    Given an authenticated owner "alice" with a conversation and completed turn
    When "alice" captures a knowledge note with title "Release checklist" and topic "Operations" linked to that conversation
    Then a durable knowledge note is created with status "proposed"
    And the note retains its link to the source conversation

  @item-03-002
  Scenario: Knowledge notes enforce authentication and strict owner isolation
    Given owner "alice" has a captured knowledge note
    When an unauthenticated caller attempts to read, search, or approve knowledge notes
    Then the request is refused without disclosing any notes
    When authenticated owner "bob" attempts to read, approve, or search "alice"'s note
    Then "bob" is refused or sees zero of "alice"'s notes

  @item-03-003
  Scenario: Proposed notes remain distinguishable from confirmed facts until explicitly approved or rejected
    Given owner "alice" has a proposed knowledge note
    When "alice" explicitly approves the note
    Then its status transitions from "proposed" to "confirmed"
    And a second proposed note explicitly rejected by "alice" transitions to "rejected"
    And capturing a note with a blank title is refused with a clear message

  @item-03-004
  Scenario: Owner can search and filter personal knowledge notes by keyword, topic, person, and status
    Given owner "alice" has confirmed and proposed notes tagged with "Architecture" and "User experience" and attributed to people
    When "alice" searches by keyword (including attributed person names) or filters by topic "User experience", person, or status "confirmed"
    Then only matching notes owned by "alice" are returned
    And selecting a note card populates the note review and attribution target ID
    And all notes persist across an abrupt restart
