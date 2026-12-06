# Second recall canary

The gate of the unit that gives `recall` its three remote sources: two models, with and without `recall`, on the
first canary's fixture project and, in addition, servers of Haystack, Chronicle and Manure that the canary starts
itself. The protocol is `PROTOCOL.md`; the results are
`docs/drafts/20261206-1215-session-index-and-recall-proxy/recall-canary-2-results.md`. The first canary's modules
(`../recall-canary/`) and the harness of `../model-comparison/` are imported. Nothing here is run by a check of
the flake.

| File | What |
|---|---|
| `settings.mjs` | the constants: classes, declared tools, bounds, the prompt's fixed text |
| `content.mjs` | the records, sessions and artifacts of the three services |
| `questions.json`, `questions.mjs`, `check-content.mjs` | the questions with their gold tokens; the check that each token is in exactly one place of the five sources or in none |
| `up.sh`, `services.mjs` | the three servers on an owned PostgreSQL cluster, filled and kept until told to stop |
| `run-one.mjs`, `plans.mjs`, `batch.mjs`, `ledger.jsonl` | one subject run (the first canary's, with MCP); the registered batches; their driver; every started run |
| `verify-dry.mjs`, `profiles.mjs`, `profiles.json`, `prepared.json` | the first request of every subject and arm, built and not sent; the baseline |
| `canary-check.mjs` | the check of the canary runs |
| `measure.mjs`, `measure.test.mjs`, `report.mjs` | what is counted of a run, with scripted cases; the tables and the rule |
| `show-run.mjs`, `readings.json` | a stored run printed for reading; the reader's categories |

```bash
pi=$(nix build --no-link --print-out-paths '.#pi-coding-agent')
extensions=$(nix build --no-link --print-out-paths '.#ponygirls-pi-extensions')
node check-content.mjs && node --test measure.test.mjs
run=$(mktemp -d "$XDG_RUNTIME_DIR/NEW-XXXXXX"); project=$(mktemp -d /tmp/w-XXXXXX)/project
node ../recall-canary/prepare.mjs --pi "$pi" --extensions "$extensions" --out "$XDG_RUNTIME_DIR/NEW" --project "$project"
RC2_EMBEDDING_OPERATION_URL=... RC2_EMBEDDING_MANIFEST_URL=... RC2_EMBEDDING_KEY_FILE=... setsid -f ./up.sh "$run" "$project" SECONDS
node verify-dry.mjs --pi "$pi" --extensions "$extensions" --prepared PREPARED --control "$run/control" --auth PI_AUTH_FILE --gateway-extension PATH
setsid -f node batch.mjs --batch canary --pi "$pi" --extensions "$extensions" --prepared PREPARED --control "$run/control" --auth PI_AUTH_FILE --gateway-extension PATH --concurrency 8
node canary-check.mjs
node report.mjs counted
touch "$run/control/stop"      # ends the servers and removes the cluster
```
