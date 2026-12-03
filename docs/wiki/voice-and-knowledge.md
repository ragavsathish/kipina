# Voice and Knowledge

## Spoken Interaction (Slice 02)

- Spoken turns reach the same active conversation as typed turns and persist in
  the same ordered history.
- Microphone access and voice listening begin only after an explicit owner
  action — never on page open, reload, or automatic retry.
- Voice sessions belong exclusively to the authenticated owner of the target
  conversation; another owner cannot start, speak into, or stop them.
- An owner can stop or barge-in on an active voice session at any time,
  cancelling any in-flight spoken response and transitioning the session to
  stopped.
- A stopped voice session refuses further spoken turns and guides the owner to
  start a fresh voice session.

## Personal Knowledge (Slice 03)

- Completed turns may be distilled into reviewable knowledge notes owned by the
  same authenticated owner, preserving a link to the source conversation and turn.
- Proposed knowledge notes remain distinguishable from owner-confirmed facts
  until explicitly approved or rejected by the owner.
- Knowledge notes are strictly private to their authenticated owner; another
  owner can never read, search, approve, or reject them.
- The owner can search and filter their own notes by keyword, topic tag, or
  review status, and notes persist across abrupt restarts.
