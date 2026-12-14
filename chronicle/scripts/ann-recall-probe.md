# ann-recall-probe: read-only recall of Chronicle search's ANN leg

`ann-recall-probe.py` measures how well the product's semantic (HNSW) leg finds the nearest rows. It takes one reader's
visible rows, as they are, and reports **recall@10 and recall@100** of the leg against an exact scan of the same rows,
each with a seeded bootstrap 95 % interval. It is the follow-up of the acceptance run H's open criterion (3).

It measures one embedding space, in the stored form of that space's vectors: `piece` or `text` ("Stored form" below).
What is said without a form's name is of both.

## Safety
It writes nothing and makes no model call.

**One transaction.** Everything runs in one `BEGIN ISOLATION LEVEL REPEATABLE READ READ ONLY` transaction, as the
product's searches do, so the ANN legs and the exact scan see one snapshot. The probe asserts
`transaction_read_only = on`.

**Timeouts: a bounded lifetime on every PostgreSQL version.** The time budget is `--max-seconds` (default 900).
- Every statement inside the transaction runs with `statement_timeout` = min(`--statement-seconds` (default 300), the
  budget left). None starts once the budget is gone.
- `idle_in_transaction_session_timeout` (`--idle-seconds`, default 60) is set as a backstop against a stalled client.
- `lock_timeout` (`--lock-seconds`, 5) is set: a statement that waits for a lock for longer ends the run, as the other
  limits do.
- On PostgreSQL ≥ 17, `transaction_timeout` = the budget is set as well (not under `--no-transaction-timeout`:
  "Vacuum" below).
- Each of the four is sent in whole milliseconds, and PostgreSQL reads 0 as no limit: a value below 0.001 of
  `--max-seconds`, `--statement-seconds`, `--lock-seconds` or `--idle-seconds` is refused before anything is sent
  (exit 1).
- The values in force are recorded in the output (`limits`).

**Budgets.** It aborts with nothing reported (exit 2, `ABORTED …`, rolled back, no file written) when any of these is
exceeded:
- `ch_search_chunks` is estimated (`reltuples`) above `--max-table-rows` (default 20,000,000), checked before any scan;
  in a `text` space the space's vector table as well;
- the exact pass returns more than `--max-exact-rows` (default 2,000,000);
- more than `--max-short` legs (default 5) return fewer than 100 rows (each would need its own exact scan);
- in a `text` space: the seconds projected for the exact pass's read of the vector table, after its first block range,
  are above the budget left, or above `--exact-seconds` where that is given ("Exact scan" below);
- a limit ends a statement, a wait for a lock or the transaction **while the probe still reads**: the statement's,
  the lock's, the transaction's, the idle one. Where it does so in a leg or in a block range of a `text` space, the
  message says how far the run was. **Once the last statement has returned, the result no longer depends on the
  session**: every row of it was read, in the one snapshot, and the probe computes with the transaction still open.
  Where the server ends the session then (the idle limit, at most `--idle-seconds` after the last statement, or
  the transaction's), the run is not aborted: it reports and writes its file as usual.

In a `text` space a reader whose owners have no vector in the space yet is refused the same way, before any scan
("Stored form" below).

**Vacuum.** On PostgreSQL 17 and later, and without `--no-transaction-timeout`, the snapshot holds back vacuum for
at most `--max-seconds`: the probe sets the transaction that limit (`transaction_timeout`), and the server ends it
there whatever the client does. Below 17 there is no such limit. Under `--no-transaction-timeout` the probe sets
none, and it clears none: a `transaction_timeout` that the role or the database gives (PostgreSQL 17 and later)
stays in force, is the one that `limits` records, and can end the transaction earlier. What bounds the transaction
where the probe has set it no limit: no statement starts once the budget is gone, and none runs past it; and after
the last statement the transaction stays open while the client computes the result (the credits, the bootstrap,
the turnover), for at most `--idle-seconds` more, where the server ends the session. So there the snapshot is held
for the budget at most and, after the last statement, for `--idle-seconds` at most beyond it. A run whose session
the server ends in that time has read everything, and reports ("Budgets" above).

**Connection.** It uses libpq's environment (`PGHOST`, `PGPORT`, `PGDATABASE`, `PGUSER`, a `.pgpass` or `PGSERVICE`) or
`--dsn`. It never reads or prints a credential. A read-only role that can read the `ch_*` tables suffices; for a `text`
space the role also reads `ponygirls_indexing_preferences`, and `psql` is of version 16 or later (the leg is sent with
bound parameters).

**What is shown.** What a run prints as this text describes it (a summary, a comparison, a refusal, an `ABORTED`
line) has counts, seconds, the settings, the reader's id and the ids of the profile and of the embedding space: no id
of a session, of a piece or of another account, no text and no vector. An error of the database that the probe does
not expect is printed as PostgreSQL words it.

**What the database's own log can hold.** PostgreSQL logs the text of a statement that fails or that a limit cancels
(`log_min_error_statement`, `error` by default), and the text of other statements where it is told to: all of them
(`log_statement`), those that take long (`log_min_duration_statement`), or a sample (`log_min_duration_sample` with
`log_statement_sample_rate`, `log_transaction_sample_rate`).
- **In a `text` space no statement of the probe has a vector, or an id of a piece, of a session or of another account,
  in its text.** A query's vector, the batch of the queries' vectors and of their bounds that the exact pass sends with
  each block range, and the ids of the pieces whose cohort and content the diagnostics read are bound parameters
  (`psql`'s `\bind`), as the service's driver sends a search's vector. A statement's text has the reader's id, the
  space's id and the names of its two tables and of its index, which are made of it, the dimensions, and numbers of
  blocks and of rows.
- The values of the parameters are another matter, and the deployment's. With one of the settings above,
  PostgreSQL logs a statement's parameters beside its text unless `log_parameter_max_length` is 0 (it is -1 by default:
  in full). **A deployment that logs statements with their parameters records the probe's query vectors as it records
  those of the service's searches**, which arrive the same way. For a statement that fails or is cancelled, the
  parameters are logged where `log_parameter_max_length_on_error` is not 0; in a `text` space the probe sets it to 0
  for its transaction, whatever the role's default, so a failed statement of the probe is logged without them.
- **In a `piece` space the probe's statements hold their query vectors, and the diagnostics' the pieces' ids, in their
  text**, as they did before the probe knew the form `text`: where a statement of such a run fails or is cancelled, or
  where statements are logged, the log has them.

The settings to read before a run, as the role of the run:

```
PGSERVICE=chronicle-ro psql -XAtc "SELECT name, setting FROM pg_settings WHERE name IN ('log_statement',
    'log_min_duration_statement', 'log_min_duration_sample', 'log_statement_sample_rate', 'log_transaction_sample_rate',
    'log_parameter_max_length', 'log_parameter_max_length_on_error', 'log_min_error_statement') ORDER BY name"
```

A module that logs statements itself has settings of its own, which this does not show: `auto_explain` logs a
statement's parameters in full unless its `auto_explain.log_parameter_max_length` says otherwise.

## What it measures
**Stored form.** The probe measures one embedding space: the space of the profile that the reader's owner target
names (`ch_owner_targets`), which a start that changes the embedding model sets to the deployment's; `--space` names
another. It reads the stored form of that space's vectors from the space's row (`ch_embedding_spaces.vector_form`,
migration 044; `docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md`). A registry of before that migration
names no form, and every space of it is of the form `piece`.
- **`piece`.** A piece's vector is in the piece's search row (`ch_search_chunks.embedding`: the sampled query vectors,
  the leg, the exact scan), and the vector index is over the search rows (`ch_search_hnsw_d<d>`). The schemas `pre-l5`
  and `l5`. Their statements are those of before the probe knew the form `text`, to the character: one read of the
  space's row precedes them.
- **`text`.** One vector, 2-byte floats, for each distinct text of an owner in a table of the space's own
  (`ch_text_vectors_<the first 32 digits of the space's id>`), which the space's one vector index is over
  (`…_hnsw`), and a reference from each piece that has a vector in a second table (`ch_text_pieces_<…>`). A piece's
  search row holds no vector. The schema `text`. It is the form of every space that a start has registered since
  migration 044: of a deployment's space after its first change of the embedding model under it.

A result names its form (`form`). A result that was written before the forms names none and is of the form `piece`.

**During a change of the embedding model** two spaces hold pieces that the reader may see. The probe measures the one
space: the target's, which is the new one, or the one that `--space` names (a left space of the form `piece` by the
statements of that form). It sends the leg's statement over that space as the space is at that moment.

**That is not always what a search returns at that moment.** A search by meaning asks what the index shows the
reader of the change (`IndexProfiles.semantic`) before it sets the scan's settings and before it sends a leg. While
one of the sessions that the index shows the reader waits to be embedded again as it stands, the service refuses
that reader's search by meaning (`embedding-change`) and sends no leg at all. Such a session is published under another
embedding space, its owner's target is the deployment's profile, the job of its head revision under that profile is
queued or running, what is published is of that revision, and no retry has taken the job since it was queued. The
probe has no such condition: in that state it measures the leg's statement, which the service will send again once
no session waits so, over an index that is still being filled, and not what a search returns then. A later run of
the same queries finds more visible pieces ("Growth" below).

In a `text` space the probe counts the reader's admitted sessions by the embedding space of their published
generation, says on the screen how many are published under another space (`m of n admitted sessions are published
under another embedding space: this leg does not search them`), and records the two counts (`admittedSessions`).
**That count is not the service's count of pending sessions.** It has every admitted session that is published
under another space. The service counts as pending only those that wait as above, and searches beside the others (a
session whose job has failed or was retried, or whose head is newer than what is published); the probe reads no
job. The probe refuses nothing for either. Where the owners whose
sessions the reader may search have no vector in the space yet, there is nothing to measure, and the probe says so
and ends before any scan: `ABORTED (rolled back, nothing measured): the owners whose sessions <reader> may search have
no vector in the embedding space yet …`, exit status 2.

**Queries.** The **baseline** run samples N stored vectors (`--queries`, default 200, at least 200). No query text, no
embedding model.
- In a `piece` space: of the reader's visible rows, the rows with the smallest `md5(seed || ':' || id)` (`--seed`,
  default 20261122).
- In a `text` space: of the reader's visible texts, each text once. A visible text is a text of an owner to which at
  least one visible piece refers; the N with the smallest `md5(seed || ':' || owner || ':' || key)` are taken. A text
  is not drawn once for each piece that holds it: an entry of the index is a text; a text of m pieces drawn m times
  would be m equal queries; and for a query on a text of k or more pieces recall@k is 1 by that text's own pieces
  wherever the leg returns them. It does not always: a leg can leave the query's own text out (in strict order an
  entry that the walk finds after a farther one is left out, and a walk can end before it reaches the entry), and
  the pieces that it did not return are not credited.
  So the values of the two forms are not one measure: a `piece` run asks with a random visible piece, a `text` run
  with a random visible text.
- The baseline **saves the vectors** (with their source row ids, in a `text` space with each text's owner and key,
  for the record) in its `--out` file.
- The **after** run **reuses exactly those vectors** (`--queries-from BASELINE.json`) and records their digest.
- Why: a fixed seed over mutable, retiring row ids would resample after growth or after rows are replaced, and so confound a change
  of the index with a change of the queries.
- The baseline also saves its exact top-100 neighbours per query, for the after run's turnover diagnostic: row id, the
  content hash of the stored vector, and distance.
- **The baseline file holds derived vectors** (embeddings of the reader's content). Keep it on the operator side, with
  the same care as the database; never put it in reports or chat. The probe writes every output as a new mode-600 file renamed
  over the target, so overwriting an existing file never leaves it readable by others. Only the printed
  summary and the counts may be shared.
- **A baseline is of one space, and so of one form.** A space has one form for good, so a run of the other form is a
  run on another space, whose vectors are no queries of this one. `--queries-from` refuses a baseline of another form
  or another space and names both.

**Which search of the service the leg is.** The service has two implementations of its session search, the one that
`search_sessions` answers from, and a process serves one of them, chosen by its configuration when it starts:
`search.index`, which is `legacy` where the configuration has no such key, or `shared`. **The probe's leg, in either
stored form, is the statement of `legacy`** (`PostgresSearch`): the search that ranks through the vector index of the
embedding space, which is the index that this probe reads. Under `search.index: "shared"` a search sends no such
statement: it reads the shared pieces index (`PostgresManifestSearch`), exactly or, where `search.indexScan` is
`approximate`, through a vector index of that index's own. **A deployment configured `search.index: "shared"` is not
measured by this probe**: what the probe reports there is the recall of a leg that the deployment's searches do not
send. The probe reads the database and not the service's configuration, so it cannot tell which of the two a
deployment serves, and it refuses nothing for it. **Before a run, read the deployment's configuration**: the `search`
object of the server's configuration file (no `search.index` in it: `legacy`). A server that starts under `shared`
also says so in its log: `search index=shared indexDeadlineMs=…`.

**ANN leg, in a `piece` space.** For each query, the product's first semantic pass (`LegPass.Index`), mirrored from
`Search.statement`:
- the per-row authorization inside the ordered index scan (`OFFSET 0`), with `Database.visible` for the reader;
- the publication predicate of the deployed version:
  - before L5 (62714e81): a row of the session's published generation;
  - from L5 on (`GenerationRows.publishedInfo`): also a retained row inside the published lineage version's piece
    segments;
- the profile compatible with the embedding space (`IndexProfiles.compatibleSql`);
- `ORDER BY l2_normalize(embedding)::halfvec(d) <=> l2_normalize(q)::halfvec(d)` (`CandidateSql.annDistance`), LIMIT
  1,000.

**ANN leg, in a `text` space.** For each query, the statement that the service sends for the agents' search by
meaning without a filter and without a scope (`PieceRetrieval.candidates` of a space of the form `text`, in the way
through the index), not mirrored part by part but taken whole: the probe sends that statement's text to the character
through its relation `ranked`, with the service's parameters bound (the reader three times, the space, the query's
vector twice; `psql`'s `\bind`, the extended protocol, as the service's driver), and after that text only the
selection of each candidate's id, its distance and its place in its session. So these are the service's own:
- the admission (`PostgresSearch.admittedIds`): the sessions that are no tombstone and have a published generation,
  of the enabled owners who are the reader or members of a group of the reader's and whose indexing is on, the
  reader being an enabled user;
- the leg (`StoredVector.Text.nearest`): the entries of the space's index nearest first, each giving the pieces that
  refer to it and that are of a profile of the space and pieces of the published generation of an admitted session
  (its own rows, or retained rows inside the published lineage version's piece segments), an entry's pieces in the
  order of equal distances, LIMIT 1,000 pieces;
- each candidate's distance to the query's vector, as the service ranks its candidates.

One literal of that text is not in the database: the deployment's default of an owner's indexing. The probe is told
it, `--indexing-default on|off`, which is **required for a `text` space and has no default**: it decides whose sessions
the leg may find. The deployed value is the service's configuration: `defaultEnabled` of its `indexing` object (the
server's `indexingPolicy.defaultEnabled`; the NixOS module's option `indexing.defaultEnabled`), and `on` where the
configuration states none. A `piece` run reads no such option.

**The leg of a `text` space is a copy of the service's statement under `search.index: legacy`, of one commit.** The
script names the commit (`SERVICE_COMMIT`), every result of the schema names it (`legOf`), and the screen shows it,
so that an operator sees which release's leg was measured. The on-demand check
`chronicle/scripts/test-ann-recall-probe.sh` holds the copy to what a native server sends under that setting (the
check's server is given no `search.index`): on an owned cluster it reads, from the cluster's log, the statement that
the server sent for a search by meaning and the statements that the probe sent, and fails unless each of the probe's
legs is the server's statement to the character through `ranked` and names no table after it, under the server's
settings of the index scan. **Between runs of that check nothing notices that the two have come apart.** Before the
probe is used on a deployment, run the check with the native server of the release that is deployed there. Where it
fails at the leg, the service's statement has changed since `SERVICE_COMMIT`: the probe is corrected first, and
measures nothing of that deployment until the check holds.

**GUCs** (`CandidateSql.configureStatements` and the first pass's scan budget):
- `hnsw.iterative_scan = strict_order`;
- `hnsw.ef_search = 1000`;
- `hnsw.max_scan_tuples = 200000`;
- `hnsw.scan_mem_multiplier = 4`;
- the `work_mem` of the service's role on the database that is probed (`--work-mem`, required, without a default).
  The probe sets it for its own session, where it sizes the scan's memory (`hnsw.scan_mem_multiplier` times it), so
  it decides which regime of the leg is measured: under 4 MB the memory ends a leg's walk of the index before
  `hnsw.max_scan_tuples` can, under 64 MB the 200,000 entries end it. Whose each value is: 64 MB is the team
  deployment's role's, by its chart and the operations text, since 2026-11-26; 4 MB is the default of the
  repository's PostgreSQL module, and what the role had when the probe was written.

**HNSW confirmation.** HNSW use is confirmed **per query**: the index's own counter in this transaction
(`pg_stat_get_xact_numscans` of `ch_search_hnsw_d<d>`, in a `text` space of the space's own index) is read before and
after each leg, and must grow. Otherwise the probe fails: it was not the product's plan. In a `text` space the probe
also fails, before any scan, where the space's index is missing or invalid.

**Schema version.** `--schema auto` (the default) picks `text` where the space is of the form `text`; else `l5` when
`ch_lineage_segments` exists, else `pre-l5`. A schema that contradicts the space's form is refused before any scan.

**Exact scan, in a `piece` space.** The same visible rows (the product's exact set: `Search.visibleChunks`, and before
L5 the rows `authorized` admits), ranked by original-vector cosine distance. Equal distances are ordered as the product
orders them:
- before L5 (4dfd4f48: `rerankCtes` and the exact pass): `distance, id`;
- from L5 on (`SearchPolicy.tieBreak`): `distance, session_id, ordinal, id`.

The leg's candidates are put in the same order before the credit. The scan reads the table once:
- One sequential pass serves every query whose leg returned 100 rows or more. It keeps, per query, the rows within
  that query's leg's 100th original-vector distance. That distance is an upper bound of the exact 100th distance,
  because those are visible rows. Each row's vector is detoasted once.
- A leg shorter than 100 rows gets a separate exact scan.
- `--verify-exact N` cross-checks the pass, in the product's order, against plain exact scans ordered by the database,
  for those of the first N queries that took the pass (development). For a query whose leg was short it makes that
  leg's separate scan a second time, which is no cross-check of the pass.

**Exact scan, in a `text` space.** The same visible pieces: the pieces that the leg's predicate passes and that have a
reference in the space. Their distances are of the stored vectors that their references name, and equal distances are
ordered `distance, session_id, ordinal, id`, as the service orders them; the leg's candidates are put in the same order
before the credit. The exact side does not read the pieces to rank them (the service's own exact ranking does, by two
lookups a piece, which is why the service ranks exactly only a set of a bounded size). It reads the texts:
- **One sequential read of the space's vector table** serves every query whose leg returned 100 pieces or more (a
  shorter leg has a ranking of its own, below): the rows of the owners whose sessions the index shows the reader,
  each text's vector once, and for each text as many distances as there are such queries (N where no leg is
  short). A vector and a reference carry the owner of
  their piece's session (migration 044 keeps `ch_sources.owner`), so every text that a visible piece holds is among
  those rows.
- Per query it keeps the texts within that query's leg's 100th distance, which is an upper bound of the exact 100th
  distance, because the leg's pieces are visible ones. Then it reads the kept texts' visible pieces through the
  references' index, by the leg's own predicate: of each text its first 100 in the order of equal distances (a text's
  pieces have one distance).
- **The read is cut into up to 16 block ranges of the table, each a statement of its own**, and each runs under
  min(`--statement-seconds`, the budget left). There are 16 where the table has 16 blocks or more, and as many as it
  has blocks where it has fewer, one at the least. Where it has two blocks or more, no statement is the whole pass.
  **A table of one block, or of none, is read by one statement, which is the whole pass.** Where every leg is
  shorter than 100 pieces there is no pass, and no range is read.
- **Where the pass has more than one range: after the first, and before the rest is read, the screen has one
  line**: the table's size, the texts of the reader's owners, the distances a text, the range's seconds, the seconds
  projected for the other ranges and the budget left. Where the projection is above the budget left, the probe ends
  there: `ABORTED …`, exit 2, no file, and nothing more of the table is read. The projection takes each of the other
  ranges for as long as the first. Where the texts of the reader's owners are not spread evenly over the table, or
  the first range was in the cache and the others are not, it is too small or too large. A pass of one range has no
  such line, and nothing is projected for it.
- **`--exact-seconds S` is a limit for that projection, and for nothing else** (default: the budget left alone): the
  probe ends the same way where the first range's seconds and those projected for the others are together above S.
  It ends no pass that goes on for longer than was projected: after the projection, a range is ended by the
  statement limit or by the budget, and by nothing of S. A table of one range has no projection, and S does nothing
  there.
- A leg shorter than 100 pieces gets an exact ranking from the sessions' side: every visible piece's distance, by the
  vector that its reference names, sorted by the database. It is one join, of the visible pieces with their
  references and with the vectors that those name, and its plan is the planner's, not the probe's. It reads the
  search rows of every admitted session, and for the join at most the space's reference table and its vector table
  whole (the planner may instead fetch a reference and a vector by their keys for each visible piece, as it did on
  the check's archive); it computes one distance a visible piece and sorts them all. What bounds it whatever the
  plan is the statement limit and the budget, as for every statement. There are at most `--max-short` such rankings
  in a run.
- `--verify-exact N` makes the ranking from the sessions' side for each of the first N queries and holds the
  query's exact list equal to it (development; N more such rankings). **It is a cross-check only for a query that
  took the read of the vector table**: the read against the ranking, which follows each piece's own reference
  whatever its owner. For a query whose leg was short the exact list is that ranking already: it is made a second
  time and compared with the first, which is no cross-check of the read.

**recall@k** (k = 10, 100):
- The leg's candidates are taken in the product's order: the product reranks them by original-vector distance, then
  the tie-break above.
- Each distinct row among the first k counts once if it is in the exact first k, or if its distance equals the exact
  k-th distance (a tie at the cutoff).
- Credits and denominators (k, or fewer when the exact list is shorter) are summed over the queries.
- The 95 % interval is a seeded percentile bootstrap over queries (2,000 resamples).
- In a `text` space equal distances are the rule where a text has several pieces: they have one vector. The tie at the
  cutoff is credited as above, so the value does not depend on which pieces of a text at the cutoff the leg gave. It
  follows that the value cannot tell whether the leg gives a text's pieces in the service's order: that is held by
  the check of the leg's text, above, and by nothing in a measurement.

**Limits.**
- It measures the first pass only. What the service does after a first pass is not measured, and the condition for
  it is not the probe's: **two conditions are called short, and they are not one.**
  - The probe's: a leg that returned fewer than 100 rows (the largest k). Its 100th distance does not exist to bound
    the exact scan, so its exact list comes from a scan of its own. The probe reports the number of such legs
    (`shortLegs`; `short legs` on the screen) and ends where they are more than `--max-short`.
  - The service's, from L5 on (`SemanticLeg`): a first pass that returned fewer pieces than min(1,000, the reader's
    visible pieces). The service then counts the visible pieces, up to a bound, and runs the leg again: an exact
    ranking where they are few enough, else a second pass through the index under a larger budget, and after a
    second pass that is short again an exact ranking up to a larger bound. A search whose leg is short in the last
    of these is refused; it is never answered from a partial window.

  A leg of 300 pieces for a reader with 1,100 visible ones is completed by the service and is not short for the
  probe. A result has what tells the service's condition: the fewest and the most rows of a leg (`legRows`) and the
  visible pieces (`visibleRows`).
- A leg in strict order can give fewer pieces than the reader has even where its walk reaches the whole index: an
  entry that the walk finds after a farther one is left out.
- A query vector is a stored row, so that row itself is normally found by both lists; in a `text` space a query is a
  text's vector, and every visible piece of that text is at the distance 0.

**Output.** A summary per k (`credits/of = recall`, 95 % interval), and with `--out` a JSON file with every per-query
credit, the settings read back, the server and pgvector versions and the snapshot time; first in it the reader, the
schema and the form. A `text` result has also the commit of the service that its leg is of (`legOf`), the default
of an owner's indexing that it was told (`indexingDefault`), the admitted sessions of this and of another space
(`admittedSessions`), and of the exact pass the table's bytes, the texts, the block ranges and the seconds
(`exactPass`); the screen names the form and that commit.

## How to run it
Run it from a host with read-only database access to the Chronicle database. Use the account whose sessions are searched
(production: the owner of the sessions), and the same seed every time. First read the deployment's `search.index`:
where it is `shared`, this probe does not measure the deployment's search ("Which search of the service the leg is"
above).

```
# Baseline: before the L5 deployment (the pre-L5 schema is detected). Saves the query vectors: keep the file private.
PGSERVICE=chronicle-ro python3 chronicle/scripts/ann-recall-probe.py measure --reader <account> --work-mem 64MB \
    --out ann-recall-baseline.json

# After: 24–48 h after the L5 deployment, once the indexing backlog is empty (no indexing job queued or running),
# reusing the baseline's query vectors.
PGSERVICE=chronicle-ro python3 chronicle/scripts/ann-recall-probe.py measure --reader <account> --work-mem 64MB \
    --queries-from ann-recall-baseline.json --out ann-recall-after.json

# The comparison: exit 0 no defect, 1 a defect, 3 refused (incompatible runs).
python3 chronicle/scripts/ann-recall-probe.py compare ann-recall-baseline.json ann-recall-after.json
```

On a space of the form `text` (the form is detected; the default of an owner's indexing is told):

```
# First, once for the deployed release: the check of the probe's leg against that release's native server
# (chronicle/scripts/test-ann-recall-probe.sh; its header has the invocation). It needs no access to the deployment.
# And before a run: what the database logs of a statement and of its parameters, as the role of the run (the
# command under "What the database's own log can hold").

# Baseline: once no session of the reader waits to be embedded again (the screen says how many are published under
# another embedding space). Saves the query vectors: keep the file private.
PGSERVICE=chronicle-ro python3 chronicle/scripts/ann-recall-probe.py measure --reader <account> --work-mem 64MB \
    --indexing-default on --out ann-recall-text-baseline.json

# After: the same options and the baseline's query vectors.
PGSERVICE=chronicle-ro python3 chronicle/scripts/ann-recall-probe.py measure --reader <account> --work-mem 64MB \
    --indexing-default on --queries-from ann-recall-text-baseline.json --out ann-recall-text-after.json

python3 chronicle/scripts/ann-recall-probe.py compare ann-recall-text-baseline.json ann-recall-text-after.json
```

Run it in a quiet hour. Production is quietest 04:00–09:00Z (`reports/deploy4/PREP.md`). Do not run it beside a start
of the service (a deployment): a start locks the service's tables exclusively, one after another, and the probe reads
them in an order of its own under a lock timeout of 5 s. Whether the two can come to wait for each other has not been
examined, for either form.

**Cost, in a `piece` space.** The ANN legs take N index scans. The exact pass reads every visible row once and computes
for each row a distance for every query whose leg returned 100 rows or more (N of them where no leg is short), on
one backend. At 16,000–20,500 visible rows it took 13–15 s locally. Scale the time budget to the
table: ≈ N × rows × 0.5 µs of CPU, plus one read of the table and its TOAST. If the budget aborts, rerun with a larger
`--max-seconds` in a quiet hour rather than fewer queries.

**Cost, in a `text` space: what a run asks of the database.**
- N legs, each the product's first pass.
- One count of the reader's visible pieces: a read of the search rows of the reader's sessions, the leg's predicate
  and one lookup of the reference on each.
- One count of the texts of the reader's owners, through the vector table's key where the planner can.
- For a baseline, the draw of the queries: a read of the owners' keys, in the draw's order, and a check of the first
  1,000 of them (4 N where that is more) for a visible piece; no vector is read but the N drawn. **Where fewer than N
  of those texts are visible, the read is made again**, eight times as far each time, until N are found or every
  text of the owners was checked: where many of the owners' texts are held by no visible piece (texts of sessions
  that are purged, not published, or of another profile), that is several reads of all the owners' keys, at most
  five for a million texts; and where the owners have fewer than N visible texts in all, the last read checks every
  text of theirs before the run ends with nothing measured.
- **The exact pass: one sequential read of the space's vector table, whose size the screen names (about 0.6 kB a text
  at 256 dimensions), and for each text a distance for every query whose leg returned 100 pieces or more** (N of
  them where no leg is short), on one backend; then the pieces of the texts that it kept. It is cut into up to 16
  statements, is one statement where the table has one block or none, and there is none where every leg is short
  ("Exact scan" above).
- For a leg shorter than 100 pieces, and for each query of `--verify-exact`, one ranking from the sessions' side: a
  join whose plan is the planner's, which reads at most the search rows of every admitted session and the space's
  reference table and vector table ("Exact scan" above).

The pass is linear in the texts and in the queries that take it. **It is for a quiet hour.** Where the pass has more
than one range, the first block range's line says what the rest will take before it is read; a trial
(`--trial --queries 20`) reads the table once as well, with a tenth of the distances where none of its legs is
short, and prints the same line. A pass of one range prints no such line. A trial of a reader whose legs are short
has no pass and prints no such line either: each of its queries is ranked from the sessions' side, and it ends
where more than `--max-short` legs are short. If the budget aborts, rerun with a larger `--max-seconds` in a quiet
hour rather than fewer queries.

Measured on scratch, and of that cluster alone (2026-12-13: the archive of the on-demand check, about 135,000 pieces;
PostgreSQL 18.7 and pgvector 0.8.7 on the development host beside other work, at a 1-minute load of about 25; the
vector table, 78 MB, in the buffer cache; the read-only role, `work_mem` 64 MB, its statements not logged; three
baselines of 200 queries, none cross-checked): the pass read 121,043 texts of 256 dimensions in 3.6 to 3.7 s, which is
0.15 µs a distance with the pieces of the texts that it kept, and a baseline took 9.5 to 10.1 s in all. The queries
of the pass are bound to each block range's statement; with them in its text, as they were before, the same three
baselines' passes took 3.8 to 4.0 s there, and a block range's plan was the same but for the scan that gives the
queries. No figure for a deployment is claimed: its texts, its cache and its load are its own, and no run of this
probe has been made on a deployment's space of the form `text`.

## The comparison rule (verbatim)
**"a drop of the after-value below the baseline's 95 % interval at either k is a defect to fix"**

`compare` applies it per k = 10 and 100: the after run's recall below the baseline's lower 95 % bound is a defect.

**Refusals.** `compare` first refuses incompatible runs (exit 3) and says why; the refusal names the stored form of
each of the two files (`REFUSED: incompatible runs (the baseline is of the form …, the after run of the form …) — …`).
Both runs must have:
- probe version 4;
- at least 200 queries, and neither a `--trial`;
- the same reader, owner-target profile, embedding space, dimensions, HNSW index, ANN GUCs including `work_mem`,
  candidate limit, k set, seed and N. A baseline that was made under another `work_mem` than the after run's is
  refused by this, and is made again under the role's value: every baseline made before the option was required
  and without it is of 4 MB;
- in a `text` space, the same default of an owner's indexing (`indexingDefault`).

The schema variants must be the same, or pre-L5 → L5 (the deployment); a run of the schema `text` is compared with a
run of the schema `text` alone. So no pair crosses the forms: the two are of two spaces, and their values are not one
measure ("Queries" above). The after run must have reused the baseline's query vectors: its `queriesFrom` and query
digest must equal the baseline's digest.

**Known false-alarm property.** The interval covers the baseline's query sampling only. With a fresh query sample, a
second measurement of unchanged data falls below it at a given k about 8 % of the time. An earlier version of this probe
did resample, and its trial showed such an alarm on identical data. With the queries reused, as the gate requires,
unchanged data and index give exactly the baseline's values (see the trial), so the remaining false-alarm risk is the
bootstrap interval's own.

**Growth.** Data growth between the runs lowers recall by itself: in the local trials, +28 % and +16 % visible rows of
uniform synthetic vectors, with an unchanged index configuration, fell below the interval. Both runs record their
visible row counts, `compare` prints them, and the diagnostics below separate new rows from the rest. For two runs on a
`text` space `compare` also prints each run's admitted sessions that are published under another embedding space: a
baseline that was taken while a change of the model was embedding the reader's sessions again is followed by growth.

## Diagnosing a "defect" verdict (not part of the rule)
Both runs print two diagnostics, and `compare` repeats the after run's. They are reported with counts, never as a
verdict.
- **Recall by neighbour cohort.** recall@k split slot by slot of the exact first k, by the generation that wrote the
  slot's neighbour:
  - *root*: a generation without a lineage version, or version 0;
  - *lineage versions*: version ≥ 1, the rows of incremental publications.

  A slot is credited to its own cohort when the leg found its neighbour. A slot at the cutoff distance is also credited
  when a candidate tied at the cutoff fills it; ties are matched cohort by cohort. A tie filling a slot of the other
  cohort is reported as *ambiguous*, and ties beyond the cutoff slots as *unassigned*. A cohort's credits never exceed its
  slots.
- **Exact top-k turnover against the baseline that the run reused** (after runs only). The same query vectors are
  used. The after run computes it against the exact neighbours in the file that `--queries-from` named, and `compare`
  repeats it as the after file has it: it is not computed against the baseline file that `compare` is given, which
  `compare` holds to the after run by its query vectors alone ("Refusals" above).
  - Neighbours are matched by the stored row's id, then by the stored vector's content hash with multiplicity. A piece
    stored again under a new id is the same neighbour; distinct pieces at an equal distance stay distinct. In a `text`
    space a piece's stored vector is the one that its reference names, so the pieces of one text have one hash, and
    a piece that leaves is matched by another piece of its text that enters.
  - Only provable classes are named:
    - an entrant is *promoted* when its row was in the baseline's top 100 (visible then, below its top k);
    - an entrant is a *new row* when its row was not in that top 100 and it is nearer than the baseline's 100th
      neighbour (every row visible then and that near was in it);
    - any other entrant is *unknown*;
    - an exit is *displaced* when its row is still visible, else *gone*.

**A "defect" verdict must be diagnosed with these before it is attributed to L5** (in a `text` space: to the index).
- Growth alone can trigger it: in the local trial, about +16 % visible rows (a new lineage version, some rows deleted)
  fell below the interval at both k. 325 of the 2,000 exact top-10 slots turned over: 310 new rows, 15 promoted, 0
  unknown.
- Neither diagnostic isolates incremental publication causally. Both cohorts share one HNSW graph, so a cohort
  difference can come from insertion order, age or content rather than from the publication path. A same-corpus
  counterfactual, the same rows published both ways, needs an offline control: H's comparison of an incremental head with
  forced-full roots.
