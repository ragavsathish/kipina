# Kipinä Cycle 17 Grading Observations (`19/20` Pass, `02-008` Fail)

## Summary
- **Candidate SHA-256**: `a44c3d5aea12cff840f59a3c3248f5f9e0b5b60d129d909c1e71a381a297d01b`
- **Score**: `19/20` (`01-001`..`01-012` `12/12`, `02-001`..`02-007` `7/7`, `02-008` `fail`)
- **Runtime**: Zero Clojure `run!` / startup warnings (`stderrRunWarnings=0`), clean SIGKILL crash-recovery and zero-orphan ACP subprocess cancellation (`61ms` post-spawn cancel; `9/9` concurrent `3x3` pre-spawn cancel), and `10ms` WebRTC barge-in via `pipecat-sim.mjs`.

## Failure (`02-008`)
1. **`GET /voice/deck-widget.js` click does not trigger offer flow or render button styles**: When executed inside a Node `vm` DOM/WebRTC/fetch sandbox, initial load correctly renders the 4 phases (`READY LISTENING THINKING SPEAKING`), `"Audio stays on this machine"`, `.filesUsed`, `"Start voice"`, and `"Stop voice"` with `0` `getUserMedia`/`RTCPeerConnection`/`fetch` calls. However, the script embeds no CSS for a filled mic button or outlined `"Stop voice"` button, and clicking `.mic` only toggles the button's `textContent` between `"Start voice"` and `"Stop voice"` without calling `getUserMedia`, `RTCPeerConnection`, or `fetch('/api/voice/offer')`.

## Non-blocking Observations & Edge Cases
1. **`GET /` CSS `:root` omits `--font-family`**: While `GET /voice` defines `--font-family:system-ui;` in `:root` (0 missing CSS vars), `GET /` uses `font-family:var(--font-family)` on `body` without defining `--font-family` in `/` `:root`.
2. **`GET /voice` lacks client `<script>` and `role="alert"` blocks**: Static HTML includes all 3 `<form toolname="...">` forms, CSS variables, filled `.mic` / outlined `.stop` styles, and zero auto-`getUserMedia`, but omits client-side form JS and `role="alert"` containers.
3. **`02-006` offline reply text**: Context-bound `POST /api/voice/:id/turns` performs genuine read-only file matching across the registered `loyly` repo (citing `23` files for a broad query and `6` files for `"INV-1"` with zero SHA-256 mutations) and returns `allowedTools` + `filesUsed` in the JSON response, while the stored conversation assistant turn uses the deterministic offline echo (`"I recorded your message: ..."`).
4. **`02-003` turn JSON schema**: Typed and spoken turns persist in order in the shared conversation across `SIGKILL` restarts, serialized as `{role, content}` without a `modality` field on `GET /api/conversations/:id`.
