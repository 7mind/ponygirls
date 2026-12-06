# Third recall canary

A regression run for the sixth source of `recall` (Blabber, unavailable in nearly every session): the second
canary's questions Y, H, A and N under the build with that source, in a session that also loads Blabber's
extension. `PROTOCOL.md` is the protocol; the results are
`docs/drafts/20261206-1215-session-index-and-recall-proxy/recall-canary-3-results.md`. The services are the second
canary's (`../recall-canary-2/up.sh`).

`settings.mjs` (the condition, the rule), `run-one.mjs` (the follow-up's run with Blabber's extension loaded),
`plans.mjs`, `batch.mjs` (the driver; `--dry yes` writes `profiles.json`), `profiles.mjs`, `canary-check.mjs`,
`measure.mjs` with `measure.test.mjs`, `report.mjs` (writes `summary.json`), `ledger.jsonl`.
