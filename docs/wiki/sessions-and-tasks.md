# Sessions and Tasks

## Conversations and Turns

- A **conversation** is a persistent, ordered sequence of owner and assistant turns
  identified by a stable conversation identity.
- An owner can start a fresh conversation without losing previous conversations,
  and can read or resume any saved conversation belonging to that owner.
- Submitting a nonempty turn appends the owner turn and its bounded reply to the
  selected conversation and survives service restart.

## Task Admission and Idempotency

- A **task request** is an owner's intent to delegate one bounded unit of work
  with a nonempty instruction, an eligible workspace, and a stable request identity.
- An accepted task receives one durable task identity that the owner can inspect.
- Repeating the same request identity with identical canonical input (trimmed
  instruction, workspace, and normalized owner) returns the **same** task identity
  and creates no duplicate task.
- Reusing an existing request identity with **different** canonical input is refused
  with a clear reason.
- Accepted tasks and their conversation history survive abrupt restart without loss.
