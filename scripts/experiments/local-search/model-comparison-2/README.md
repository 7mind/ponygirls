# The second comparison of models, with and without `recall`

Protocol: `docs/drafts/20261206-1215-session-index-and-recall-proxy/model-comparison-2-protocol.md`; results beside it.

1. Fixture: the session canary's `prepare.mjs` and the first recall canary's `prepare.mjs` (as the fourth canary's
   protocol says); the second canary's `up.sh` with `NODE_OPTIONS=--import=<here>/register-content.mjs`, then
   `node add-artifacts.mjs --control RUN/control --project PROJECT`; `blabber-up.sh RUN LIFETIME` (BLABBER.md).
2. `node derive-run-one.mjs`, `node questions.mjs`, `node --test measure.test.mjs`.
3. `node batch.mjs --batch pilot|counted --dry yes|no …`; `node report.mjs BATCH`.
