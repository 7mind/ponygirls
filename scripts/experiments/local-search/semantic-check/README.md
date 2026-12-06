# The semantic check (unit S5a)

An experiment, not a feature: does the engine's ranking by meaning put the passage that answers a question on the
first page, when the question is asked in other words than the passage's? The protocol, fixed before the first
ranking, is `docs/drafts/20261205-1815-local-search-engine/semantic-check-protocol.md`; the results are
`semantic-check-results.md` beside it.

## Reproducing the figures

With Node 24.22 or later, the repository's history (the corpus is made from commit `7e2ccf62c`) and a running
embedding service:

```bash
search=$(nix build --no-link --print-out-paths .#ponygirls-pi-search)
node scripts/experiments/local-search/semantic-check/run.mjs --search "$search" \
  --operation-url URL --manifest-url URL --credential-file PATH --splits all
```

The file of the credential is named to the engine's client, which reads it at each request; no script here opens
it. The run makes the corpus twice in clean checkouts (clones in a scratch directory), compares the digests with
each other and with `corpus-digests.json`, checks the committed questions, embeds the corpus into an index in a
private directory under `$XDG_RUNTIME_DIR` (removed at the end), ranks every question, writes the traces to
`results/` and prints the figures. `node measure.mjs --split held-out` prints the figures of a committed trace
again, without a service.

## The files

| File | What |
|---|---|
| `settings.mjs` | What the protocol fixes, as constants: the base commit, the seed, the bounds, the quotas, the function words, the rule |
| `commands.json` | The 832 commands whose output is the corpus; `make-commands.mjs` drew the list once by the seed |
| `corpus.mjs` | The corpus builder: each command in a clean checkout, two generations compared; `corpus-digests.json` holds the digests the targets were drawn from |
| `chunks.mjs`, `corpus-index.mjs` | The corpus in an index of the engine, and its chunks as the engine cuts them |
| `targets.mjs`, `sample.mjs`, `targets.json` | Which chunk may be a target, the sampler, and the 150 targets with their split |
| `questions/` | The questions as JSON: for each target a paraphrase question, a lookup query and the wordings that failed the word rule |
| `questions.mjs`, `check-questions.mjs` | The mechanical check of the questions |
| `show-targets.mjs` | Prints target chunks for whoever writes questions |
| `run.mjs` | The runner |
| `measure.mjs` | The measurer: recall with intervals, the controls, the rule |
| `overlap.mjs` | A look after the run, no part of the protocol: missed targets whose lines another document on the page holds |
| `results/` | The trace of each run: for each question the ten hits of each ranking, by key, start, length and score; no text |
| `engine.mjs`, `arguments.mjs`, `random.mjs` | How the built package and the service are reached; argument reading; the seeded generator |

`results/development-before-restart.json` is the trace of the first development run, made before the embedding
service was restarted under another manifest id. It is kept as a trace and is not counted; it lacks the two
members `ranAt` and `adoptedAt`, which the runner writes since.
