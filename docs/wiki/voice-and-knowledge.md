# Voice and Knowledge

## Spoken Interaction (Slice 02)

- Spoken turns reach the same active conversation as typed turns and persist in
  the same ordered history.
- Microphone access and voice listening begin only after an explicit owner
  action — never on page open, reload, or automatic retry.
- Voice sessions belong exclusively to the authenticated owner of the target
  conversation; another owner cannot start, speak into, or stop them.
- An owner can mute or unmute their microphone, or barge-in during an active
  spoken reply to cancel speech output and return immediately to listening
  without ending the voice session.
- An owner can explicitly stop an active voice session at any time; a stopped
  voice session refuses further spoken turns and guides the owner to start a
  fresh voice session.
- Replies may include a visual presentation rendered on the live response canvas
  alongside spoken output without mutating the underlying conversation history.
- Spoken audio passes through the owner's selected server-side input audio filter
  (enrolled target-speaker isolation or background noise suppression) before voice
  activity detection, turn detection, and speech transcription; filter readiness
  is surfaced explicitly without exposing enrollment samples or embeddings, and
  selecting an unsupported or unready filter is refused without silently
  bypassing filtering.
- During an active voice session, continuous spoken audio is monitored
  automatically for speech activity and semantic end-of-turn completion so
  turns submit hands-free without requiring a manual stop click, and speaking
  during an active reply automatically interrupts playback and returns to
  listening.
- If end-of-turn transcription yields no recognizable speech (for example after
  input-filter suppression of background noise), the stream signals an empty
  transcript cleanly and the voice interface returns immediately from thinking
  to listening with live payload-free microphone/stream feedback. Starting voice
  explicitly unlocks both capture and spoken reply playback within the click
  gesture without ever capturing audio on page load.

## Personal Knowledge and Journal Review (Slice 03 & Discovery)

- Completed turns may be distilled into reviewable knowledge notes owned by the
  same authenticated owner, preserving a link to the source conversation, turn,
  evidence quote span, and confidence score.
- Proposed knowledge notes remain distinguishable from owner-confirmed facts
  until explicitly approved or rejected by the owner; default personal search
  and the knowledge map include confirmed notes only.
- While a note is still proposed, the owner may correct its quoted evidence span
  before approving or rejecting it. Already-reviewed notes refuse re-review or
  evidence edits.
- Knowledge notes are strictly private to their authenticated owner; another
  owner can never read, search, edit, approve, or reject them.
- The owner can search and filter their own notes by keyword, topic tag, or
  review status, and notes persist across abrupt restarts.

## Audio Diagnostics and Retention (Discovery)

- Stopping a voice session automatically records a private audio diagnostic
  summary for that owner, including duration, selected input filter, and any
  dropped audio chunks surfaced truthfully.
- An owner may select their preferred input filter before starting a voice
  session and inspect recorded diagnostic metrics privately.
- Completed audio diagnostics are bounded to the 5 most recent sessions per
  owner; recording a 6th completed session evicts the oldest one.
