# Read-only retrieval diagnostics

`SearchDiagnostics.scala` is evaluation-only: it is **not** in the server's normal
source directories. It reuses package-visible `PostgresSearch.statement` and
`legacyStatement`, without changing production search, schemas, APIs or models.

## Input

Four positional arguments: `CONFIG REQUEST NEW_OUTPUT FIXTURE`.
`CONFIG` is the actual owned-database server configuration (credential file
references stay in that file). The helper reads the statements of the session
search of `search.index: legacy` (`PostgresSearch`), whatever `search.index` the
configuration names; of a server that serves `search.index: shared` a capture
does not describe the served search. The helper never initializes/migrates the database,
starts a worker, ingests content or calls a model. Supply real 768-dimensional
query embeddings generated separately using that configuration's actual model.

The tool of this release reads a database on which a server of this release has
started (its registry of embedding spaces has the column `vector_form`, which
migration 044 adds, and the rows of its revisions have the column `superseded`,
which migration 045 adds) and whose configured space is of the form `piece`;
another is refused at the tool's start, whatever the request and before an
output file is created (`diagnostic-database-before-044`,
`diagnostic-database-before-045`, `diagnostic-space-form-text`), and the remedy
for an earlier database is one start of this release's server on it.

Two limits of the inputs, as read in the code and not repaired here. The
configuration must declare its embedding identity in the file: the tool reads it
with `Config.load`, which refuses (`config`) an `embedding` block with
`manifestUrl`, the form that only a server's start resolves. `FIXTURE` needs
`tasks[]` with `id`, `query` and `principal` and `documents[]` with `id` and
`principal`: `semantic-fixtures.json` and `session-scope-fixtures.json` have
them, the tasks of `fixtures.json` have no `principal` and it is refused
(`diagnostic-input`).

Request shape (replace placeholders; no vector generation or fallback occurs):

```json
{
  "fixtureSha256": "SHA256_OF_EXACT_FIXTURE_BYTES",
  "maxCorpusChunks": 10000,
  "statementTimeoutSeconds": 60,
  "cases": [{
    "namespace": "attempt-1.q01.hybrid",
    "caseId": "q01",
    "principal": "ACTUAL_DB_USER_ID",
    "evaluatorPrincipal": "reader",
    "searchQuery": {
      "query": "EXACT_TASK_QUERY_FROM_FIXTURE",
      "mode": "Hybrid",
      "filter": {"project": null, "gitBranch": null, "after": null, "before": null, "tags": []},
      "limit": 100,
      "offset": 0
    },
    "vector": ["REPLACE_WITH_768_REAL_FINITE_NUMBERS"],
    "expectedPublications": [{
      "documentId": "d01",
      "sessionId": "ACTUAL_SESSION_UUID",
      "generation": "ACTUAL_GENERATION_UUID",
      "revision": 1
    }]
  }]
}
```

`expectedPublications` must contain **every** published fixture document belonging
to the evaluator principal, including documents with zero search chunks. The
reader and restricted catalogs are disjoint, not a restricted-reader superset.
The actual visible published catalog must match exactly. Source keys, immutable
revision binding IDs and profile IDs are recorded without document text.
Semantic and Hybrid modes are accepted; the full typed SearchQuery, including all
filters, is decoded by the actual generated codec. Unknown query/filter fields
fail the codec round-trip check instead of disappearing silently.

All cases share one checked JDBC read-only repeatable-read transaction. Each
case has a unique explicit namespace. Bounds: 16 MiB per input file, 64 cases,
100,000 corpus chunks per case maximum, 200,000 exhaustive rows overall,
256 MiB output, and explicit 1–600 second per-statement deadline. Exceeding a
bound fails, never truncates or relaxes the limit. Output uses CREATE_NEW;
a failed attempt may leave an empty output file, which must not be reused.
Errors print only a stable category, not JDBC/configuration details.

## Build and run

The repository has one sbt build, the root's. The tool is compiled with the server as one more source of the
project `chronicleServer` (which `chronicle/scripts/sbt.sh` selects), for one sbt invocation. From the repository
root of an owned checkout, enter the pinned toolchain:

```bash
nix develop .#chronicle --command bash
```

The pinned shell supplies Java, `SBT_LAUNCH_JAR`, `SBT_JAVA_OPTS` with Maven Central configured, Python and
PostgreSQL. sbt uses its standard caches (`~/.sbt`, `~/.cache/coursier`). With those filled it needs no network
(the runs behind this text, 2026-12-07, had `COURSIER_MODE=offline` and `-Dsbt.offline=true` appended to
`SBT_JAVA_OPTS`); with an empty cache it needs approved network access. This is **not** an offline environment
by itself.

Still at the repository root inside that shell, set `CONFIG`, `REQUEST`, `FIXTURE`, `NEW_CAPTURE`, `NEW_REPORT`
and `LOG` to absolute paths. Inputs must exist; `NEW_CAPTURE` and `NEW_REPORT` must not exist. Then run this
block. The source setting, the compilation and `runMain` deliberately share **one invocation**: a setting made
by `set` lasts for that invocation only.

<!-- diagnostics-demo.sh extracts the next block and runs it: keep this line directly above it. -->
```bash
set -euo pipefail
: "${CONFIG:?absolute owned-database config required}"
: "${REQUEST:?absolute diagnostic request required}"
: "${FIXTURE:?absolute frozen fixture required}"
: "${NEW_CAPTURE:?absolute new capture path required}"
: "${NEW_REPORT:?absolute new report path required}"
: "${LOG:?absolute path for the compile and run log required}"
for path in "$CONFIG" "$REQUEST" "$FIXTURE" "$NEW_CAPTURE" "$NEW_REPORT" "$LOG"; do
  [[ "$path" == /* ]] || { printf '%s\n' 'absolute paths required' >&2; exit 1; }
done
chronicle/scripts/sbt.sh \
  'set Compile / unmanagedSources += baseDirectory.value / "eval/relevance/SearchDiagnostics.scala"' \
  'Compile / compile' \
  "runMain chronicle.SearchDiagnostics \"$CONFIG\" \"$REQUEST\" \"$NEW_CAPTURE\" \"$FIXTURE\"" \
  </dev/null >"$LOG" 2>&1
python3 chronicle/eval/relevance/search_diagnostics_report.py \
  --capture "$NEW_CAPTURE" --fixture "$FIXTURE" --output "$NEW_REPORT"
python3 -m unittest discover -s chronicle/eval/relevance/tests \
  -p test_search_diagnostics_report.py -v
```

`runMain` forks a JVM whose working directory is `chronicle/`, which is why the paths are absolute. A refusal
of the tool ends the block at the sbt line with exit 1; its code is the line `search-diagnostics failed: <code>`
in `LOG`. In the checkout the block writes only into ignored directories: sbt into `target/`, `project/target/`
and `project/project/`, Python into the `__pycache__` beside its scripts. Keep `LOG`, the inputs and the new
outputs as evidence. Do not rerun against an existing capture or report.

[`diagnostics-demo.sh`](diagnostics-demo.sh) is the on-demand demonstration of both steps (its header has the
invocation; it is not part of verify and not a test suite). It makes an owned PostgreSQL cluster under `/tmp`,
publishes seven small synthetic sessions with given vectors and no model
([`DiagnosticsDemoCorpus.scala`](DiagnosticsDemoCorpus.scala), compiled the same way), writes the three inputs,
runs the tool and the report step, shows what their checks refuse on changed copies of the database and of the
captures, extracts the block above from this file and runs it as it stands, and removes the cluster. Run it when
the tool, the report step, this block or the search statements they read change. It shows that the two steps
work, not anything about relevance.

## Current production ranking

Semantic search selects up to 1,000 normalized-halfvec ANN chunks, then orders
those candidates by full-vector cosine distance. Hybrid adds up to 1,000
independently selected lexical chunks, where its lexical leg has candidates of
its own ("The production statement the tool captures", below), and recomputes
both ranks over their union:

```text
hybridScore(chunk) = 1 / (60 + vectorRankInUnion)
                  + (lexicalScore > 0 ? 1 / (60 + lexicalRankInUnion) : 0)
```

The lexical side reads a piece's word list (`ch_search_words.words`, migration
036): the piece's text, generated summary and tags, cut at every character that
is no letter or digit and again at changes of case (`ch_passage_words`). The
query is bound rewritten term by term as the lists are cut
(`WordRule.websearch`): the typed `flake.lock` is bound as `"flake lock"`, and
typed as it is it matches no list. `lexicalScore` is zero unless the list
satisfies the complete `@@ websearch_to_tsquery('english', bound)` predicate;
otherwise it is the cover-density score of the list for the bound text.
Nonmatches therefore neither receive lexical credit nor consume ranks ahead of
positive lexical matches. A positive cover-density score alone is not evidence
that the whole query matched. In Semantic mode no list is read: a candidate's
`lexicalScore` is 0 and enters no score or order.

Exactly equal values are ordered by session id, then by the chunk's ordinal in
its session (a chunk without one after the ordered ones), then by chunk id.
That order decides `lr` and `vr` among equal lexical scores and equal distances,
and a session's winner among chunks of an equal score. Every candidate without
lexical credit ties in the lexical rank, so nearly every ranking has such ties.
Sessions of an equal score are ordered by session id.

Every union candidate receives the vector term, including lexical-only candidates.
Lexical terms can also apply to matching ANN candidates. This differs from retaining each
leg's original membership ranks. The best chunk determines each session's score.
There is no learned or cross-encoder reranker. A positive RRF score is not answer
confidence; unrelated authorized neighbors can score positively.

Document vectors encode Problem piece text plus the configured document prefix.
The word list additionally holds the generated summary and tags. Context
is not embedded. Neither source publication nor eventual agent success alone
establishes searchable Problem coverage or first-query relevance.

## What the two steps check

The tool names a refusal by its code alone; the three checks of the corpus share
`diagnostic-corpus`. What each compares:

1. Before the database (`diagnostic-input`, `diagnostic-fixture`; `config` for
   the configuration, `invalid` for a vector): the bounds; the fixture's digest;
   each case's query and principal against the fixture's task;
   `expectedPublications` against the fixture's documents of that principal;
   768 dimensions; every vector finite and not all zero.
2. The catalog (`diagnostic-catalog`): the published sessions visible to the
   principal are exactly the expected ones, each with the expected generation
   and revision.
3. The corpus (`diagnostic-corpus`): no chunk of the oracle's corpus has a
   vector of another dimension or of zero norm, and the count is within the
   bounds.
4. The projection, what a search reads (`diagnostic-corpus`): every chunk of
   the oracle's corpus has its search row (`ch_search_chunks`) with the oracle's
   generation, session and revision, the generation's profile and the chunk's
   vector. In a Hybrid case it also has its list row (`ch_search_words`), and
   the row's `words` equal the list the oracle computes from the stored chunk.
   A Semantic case asks for no list row: the semantic statement reads none, so
   nothing such a capture records depends on one. Not compared: the old
   `document` column of a search row, which no search reads (a row of a release
   before migration 043 holds a value there, a later row NULL); the list row's
   own copies of generation, session, revision, profile and ordinal; a search
   row's ordinal; search rows outside the oracle's corpus.
5. The candidates (`diagnostic-corpus`): every row the production statement
   returns is a chunk of the oracle's corpus and equals its oracle row in
   session, generation, revision, `distance`, `halfDistance` and `lex`. Once
   check 4 holds, the two statements read the same lists and vectors, so a
   difference here is one of the tool's own statements against the product's
   (a credit bound to another text, a credit where the product has none): it
   says the tool has fallen behind the product, not that the data is wrong.
   `ordinal` is recorded in both arrays and not compared.

The report step recomputes, from the capture alone, both ranks of both arrays in
the order of equal values above, the score formula and its two terms, the exact
score text, each session's winner and rank, and that a production row equals its
corpus row in session, generation, revision, `lex`, `distance` and
`halfDistance`. Any difference is a refusal (`ValueError`) and no report.

## The capture and older captures

`schemaVersion` is 1 and every earlier key is as it was. Each row of
`exhaustive` and `production` now also carries `ordinal`, the chunk's place in
its session as that statement read it (null where a search row has none), and
`sessionTiePolicy` states the order of equal values.

A capture written before the key has no `ordinal` in any row. The report step
then orders equal values by chunk id alone, which was the product's order until
2026-11-21 and the tool's until this change, so a capture of that time is read
as it was (held by the report step's unit tests on rows made in Python; no
capture of that time was at hand to read again). A capture written by the tool
between 2026-11-21 and this change (none is recorded) holds the oracle's lexical
ranks in one order and every other rank in the other: it is refused
(`captured union rank differs`) wherever the two orders differ for its equal
values. A case with `ordinal` in some rows only is refused.

`lexicalCreditPolicy` is still `full-websearch-match-before-lexical-rank-v1`.
The label was not given a new version when the policy's inputs changed with the
word search (2026-12-05) from the stored `document` and the typed text to the
word list and the bound text, so the label alone does not say which a capture
used. A capture whose rows carry `ordinal` is of the tool after this change.

## Interpretation and limits

The report separates exhaustive full-cosine entity winners, exact full-cosine
chunk-budget loss, exact normalized-halfvec selection followed by full reranking,
and actual production ANN membership (of the session search of
`search.index: legacy`) followed by full reranking. It also checks
the actual captured union formula independently and compares union simple cosine
and a deliberately different membership-only RRF diagnostic. Current hybrid
ranking grants vector RRF to every union candidate and lexical RRF when lex>0,
regardless of leg membership; this is not automatically a defect.

One actual SQL statement consumes one MATERIALIZED ANN traversal for scores,
leg memberships and winners. ANN ordinals and traversal order within half-distance
ties are not observed. The exact reference windows (the full-cosine and the
halfvec chunk budgets) break ties by chunk UUID, which is neither the ANN order
nor the product's order of equal values; boundary-tie differences
are identified separately from strictly-better misses. Actual SQL score text is
preserved for exact numeric tie ordering; approximate formula checks do not
replace PostgreSQL's ordering with Python binary-float sums. The membership-only
RRF counterfactual instead compares exact `Fraction` sums: mathematical ties use
the order of equal values above for the session winner, then session UUID for
session order. Its
`scoreRational` numerator/denominator and rational `scoreExact` string preserve the
exact value; `score` is a display-only float, never its ranking key. This rational
policy does not replace or reinterpret actual PostgreSQL numeric ordering.

The exhaustive cosine oracle retains the legacy Semantic statement: every chunk
of the principal's corpus, with its word list computed from the stored chunk
and not read from `ch_search_words`. Its lexical observations and ranks use the
current credit policy. In a Hybrid case a chunk's `lex` is the oracle's
cover-density score where the computed list fully matches the bound text and 0
otherwise, ranked in the order of equal values above; in a Semantic case it is
0 for every chunk, as the product's is. The retained production1.0 path and
historical captures are not rewritten.

The production statement the tool captures is the one the product sends on its
first pass through the vector index, without a session scope: the relations of
the retrieval of the pieces of one text. In a Hybrid case its lexical leg has
candidates of its own only where the ANN leg holds 1,000 chunks (with fewer it
holds every chunk of the principal already) and at most 10,000 of the
principal's pieces match the text. Otherwise `lexicalMember` is false in every
row, `lexicalChunks` is 0, the membership-only RRF layer has no lexical term,
and the words only give their credit to the ANN members: so in every case of
fewer than 1,000 chunks, as the demonstration's are, and for a frequent word
(within the tool's bound of 100,000 chunks a case a word can pass 10,000
matches). Two things the product does
beyond it are not followed. First, under a structured filter the product counts
the principal's admitted pieces before any leg and, where they are at most
125,000 (20,000 where the admitted sessions' recorded pieces sum to more than
125,000), ranks them
exactly through their sessions: the pass through the index
that the tool captures is then a statement the product did not send, and
`productionStatementSha256` is its digest all the same. Second, the product
repeats a semantic leg that came back short, exactly or under a larger budget,
and after the larger budget once more, exactly, where the leg is still short
and its set holds at most 500,000 pieces; the tool captures the first pass
only, so `production` can hold fewer ANN members than the product ranked. A
reader recognises such a case in the report by the product's own condition for
the repetition: the case's `annChunks` is below the smaller of the capture's
`candidateBudget` (1,000) and the case's `corpusChunks`. The case's layer
`productionActualUnionFormula`, and every other layer made from `production`,
is then the first pass ranked and not the product's answer, while
`formulaVerified` is still true. The unit's independent review reached this
with 3,000 chunks of 7 distinct vectors: 412 to 429 index members were
captured, and that layer differed from what the product answered in 4 of 5
cases (the review's run, 2026-12-07; not repeated here).

A corpus the projection check refuses although the product serves it: the
oracle gives every chunk the published generation and its revision, while a
search row that a later version of a lineage kept from an earlier one carries
its own. Sessions published once each have no such row; a session that was
appended to and published incrementally can (as read; not run).

The checks above do not cover unselected extra live rows. Actual statement
execution alone does not prove HNSW index use. Pure tests and compilation do not
establish SQL runtime validity, planner behavior, real embedding provenance,
relevance, correct abstention or answer synthesis. Those require the separately
owned real-database evaluation.

What has been run: both steps, to their ends, on the demonstration's corpus of
seven sessions and nine chunks (2026-12-07, `diagnostics-demo.sh`), and no
other. No run on a corpus of size is recorded since 2026-10-30. The three
statements over the oracle compute the word list of every chunk of the corpus:
whether they finish within the statement deadline on such a corpus is not known.
