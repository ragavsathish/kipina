# Domain Wiki

This wiki defines stack-free domain behavior grounded in [`raw/README.md`](../../raw/README.md).
It describes **what** the personal agent workspace must do, never **how** it is built.

- [Why Kipinä exists](why-kipina.md) captures the owner's core human problem, multi-modality understanding loop, and decision-to-action purpose grounded in [`raw/interviews/2026-12-03-owner-why-interview.md`](../../raw/interviews/2026-12-03-owner-why-interview.md), grounding [slice 05](../plan/05-multimodal-canvas/spec.feature).
- [Owner workspace](owner-workspace.md) defines authenticated owner entry, private scope, and safe visibility for [slice 01](../plan/01-owner-session-task-core/spec.feature).
- [Sessions and tasks](sessions-and-tasks.md) defines durable conversation history, typed turns, and idempotent task admission for [slice 01](../plan/01-owner-session-task-core/spec.feature).
- [Voice and knowledge](voice-and-knowledge.md) defines explicit spoken turn entry and barge-in cancellation for [slice 02](../plan/02-live-voice-turn/spec.feature), and personal knowledge capture, owner review, and private search for [slice 03](../plan/03-personal-knowledge-capture/spec.feature).
- [User and system requirements](requirements.md) captures traditional user stories (`UR-01`–`UR-09`) and system acceptance criteria (`SR-*`) correlated to the Event Model across all discovery surfaces, grounding [slice 04](../plan/04-digital-twin-and-attribution/spec.feature).
- [Problem statements and open tensions](problem-statements-and-tensions.md) clusters recurring pains from `raw/` evidence and records resolved architectural tensions (`Q1`–`Q5`).
- [Session synthesis](session-synthesis.md) distills stack-free domain findings from the December 2026 qualitative coding synthesis (scope boundaries, durable cancellation invariants, and owner governance; full dual-coder report in [`docs/research/2026-12-session-synthesis.md`](../research/2026-12-session-synthesis.md)).
