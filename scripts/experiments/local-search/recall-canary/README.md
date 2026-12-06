# Recall canary

A small trial of the tool `recall` before it is wired: two models, with and without it, on a fixture project with
a Historian journal and an archive. The protocol is `PROTOCOL.md`; the results are
`docs/drafts/20261206-1215-session-index-and-recall-proxy/recall-canary-results.md`. The harness is that of
`../model-comparison/`, whose modules are imported. Nothing here is run by a check of the flake.

| File | What |
|---|---|
| `settings.mjs` | the constants: classes, tools of a cell, bounds, the prompt's fixed text, the rule |
| `fixture.mjs`, `documents.mjs` | the synthetic journal, the documents of the archive, the summary |
| `questions.json`, `questions.mjs`, `check-fixture.mjs` | the questions with their gold tokens; the check that each token is in exactly one place or in none |
| `harness.mjs`, `prepare.mjs`, `prepared.json` | the session and the journal every run starts from |
| `run-one.mjs`, `plans.mjs`, `batch.mjs`, `ledger.jsonl` | one subject run; the registered batches; their driver; every started run |
| `verify-dry.mjs`, `profiles.mjs`, `profiles.json` | the first request of every cell, built and not sent; the baseline of what a subject is sent |
| `canary-check.mjs` | the check of the canary runs |
| `measure.mjs`, `measure.test.mjs`, `report.mjs` | what is counted of a run, with scripted cases; the tables and the rule |
| `show-run.mjs`, `readings.json` | a stored run printed for reading; the reader's category of every answer of class U |

```bash
pi=$(nix build --no-link --print-out-paths '.#pi-coding-agent')
extensions=$(nix build --no-link --print-out-paths '.#ponygirls-pi-extensions')
node check-fixture.mjs && node --test measure.test.mjs
node prepare.mjs --pi "$pi" --extensions "$extensions" --out "$XDG_RUNTIME_DIR/NEW" --project "$(mktemp -d /tmp/w-XXXXXX)/project"
node verify-dry.mjs --pi "$pi" --extensions "$extensions" --prepared PREPARED --auth PI_AUTH_FILE --gateway-extension PATH
setsid -f node batch.mjs --batch canary --pi "$pi" --extensions "$extensions" --prepared PREPARED --auth PI_AUTH_FILE --gateway-extension PATH --concurrency 8
node canary-check.mjs
node report.mjs counted
```
