# Kipinä Cycle 07 Black-Box Grading Observations & Surprises

Independent black-box grading of the sealed candidate (`candidate.tar.gz`, SHA-256 `8360f6fbead2910e5bd0e7790cd4023db3de23652fe2986305fedca7217eb370`) passed **33/33** checklist items across Slices 01–05, along with `node --test test/run-tests.mjs` (8/8) and `python3 test/e2e-playwright.py`.

## Observations & Minor Edge Cases

1. **`POST /api/knowledge/:id/supersede` inherits `topics` from the superseded note:**
   When calling `POST /api/knowledge/:id/supersede` with a `topics` field in the JSON body (e.g., `["User experience"]`), the newly created replacement note retained the original note's `topics` rather than adopting the new `topics` array from the supersede request. Tagging the original note with the desired topic or filtering by original topics works as expected.
2. **Static SSR form placeholder in `GET /`:**
   The unauthenticated SSR HTML shell at `/` contains `placeholder='Check release notes'` on the task instruction input. While this string matches the Gherkin example instruction in `@item-01-005`, testing with a distinct secret instruction (`AliceUniqueSecretTaskXYZ`) confirmed zero owner state is disclosed when unauthenticated.
3. **Workspace payload shape for voice sessions:**
   `GET /api/workspace` returns `ok`, `owner`, `conversations`, `tasks`, `activeRoute`, and `message`, without a top-level `voiceSessions` list; voice session state is observed directly via `/api/conversations/:id/voice` and `/api/voice/:id/*`.
4. **Domain event naming:**
   Attribution emits `NoteAttributionRecorded` and canvas creation emits `ModalityTransformed` in `GET /api/events`.
5. **Mattermost bridge adapter environment lookup:**
   `GET /api/bridges/mattermost/status` and `POST /api/bridges/mattermost/action` run inside the Kipinä HTTP server, whereas `post_note_proposal_BANG_` and `mirror_voice_turn_BANG_` in `dist/kipina/bridge/mattermost.mjs` read `KIPINA_MATTERMOST_URL` and `KIPINA_MATTERMOST_BOT_TOKEN` from `process.env` of the invoking Node process when called directly as library functions.
