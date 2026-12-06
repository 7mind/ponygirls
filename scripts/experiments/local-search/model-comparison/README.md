# Comparison of models: does a hybrid mode of `find` let a model answer more?

The scripts and data of unit S5b2. The protocol is
`docs/drafts/20261205-1815-local-search-engine/model-comparison-protocol.md`, the results
`model-comparison-results.md` beside it. Nothing here is run by a check of the flake.

| File | What |
|---|---|
| `settings.mjs` | the protocol's constants: sizes, subjects, bounds, the prompt's fixed text, the rule |
| `sample.mjs`, `sample.json`, `targets.json` | the archived sample, the recent results and the targets, drawn once |
| `show-targets.mjs`, `questions.json`, `questions.mjs`, `check-questions.mjs` | the questions with their gold tokens, and their mechanical check |
| `tokens.mjs` | how a gold token is looked for in a text: one rule for the checker and the scorer |
| `history.mjs`, `prepare.mjs`, `prepared.json` | the seeded histories and the embedded index every run starts from |
| `harness.mjs`, `run-one.mjs`, `plans.mjs`, `batch.mjs` | one subject run; the registered batches; their driver |
| `verify-dry.mjs`, `profiles.mjs`, `profiles.json` | the first request of every cell, built and not sent; the baseline of what a subject is sent |
| `canary-check.mjs` | the check of the canary runs |
| `score.mjs`, `score.test.mjs`, `report.mjs` | the scorer with its scripted cases; the tables and the rule |
| `show-run.mjs`, `found-by.mjs`, `readings.json` | a stored run printed for reading; by which kind of call a run came to its gold token; the reader's notes that the refined coding rests on |
| `runs/` | the stored runs, one JSON file a run, and the ledger of every started run |

```bash
pi=$(nix build --no-link --print-out-paths '.#pi-coding-agent')
extensions=$(nix build --no-link --print-out-paths '.#ponygirls-pi-extensions')
search=$(nix build --no-link --print-out-paths '.#ponygirls-pi-search')
service="--operation-url URL --manifest-url URL --key-file PATH"     # the embedding service; the key's file is named, never opened

node check-questions.mjs --search "$search"
node --test score.test.mjs
node prepare.mjs --pi "$pi" --extensions "$extensions" --search "$search" --out NEW_DIRECTORY $service
node verify-dry.mjs --pi "$pi" --extensions "$extensions" --prepared PREPARED $service --auth PI_AUTH_FILE --gateway-extension PATH
node batch.mjs --batch canary --pi "$pi" --extensions "$extensions" --prepared PREPARED $service --auth PI_AUTH_FILE --gateway-extension PATH --concurrency 8
node canary-check.mjs
node report.mjs counted
```

A preparation writes entry ids of its own into the histories, so the baseline `profiles.json` and the stored runs
belong to one preparation: `prepared.json` holds its digests, and a run refuses a prepared session with another.
The prepared directory holds the sample's text and its index; keep it in a private scratch directory.

## Where the stored runs are

The 568 run records (`runs/`, 19 MB) are not in this repository, whose whole tree is 33 MB. They are on Manure as
artifact `9f1d6b322b66613e131142101bb8303c`; `manure fetch 9f1d6b322b66613e131142101bb8303c runs` in this directory puts them back, after which
`node report.mjs counted` gives the tables again. In the unit's own history (local branch
`archive/local-search-s5b2`: commits de88ab13c, 227511de3, 9c7067d68) the protocol, the questions and the scorer
were committed before the first subject run, and the runs beside the results.
