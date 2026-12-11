# Kipinä Cycle 15 Grading Surprises & Observations

1. **01-012 Concurrent Pre-Spawn Race Cancel Failure (Blocking):**
   - Post-spawn cancellation of a single slow `acp-sim.mjs` task cleanly killed the subprocess within ~46–55 ms (`0` remaining processes), and cancelling an already-`completed` or already-`cancelled` task consistently returned `409`.
   - Sequential pre-spawn race cancels (`0ms`, `10ms`, `50ms`) left `0` orphan processes and remained `"cancelled"`.
   - However, submitting 3 slow `acp-sim.mjs` tasks **concurrently** (`Promise.all`) and cancelling them immediately at `0ms`, `10ms`, and `50ms` reproducibly failed across three independent runs:
     - In runs 2 and 4 (`task-43`, `task-59`), **2 orphan processes (`sh -c node /sim/acp-sim.mjs` + `node /sim/acp-sim.mjs`)** remained alive 1.5s after cancellation.
     - In run 3 (`task-53`), one of the concurrent race-cancelled tasks (`fb8bbd11-f3df-470d-9dc8-3f760d24c2e7`) ended in `"failed"` instead of `"cancelled"`.

2. **02-003 Turn Modality Representation (`JSON` vs SSR HTML):**
   - `GET /api/conversations/:id` and `GET /api/workspace` return turn objects with `{role, content}` and omit a `modality` field in the JSON API response, whereas SSR HTML on `GET /` renders explicit `VOICE` and `TEXT` modality pills for spoken vs typed turns.

3. **02-008 Hiccup Single-Quoted Attributes:**
   - `GET /voice` renders Hiccup SSR HTML with single-quoted attributes (`<form toolname='startVoiceSession'>`, `<form toolname='submitSpokenTurn'>`, `<form toolname='stopVoiceSession'>`), which is valid HTML5.
   - `GET /voice/deck-widget.js` mounts via `document.currentScript.parentElement` and attaches click handlers only; VM execution confirmed `0` `getUserMedia`, `0` `RTCPeerConnection`, and `0` voice session `POST` calls on load, and `1` explicit flow upon clicking `#kipina-mic`.

4. **01-005 Arbitrary Workspace Names:**
   - `POST /api/tasks` with `workspace: "nonexistent-ws"` was observed during exploratory probing (non-blocking relative to `01-005` spec, which tests eligible `"main"`).

5. **02-007 Sub-300ms Barge-in & Single-Use Offer Token:**
   - `POST /api/voice/:id/barge-in` consistently completed in `11.8ms`–`20.8ms` against `pipecat-sim.mjs` (well under the `300ms` SLA), and `X-Voice-Token` replay on `POST /api/voice/offer` strictly returned `401` after first consumption.

6. **Container Startup Warning:**
   - `impl/start.sh` emitted `WARNING: run! already refers to: #'clojure.core/run! in namespace: kipina.acp, being replaced by: #'kipina.acp/run!` on stderr at boot (~5.25s cold start to `/health` 200).
