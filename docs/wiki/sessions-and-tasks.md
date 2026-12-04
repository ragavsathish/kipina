# Sessions and Tasks

## Conversations and Turns

- A **conversation** is a persistent, ordered sequence of owner and assistant turns
  identified by a stable conversation identity.
- An owner can start a fresh conversation without losing previous conversations,
  and can read or resume any saved conversation belonging to that owner.
- Submitting a nonempty turn appends the owner turn and its bounded reply to the
  selected conversation and survives service restart.
- Inline tool activity invoked during a turn is recorded in order between the
  owner message and the assistant reply with its visible completion status.
- If a typed turn is still unresolved or uncertain after an abrupt interruption,
  sending a different message is refused until the owner retries or aborts the
  unresolved turn.
- An owner can compact a conversation's context window using an idempotent
  command identity; if compaction is interrupted by restart, the session enters
  a held state for inspection rather than silently re-running compaction.

## Task Admission, Routing, and Lifecycle

- A **task request** is an owner's intent to delegate one bounded unit of work
  with a nonempty instruction, an eligible workspace, and a stable request identity.
- An accepted task receives one durable task identity that the owner can inspect.
- Repeating the same request identity with identical canonical input (trimmed
  instruction, workspace, and normalized owner) returns the **same** task identity
  and creates no duplicate task.
- Reusing an existing request identity with **different** canonical input is refused
  with a clear reason.
- Accepted tasks emit ordered progress updates through completion or failure, and
  expose owner-only downloadable output artifacts.
- An owner can attach at most one task to their active conversation route (and
  detach it at any time), request spoken narration over a range of progress
  updates, or cancel a non-terminal task. Terminal tasks refuse cancellation.
- Accepted tasks and their conversation history survive abrupt restart without loss.
