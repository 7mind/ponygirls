# Session recall canary

Two models, each alone, with the tool `session_recall` of `ponygirls-session-index` as their only tool, on a
fixture of 45 synthetic session files in three projects. `PROTOCOL.md` is the protocol; the results are
`docs/drafts/20261206-1215-session-index-and-recall-proxy/session-recall-canary-results.md`.

| File | What |
|---|---|
| `settings.mjs` | the constants: classes, bounds, the prompt's fixed text, the rule |
| `fixture.mjs`, `prepare.mjs`, `prepared.json` | the sessions; the preparation (projects, session files, the worker's index, the checks of it); what it found |
| `questions.json`, `questions.mjs` | the questions with their gold tokens; the check against the fixture |
| `run-one.mjs`, `plans.mjs`, `batch.mjs`, `ledger.jsonl` | one subject run; the batches; the driver (`--dry yes` writes `profiles.json`); every started run |
| `profiles.mjs`, `profiles.json`, `canary-check.mjs` | the baseline of what a subject is sent; the check of the canary runs |
| `measure.mjs`, `measure.test.mjs`, `report.mjs` | what is counted, with scripted cases; the tables and the rule |
| `readings.json` | the reader's notes on the answers of N and I |

```bash
pi=$(nix build --no-link --print-out-paths '.#pi-coding-agent'); extensions=$(nix build --no-link --print-out-paths '.#ponygirls-pi-extensions')
node --test measure.test.mjs
node prepare.mjs --extensions "$extensions" --out "$(mktemp -u "$XDG_RUNTIME_DIR/w-XXXXXX")"
node batch.mjs --batch canary --dry yes --pi "$pi" --extensions "$extensions" --prepared PREPARED --auth PI_AUTH_FILE --gateway-extension PATH --concurrency 2
node batch.mjs --batch canary --dry no ... --concurrency 8 && node canary-check.mjs
node report.mjs counted
```
