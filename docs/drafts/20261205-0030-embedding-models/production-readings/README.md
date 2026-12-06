# Readings of the team's Chronicle database, 2026-12-05 00:33 to 00:35 UTC

Read-only, by the owner's answer to inbox question Q425. Each file of `sql/` is one statement; `out/` holds what it
answered as tab-separated text. `indexing.claimOrder` was read from the server's configuration: `waiting`.

How they were run: one `psql` session per statement inside the database's container, as a read-only session
(`default_transaction_read_only=on`) with a statement timeout of at most 20 seconds and a lock timeout of 2 seconds,
ended inside the container after 45 seconds at the latest; the output is accepted only with its end marker. The
containers' restart counts were read before and after (`out/00-restarts-*.txt`: all zero), and no process of these
sessions was left in the container.

Sizes are bytes. `estimated_rows` is the planner's estimate; the rows of `04` and `07` are counted.
`octet_length` and `pg_column_size` read a value's size without reading the value.

# Second set of readings, 2026-12-05 12:43 to 12:45 UTC

Read-only, by the owner's answers to inbox questions Q432 (how the embedding parts divide) and Q443 (count, size,
plan and timing readings for this campaign, each saved and reported). Run as the first set was: one statement a
file, one `psql` session a statement inside the database's container, read-only by the session's defaults, a
statement timeout of at most 20 seconds, a lock timeout of 2 seconds, ended inside the container after 45 seconds at
the latest, the output accepted only with its end marker. Restart counts before and after: all zero
(`out/10-restarts-*.txt`). Before the first statement the server's cumulative statistics views were saved to files
on the reading host (not in this repository), as the practice for such sessions asks.

| File | What | Answer |
|---|---|---|
| `19-extensions` | the extensions of the database | `vector` 0.8.7, `pg_trgm` 1.6; no `pg_stat_statements` |
| `20a-…-plan` | the plan of `20` (not executed) | one sequential scan of `ch_index_checkpoints`' main heap, hash joins, the references as one hashed sub-select |
| `20-embedding-parts-by-class` | every embedding part by the class that decides its removal (the classes of `chronicle/scripts/embedding-part-counts.sql`, as one statement), with the bytes its value takes as stored | 650,569 parts, 105.39 GiB. **Removable: 643,221 parts, 104.07 GiB (98.75 % of the bytes)**: `published` 514,584 parts, 84.69 GiB; `superseded` 128,637 parts, 19.38 GiB. Kept: `failed_at_head` 7,334 parts, 1.32 GiB; `pinned` 14 parts, 2.7 MiB. No part of an open run, of an earlier run of a job, or without a source row. The statement took 2.4 s of wall time including the session's start |
| `21-embedding-references` | the references to embedding parts | 68,353 held by runs that have ended, 14 by other runs |
| `22-jobs-by-state` | jobs by state and by whether their revision is their source's head | 62,440 jobs: `Complete` 13,375 at the head and 27,461 below; `Failed` 1,286 at the head and 20,317 below; `Running` 1 |
| `23-failed-at-head-by-code` | the 1,286 jobs `Failed` at their source's head, by code and stage, and whether the session is published (at its head) | 645 `obsolete-owner-target` and 443 `explicit-rebuild-superseded` (jobs of earlier targets and of superseded rebuilds, their sessions published at the head); 128 `model-output`; 41 `annotation-attempts-exhausted`, of which 8 in sessions published below the head and 33 in sessions never published; 19 `invalid`; 5 `model-http`; 2 `lease-exhausted`; 2 `model-timeout`; 1 `explicit-rebuild-superseded` in a session never published |
| `24-published-by-head-job` | the published sessions by the state of the job of their head under their owner's target | 12,699 published sessions: 12,691 published at their head with that job `Complete`; **8 published below their head with that job `Failed`** |

What follows from them:

- The removal of embedding parts as built (unit E1) frees 104 GiB of 105 GiB; the parts it keeps for jobs that
  failed at their source's head hold 1.3 GiB. Removing those too is not worth a second mechanism.
- Of the published sessions, 8 have a failed job at a head ahead of their publication: the class that a change of
  the embedding space carries as failed (the specification of that change, its open point O8) is 8 sessions, and 36
  sessions with a failed head job were never published.
- A statement that classifies all 650,000 parts reads the table's main heap once and takes about two seconds on the
  team's database.

While these were taken, another campaign's build of the word lists of migration 036 was running in the same
container (a `psql` process with the application name `build036-build-1`, seen in the process list at 12:45; not
touched). Each statement here ran for at most a few seconds and read none of the tables that build writes.

## Third set: 2026-12-05 12:53 and 13:27 to 13:30 UTC (owner's answers Q443 and Q440)

Read-only as the first two sets (`25`, `30`, `31`: one statement each through the same wrapper). The restart counts
of the four containers were zero before (13:27:00) and after (13:30:24); no session and no process of the reading was
left in the container.

| File | What | Answer |
|---|---|---|
| `25-generation-sizes` (12:53) | the pieces of a generation's lineage version | 34,877 rows of `ch_generation_lineage`; median 576 pieces, 99th percentile 62,191, the largest 80,096; 621 above 35,000, none above 100,000 |
| `30-activity` | the sessions of the database by application name and state (no statement's text is read) | the server's pooled connections idle; **three sessions `build036-build-2` to `-4` active**: another campaign's build of the word lists of migration 036 |
| `31-migrations-and-relations` | the applied migrations, the relations the next reading needs, the indexes of `ch_search_chunks` | migrations to 33 (034 and 036 not applied: the running release is the one before them); `ch_search_words` exists (that build's), `ch_embedding_manifests` does not; `ch_search_hnsw_d768` valid, 10.8 GB |

### `40-index-agreement`: the real vector index against itself under a wider scan (Q440)

**What was run.** For 50 query vectors (the benchmark's 46 scored tuning queries of Chronicle's own, slice R, and
4 of Haystack's tuning queries, slice T; the stock model's stored vectors; no held-out query), one read-only
session each: the first pass of the unscoped semantic search **as local `main` builds it**
(`PostgresSearch.statement`, mode Semantic, `LegPass.Index`, no scope, no filter, then `pageStatement`, limit 10),
three times in one snapshot: with production's `hnsw.ef_search` = 200, with 400, and with 1,000 (the setting's
maximum in pgvector 0.8.7; the question had named 2,000), every other setting as the server sets it
(`hnsw.iterative_scan = strict_order`, `hnsw.max_scan_tuples = 200000`, `hnsw.scan_mem_multiplier = 4`). The
answers were compared inside the database; one line of counts left it for each query
(`out/40-index-agreement.tsv`: a row a reading; the columns are named in its first line). The script is
`sql/40-index-agreement-reading.sql`, generated from the server's code by a throwaway test and run with the query's
vector as a bind parameter; its preparation, its test on a fixture and the vectors are in the benchmark's private
directory (`q440/`). The reader was the owner with the most published sessions. The session's isolation was
REPEATABLE READ, as the server's read; a statement timeout of 20 s covered the six executions of a reading; each
reading took about 2 s.

**What it found.**

| Compared | Sessions of the first ten in both answers | The same ten sessions | The same first session | Candidate pieces (of 1,000) in both |
|---|---:|---:|---:|---:|
| 200 (production) and 1,000 | 9.26 of 10 (least: 2) | 36 of 50 | 45 of 50 | mean 850, least 390 |
| 200 and 400 | 9.42 (least: 3) | 40 of 50 | 47 of 50 | mean 939, least 668 |
| 400 and 1,000 | 9.80 (least: 7) | 44 of 50 | 47 of 50 | mean 902, least 583 |

Every leg returned its full 1,000 rows under every setting (no short leg; the second pass would not have run), and
every answer had ten sessions; a window of 1,000 pieces held 456 sessions on average (109 to 789).

**Against the benchmark's sample.** For the same 50 queries the sample's index (1.86 million pieces, one bulk build)
gave, 200 against 1,000: 9.42 sessions in both, the same ten for 38 of 50, the same first session for 49 of 50
(`benchmark-index-prefix.md`, from its saved answers). The real index (5.9 million pieces, built by single inserts
over months, with the real statement's conditions) agrees with itself under a wider scan **no better than the
sample's did**: the sample's finding is not an artefact of how the sample's index was built.

**What it does not show.**
- Not the distance from exact search: both answers are the index's. On the sample `ef_search = 1000` agreed with
  exact search at 94 % and production's setting at 82 %; that the same holds for the real index is inferred, not
  read (an exact ranking would read every stored vector).
- **Not the cost of a wider scan.** The page statement took a median of 196 ms at 200, 86 ms at 400 and 68 ms at
  1,000 (largest: 497, 127, 114 ms), but the three ran in that order in every reading, so the later ones found in
  memory what the first had read; and the word-list build of `30-activity` was running. What can be said: with the
  pages in memory an execution at 1,000 took at most 114 ms. A fair comparison of the settings' time belongs to
  the benchmark of a change of the setting, on the sample; it was not taken here.
- The statement is the one the next release runs; the release that was serving builds an earlier form of it (the
  same index expression, order and limit). The first pass only; an unscoped search only; one reader; 50 queries;
  the queries' vectors were the stored 2-byte copies.
- The server prepares the statement through its driver and may reach a generic plan; the reading planned each
  execution with its values.

### `32`, `33`: the registered profiles and the jobs under them (13:42 to 13:43 UTC; owner's answer Q443)

Two more statements of counts through the same wrapper (restart counts zero before and after).

| File | What | Answer |
|---|---|---|
| `32-registered-profiles` | the profile registry | 4 profiles on **1 embedding space**; 4 annotation identities (policy and descriptor), **none with more than one space**; 1 profile is the target of every owner, the profile of every published session and of every search row; jobs exist under 5 profile ids |
| `33-jobs-by-profile-kind` | jobs by the kind of their profile (the owners' target; registered and no owner's target; not registered), state, and whether at their source's head. The profiles are numbered in the order of their ids; no id is printed | the target: 12,704 `Complete` at the head (27,430 below), 41 `Failed` at the head (18,758 below), 5 `Queued`, 4 `Running`; three registered profiles that are no owner's target: 684 `Complete` and 1,024 `Failed` at the head together; one profile id that no row registers: 227 `Failed` jobs |

What follows:

- No second embedding space of any annotation identity is registered: by the specification of a change of the
  embedding space (its section 3.2), installing that unit on this database is an ordinary release that can be rolled
  back, and the one-way step is the first start under another manifest.
- Of the 1,286 jobs `Failed` at their source's head (`22`, `23`), 41 are under the owners' target; the others are
  of earlier annotation identities (the `obsolete-owner-target` and `explicit-rebuild-superseded` jobs of `23`),
  whose sessions are published under the target.

### `34` to `38`: can two chunks of one generation share an ordinal? (14:49 to 14:51 UTC; owner's answer Q443)

Asked by the review of the unit that erases vectors of unserved pieces: a range's unit of that unit is bounded by
1,250 consecutive ordinals, which is as many chunks only while a generation's ordinals are unique; the schema does
not enforce it (`ch_chunks_order` is not unique). By the code every writer in the repository's history gives a
generation's chunks distinct ordinals; the one statement that can leave equal ones is `001.sql`'s
`ADD COLUMN … DEFAULT 0` on a table older than the repository, which would leave them at ordinal 0. Through the
same wrapper; restart counts zero before and after; one session of ours at the end (the checking one).

| File | What | Answer |
|---|---|---|
| `34-chunk-relations` | `ch_chunks` and its two `(generation, …)` indexes, from the catalogue | `ch_chunks_order` on `(generation, ordinal)`: **not unique**, 1.31 GB; `ch_chunks_generation_identity` on `(generation, id)`: unique, 1.29 GB; the table's main relation 22.1 GB (of the 130 GiB that reading `02` gives for the table with what is stored out of line), 2,675,732 of its 2,685,534 pages all-visible; about 18.9 million rows by the catalogue's estimate |
| `35-equal-ordinals-plan` | the plan only of the count of `(generation, ordinal)` pairs held by more than one chunk | an index-only pass over all of `ch_chunks_order`, estimated cost 706,363 |
| `36-equal-ordinals` | that count | **not obtained**: cancelled by its own 40 s statement timeout (`out/36-equal-ordinals.err`); not repeated |
| `37-equal-ordinal-zero-plan` | the plan only of the narrower count: generations with more than one chunk at ordinal 0 | an index-only scan with the condition on both columns, estimated cost 26,671 |
| `38-equal-ordinal-zero` | that count (7.1 s) | **30,502 generations have a chunk at ordinal 0; none has more than one** |

What follows: the one known way to equal ordinals did not happen on this database. That no two chunks of a
generation share any other ordinal rests on the writers' code, not on a reading.

### `41`: how many owners have published sessions (2026-12-05 23:36 UTC; owner's answer Q443)

One statement of counts through the same wrapper (no owner is named, no row of content read); restart counts zero
before and after (`out/41-restarts-*.txt`); one session of ours at the end (the checking one). Asked for the review of
the specification of a `text` space's vectors (one stored vector for each distinct text): whether a vector shared
by several owners is a state the team's database has.

| File | What | Answer |
|---|---|---|
| `41-owners-of-published` | the owners that have a published session that is not removed, and how the published sessions divide among them | **1 owner; 12,935 published sessions, all of that owner** |

What follows: on the team's database every piece is of one owner, so "one vector for each distinct text of the
space" and "one for each distinct text of an owner" store the same vectors there; the difference between the two is
of a deployment with several owners.

### `42`: equal stored vectors in a block sample of the search rows (2026-12-05 23:49 UTC; owner's answer Q443)

One statement of counts through the same wrapper, 2.0 s (no vector, no text and no id is returned: the rows are
grouped by a digest of the stored vector and only the groups' sizes are counted); restart counts zero before and
after (`out/42-restarts-*.txt`); one session of ours at the end. Asked for the first of the three handed-over
retrieval findings (rows of exactly one vector in the vector index) and for the specification of a `text`
space's vectors: whether the stored rows of the team's database hold equal vectors across sessions, as the
campaign's sample does.

| File | What | Answer |
|---|---|---|
| `42-equal-stored-vectors-sample` | in a block sample of 0.2 % of `ch_search_chunks` (12,717 rows): the distinct vectors, the vectors that several sampled rows hold, of them those whose rows are of several sessions, the largest group | 12,670 distinct vectors; **18 vectors held by several sampled rows (65 rows), 15 of them by rows of several sessions (58 rows), 8 by rows of three or more sessions**; the largest group in the sample 7 rows, of 7 sessions; no group larger than one request to the embedding service holds (16) |

What follows, and what does not: the team's stored rows hold exactly equal vectors in rows of different
sessions, which cannot come from one request; so the state the finding needs exists there. **The sample does not
give the size of a group in the table**: a group of n rows shows about n/500 of them in a sample of 0.2 %, so
the sample's largest group of 7 is what a group of a few thousand rows would show, and it would equally be the
chance of a smaller one; the campaign's benchmark sample (1,858,117 rows of the same service, read through the
API) has groups of up to 3,137 rows (the campaign's own count over that sample, by scripts that print counts; it
is not in a document of this repository yet: the specification of a `text` space's vectors will carry it). A count of the groups
over the whole table was not made: it reads every stored vector (about 48 GiB), which is not a reading of
seconds.
