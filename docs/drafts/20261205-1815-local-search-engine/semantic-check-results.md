# Semantic check (unit S5a): results

The protocol is `semantic-check-protocol.md`, committed before any question was written or ranked. The scripts,
the questions and the traces are in `scripts/experiments/local-search/semantic-check/`.

## 1. What the rule yields

**Undecided.** On the 100 held-out paraphrase questions, at the level of the document, the target is on the first
page of ten for **46 questions: recall at 10 is 46.0 %, with a 95 % interval of 36.0 % to 56.0 %**, the same for
`semantic` and for `hybrid`.

- It is not *proceed*: the figure is below 50 % and the lower end of its interval is not above 40 %.
- It is not *stop*: the upper end of the interval, 56.0 %, is not below 50 %.
- The run is valid: the negative control is 1.0 % (bound: at most 5 %), the positive control 98.0 % (bound: at
  least 90 %).

The rule is a convention of the campaign's coordinator, open to being struck by the owner. Under it, this result
does not decide whether the comparison of agents (S5b) is built.

## 2. The run

| | |
|---|---|
| Run | 2026-12-06, 00:20 UTC, one run of both splits (`run.mjs --splits all`) |
| Corpus | 832 documents, 8,776,469 bytes, 4,852 chunks, made from commit `7e2ccf62c`; two generations and the committed digests agree |
| Engine | `@ponygirls/pi-search` built from that commit (`.#ponygirls-pi-search`), unchanged |
| Manifest id of the measured vectors | `0d0c951bd34f75ad7ba9895c3de54538eea66f8865b48aaebc165b9a94701c5e`, as the engine computed it from the manifest the service reported to this run and adopted at 00:20:54 UTC; 768 dimensions |
| Questions | 100 held out and 50 development, written by `claude-fable-5-2`; no target dropped; 7 questions written again once (3 held out, 4 development) |
| Refused questions | none |
| Traces | `results/held-out.json`, `results/development.json` |

The order of the commits: the protocol with the corpus and the targets (`e8f94fdfd`); all questions (`8e3617513`);
the runner and the measurer (`41a6438d0`); then this document with the traces. No question, lookup query, target
or setting of the protocol changed after `8e3617513`.

## 3. The figures

Held-out paraphrase questions (100). Share of the questions whose target is among the first hits; in brackets the
95 % interval by bootstrap over the questions (10,000 resamples, seed 20261205).

| Level | At 1 | At 5 | At 10 |
|---|---:|---:|---:|
| Document (any chunk of the target's document) | 12.0 % (6.0 to 19.0) | 37.0 % (28.0 to 47.0) | **46.0 % (36.0 to 56.0)** |
| Chunk (the target chunk itself) | 6.0 % (2.0 to 11.0) | 17.0 % (10.0 to 25.0) | 27.0 % (19.0 to 36.0) |

**`semantic`, `hybrid` and the exact ranking gave the same page for every question**, so the table is the table of
each. The reasons are in sections 4 and 5.

Development questions (50), for comparison only: document 24.0 %, 42.0 % and 50.0 % (36.0 to 64.0) at 1, 5 and 10;
chunk 8.0 %, 26.0 % and 34.0 %.

## 4. The controls

| Control | Figure | Bound |
|---|---:|---|
| Negative: each held-out question against the target of another one, document, at 10 | 1.0 % (1 of 100) for `semantic` and for `hybrid` | at most 5 % |
| Positive: the held-out lookup queries through `words`, document, at 10 | 98.0 % (98 of 100; 95.0 to 100.0) | at least 90 % |
| Graph: `VectorGraph.agreement` at 10 over the held-out questions' vectors | 100.0 % | none |
| Graph: share of the ten nearest by `Vectors.exact` that the page of `semantic` holds | 100.0 % | none |

- The two lookup queries that missed (`ch_jobs_running`, `goal50`) match 42 and 38 chunks: the commit lines they
  name are printed by many overlapping `git log` ranges. At the level of the chunk the positive control is 97.0 %.
- The graph lost nothing against the exact ranking at this size, so the figures are the model's.

## 5. Secondary figures (no part of the rule)

**By kind of output**, recall at 10, document, held out (the intervals are wide: 8 to 24 questions a kind):

| Kind | Held out | Development |
|---|---:|---:|
| `prose` (documents read) | 62.5 % (15 of 24; 41.7 to 79.2) | 8 of 12 |
| `patch` (`git show`, `git diff`) | 66.7 % (8 of 12; 41.7 to 91.7) | 4 of 6 |
| `code` (sources and configuration read) | 50.0 % (12 of 24; 29.2 to 70.8) | 7 of 12 |
| `history` (`git log`, `--stat`) | 31.3 % (5 of 16; 12.5 to 56.3) | 2 of 8 |
| `search` (`rg`) | 25.0 % (4 of 16; 6.3 to 50.0) | 3 of 8 |
| `listing` | 25.0 % (2 of 8; 0.0 to 62.5) | 1 of 4 |

Both splits order the kinds alike: running text and patches above one half, output of one line a record (history,
search, listings) near one quarter to one third. No single kind's figure is established by 8 to 24 questions.

**The word search with the paraphrase question** found the target for 0 of 100 questions and matched no chunk at
all for any of them (nor for any of the 50 development questions). This is by construction: `words` requires every
word of the query in one chunk. It is also why `hybrid` equals `semantic` here: its word leg returned nothing, so
the join had one leg. **For a question written as a sentence, the engine's `hybrid` is its `semantic`.**

**Near words.** 18 of the 100 held-out questions have a word of five letters or more that shares its first five
letters with a word of the target chunk (the word rule does not see `restarts` beside `restart`). Over the 82
without one, recall at 10 at the level of the document is 46.3 % (38 of 82; 35.4 to 57.3): the result does not
rest on such words.

## 6. Times and load

- **Embedding:** 4,852 chunks in 33.5 s, 145 chunks a second, in 306 steps of at most 16 chunks, no failed request.
  The time includes storing the vectors and the graph's insertions, which the same steps do; the graph held every
  vector 33.6 s after the first step.
- **A query, median:** `semantic` 48.5 ms, `hybrid` 48.0 ms, both with the request for the query's vector;
  `words` with a lookup query 0.6 ms. The slowest `semantic` took 68 ms.
- **Load seen:** 128 processors, load average about 30 at the start and 33 at the end. The service's GPU showed
  75.8 GB of memory in use and 0 % utilisation at the two instants looked at (before and after the run).
- Times are orders of magnitude, one run each.

## 7. What the figures show

- The ranking by meaning is far above chance on this corpus (46 % against 1 %), for questions that share no word
  with their passage beyond function words.
- At the level of the document it finds about one target in two on the first page, and about one in eight in the
  first place. At the level of the chunk it finds about one in four on the first page.
- It is not a ranking that can be relied on to find a passage: more than half of the targets are not on the page.
- The join with the word ranking adds nothing for a question in sentences (section 5). A hybrid mode can differ
  from a semantic one only where a query's words all occur in some chunk, which is how a model writes a lookup, not
  a question.
- The approximate index costs nothing at 4,852 vectors.

## 8. What the figures do not show

- **Whether a model answers more questions with such a mode.** That is the comparison of agents; this check is its
  necessary condition only.
- **Whether a miss is a failure to answer.** A question has one target; a page that holds another passage that
  answers it counts as a miss. A look after the run (`overlap.mjs`, no part of the protocol) found one of the 54
  missed targets with a chunk of another document on the page that shares a line of 40 characters or more with it.
  Passages that answer in other text were not looked for: nobody read the pages.
- **An archive.** The corpus has no build log, test output, stack trace or answer of a service, and its mix of
  kinds is the protocol's choice (section 10.2 there), not a measurement. The main figure is an average over that
  mix; by the figures by kind, another mix moves it.
- **A larger archive.** 4,852 chunks; the largest session has about 100,000. More chunks are more competitors.
- **Questions as a model would ask them.** The word rule forbids every content word of the chunk, which forces
  roundabout wording ("the group-talk backend"). A model that remembers what a result was about will often use some
  of its words; such questions are easier for a ranking by meaning and are where the word leg can take part. They
  were not measured. In the other direction, the writer had the chunk before it and asked about what the chunk
  says; a question from memory is vaguer.
- **Other writers, other corpora, other models.** One writer (a language model), one repository, one embedding
  model as served, one run. The intervals are over the questions only.
- **How near the threshold is by chance.** 46 of 100 with a threshold at 50: four questions decide between
  *undecided* and the first condition of *proceed*, and the second condition (the lower end above 40 %) needs a
  few more than 50 of 100.
- **Anything beyond the first page**, a scope of keys, or times at another size.

## 9. What happened beside the protocol

- **The embedding service was restarted between two runs, under another manifest id.** A first run of the
  development questions alone (the first ranking of anything, after `8e3617513`) was made under manifest id
  `db6c7fdd53a438cf83b8044465192e34170b533b341aa2d2ec2aa17d67386d23`. The coordinator then announced the restart:
  the same model, weights, prefixes and dimensions, another revision text. That trace is kept as
  `results/development-before-restart.json` and is not counted. The run reported here was made after the restart
  with a new index and a new semantic object. The development figures of the two runs are equal in every figure of
  recall and of the controls.
- **The held-out questions were ranked once**, in the run reported here.
- **A failed request stops the run at once** (`MAX_FAILED_REQUESTS` 1), where the protocol allowed five in a row:
  the coordinator asked for it before the held-out run. No request failed.
- **Added after the first development run:** the members `ranAt` and `adoptedAt` of a trace, and `overlap.mjs`.

## 10. What was not done

- No comparison of agents, no change of the engine or of an extension, no tuning of anything.
- No reading of the pages to judge whether another hit answers a question.
- No second run of the held-out questions, no second writer, no second corpus, no second embedding model.
- No queries of the kind a model writes for a lookup through `hybrid`.
- The model's name was not read: the service is identified by its manifest id alone.

## 11. Where the brief left the method open

Section 10 of the protocol lists the fifteen places with what was chosen and why. Those that bear most on the
figure: the mix of kinds and the quotas of targets by kind (10.2, 10.3), listings as targets (10.4), the size of
the corpus (10.1), and that a dropped target is not replaced (10.8; none was dropped).

## 12. Reproducing

```bash
search=$(nix build --no-link --print-out-paths .#ponygirls-pi-search)
node scripts/experiments/local-search/semantic-check/run.mjs --search "$search" \
  --operation-url URL --manifest-url URL --credential-file PATH --splits all
node scripts/experiments/local-search/semantic-check/measure.mjs --split held-out    # from the committed trace
```

The first command needs the repository's history, the host's `git`, `rg` and core utilities in versions that
print the committed bytes (the run fails otherwise and says so), Node 24.22 or later and a running embedding
service; another service's vectors give other rankings.
