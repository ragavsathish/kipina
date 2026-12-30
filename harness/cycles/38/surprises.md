# Kipinä Cycle 38 — Independent Black-Box Grader Notes & Surprises

1. **Paired `Authorization: Bearer` + `X-Owner` header behavior vs. `run-probes.py`:**
   - Unauthenticated requests carrying only `X-Owner: alice` are rejected with HTTP `401` (`Authentication required. Sign in through Tailscale or provide a valid Bearer token.`), satisfying `@item-01-009` ("only spoofed caller-supplied headers").
   - However, pairing a valid `Authorization: Bearer alice-token` with `X-Owner: bob` returns HTTP `200` (authenticating as `alice` and ignoring `X-Owner: bob`, with zero privilege escalation to `bob`) rather than returning HTTP `401`.
   - `harness/probes/run-probes.py` explicitly asserts `401` on paired `Bearer + X-Owner` and also loops over `/api/events` with `urllib.request.urlopen(...).read()`. Because Wave 2 (`@simplify-002`) converted `GET /api/events` into an open-ended `text/event-stream` SSE endpoint, `run-probes.py` hangs for 10s on `GET /api/events` and aborts with `TimeoutError`.

2. **Concurrent JVM startup contention across self-booting probes:**
   - Solo `impl/start.sh` startup takes ~7.6s to answer `GET /health`.
   - When multiple self-booting probes (`probe-slice01.mjs`, `probe-slice02.mjs`, `probe-slice03.mjs`, `probe-slice05.mjs`) were launched concurrently, CPU contention pushed JVM startup past their hardcoded 15s `waitHealthy` / `waitUrl` deadline. Running them sequentially resulted in 4/4 clean passes.

3. **Live DB ordering sensitivity between `probe-ux-golden.mjs` and `probe-visual-mcp.mjs`:**
   - `probe-ux-golden.mjs` asserts `page.locator("#canvasList [data-canvas-id]").count() == 1` when filtering `/canvas` by `slides`.
   - Because `probe-visual-mcp.mjs` creates a `slides` canvas via Pi voice auto-presentation, running `probe-visual-mcp.mjs` before `probe-ux-golden.mjs` on the same SQLite DB would yield 2 slide decks and fail `probe-ux-golden.mjs`. Running `probe-ux-golden.mjs` before `probe-visual-mcp.mjs` passes all 6 live probes cleanly against the shared server.

4. **Knowledge `status` filter and inactive Slice `04-006` route:**
   - `GET /api/knowledge?status=bogus` returns HTTP `200` with `{"notes":[]}` rather than a `400` validation refusal.
   - `GET /api/knowledge/export?format=xml` returns HTTP `404` (`Knowledge note was not found for this owner.`) because Slice `04-006` is not part of Cycle 38's active slices, so `/api/knowledge/:id` matches `:id = "export"`.
