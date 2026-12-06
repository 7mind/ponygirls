# Follow-up to the second recall canary

Twelve questions whose answer is in a Haystack record, asked after the Haystack server was stopped, under three
conditions: no `recall` (A), `recall` as in the second canary (B), `recall` with the failed source named first
(B2). The protocol is `PROTOCOL.md`; the results are
`docs/drafts/20261206-1215-session-index-and-recall-proxy/recall-canary-2b-results.md`. The second canary's modules
(`../recall-canary-2/`) are imported; its `up.sh` starts the services.

| File | What |
|---|---|
| `settings.mjs` | conditions, the states of the Haystack server, the hidden tools, the rule's constants |
| `content.mjs`, `extra-records.mjs` | six added Haystack records; the script that puts them into the running fixture |
| `questions.json`, `questions.mjs`, `check-content.mjs` | the twelve questions of class F with their gold tokens, and the check |
| `run-one.mjs`, `plans.mjs`, `batch.mjs`, `ledger.jsonl` | one subject run (the second canary's, with a condition and a state of the server); the batches; the driver; every started run |
| `verify-dry.mjs`, `profiles.mjs`, `profiles.json`, `prepared.json` | the first request of every cell, built and not sent; the baseline |
| `canary-check.mjs` | the check of the canary runs of a step |
| `measure.mjs`, `measure.test.mjs`, `report.mjs`, `summary.json` | the mechanical count and the other measures, with scripted cases; the tables and the rule |
| `readings.json` | the reader's category of every answer of class F |

```bash
node check-content.mjs && node --test measure.test.mjs
# the services: ../recall-canary-2/up.sh RUN PROJECT SECONDS (its README), then
node extra-records.mjs --control RUN/control
node verify-dry.mjs --cells A/present,B/present,A/absent --pi PI --extensions-b BUNDLE_B --extensions-b2 none --prepared PREPARED --control RUN/control --auth PI_AUTH_FILE --gateway-extension PATH
node batch.mjs --batch canary-1 --pi PI --extensions-b BUNDLE_B --extensions-b2 none --prepared PREPARED --control RUN/control --auth PI_AUTH_FILE --gateway-extension PATH --concurrency 8
node canary-check.mjs canary-1
node report.mjs
```
