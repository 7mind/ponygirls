# Second session recall canary

A count asked when the asking session is already indexed and matches, with (arm B) and without (arm A) the clause
"this session among them" in the line of the count. `PROTOCOL.md` is the protocol; the results are
`docs/drafts/20261206-1215-session-index-and-recall-proxy/session-recall-canary-2-results.md`. The fixture and the
instrument are the first canary's (`../session-recall-canary/`), imported.

`settings.mjs` (arms, words, forms, the rule), `questions.json`, `plans.mjs`, `check-words.mjs` with
`prepared.json`, `run-one.mjs` (the first canary's run with two prompts and the wait between them), `batch.mjs`
(`--dry yes` writes `profiles.json`; repeats runs without the precondition), `profiles.mjs`, `measure.mjs` with
`measure.test.mjs`, `report.mjs`, `readings.json`, `ledger.jsonl`.
