# Chronicle operations

## Deployment

Chronicle is separate from Haystack and Manure. The server is Linux-native; the collector CLI supports Linux/macOS discovery, but the managed collector daemon is currently Linux/systemd-user only. Nothing collects sessions until explicitly enabled.

**Coordinated cutover:** install the UEBA server, dashboard, CLI, collectors and Pi Historian together.
Old JSON clients cannot negotiate this protocol, even though the domain stays at `1.9.0`. Stop old writers
before switching, reload the browser, and use the same spool and journal directories on restart. Do not
regenerate pending request IDs or discard multipart state. Probe `GET /api/versions` with
`Accept: application/x-baboon-ueba` and check a real client read before resuming uploads. See the
[rollout and transport guide](../../shared/baboon-runtime/README.md).

PostgreSQL remains the default. For a disposable simulation with a hand-written server configuration, see
[Selecting a store](../README.md#selecting-a-store). Memory loses all process state on restart and has no Models
view or one-shot maintenance commands. The NixOS and Home Manager modules do not render `storage`.

```bash
nix develop .#chronicle
nix build .#chronicle .#chronicle-collector
```

The Linux build uses GraalVM's supported fully-static musl target. This avoids the pinned glibc 2.44 mixed static-libm/dynamic-libc linker defect (`_dl_x86_cpu_features`), independently reproduced with a C `log2` program. It is still a native image, not a JVM fallback. The server uses Scala 3.9.0 with `-Yretain-trees`; Baboon 0.0.202 codecs compile in an isolated Scala 2.13.18 library because that generator's runtime is not Scala-3-source-compatible. See the server README for build probes.

Create password hashes with stdin, not password arguments or Nix literals:

```bash
read -rs -p 'Password: ' password; printf '\n'
printf '%s\n' "$password" | chronicle-server password-hash > /secure/runtime/password-hash
unset password
chmod 600 /secure/runtime/password-hash
```

Provision the referenced credentials with your normal secret manager. Model key files may be explicitly empty for an unauthenticated local vLLM endpoint. They must still exist. The managed database password must be nonempty.

```nix
{ config, inputs, ... }:
let database = config.ponygirls.servicePostgres.connections.chronicle;
in {
imports = [ inputs.ponygirls.nixosModules.chronicle ];
ponygirls.servicePostgres = {
  enable = true;
  stateDirectory = "/var/lib/ponygirls-postgres-18";
  databases.chronicle = {
    name = "chronicle";
    user = "chronicle";
    passwordFile = "/run/secrets/chronicle-db-password";
    lockTimeoutMs = 35000;
    idleTransactionTimeoutMs = 60000;
  };
};
smind.services.chronicle = {
  enable = true;
  publicUrl = "https://chronicle.example.net";
  users.alice = {
    login = "alice";
    passwordHashFile = "/run/secrets/chronicle-alice-password-hash";
  };
  database = {
    inherit (database) jdbcUrl readinessUnit;
    user = database.databaseUser;
    passwordFile = database.databasePasswordFile;
    limits.maxConnections = database.maxConnections;
  };
  annotation = {
    requestPolicy = "strict-json-schema";
    endpoint = "http://127.0.0.1:8000/v1/chat/completions";
    model = "archive-annotator";
    revision = "your-immutable-deployment-revision";
    credentialFile = "/run/secrets/chronicle-annotation-key";
  };
  embedding = {
    endpoint = "http://127.0.0.1:8001/v1/embeddings";
    model = "nvidia/llama-nemotron-embed-1b-v2";
    revision = "your-immutable-checkpoint-revision";
    dimensions = 2048;
    sendDimensions = false;
    queryPrefix = "query: ";
    documentPrefix = "passage: ";
    credentialFile = "/run/secrets/chronicle-embedding-key";
  };
  proxy.acmeHost = "chronicle.example.net"; # or terminate TLS at your existing edge
};
}
```

The provider owns the single PostgreSQL service; Chronicle consumes its isolated
database/role with finite JDBC limits and an independent readiness dependency.
The new marked provider directory does not adopt an old cluster. Migrate existing
data explicitly before activation; retain existing credentials and do not point
the provider at an unmarked production directory.

One archive per database. More precisely: an archive's search path must hold no other archive's relations (for
example a second archive in `public` behind an archive in a schema of its own). This is not supported, and a start
does not check it: a start and the one-shot commands find some relations along the path (among them the tables that
migration 021 removes, the migrations ledger and the jobs of `reseed-claim-order`, and the word-list index), and
those would then be the other archive's.

Nor is a search path supported on which a schema that holds an object named as one of PostgreSQL's own (a collation
`"C"`, a function, a catalogue table) comes before `pg_catalog`. PostgreSQL looks in `pg_catalog` first unless the
search path names it at a later place; the server's statements and migrations name PostgreSQL's own collations,
functions and catalogue tables without their schema and would use that other object instead: in the order of every
page that a statement sorts by a text under such a collation (Activity's, the archive's, the tags'), and in the check
of a start that refuses a database of a later release's stored form. A start does not check this either.

The backend remains loopback-only. The module does not open firewall ports. Without `proxy.acmeHost`, arrange TLS at the existing edge; the configured `publicUrl` must remain the exact browser Origin. Deliberately trusted private-network HTTP requires `allowInsecureHttp = true` and an `http://` `publicUrl`; it exposes credentials/data on the wire, keeps the backend loopback-only, and does not open firewall ports (see the server README). Standalone server JSON configuration is in `config.example.json`. All model endpoints are **full operation URLs**, not just `/v1` base URLs.

## Upgrading to the epoch layout

From the release with the epoch layout (migration 024) on, every revision switch of a source finds the source's previous
search candidates through the index `ch_archive_fragments_session_candidates`. Its start builds that index itself only while it measures `ch_archive_fragments` at
most 1 GiB (`pg_relation_size`, read before migration 017); on a larger archive it refuses with `migration-required` until the index exists, and it
refuses an invalid one (left by an interrupted concurrent build) at any size. The bound is of the heap as measured:
where migration 017 is applied for the first time (an archive from before it), that migration's own backfill of
`head_candidate` rewrites rows of the table between the measure and the build, and the heap the index is built on can
be larger than the measured one (on the fixture of this change's reviewer, 319,488 bytes at the build for 163,840
measured). Build it before the upgrade while the
running release keeps serving (a concurrent build blocks neither reads nor writes; it waits for transactions already
writing the table), in psql as the owner of the table, without the service's timeouts:

```sql
SET statement_timeout = 0;
SET lock_timeout = 0;
CREATE INDEX CONCURRENTLY IF NOT EXISTS ch_archive_fragments_session_candidates ON ch_archive_fragments(session_id) WHERE head_candidate;
```

If the build is interrupted, run `DROP INDEX CONCURRENTLY ch_archive_fragments_session_candidates;` and build it again.
The down-script of 024 (`chronicle/scripts/down-024-epoch-layout.sql`) drops the index.

Do not begin a concurrent build, reindex or drop of an index of `ch_archive_fragments` while a release starts. A start
looks for the index when it begins and again in its last transaction, each time without keeping a lock on the table: a
start that finds the index invalid, because a concurrent build of it runs, refuses with the text of an interrupted
build and does not disturb the build. A start that passes then takes the table's `SHARE` lock, asks once more under it
(an index dropped meanwhile on a table above 1 GiB refuses the start there) and applies migration 017 under it. That
lock waits for the table's writers and for a concurrent build, reindex or drop of any index of the table. Beside a
concurrent drop the wait ends with the drop. Beside a concurrent build either the build ends first and the start goes
on, or PostgreSQL finds a deadlock between the build and the waiting start and ends one of the two after
`deadlock_timeout`; in the probe it was the build, whose index stayed invalid (both observed with the start's
statements in psql on PostgreSQL 18.7).
A wait longer than the statement timeout (`databaseLimits.statementTimeoutMs`; 30 s in the NixOS module unless set,
below its lock timeout of 35 s) fails the start (from the configuration; not run). Where migration 017 is
recorded as applied (a restart, or an upgrade from a release that applied it), that migration's first statement on the
table took the same lock at the same place in the releases before, with the same waits. Where it is applied for the
first time, the lock now comes before the migration's exclusive locks on `ch_users`, `ch_sources`, `ch_revisions` and
the table, which the releases before took first: a writer that holds `ch_users` and then writes
`ch_archive_fragments`, beside a start that holds the table and waits for `ch_users`, is a deadlock that the earlier
order let both finish (reproduced by this change's reviewer).

## Upgrading to streamed indexing (migration 026)

From this release on an indexing job holds one window of its revision at a time, whatever the revision's size
([Oversize guards](../CONTRACT.md#oversize-guards)): it reads its messages by position, keeps each window's accepted
annotation and embedding parts as its durable checkpoints, then publishes from them in batches of at most 500 rows and
8 MiB into a *staged* generation (`ch_staged_generations`) that no read reaches, and switches the source to it in one
short transaction. Search rows are written last, by at most four writers in the whole process (they share the
connection pool), each statement of 500 rows committed.

- **Nothing is indexed again.** The index profile, the checkpoint keys and the published rows are those of the previous
  release; a job running at the deploy is claimed again after its lease and continues from its accepted windows.
- **Configuration.** `maxIndexingBudgetBytes` keeps its default (2,147,483,647) and now bounds one window and one
  message, not a job. `maxSmallJobBudgetBytes` is retired: a configuration that sets it still starts, the value has no
  effect, and the server logs `retired configuration key ignored key=maxSmallJobBudgetBytes` once at start; remove it.
- **Jobs ended `index-budget-exceeded`** by an earlier release stay so; `RetryJob` indexes them, and so does the
  source's next upload. Each costs its annotation calls (about one per 128 KiB of source).
- **Migration 026** (applied by the start) creates two empty tables and sets `ch_search_chunks`'
  `autovacuum_vacuum_scale_factor = 0`, `autovacuum_vacuum_threshold = 100000`: catalog changes only, whatever the
  archive's size (the `ALTER TABLE` takes the table's SHARE UPDATE EXCLUSIVE lock once, which waits for a running
  vacuum of that table; reads and writes go on).
- **Semantic search while a large session publishes.** Committed staged search rows and the replaced generation's rows
  until they are vacuumed are index entries a query may not see; each one the HNSW scan meets costs it time, and a scan
  that meets more of them than its budget before its first 1,000 visible rows returns fewer rows. The staged rows exist
  only while the search rows are written (the last step of a publication); the replaced ones are deleted right after the
  switch, 10,000 per statement, and the threshold above makes 100,000 deleted rows enough for an autovacuum within a
  minute. The vacuum walks the whole HNSW index (minutes at a million rows). Index cleanup is not forced: when the dead
  rows sit in less than 2 % of the table's pages, PostgreSQL skips the index and their entries stay until a later vacuum
  crosses that line — at the production table's ≈ 11 rows per page that is fewer than ≈ 20,000 entries, below the scan
  budget, while `vacuum_index_cleanup = on` would make every vacuum of the table (also those its inserts trigger) walk
  the whole index. This paragraph is of an embedding space of the form `piece`, whose vector index holds the search
  rows. A search row of a space of the form `text` holds no vector and is an entry of no vector index: that space's
  index has one entry for each stored vector ("Vectors of a `text` space (migration 044)").
- **Disk.** A re-published session's staged rows exist beside its published ones until the switch (twice its index rows
  during its publication). Earlier generations' chunk and passage rows stay, as before, without their vectors (from
  migration 039 on: "Vectors of pieces that search no longer serves" below); those an explicit rebuild retires are
  deleted after its switch in bounded statements (`ch_generation_retirements`), no longer inside it.
- **Rollback.** Stop the server and run `chronicle/scripts/down-026-staged-generations.sql` (read-only preflight, then
  `mode=apply` with the confirmation it names) **before** starting the previous release: it deletes every staged
  generation, completes the retirements still running (search rows; a rebuild's retired rows), resets the two autovacuum
  settings and drops the tables. Without
  it the previous release fails the publication of a job whose run staged a generation (its chunk ids are the staged
  ones) until the source's next revision. Generations published by this release are ordinary rows to the previous one;
  jobs too large for its estimate end `index-budget-exceeded` again there. Before an older rollback (part uploads,
  epoch layout) run this script first, then `down-025`, then `down-024`. The offline purge in `down-024` refuses
  before making any change if a selected source still has a live manifest incarnation. On
  `DOWN024.result|refused-live-incarnations|sources=N`, start this release and use the owner purge for those
  sessions. Stop the server again and repeat the rollback sequence, taking a fresh preflight plan at each step.
  **Closed once a space of the form `text` is registered:** on such a database no release before the unit of
  "Vectors of a `text` space (migration 044)" is started, whatever this paragraph says of the previous release; "The
  one-way step" of that section says how to tell, and what such a release would do.

## Window reuse (migration 027)

A job annotates only the windows no earlier run of the same source and index profile accepted for the same input:
after an append, the windows from the previous revision's last one on (a window's input is its source fragments with
their message positions and the passage carried into it). Each reused decision is recorded as a reference to the exact
checkpoint it took (`ch_index_checkpoint_refs`); the publication and a resumed job read those references, never a new
lookup. Embedding parts are not reused across runs: a run embeds the pieces of every window it indexes, keeps its own
parts across its attempts, and loses them once it has ended
([Embedding parts of ended runs](#embedding-parts-of-ended-runs-migration-038); the releases before that one also took
an embedding part of equal texts by reference, and their references stay readable). A `RetryJob` of a Complete job
republishes its revision from its decisions: its new run takes every window's decision (no annotation call) and embeds
every piece again. A confirmed owner rebuild ("Rebuild archive index") reuses no earlier run's work, also into an
unchanged profile: it annotates and embeds every window again — use it to replace accepted annotations. The mass
retry (Activity → Maintenance) does the same for the sessions whose job failed `annotation-decision-unmatched`, and
for no other: the run that it gives such a job reuses no earlier run's work either ("The two job errors of a
change" below). A replacement
reuses a decision only where the source and its positions are unchanged. Purge removes jobs, checkpoints and references
together.

- **Nothing is indexed again.** Profiles, checkpoint keys and published rows are unchanged; checkpoints written before
  027 have no content hash and are never reused.
- **Migration 027** (applied by the start) adds a nullable column and a partial index to `ch_index_checkpoints` (the
  index build reads the table's main heap, about 40 MB for 380,000 checkpoints; the values are out of line) and creates
  the empty reference table.
- **Rollback.** Stop the server and run `chronicle/scripts/down-027-window-reuse.sql` (read-only preflight, then
  `mode=apply` with the confirmation it names) **before** starting the previous release: it copies the references of
  jobs that are not Complete into their own checkpoints (the preflight prints how many and their bytes), so such a job
  resumes from exactly the work it accepted, then drops the reference table, the index and the column. Before an older
  rollback run it first, then `down-026`.
  **Closed once a space of the form `text` is registered:** on such a database no release before the unit of
  "Vectors of a `text` space (migration 044)" is started, whatever this paragraph says of the previous release; "The
  one-way step" of that section says how to tell, and what such a release would do.

## Incremental publication (migration 028)

An append to an indexed session publishes only its tail: the next *version* of the published generation's *lineage*
(`ch_lineage_segments`). The job annotates, embeds and writes the windows from the published generation's last one on
(its *cut*), plus the pieces of the passage open at that window whose metadata the new windows change (below); every
other row stays the published generation's, shared by the next version and never rewritten. The switch changes a number
of segment rows proportional to the windows of that rewrite region (at most 2 · 16 + 10 under a horizon of 16); the
replaced rows' search rows are deleted after it (`ch_search_retirements`), 10,000 per statement. Rows written, embedding
calls, HNSW insertions and later vacuum are proportional to the addition plus the rewritten pieces, not to the session.
A *root* (a full publication) starts a lineage: the first index of a session, a replacement (a new epoch), a legacy
revision, an explicit rebuild, `incrementalPublication` false, the first publication of a session published by an
earlier release or under another `metadataHorizonWindows`. A root's switch changes at most 6 rows; its tag counts are
written with its rows before it.

- **Metadata: final by default.** With the default `metadataHorizonWindows` (2147483647) every piece carries its
  passage's final summary and tags, as before incremental publication: search answers are those of a full
  re-publication. An append whose new windows change the summary or tags of the passage open at the cut writes all that
  passage's earlier pieces again (texts, spans and vectors copied, not re-embedded; a probe of one piece per window
  decides), and nothing else before the cut: **append publication work = the addition plus the passage still open at the
  cut (clone: p99 20 windows / 1,210 pieces, max 64 windows / 3,858 pieces)**; such an append costs that passage's
  pieces (about 64 a window) in rows, HNSW insertions, retired search rows and their vacuum. Passages end where the
  annotator closes them; nothing bounds their length. In an embedding space of the form `text` a piece that is written
  again takes the reference of the piece that it is written from: no vector is copied, and no entry of the vector
  index is added for it ("Vectors of a `text` space (migration 044)").
- **Finite metadata horizon (behaviour change for newly published content):** opt-in; its effect on real-model relevance
  is not measured (scripted mechanism result only: reports/ingest-c/REL/RESULTS.md); on the clone it would save ≈ 2 % of
  append work. With `metadataHorizonWindows` H (for example 16) a piece carries its passage's summary and tags as they
  stood H windows after its own window (or at the passage's last window): an append writes again at most the open
  passage's pieces of the H windows before the cut. The older pieces of a passage longer than H + 1 windows show what
  the annotator held H windows later, not the final summary and tags: lexical and hybrid search, Related, tag filters,
  facets and the tag catalog match those pieces by that intermediate vocabulary (a query phrased with the passage's
  final wording can miss its early pieces; one phrased with the earlier wording can find them). Vectors and passage rows
  (`GetPassages`) are unchanged. Both kinds of publication follow the rule, so an incremental publication reads exactly
  as a full one of the same content.
- **Configuration** (server JSON `indexing`, both optional, part of no profile): `incrementalPublication` (default
  true; false publishes every revision whole — the off switch, and the comparison oracle); `metadataHorizonWindows`
  (1..2147483647, default 2147483647: final metadata). A lineage continues only under the horizon it was published with:
  after a change each session's next publication is a root (staged publications restart), and generations published
  earlier keep their rows; nothing else is indexed again. The server logs both once at start. The NixOS module does not
  set them.
- **Migration 028** (applied by the start) is DDL only: lineage columns, segment, lineage, tag and retirement tables,
  `ch_search_chunks.ordinal`, the format check admitting `ContextAwareProblemsLineage` (the stored label of a version
  of 1 or more; readers answer it as `ContextAwareProblems`). Ties in ranking are ordered by session, the chunk's place
  in its session and chunk ID.
- **Rollback.** Stop the server and run `chronicle/scripts/down-028-generation-lineage.sql` (read-only preflight, then
  `mode=apply` with the confirmation it names) **before** starting the previous release, which otherwise refuses to
  start while a lineage version exists: per source it flattens the published version into rows of its own generation
  (and retires the source's other lineage versions: their pins answer `indexed-view-retired`), restartable after an
  interruption. Before an older rollback run it first, then `down-027`, then `down-026`.
  **Closed once a space of the form `text` is registered:** on such a database no release before the unit of
  "Vectors of a `text` space (migration 044)" is started, whatever this paragraph says of the previous release; "The
  one-way step" of that section says how to tell, and what such a release would do.

## Publication after a database restart (migration 029)

A transient database failure of an indexing job — a statement cut by its timeout (57014), a connection the server lost or
refused while it starts, stops or is full (class 08, 57P01-03, 53300), a full or timed-out admission — is not charged to
the job's five attempts, and neither is a lock timeout at the start of a publication while a statement of an earlier
attempt of the same job still runs in PostgreSQL. The job is **held**: `Queued` with error `database-transient`, its
failure stage, and `lease_until` = its next attempt, 1, 2, 4, 8, then 15 minutes after its 1st, 2nd, … consecutive such
failure (no claim takes it before); the 10th in a row fails it `database-transient` (at least 90 minutes after the
first). An attempt that commits progress — a model answer's checkpoint, a staged publication step, or the search-row
range the previous attempt stopped in (written alone, first) — starts the count again; any other failure, a retry and a
rebuild reset it. Every other failure is charged as before.

- **Restarts.** The hold is written by the job's fenced failure record. Each try checks that the claim still holds the
  job and ends by one deadline, 4.5 s after its start and never after the attempt's lease end as the worker tracks it
  (300 s after its claim or last renewal, less a 5 s margin): its wait for a permit, the connection, its locks,
  statements and COMMIT all spend from it. How a try ends at its deadline depends on where it is: still waiting for a
  permit, it fails `admission-timeout`; still waiting for a connection, `connection-unavailable`; once it has its
  connection, the engine refuses any further statement or COMMIT, cuts the connection and drops it from the pool, and the
  try fails `deadline-expired` (only for that refusal or cut; a statement timeout the try set itself near the deadline
  may end it first with 57014). A try cut during COMMIT may have committed: the next try reads the job again under the
  claim's fence and reports that hold without writing it twice. The worker tries again, 2 s after the failed try, after
  `deadline-expired`, a lock timeout (55P03) and every transient failure above (incl. `admission-timeout` and
  `connection-unavailable`), until the tracked lease end (no try starts with less than 100 ms of it left); then `job
  failure not recorded`. Any other failure of a try (e.g. a permission error or a trigger's exception) is reported at once
  (`job failure not recorded … sqlState=<s>`), also when it arrives after the deadline. So a PostgreSQL restart that ends at least 45 s before the in-flight job's lease ends charges no attempt, provided no
  other transaction holds that job's rows; longer outages charge one attempt through reclaim and can lose one paid model
  answer; crashed jobs resume as today. Why 45 s: the 5 s margin + at most 5 s of the pool's back-off before its next
  login + the 2 s after a failed try + under 1 s for the login and the record ≈ 13 s, plus up to one 30 s renewal
  interval when a renewal committed but the restart cut its reply. This assumes PostgreSQL in the same pod (logins
  before it is ready fail at once; a hanging login to a remote or black-holed database is outside it) and records not
  queued behind long work on the shared background connections (right after a restart the interrupted publications are
  themselves held for at least 1 min). As before, a model answer whose uncommitted checkpoint write a restart cuts is
  lost (its reservation stays charged, at most one per lane). Stopping the server stops scheduling at once; an in-flight
  recording try ends within 5 s of its start; the job keeps its lease, as before.
- **Logs** (warn, ids and codes only): `job held jobId=… code=database-transient sqlState=<s|none> class=<class>
  stage=<stage|none> consecutive=<k> nextAttemptAt=<ISO>`; at the limit `job failed … consecutive=10 nextAttemptAt=none`.
- **Visible state.** Activity and the dashboard show a held job as `Queued`, Lease **Waiting** (title "Next attempt
  <time>"), reason `Prior: database-transient`; the lease filter value of a held job is `inactive`. `chronicle jobs`
  shows it Queued with its error. Retry starts it at once.
- **Publication timeout.** The publication's batches and search-row statements (P1-P3) run under
  `indexing.publicationStatementTimeoutMs` (server JSON, optional; default 300000, or `databaseLimits.statementTimeoutMs`
  when that is larger; valid `databaseLimits.statementTimeoutMs`..3600000), set per transaction above the role's
  setting, with the network timeout following it. Every other transaction keeps `databaseLimits`; lock and
  idle-in-transaction timeouts are unchanged.
- **Connections.** The server holds one connection pool (restart-robustness spec §5). With `databaseLimits.maxConnections`
  of 8 or more and the optional `requestConnections`/`backgroundConnections` omitted it opens `maxConnections` − 2
  connections at start and keeps them (12 → 10; two of the role's limit stay free for an exiting backend and an operator
  session): half for requests — REST, MCP, WebSocket, sign-in (12 → 5) — and half for indexing and maintenance (5). Of
  the latter one is the renewal permit, which only lease renewals use, so they never wait behind publication statements,
  failure records or any other transaction; the other 4 serve claims, checkpoints, failure records, a publication's
  start and switch, and long work: publication batches and search-row statements, epoch maintenance and retirements pass
  a publication gate first, which admits `backgroundConnections` − 2 at once (3; waiting at most the publication
  timeout, holding no connection meanwhile), so one connection always stays for short work; a publication's search-row
  writers are at most the gate's permits. Set, the keys need `requestConnections` ≥ 1, `backgroundConnections` ≥ 3 and
  both together ≤ `maxConnections` − 2 (else a `config` failure naming the key). Below 8 with the keys omitted one
  admission serves everything with one connection kept for renewals (`maxConnections` − 1 + 1, gate 1, connections
  opened on use); with 1 everything shares that connection, as before (a long publication statement then delays
  renewals: not a production budget). More than 4 annotation sessions need a larger `backgroundConnections`. `migrate`
  opens connections on use (one), so it fits beside a serving process. Annotation continuations (migration 031, with
  `indexing.annotationContinuations` on) add no lane: a window's part-2 writes — `loadPartial`, the reservation and
  rejection of a window with kept parts, `continueAnnotation`, `acceptAnnotation` and `discardPartial` — are short work on
  the shared background permits, as the checkpoint write is. The counts script (`annotation-counts.sql`) runs from an
  operator's `psql`, not the server: as `chronicle` over TCP it takes 1 of the 2 connections the pool leaves free under the
  role's limit; as the superuser over the pod's socket it is outside that limit.
- **Database unavailable.** A request that gets no connection — its admission full or timed out after
  `queueTimeoutMs`, none by the acquisition deadline (`connectTimeoutMs` rounded up to whole seconds; a fenced role's
  28000 included) — or whose connection fails (08xxx, 57P01-03) is answered REST 503 `unavailable` with `Retry-After: 5`
  (MCP: 503 at bearer authentication, a tool call's failure as tool error `unavailable` in 200; WebSocket operations
  `unavailable`, as before). Fencing the role (a rollback): 1) `ALTER ROLE chronicle NOLOGIN`; 2) terminate its
  sessions; 3) check `SELECT count(*) FROM pg_stat_activity WHERE usename='chronicle'` = 0, repeating 2–3 until it is;
  4) roll back; 5) `ALTER ROLE chronicle LOGIN` only after that check. `NOLOGIN` alone leaves pooled sessions working
  until they are retired (22.5–30 min); while fenced the pool retries its logins (back-off up to 5 s, one FATAL 28000
  per try in the server log); after `LOGIN` the next retry succeeds without a restart. After a PostgreSQL restart with
  connections lost silently (no reset from the network) a borrower can need more than one acquisition budget, each
  stale connection costing up to a quarter of it; later borrows recover.
- **Known limit.** A purge of a source whose publication statement is running waits for it and fails `unavailable`
  at its own statement timeout (30 s); it succeeds once that statement ends (at most the publication timeout).
- **Migration 029** (applied by the start) adds `ch_jobs.transient_failures` and `ch_jobs.transient_range`
  (metadata-only, no rewrite).
- **Rollback.** The previous release starts on a database migrated to 029: it ignores both columns and claims a held
  job at once. To drop them, stop the server and run `chronicle/scripts/down-029-transient-failures.sql` (read-only
  preflight, then `mode=apply` with the confirmation it names): it clears the holds and drops the columns. Before an
  older rollback run it first, then `down-028`.
  **Closed once a space of the form `text` is registered:** on such a database no release before the unit of
  "Vectors of a `text` space (migration 044)" is started, whatever this paragraph says of the previous release; "The
  one-way step" of that section says how to tell, and what such a release would do.
- **Migration 030** (applied by the start) adds `ch_tokens.operate_jobs` and `ch_mutations.token` (metadata-only, no
  rewrite): the OperateJobs grant of a token and the token that executed a mutation first (job operations for tokens,
  CONTRACT.md). Since migration 035 the tokens are rows of the shared account table and the grant is the scope
  `OperateJobs` of a token's row there; the column is added only on a database whose `ch_tokens` is still a table.
- **Rollback past OPS.** Remove `"OperateJobs"` from configured tokens' `scopes` (the earlier release refuses a configuration
  that names it), then deploy the earlier release. No data step and no down script: the earlier release ignores both
  columns. Issued tokens with OperateJobs act with their typed scopes and regain OperateJobs if OPS returns; revoke them
  first if that is unwanted. For an older rollback, 030 needs nothing: run `down-029`, then `down-028`.
  **Closed once a space of the form `text` is registered:** on such a database no release before the unit of
  "Vectors of a `text` space (migration 044)" is started, whatever this paragraph says of the previous release; "The
  one-way step" of that section says how to tell, and what such a release would do.

## Resumable annotation continuations (migration 031)

**The switch.** `indexing.annotationContinuations` in the server configuration (`server.json`; NixOS
`smind.services.chronicle.indexing.annotationContinuations`), a boolean, default `false`. It is read once at start: a
change takes effect only after a restart. A configuration may set only this key in its `indexing` section: every key of
the section is optional and an omitted one keeps its default; a value that is not a boolean refuses the start
(`config: indexing.annotationContinuations must be true or false`). The switch is not part of the index profile (no
rebuild, no reuse change). Write the section in full — `"indexing":{"annotationSessions":4,"embeddingRequests":8,
"embeddingBatchSize":16,"annotationContinuations":true}` (the defaults; NixOS renders it so): a release before the switch
ignores the key but refuses an `indexing` section without the three capacities.

- **Off** (the default): annotation behaves as before 031. An answer that does not cover its window, also one that stops
  at a fragment boundary, is rejected `annotation-partition-incomplete` and the whole window is asked again; nothing of it
  is kept, no partial is written or loaded, and the accepting authorization's `accepted_continuations` stays NULL. Partial
  rows left by a run with the switch on are never loaded (the window is asked in full; their `annotation-partition-continued`
  rows count among the window's five non-final answers as any reason does); they are deleted when the window is accepted.
- **On**: an annotation answer that stops at a fragment boundary of its window (instead of covering the window) keeps its
  parts: the next request asks only for the rest of the window, from that fragment on, with the carry after the kept
  parts, and the window is stored as one complete decision as before (Replay and publication are unchanged). A kept answer
  counts among the window's five non-final answers (reason `annotation-partition-continued`); the fifth non-final answer
  ends the window `annotation-attempts-exhausted` even when it stops at a boundary, and an answer whose rest would exceed
  the request bounds is rejected `annotation-continuation-unrequestable`. The ten authorizations per window and retry epoch
  are unchanged, across claims and restarts. The kept parts are committed (with their authorization) before the rest is
  asked, so a re-claim, crash, transient hold or deploy resumes the window with only its rest; the next claim validates
  the stored parts against the window's own authorization rows and its active chain, and discards anything that does not
  match (then the whole window is asked). A window whose authorization rows were reserved for another input (its source or
  carry changed under the run) fails the job `annotation-input-changed` (retry starts a new epoch) instead of stopping the
  server (off: the internal fault it was before).
- **Turning it on** needs nothing else (no migration step); windows accepted while it was off stay accepted and are
  reused. **Turning it off** again: see above. Either way a job's partial rows are deleted when the job ends superseded
  (a newer revision, also one the start finds left by the previous process; an owner profile switch or rebuild).

- **Migration 031** (applied by the start, whatever the switch) adds `ch_annotation_attempts.accepted_continuations`,
  `.continued_kept_hash` and `.chain_id`, and the tables `ch_annotation_partials` (the kept parts of unfinished windows: at
  most one row per job, run, retry epoch and window; deleted when the window is accepted, discarded, by RetryJob, when the
  job ends superseded or with the job) and `ch_annotation_active_chains` (DDL only, no rewrite). With the switch off
  nothing is added to them or to the three columns; acceptances and supersessions only delete rows a run with it on left.
- **Logs** (ids and numbers only, switch on): `annotation answer continued jobId=… fence=… windowOrdinal=… totalWindows=…
  attempt=… coveredFragments=… windowFragments=…`; `annotation partial resumed … coveredFragments=… windowFragments=…
  continuations=…`; `annotation partial discarded … reason=<format|profile|content-hash|kept-hash|window-shape|range|
  kept-decode|boundary|carry|provenance>` (warn; product-written rows pass every check, so a discard from production data
  is a defect to report); `windows accepted … continuedWindows=… resumedWindows=…` (off: the line without the last two).
- **Counts** (read-only, per job set; accepted windows in each job's current run, answers and authorizations in its
  current retry epoch): `psql -X -q -v ON_ERROR_STOP=1 -v jobs=<uuid>[,<uuid>...] -v continuations=<on|off> -f
  chronicle/scripts/annotation-counts.sql`, with `continuations` the serving release's switch (required; the script cannot
  read the configuration), prints it, then the accepted windows by the marker of their accepting authorization —
  `windows.one_answer` (0), `windows.after_continuation` (≥ 1), `windows.accepted_unmarked` (none: accepted with the
  switch off, or by an earlier release) — then kept, abandoned and rejected answers (per stored reason, e.g.
  `answers.rejected.annotation-partition-incomplete`), authorizations without an answer, reused windows, R = rejected /
  answers, and the partials in four disjoint counts: `stale` (the next claim never reads them), `open` (switch on: it
  would load them and they pass every loader check the database can evaluate: format, profile, ranges, the window's active
  chain, the chain's kept rows, their count, latest attempt and latest hash, the earlier non-final answers, the stops),
  `invalid_or_inactive` (switch on: it would load and discard them), `ignored_switch_off` (switch off: the rows it would
  load with the switch on; never loaded, deleted when their window is accepted; their kept answers count as abandoned). The script cannot evaluate what needs the window's source, carry
  or the product's canonical JSON hash (content hash, recomputed kept and prefix hashes before the last stop, fragment
  count, the kept decision against the window, the rest's request bound, a changed input); product-written rows pass
  those, so on unaltered data `open` is what the next claims resume (switch on; off they resume nothing). Its header lists every check. With the switch off
  every acceptance is `accepted_unmarked`; once it is on, new acceptances carry a marker (`one_answer` or
  `after_continuation`): that is how to see that the switch took effect.
- **Rollback.** The previous release starts on a database migrated to 031: it neither reads nor writes the new columns
  and tables, annotates an unfinished window in full and counts kept answers among its five non-final answers (a window
  with many of them has fewer re-asks left). Its loader refuses an `indexing` section without the three capacities: before
  rolling the image back, restore that JSON (the full form above, or no `indexing` section). Turning the switch off is the
  lighter rollback (a restart, above). To drop the
  031 objects, stop the server and run `chronicle/scripts/down-031-annotation-partials.sql` (read-only preflight, then
  `mode=apply` with the confirmation it names). Before an older rollback run it first; then 030 needs nothing:
  `down-029`, then `down-028` (the connection pool adds no migration).
  **Closed once a space of the form `text` is registered:** on such a database no release before the unit of
  "Vectors of a `text` space (migration 044)" is started, whatever this paragraph says of the previous release; "The
  one-way step" of that section says how to tell, and what such a release would do.

## Claim order columns (migration 033)

- **Migration 033** (applied by the start and by `migrate`) adds `ch_jobs.waiting_since` (when a job began waiting) and
  `ch_jobs.bulk` (bulk work: a retry-failed apply, a mass retry's apply, an owner rebuild, or the job that a change of
  the embedding model
  queues for a published session in the place of a Complete or a Failed job), nullable without a default (no
  rewrite), and four
  partial indexes (`ch_jobs_class`, `ch_jobs_age`, `ch_jobs_sized`, `ch_jobs_running`). The server writes both on every
  insert and re-queue that starts a wait, whatever the claim order configured: a revision switch keeps its queued
  predecessor's, RetryJob starts the job now as fresh work, a retry-failed apply, a mass retry's apply or a rebuild
  starts all its jobs at one time as bulk work, a start that retargets owners writes both for every job it makes
  (a job in the place of an
  unfinished one gets that job's values, whatever its session:
  [A change of the embedding model](#a-change-of-the-embedding-model-migration-040)); claims, deferrals, holds,
  failures and preference changes keep them. No authority check reads them.
- **An offline step.** Adding the columns takes ACCESS EXCLUSIVE on `ch_jobs` and holds it until the start transaction
  commits (index builds and the start fill included): every reader and writer of `ch_jobs` waits meanwhile. Stop or replace
  the serving release before the first start of this release on a database without 033; never run `migrate` beside a
  serving image for it. Later starts skip the physical column and index work but still issue `ADD COLUMN IF NOT EXISTS`,
  so they still take ACCESS EXCLUSIVE on `ch_jobs` until the start transaction commits, including the start fill, which runs before
  that commit: an applied 033 does not make an online `migrate` safe.
- **Start fill.** Every start fills the NULLs of unfinished jobs (Queued, Running) in its transaction, all with that
  transaction's time, and reports `claim order start fill rows=N` (`serve`: an info line `chronicle start line=claim order
  start fill rows=N` once the server listens; `migrate`: a stderr line `chronicle claim order start fill rows=N`), only
  after the whole start succeeded. A failed start does not report a fill count. The fill rolls back if its own transaction
  fails; a later startup failure does not undo a committed migration or fill. A job is filed bulk when it is a
  member of a cohort at its owner's current target (an owner's rebuild's, or a job that a mass retry renewed; the
  member's run and target epoch still the job's), or was retried since a start
  that retargets or a rebuild last wrote its row (`annotation_retry_epoch` > 0: single retries before 033 are filed
  bulk once, and every job that a mass retry queued has such a count; such a start and a rebuild write the count 0 on
  a row that they write again), or embeds a published
  session again (its session's published generation is of a registered profile of the job's annotation identity on
  another embedding space:
  [A change of the embedding model](#a-change-of-the-embedding-model-migration-040)); every other job fresh.
- **Reseed.** `chronicle-server reseed-claim-order CONFIG.json`, with the server stopped (it takes the start lock
  71393721), gives every unfinished job one new time and the class above and prints `claim order reseed rows=N bulk=B
  fresh=F`. So a job that a change of the embedding model had queued as fresh work for a published session, in the
  place of an unfinished job, is bulk work after a reseed; without that case a reseed during a change would file every
  job that embeds again as fresh work, and new sessions would lose their precedence.
  It is MANDATORY after any period in which a release older than 033 served a migrated database and retried or
  rebuilt jobs (a rollback window), even when the next start fill reports `rows=0`: those releases re-queue jobs without
  touching the columns, leaving stale non-NULL values the fill cannot see. The ages before the reseed are lost. It
  refuses (`migration-required`) on a database without 033.
- **Rollback.** The previous release starts on a database migrated to 033: its inserts name their columns (NULLs, filled
  by the next start of this release), it never reads them, and claims in its own order. Then reseed as above before serving with this release again. To drop the 033 objects
  (full revert only), stop the server and run `chronicle/scripts/down-033-claim-order.sql` (read-only preflight, then
  `mode=apply` with the confirmation it names); a later start migrates again (ages lost). Before an older rollback run it
  first.
  **Closed once a space of the form `text` is registered:** on such a database no release before the unit of
  "Vectors of a `text` space (migration 044)" is started, whatever this paragraph says of the previous release; "The
  one-way step" of that section says how to tell, and what such a release would do.

## Session start times and the time filters of search

A session's start (`metadata.startedAt`) is what the time filters of search (`after`, `before`) compare. The filters
compare what PostgreSQL's `timestamptz` reads: an instant with a year written as the four digits `0001` to `9999`, an
offset under 16 hours and no second 60 with a fraction of a microsecond or more.

- **Before this release** an ingest and an upload admitted every instant the JVM reads, a start outside that domain
  among them. While one such revision was stored, the time-filtered facets and tag catalog of every reader could fail
  (`unavailable`, "operation failed"; in PostgreSQL's log the cast's errors 22007, 22008 and 22009), also for readers
  who may not read that session.
- **From this release on** `/api/ingest` and the open of a part upload refuse such a start (`invalid`, "start time out
  of range"); a collector records the refusal for the session and does not retry it. The filters read such a start,
  where an earlier release stored one, as no start: the session passes no time bound and every other filter, and no
  read fails for it. A time bound outside the domain is `invalid` ("time filter out of range"). No migration, and no
  stored row changes.
- **What is stored.** `psql -X -q -v ON_ERROR_STOP=1 -f chronicle/scripts/check-start-time-domain.sql` counts the
  stored revisions, the heads and the published revisions with a start outside the domain, by kind, and their owners
  (read-only; counts only; its header names every line). Nothing has to be repaired. Run it after the deployment and
  once more an hour later: an upload attempt that the earlier release opened with such a start still commits within
  its lease (an hour, which each part renews), and the script's `uploads.open.outside` counts those that can.
- **Rollback.** The previous release reads the same rows and fails as before while such a start is stored.
  **Closed once a space of the form `text` is registered:** on such a database no release before the unit of
  "Vectors of a `text` space (migration 044)" is started, whatever this paragraph says of the previous release; "The
  one-way step" of that section says how to tell, and what such a release would do.

## The shared account tables, before the credential store moves

Chronicle kept its browser sessions and its tokens in tables of its own (`ch_sessions`, `ch_tokens`). Both have moved,
the sessions in one release and the tokens in the next, into the tables of the shared account library that Haystack,
Manure and Blabber use (`ponygirls_account_users`, `ponygirls_account_sessions`, `ponygirls_account_tokens`, with the
ledger `ponygirls_account_schema`); each move is an offline step and has its own section here (the sessions: migration
034; the tokens: migration 035; both below). A deployment may take both in one start.

- **The release before migration 034** makes those tables at a start, in the start's first transaction, and leaves
  them empty: no sign-in, session, token or start of it reads or writes a row of them. No migration number, and no
  stored row changes.
- **Rollback to a release before the tables.** It starts on a database that has the tables and ignores them. Nothing is
  to be removed. (From a database whose sessions have moved, see the rollback of migration 034.)
  **Closed once a space of the form `text` is registered:** on such a database no release before the unit of
  "Vectors of a `text` space (migration 044)" is started, whatever this paragraph says of the previous release; "The
  one-way step" of that section says how to tell, and what such a release would do.
- **What the moves will find.** `psql -X -q -v ON_ERROR_STOP=1 -f chronicle/scripts/check-shared-credentials.sql` counts
  the sessions and tokens that the moves carry and those they do not, and the users whose id or login the shared
  library's rule refuses (read-only; counts only: no id, login, owner, name or hash; its header names every line).
  - Run it before the release that moves the sessions: every count, of which that release needs the users' and
    `sessions.not_carried`.
  - Run it again once that release has started and before the one that moves the tokens. `ch_sessions` is then the view
    which the move left under the name, and the one line `sessions.moved|1` stands for the session counts (the sessions
    are rows of the shared table by then, which `shared.sessions` counts). The tokens, receipts and users are counted
    as before: that release needs `tokens.not_carriable`, and its refusal of a start names this run's `mode=list`.
  - After both moves the run is refused (`refused-missing-objects`): nothing is left to count.
  - `tokens.not_carriable` is to be 0: the release that moves the tokens refuses its start while a token row cannot be
    carried (a name, scopes, a creation time or a hash that the shared tables do not take, or the text `OperateJobs`
    among its scopes, which only a hand-written row has; no row that the server wrote is one). `-v mode=list` prints, beside the same counts, one line `CSC.list.token|<id>` for each such row, and
    nothing else of it. The remedy is to remove the listed rows by id with the server stopped (`DELETE FROM ch_tokens
    WHERE id='<id>'`): those tokens stop working, and the receipts of job operations that name one keep its id.
  - `sessions.not_carried` counts the sessions that end with the move: those past their end and those of disabled
    users, which a start deletes today, and rows whose hash no cookie can match. Every other session is carried, with
    its cookie.
  - `users.id_empty`, `users.id_over_128`, `users.login_empty` and `users.outside_library_rule` count over every user
    the table holds, declared now or not; compare a count above 0 with the configuration. From the release that moves
    the sessions on, a start is refused while a declared user, enabled or not, has such an id or login. A login is
    remedied by another login for that user in the configuration, which the next start writes; an id is not: it is the
    key of everything the user owns, so do not take that release while such a user is declared.

## Browser sessions on the shared account tables (migration 034)

- **Migration 034** (applied by the start and by `migrate`, in the start's first transaction) moves the browser sessions
  from `ch_sessions` into the shared account library's `ponygirls_account_sessions`, drops `ch_sessions` and leaves a
  view under its name that says where the sessions went. From this release on a sign-in, a sign-out, a renewal and every
  check of a session read and write the shared table; the start installs the declared users there
  (`ponygirls_account_users`, one fingerprint a user) and ends every session that is not valid under the declaration it
  installs. The tokens stayed in `ch_tokens` in that release and move with migration 035 (the next section). Three triggers of Chronicle on the shared table keep
  the security epoch: a removed session, a changed owner, digest or password identity, an end that is set, moved
  earlier or changed after it passed, and a `TRUNCATE` advance it, whoever does it.
- **What is carried.** Every session that is valid when the migration takes its lock keeps its cookie: nobody signs in
  again because of the move, and a session with an end keeps its end. Not carried, and so ended: a session past its end
  and one of a disabled user (a start deleted both before), and a row whose hash no cookie can match. A session is
  carried under the password hash its user has in the database at that moment; if the user's hash file changed since
  the last start, this start ends the session, as a start always did.
- **Before the upgrade, on the serving release.** Run `psql -X -q -v ON_ERROR_STOP=1 -f
  chronicle/scripts/check-shared-credentials.sql` (the section above) and compare `users.id_empty`, `users.id_over_128`,
  `users.login_empty` and `users.outside_library_rule` with the configuration. This release refuses a configuration that
  declares a user, enabled or not, with an empty id, an id of more than 128 characters, an empty login, or a login of
  more than 128 characters or with a control character: `chronicle-server migrate` and `serve` end with `chronicle
  failure stage=config code=config … message="invalid user: an id is 1 to 128 characters without U+0000, a login 1 to
  128 characters without control characters"`. Nothing warns earlier: the units have no separate check of the
  configuration, so the migrate unit fails at the switch, the server unit does not start, and the service is down until
  the configuration is corrected or the previous generation is started again, which needs no script, since nothing was
  written. A login is corrected in the configuration (the next start writes it, and the user's sessions and tokens
  stay); an id is not, it is the key of everything the user owns: do not take this release while such a user is
  declared. `sessions.not_carried` says how many sessions end with the move.
- **An offline step.** Stop the serving release, a stand-by included, before the first start of this release: the
  migration takes `ch_sessions` exclusively and waits for every transaction that uses it, under the start's lock timeout
  (a start that cannot take it fails and leaves nothing). An earlier server that is still running afterwards answers
  every browser request with a `503` or `500` `unavailable` (the view has none of the table's columns: it accepts no
  session and calls none invalid) and keeps answering bearer requests until the tokens move (migration 035: then
  those fail the same way).
- **The previous release cannot start on a moved database.** Its start fails in its migrate stage, at the trigger it
  makes on `ch_sessions`, which is a view now, and leaves nothing: `chronicle failure stage=migrate code=jdbc-42809
  error=JdbcFailure message="database-unavailable"` (42809: the object is of the wrong kind). This
  is deliberate: started there, that release would make an empty `ch_sessions` and serve, none of its revocations
  would reach the sessions in the shared table, and those would be valid again at the next start of this release.
- **Rollback.** Stop the server and run `chronicle/scripts/down-034-shared-sessions.sql` (a preflight first, then
  `mode=apply` with the confirmation it names) **before** starting the release before migration 034; on a database
  whose tokens have moved as well, `chronicle/scripts/down-035-shared-tokens.sql` first (the next section), since that
  release keeps its tokens in `ch_tokens`. It puts `ch_sessions` back as
  that release has it and copies back every session of an enabled user that was made under the password hash the user
  has now, each with its end as it is: a session past its end comes back with that end, the previous release refuses it
  by it and deletes it at its next start. A session of a disabled user and a session made under another password hash
  than its user has now are not copied and are ended. It empties `ponygirls_account_sessions`, drops Chronicle's
  triggers on it and the ledger row; the shared tables themselves and the fingerprints stay, which the previous release
  ignores. A later start of this release moves again; sessions made in between survive both ways. Its lines are
  `DOWN034.<key>|<count>` (no row, owner or digest); `DOWN034.result|absent` means that no view is under the name: the
  sessions have not moved there (the same answer where a dry run or an apply finds a table there only once it has
  its lock: another transaction put it there while the script waited for that lock, and the script answers before
  it asks for its other locks). It takes back the view of migration 034 and no other: a view under the name
  `ch_sessions` that is not that one is refused, `DOWN034.result|refused-another-view`, exit 3, in the preflight and
  again inside the transaction that would change, and nothing is changed. It knows the view from the catalog (its one
  text column `moved`, and its definition, the constant text that the migration writes) and runs the query of no view
  under the name, so that a refusal has not run what another view would do; for that comparison it makes one temporary
  view of its own session. Like the other down scripts it addresses the schema `public`. If the view was removed by hand
  and the previous release served without the script, the next start of this release ends every session the shared table
  held (it cannot know which of them that release revoked) and carries those made in between.
  **Closed once a space of the form `text` is registered:** on such a database no release before the unit of
  "Vectors of a `text` space (migration 044)" is started, whatever this paragraph says of the previous release; "The
  one-way step" of that section says how to tell, and what such a release would do.
- **A process and its declaration.** A server process serves a configured user's session only while its own
  configuration of that user (id, login, password hash, enabled) is the one the last start installed. A stand-by that
  keeps running while a start installs another declaration of a user answers `401` to that user's sessions and sign-ins,
  also for a user that start added or enabled again, and for the accounts of the imperative plane while the stand-by has
  `accounts.enabled` off, until it is restarted with the new configuration. Before this release it followed `ch_users`
  as the start wrote it.
- **A start beside a serving stand-by, after the first application.** A later start no longer
  takes the session table exclusively, and it ends no check of a session that is in flight. Its first transaction still
  takes tables in the order of its migrations and holds each to its end: exclusively `ch_jobs` (003) and then
  `ch_users` (009), which every check of a credential reads (and, until migration 035 moved the tokens, `ch_tokens` at
  005); after that the shared session and token tables in
  `SHARE` mode (the library initialiser's index statements) and, in a start that changes a user or ends sessions, the
  library's exclusion of those owners. So every authenticated request waits from migration 009 until that transaction
  ends (until migration 035 a bearer request waited from 005), a few tens of milliseconds in a start that changes nothing: measured on
  the test host, such a start took 29 to 80 ms and the longest check or renewal beside it under 40 ms, and none was
  ended. A check of a session, a renewal, a sign-in and the two HTTP sign-outs reach `ch_users` before they hold
  anything that a start needs (the renewal reads its user's row before it takes its session's row), so they only wait.
  PostgreSQL ends a request, or the start, only where each holds what the other waits for (`deadlock detected`, after
  its deadlock timeout): the request is answered `503` or `500` `unavailable` and can be sent again, or the start fails,
  leaves nothing and is started again. What can still meet a start that way: a unit that has checked its session or
  token, and so holds `ch_users`, and then uses a table which the start took before 009, while the start waits at 009: a
  mutation, a job operation or a read that uses `ch_jobs`, `ch_chunks` or `ch_generations`, as before this release (and,
  until migration 035, a token's mint or revocation and the account read's list of tokens, which used `ch_tokens`); a
  unit that holds a table which the
  start takes after 009 and then needs `ch_users`, while the start waits for that table: every mutation over the
  WebSocket, its Logout among them, reads its receipt in `ch_mutations` (which the start takes in 030) before it takes
  its user's row, as before this release; and an operation of the imperative accounts (a sign-up, a sign-in, a change of
  an account), which takes the library's exclusion of the directory or of its account before it reads `ch_users`, while
  the start asks for the same exclusion in its installation: the directory's at every start, as before this release, and
  an account's when the start ends that account's sessions (the master switch turned off). Before this release every
  start beside a stand-by also ended the session reads in flight: measured on the test host, each such start took about
  a second and ended one authenticated request of each concurrent caller. A start that retargets owners
  ([A change of the embedding model](#a-change-of-the-embedding-model-migration-040)) is a start like any other here:
  its retargeting adds statements to the first transaction and no other kind of failure. Ended beside a serving
  process it has written nothing (no target is moved and no job is written); it is started again, and that start
  retargets. The retargeting asks for the rows of the owners' targets while the start holds the tables of its
  migrations, so a unit that holds such a row and then waits for one of those tables is one more of what can meet a
  start that way. Which units can be in that position was not established.
- **Cost.** Resolving a session is four statements where it was one (the directory of imperative accounts, the
  session's row, its user's fingerprint, the user's row in `ch_users`; three for an account of the imperative plane),
  and so is every check of a session inside a request: a raw download repeats it for each window. The directory's
  statement reads every imperative account's row, with the master switch on or off, so a check costs more the more
  such accounts the database holds. A configured user's sign-in is two transactions with the password's check
  between them, where it was one with the check inside; a sign-in for a login that names nobody costs one check of a
  password, where it cost two.
- `check-legacy-free.sql` reads the sessions with an end from the shared table (`LP.sessions.deadline`) and expects
  `ponygirls_account_sessions` in place of `ch_sessions`.

## Tokens on the shared account tables (migration 035)

- **Migration 035** (applied by the start and by `migrate`, in the start's first transaction, after migration 034) moves
  the tokens, issued and configured, from `ch_tokens` into the shared account library's `ponygirls_account_tokens`, drops
  `ch_tokens` and leaves a view under its name that says where the tokens went. From this release on a bearer request,
  a mint, a revocation, the list of tokens and the check of a job operation read and write the shared table, and the
  start installs the configured tokens there together with the declared users: a configured token is a row marked as
  managed by configuration, the token files keep the secrets, and the table holds their SHA-256 digests, as `ch_tokens`
  did. A token's scopes are texts of its row, the job-operation right the text `OperateJobs` after them
  (`ch_tokens.operate_jobs` before). The move makes no trigger: no change of a token advances an epoch.
- **What is carried.** Every token, with its secret, id, name, scopes, job-operation right and whether it is revoked:
  nobody issues a token again because of the move, a collector keeps its token, and a receipt keeps naming the token
  that executed it. A configured token keeps its time of creation through the move and the installation that follows
  it. A token of a disabled user is carried, and refused while the user is disabled, as before. A time of creation is
  kept to the microsecond: one that was stored with more decimals is cut.
- **What a client can notice afterwards** (decided with the move). A token's name in a mint may hold no control
  character (`400 invalid`; on the WebSocket the text is "invalid token name"); existing names stay as they are. Of a
  user's revoked issued tokens the 100 newest are kept, and the older ones are removed from the table at two events:
  when that user revokes a token, and, for every declared user, at a start whose declaration of the users differs from
  the one last installed (a user added, removed, disabled, enabled, or with another login or password hash). The move
  itself removes none: on a database of the previous release every revoked token is carried and the older ones go at
  one of those two events; on a database of the release before migration 034, whose first start of this release
  installs every user, they go in that start. A receipt still names such a token by its id, and
  `tokens.most_revoked_of_one_owner` of the check script says before the upgrade whether a user has more than 100. A value presented as a bearer credential that has neither
  the form of the secrets the server makes nor the characters and lengths of a token file's secret is refused without
  a lookup, with the answer of an unknown secret. A start that is refused for its configured tokens (an id that
  another user's token or an issued token holds, a secret that another token holds, more than 100 tokens of one user)
  ends with one line for all of these, and for a configured user that an account of the imperative plane has taken:
  `chronicle failure stage=migrate code=config error=DomainError message="configured users or tokens conflict with
  stored accounts or tokens (an id, a login or a token's secret already held, or more than 100 tokens of one owner) or
  with the account schema"`. (The reconciliation of before named its cause: "static token ID collision", "static token
  value collision", "active issued and configured token owner limit".) Such a start is refused before it writes its
  users, where it was refused after them; either way it leaves nothing.
- **Before the upgrade, on the serving release.** Run `psql -X -q -v ON_ERROR_STOP=1 -v mode=list -f
  chronicle/scripts/check-shared-credentials.sql` (the section "The shared account tables, before the credential store
  moves"). `tokens.not_carriable` is to be 0. This release refuses its start while a row of `ch_tokens` cannot be
  carried, before it writes anything: `chronicle-server migrate` and `serve` end with `chronicle failure stage=migrate
  code=migration-required error=DomainError message="ch_tokens holds N tokens that cannot be moved to the shared account
  tables; list them with chronicle/scripts/check-shared-credentials.sql (mode=list), remove them by id with the server
  stopped, then start again"`, and the previous generation still starts, since nothing was written. The rows that the
  start refuses are exactly those that the script counts and `mode=list` names by id: a name that is no text or is
  empty; scopes that are no list of 1 to 16 distinct non-empty texts without a control character (15 beside the
  job-operation right); a time of creation that is not in the server's form or names no time; a hash that is not 64
  lower-case hexadecimal digits; and the text `OperateJobs` among the scopes, whatever the row's `operate_jobs` says.
  No row that the server wrote is one of them. The remedy is the removal of the listed rows by id with the server
  stopped (`DELETE FROM ch_tokens WHERE id='<id>'`): those tokens stop working, and a receipt that names one keeps its
  id. The script counts `ch_tokens`: it is run before this upgrade, and refuses (`refused-missing-objects`) once the
  tokens have moved. It runs on the older layouts too: a database of a release before migration 030, or before 005,
  which this release still upgrades, has a token table without `operate_jobs`, or without that and `static_config`,
  and receipts without the column that names a token; the script reads a token's column that is not there as those
  migrations give it to an existing row, false, counts no receipt as naming a token, and counts and lists as on the
  current layout, before the upgrade and after a refused start alike (the start that adds the columns left
  nothing). It writes nothing on any layout.
- **An offline step.** Stop the serving release, a stand-by included, before the first start of this release: the
  migration takes `ch_tokens` exclusively and waits for every transaction that uses it, under the start's lock timeout
  (a start that cannot take it fails and leaves nothing). An earlier server that is still running afterwards answers
  every bearer request with a `503` or `500` `unavailable` (the view has none of the table's columns: it accepts no
  token and calls none invalid, so a collector retries), as it answers every browser request since migration 034.
  A start sets its first transaction to READ COMMITTED itself, whatever `default_transaction_isolation` is for the
  server, the database, the role or the connection, so that each of its statements reads what is committed when it
  begins. The migration locks the table before the statements that check and carry the tokens (as migration 034 locks
  `ch_sessions` before the one that carries the sessions): they read the rows as they are once the start holds the
  table, with what an earlier server committed while the start waited for it, and nothing is written to the table
  afterwards. It was observed so for the tokens, where the role's default level in the database was repeatable read: a
  transaction that had issued one token and revoked another held the table while a start waited for it, and committed
  then; after the start the shared table had the first, and the second as revoked. So the move rests on the
  migration's lock; the earlier release is stopped for the wait above and for what it answers afterwards.
- **The previous release cannot start on a moved database.** Its start fails in its migrate stage, at the column it
  adds to `ch_tokens` (migration 005), which is a view now, and leaves nothing: `chronicle failure stage=migrate
  code=jdbc-42809 error=JdbcFailure message="database-unavailable"` (42809: the object is of the wrong kind). This is
  deliberate: started there, that release would make an empty `ch_tokens`, answer `401` to every issued token, which a
  collector takes as final, and write its configured tokens again beside the rows of the shared table.
- **Rollback.** Stop the server and run `chronicle/scripts/down-035-shared-tokens.sql` (a preflight first, then
  `mode=apply` with the confirmation it names) **before** starting the previous release; to go back past migration 034
  as well, run `chronicle/scripts/down-034-shared-sessions.sql` after it, in that order. It puts `ch_tokens` back as
  the previous release has it and copies back every token, issued and configured, active and revoked, whatever its
  user's state: the id, the hash, the name, the scopes, the job-operation right and the configured mark in their
  columns, and the time of creation in the text the server prints, so that a token is listed with the same time
  before and after. It empties `ponygirls_account_tokens` and removes the ledger row; the shared tables themselves stay,
  which the previous release ignores. A later start of this release moves again; tokens issued and revoked in between
  survive both ways. It returns the tokens that the shared table holds: a revoked token that was removed there (beyond
  the 100 newest of its user, above) does not come back. Its lines are `DOWN035.<key>|<count>` (no id, owner, name or
  digest); `DOWN035.result|absent` means that nothing or a table is under the name: the tokens have not moved there
  (the same answer, exit 0 and nothing changed, where a dry run or an apply finds a table there only once it has
  its lock: another transaction put it there while the script waited for that lock, and the script answers before
  it asks for its other locks).
  It refuses, before any change and in every mode (`DOWN035.result|refused-tokens`, exit 3, with five counts), a
  token that the previous release's table or a later move of this release cannot take: an id that is no UUID in its
  canonical text (`tokens.refused.id_no_uuid`: that table's uuid column would give it another text), an owner without
  a row in `ch_users` (`tokens.refused.owner_without_user`), a time of creation outside the years 0001 to 9999 of
  UTC (`tokens.refused.created_before_year_1`, `tokens.refused.created_after_year_9999`, a time that is not finite
  among them: migration 035 takes a year of four digits only, so a later start could not move such a row again),
  and a row that the migration would refuse as the script writes it (`tokens.refused.row_not_carriable`: the script
  forms the rows it is about to write and applies to them the predicate of the migration and of the check script; of
  the shared table's columns that is a name that is empty, or scopes that, without the job-operation right, are
  none, more than 16 or 15 beside the right, not all different, or hold an empty text, a control character or no
  text, so that a token whose only scope is the right is one; or a time of creation whose text as the script
  writes it the migration does not take: one at or after year 10000 or not finite, which its year's count names
  too, and 29 February of a leap year before year 1, whose text names no time). A token is counted under every count whose condition it
  meets. No row that this release wrote is one: the move writes an id as the text of a uuid, a mint the text of a
  random UUID, a configured token's id is the UUID of its configuration, a time of creation is the server's clock,
  and a mint and a configuration take a name that is not empty and Chronicle's own scopes, `Read` beside the right.
  Such a row was written by hand (one case comes through the move: a token of the previous release's table whose
  time was written as hour 24 or second 60 of 9999-12-31, which PostgreSQL reads as the first instant of year 10000).
  The script's header gives the two statements that find them. With the server stopped, correct the row in
  `ponygirls_account_tokens` (its id to the canonical text where no other row has that id, its `created_at` to a time
  within those years, its name to one that is not empty, its scopes to 1 to 16 different texts that are not empty
  and hold no control character, 15 beside the right) or remove the token, which then no longer works, and run the
  script again. A relation under
  the name that is neither a table nor a view (a materialized view, a foreign or partitioned table, a sequence, a
  composite type, an index) is refused before a plan in every mode, `DOWN035.relation|<kind>` and
  `DOWN035.result|refused-another-relation`, exit 3, and nothing is read from it; the same two lines, and nothing
  changed, where another transaction put such a relation under the name while a dry run or an apply waited for its
  lock (the kind is then the one that PostgreSQL's lock statement refused, which the script takes from the English
  text of that error's detail and not from the name: the line is `DOWN035.relation|?` where the server words the
  detail otherwise). Two ends of a dry run or an apply are PostgreSQL's own error and no refusal of the script's,
  exit 3, nothing changed and no `DOWN035.result` line: a lock that is not granted within the script's 5 s (SQLSTATE
  `55P03`: something still uses the tables; stop it and run the preflight again) and a name that holds nothing when
  the lock is taken (`42P01`). A third such end, in every mode, where two runs of the script meet: a run whose
  first check was already waiting for the view's definition while another run held the name ends, when that run
  commits, with PostgreSQL's own error (`XX000`, could not open relation), exit 3, with the `DOWN035.database` line
  only (where the other run rolls back, the waiting run goes on; a wait of more than the 5 s ends with `55P03`);
  and a run that read the kind under the name before the other run's commit and tests the view after it can print
  `DOWN035.result|refused-another-view`, exit 3, though a table and no view is under the name by then. Nothing is
  changed in either case: run the preflight again. The transaction that changes states its isolation level, read
  committed, so that a default of the caller's session, of the role or of the database
  (`default_transaction_isolation`) does not matter, and it reads the rows from the table that its lock holds under
  the library's name. An apply is refused (`refused-unconfirmed`) when the rows under its locks give another plan
  than the one it was told to expect. A plan is made of each row's id and of how the row is judged (for a token
  also of whether it is revoked and whether it is configured), of the counts and of the ledger's row, not of a
  digest or of the rest of a row: a plan that matches does not show that the table, or a credential's digest in
  it, is the one that the preflight read.
  `down-034-shared-sessions.sql` answers all of this the same way under `ch_sessions` (`DOWN034.…`). It takes back
  the view of migration 035 and no other: a view under the name `ch_tokens` that is not that one is refused,
  `DOWN035.result|refused-another-view`, exit 3, in the preflight and again inside the transaction that would change,
  and nothing is changed. It knows the view from the catalog (its one text column `moved`, and its definition, the
  constant text that the migration writes) and runs the query of no view under the name; for that comparison it makes
  one temporary view of its own session. Like the other down scripts it addresses the schema `public`. If the view was
  removed by hand and the previous release served without the script, the next start of this release ends no token
  (that release could neither list nor revoke a token of the shared table), carries the tokens issued in between, and
  keeps the shared table's row of a configured token that the previous release wrote again.
  **Closed once a space of the form `text` is registered:** on such a database no release before the unit of
  "Vectors of a `text` space (migration 044)" is started, whatever this paragraph says of the previous release; "The
  one-way step" of that section says how to tell, and what such a release would do.
- **A view under the name.** Migration 035 takes any view under the name `ch_tokens` for the moved state, as 034 does
  for `ch_sessions`: a view put there by hand keeps a start from moving anything, and only the way back tells the
  migration's view from another.
- **A process and its declaration.** A token is refused while its user is not enabled, and works again once the user
  is: nothing revokes a token for its user's state, and a changed password hash or login of the user leaves the
  user's tokens working in every process. A server process judges that by its own configuration and by `ch_users` as
  the last start wrote it, and the stricter of the two decides. So a stand-by that keeps running while a start disables
  or removes a user refuses that user's tokens at once, as before this release. The other way round it does not follow:
  beside a start that adds a user or enables one again, and for the accounts of the imperative plane while the
  stand-by has `accounts.enabled` off, the stand-by answers `401` to that user's tokens until it is restarted with the
  new configuration, where before this release it accepted them once that start had committed. A collector stops an
  entry at a `401` until it is retried by hand: restart a stand-by with the configuration of the start.
- **A start beside a serving stand-by, after the first application.** A later start takes no lock on `ch_tokens`: the
  statements of migrations 005 and 030 for it run only on a table, and the reconciliation's table lock is gone. It
  takes the shared token table in `SHARE` mode at every start (the index statement of the library's initialiser),
  after `ch_users` and until its first transaction ends: a read passes that lock, and a write of a token row (a mint,
  a revocation) waits for the end of that transaction, as the start's statement waits for a write in flight. A bearer
  request therefore waits, as a browser request does, from migration 009, where the start takes `ch_users`, until the
  start's first transaction ends, and no longer from 005; the wait ends none. The start reads the shared token table
  once, and writes it only when its declaration changes a configured token, then under the library's exclusion of
  that token's owner, which a mint and a revocation of the same owner take too: they take effect one after the
  other. What can meet a start so that PostgreSQL ends one of the two (`deadlock detected`: the
  request is answered `503` or `500` `unavailable` and can be sent again, or the start fails, leaves nothing and is
  started again): the classes of the section above, without the token's mint, revocation and list that used
  `ch_tokens`; and one that this release adds for a mint and a revocation, which take the library's exclusion of their
  user before they read `ch_users` in their unit, as an operation of the imperative accounts does: a mint or a
  revocation that has taken that exclusion when the start takes `ch_users`, while the start asks for the same user's
  exclusion. A start asks for a user's exclusion when it ends a session of that user or writes a configured token of
  it, and for the exclusion of every declared user when its declaration changes any declared user. (A request first
  resolves its session in a transaction of its own, which reads `ch_users`: one that arrives after the start took
  `ch_users` waits there and holds nothing. Read from the code; no run of this release provokes it.)
  Another start can meet a start that way too, on any database and as before this release: the start lock orders the
  first transactions of two starts and nothing after them. A start's backfill, which follows its first transaction,
  begins with one read of `ch_revisions` and then of `ch_revision_info`, and every start's first transaction takes
  `ch_revision_info` exclusively at migration 006 and `ch_revisions` exclusively at 009. Where one start's read
  falls between the other's 006 and 009, each holds what the other waits for, and PostgreSQL ends one of the two: it
  ends with `chronicle failure stage=migrate code=jdbc-40P01 error=JdbcFailure message="database-unavailable"`, and
  the other start ends well. The ended start's first transaction was either committed before or leaves nothing: start
  it again. (A case holds this schedule, made certain by barriers.)
- **Cost.** Resolving a token is three statements where it was one (the directory of imperative accounts, the token's
  row, the user's row in `ch_users`); a secret that no token has costs two, a value of no admitted form one. A job
  operation's mutation checks its token again with four (the user's row shared, the directory, the token's row held,
  the token's row read again for its right) where it was one. The directory's statement reads every imperative
  account's row, with the master switch on or off, as for a session: a check costs more the more such accounts the
  database holds. A mint is 15 statements in its two transactions on the account route where it was 16, and 13 over
  the WebSocket where it was 10; a revocation 16 where it was 16, and 14 where it was 10. A mint reads its user's
  token rows once and a revocation twice (the limit; the removal of the revoked tokens beyond the 100 newest), where a
  count was read. A start that changes nothing sent no more statements with this migration than before it (80 where it
  had sent 94 with three configured tokens, and 80 without any, as before): it reads the shared token table once,
  whole, where the reconciliation locked `ch_tokens` and read and wrote each configured token. The two counts, like
  the start's times below, are of the commit that brought this migration: the start of a later release sends the
  statements of later units beside them, and no count was taken of one. Measured on the test host with one caller
  (medians of three pairs of runs): a resolution took 0.3 to 0.4 ms before and 0.4 to 0.6 ms after, and 3 ms with 1,000
  imperative accounts stored; a mint or a revocation 1.0 to 1.6 ms before and 1.5 to 2.1 ms after; a job operation's
  mutation 2.9 to 4.0 ms before and 3.3 to 4.2 ms after; a start that changes nothing 29 to 35 ms before and 31 to 37 ms
  after, on a database whose token table held about 140 rows.

## Word lists (migration 036)

- **Migration 036** makes the word lists of the word search: the table `ch_search_words` (one row a search row: the
  words of the passage's text, summary and tags as one `tsvector`, with its GIN index `ch_search_words_fts`), the column
  `ch_revision_info.words` (one list for each metadata value of a revision), seven functions (`ch_words_plain`,
  `ch_words_cased`, `ch_word_list`, `ch_passage_words`, `ch_metadata_words` and the two trigger functions) and two
  triggers: every statement that inserts search rows inserts their lists, and every revision's info row gets its
  metadata lists as it is inserted, whichever release writes. A list goes with its search row. This release only
  keeps the lists; no search reads them yet. Ledger row 36 says that every search row has its list, every head its
  metadata lists and that the index is valid.
- **Before the first start of this release on an existing archive.** A start builds the lists itself only on an archive
  of at most 10,000 search rows and 50,000 sources. A larger one it refuses with `migration-required` until
  `chronicle/scripts/build-036-search-words.sql` has run, and it refuses an invalid `ch_search_words_fts` (an
  interrupted concurrent build) at any size. Run the script before the upgrade, while the running release keeps
  serving, with psql in autocommit:

  ```
  psql -X -q -v ON_ERROR_STOP=1 -f chronicle/scripts/build-036-search-words.sql
  psql -X -q -v ON_ERROR_STOP=1 -c 'SET ROLE <owner>' -f chronicle/scripts/build-036-search-words.sql    # an admin session
  ```

  Run it only so, with `-f` in a session of its own: a failure then ends the session and with it the start lock that
  step 2 holds ("Locks of step 2" below). Run from an open interactive session (`\i`), a failure in step 2 returns to
  the prompt with the lock still held, and a second run in that session takes it a second time and gives it back
  once: it stays held through the batches and until that session ends, and every start of a release fails at its
  lock timeout meanwhile.

  It prints `BUILD036.<key>|<value>` lines (names, counts and ids, never stored text) and ends with
  `BUILD036.result|built` once the ledger row is written.
- **How long.** On production on 2026-12-05, 6.08 million search rows beside the serving release: 68 minutes for the
  batches in six sessions over disjoint ranges, then under 8 minutes for the run without a range (steps 4 to 6), about
  7 of them the index. That run used the script as it then was, whose batches read every list below them again; a
  batch now reads only the lists of its own range, and the corrected script has not run at that size: expect less.
  Most of a batch's time is reading the chunk's row and its out-of-line JSON, and that depends on what is cached: a
  block read cost 0.43 ms that day and 2.6 ms the night before, when one session was estimated at 9 hours. More than
  six sessions were not measured. The ids are version-3 UUIDs, so ranges by
  the first hexadecimal digit are equal shares: `-v from=00000000-0000-0000-0000-000000000000 -v
  until=30000000-0000-0000-0000-000000000000` is three sixteenths. `from` and `until` are both exclusive: a search row
  whose id is a bound itself is left to the last run. Sessions over ranges may be started together: step 2 of each
  waits for the start lock and then finds what exists; when all have ended `range-complete`, run the script once
  without a range for steps 4 to 6.
- **As the owner of the service's tables.** The script compares its role with the owner of `ch_search_chunks` and
  `ch_revision_info` before it makes anything, and stops (`refused-another-role`, with the `SET ROLE` command) when they
  differ. Objects made by another role, a superuser included, would belong to that role: the trigger then runs the
  service's insert into a table the service may not write, so every publication of the serving release fails
  (`permission denied for table ch_search_words`), and the next start fails at `CREATE OR REPLACE FUNCTION` (`must be
  owner of function`). An admin session becomes the owner with `-c 'SET ROLE <owner>'` ahead of `-f`: the whole file
  then runs as that role. `down-036` makes the same check.
- **What the script does.** (1) A preflight that only reads: the role, PostgreSQL 18 with the Unicode 16.0 tables, the
  counts, and a probe (about 10 s): a digest of the word lists of every character, which must be the one the tests
  hold; a database host whose text search parser or Unicode tables give another digest is refused before anything is
  made (`refused-another-probe`; what to do then is a decision of its own). (2) The objects, by the migration file a
  start runs. (3) The lists of the search rows that have none, 200 rows a batch in id order, each batch committed.
  (4) The metadata lists of the heads that have none. (5) `CREATE INDEX CONCURRENTLY IF NOT EXISTS
  ch_search_words_fts`. (6) The final check (no search row without a list, no head without metadata lists, the index
  valid), and only then ledger row 36.
- **Beside the serving release.** The script only inserts lists, sets the `words` of head rows that have none and
  creates objects. From step 2 on the triggers list everything the serving release writes. A batch locks the search
  rows it lists until it commits and never waits for a row: a search row that the serving release is deleting at that
  moment is passed over. So the script cannot deadlock with a statement of the serving release; a delete of the
  serving release (a retirement, a purge) that meets a row of a running batch waits for that batch, about a
  second, and can meet several batches one after another. A row that was passed over is gone when its deletion
  commits; if the deletion is rolled back the row has no list, and the next run lists it. The script can be
  interrupted at any point and run again; what exists is passed
  over. Several sessions can share step 3: `-v from=<uuid> -v until=<uuid>` confines a run to the search rows with
  `from < id < until`, and such a run ends after step 3 (`range-complete`, with
  `BUILD036.range.search_rows_without_list`: how many search rows of its range have no list); a last run without them
  does the rest. The index build of step 5 waits, as every concurrent build, for the transactions that have written
  the table.
- **When it stops, and what to do then.** A run that ends otherwise than `built` or `range-complete` has written no
  ledger row; after the remedy the same command is run again and goes on where it stopped.
  - `refused-another-role`: run it as the owner (the printed `BUILD036.as_owner` line). `refused-invalid-range`:
    `from` and `until` must be UUIDs. `refused-missing-tables`: the session's schema is not the service's.
    `refused-another-server`, `refused-another-probe`: this database host is not the tested one; do not upgrade, and
    ask for a decision. Nothing was made in any of these cases.
  - `canceling statement due to lock timeout` in step 2 (no result line): a transaction of the service held the table
    for more than 5 s; nothing of that statement was done. Run the script again.
  - A failed batch (an error `build-036: a batch of word lists failed`, no result line): a chunk whose stored JSON has
    no `text` or `summary` string, or `tags` that are no array, has no list. The error names the ids of such search
    rows of that batch and nothing else; every earlier batch stays committed. What is done with such a row is a
    decision of its own; once the row is repaired or removed, run the script again.
  - `check-failed`: the three counts are printed. Search rows without a list are rows that were passed over while a
    deletion that was then rolled back was in flight: run the script again. An index that is not valid was left by an
    interrupted build, and a start refuses it too: `DROP INDEX CONCURRENTLY ch_search_words_fts;` and the script again.
- **Locks of step 2.** The script runs the migration file under `lock_timeout` 5 s, each statement in its own
  transaction. `ALTER TABLE ch_revision_info ADD COLUMN words` takes ACCESS EXCLUSIVE on `ch_revision_info` and waits
  for every open transaction that has read or written the table; while it waits, at most 5 s, every statement of the
  service that needs the table (every archive and session read, every ingest) queues behind it. `CREATE TRIGGER` on
  `ch_revision_info`, and `CREATE TABLE ch_search_words` with its foreign key and `CREATE TRIGGER` on
  `ch_search_chunks`, take SHARE ROW EXCLUSIVE: they wait for open transactions that wrote the table (also for a
  vacuum, an analyze or an index build on it), and new writes queue meanwhile; reads go on. Once granted each is a
  change of the catalog and gives its lock back at once. A statement that does not get its lock in time fails
  (`canceling statement due to lock timeout`) and has changed nothing: run the script again, its guards pass over what
  exists. On a database on which the script has run, a start finds every object and takes no lock for them.
  While it runs the migration file the script holds the start lock (the advisory lock 71393721, under which a start
  applies the migration files): a release that starts at that moment waits for it, and the script waits for a
  start's first phase and for another session of the script in its step 2. It asks for the lock before the 5 s
  apply, so that wait has no bound, prints `BUILD036.start_lock|held` once it has it, and gives it back after the
  file; a session that ends inside step 2 gives it back by ending.
  A start waits for the lock at most its own lock timeout (`lockTimeoutMs`, 35 s as deployed), then fails and is
  started again. Sessions queued for step 2 can outlast that while the objects are not all made: each can wait up to
  5 s for a table lock at each of the file's four statements that take one; so can one session given a large
  `-v lock_timeout`. So start no release while sessions of the script are in step 2: a session has left it once it
  has printed `BUILD036.objects|present`, or has ended.
- **A start that makes the objects itself** (a small archive on which the script has not run) holds the same locks
  until its first transaction commits. As for migrations 033 and 034, that first application is an offline step: the
  previous release must not serve beside it.
- **Cost.** From step 2 on, the release that serves pays for the list of every search row it inserts: about 0.8 to
  0.95 ms a row on the test host, so about 0.4 to 0.6 s for a statement of 500 search rows. On production on
  2026-12-05, for 6.08 million search rows: 19.6 GB of disk (the table 3.1 GB and 13.8 GB out of line, its primary
  key 0.3 GB, the word index 1.9 GB) and 55 GB of write-ahead log in 103 minutes, the service's own included:
  besides the lists, a batch's row locks write each listed search row's page once more after every checkpoint. Its
  volume started three checkpoints (`max_wal_size` 16 GB there); with archiving or a replication slot that log has
  to fit somewhere. No session of the service waited behind a batch at any poll, 24 s apart.
- **Cache.** A search for a word reads the list row of every passage that holds it: 473,830 rows in 273,011 blocks of
  the table for one frequent word on production, 1.9 s with everything in memory. A phrase and the MCP search's
  ranking also read the lists themselves, which are stored out of line. Before the release that reads the lists
  serves, the table, its out-of-line storage and the word index should be in memory (on production 3.1, 13.8 and 1.9
  GB); a deployment that warms relations at its start has to be told about them.
- **Very frequent words in the MCP search.** A lexical search whose text matches more than 200,000 passages is answered by a
  statement of its own that finds and counts every matching session and ranks each by its first 8 matching passages
  (`CONTRACT.md`). From the release with the index of a list's place on
  ([The place index of the word lists](#the-place-index-of-the-word-lists-migration-042)) that statement has two forms.
  No answer depends on which of them a search is sent. How long such searches take is in the server's log: a line
  `client operation transport=mcp operation=search_sessions … millis=…` for every search of a second or more. The
  statement deadline is 30 s.
  - *The statement that reads the row of every matching passage,* which is the only form of the release before: for a
    text with a phrase, without a scope (a quoted phrase, and every term that the word rule cuts into several words,
    such as `gateway_deploy.py`); and for a text without an indexable part (negations only), with a scope or without.
    On production on 2026-12-06,
    with 6.2 million passages in 13,100 sessions, it took 2.4 to 2.6 s for a word in 8 % of the passages, 5 to 6 s for
    one in 25 %, 5 to 9 s for one in 39 % and 7 to 10 s for the most frequent word tried (74 %). Its time grows with the
    passages that match (about a second a million) and with the sessions that hold the word, so with the archive: when
    such searches come near the deadline, nothing in the configuration widens the margin. It keeps the matching
    passages' rows in a temporary file, 0.3 GB for the most frequent word then (a `temp_file_limit` has to allow that),
    and it sorts each session's matches among its first 64 passages in memory, 58 MB for that word.
  - *The statements that read the lists through the index,* for every other such text. Without a scope the statement
    first reads the text's matches among the first 64 passages of each of the reader's sessions, through both indexes at
    once. It goes on through the index only for a *dense* text, one with more than 8 such matches a session of the
    reader's corpus on average; for any other it then reads the row of every matching passage once, as the release
    before. And it takes no step through the index at all where the search's filter leaves the reader at most 3,125
    sessions: there it is the statement of the release before with one count of the sessions before it. Under a scope
    the statement reads the lists of the scope's sessions through both indexes, for a phrase too.
  - *These statements have not been measured on production:* the index does not exist there until the operator's
    commands of the next section have run. What to expect is known only from a local copy of production's size
    (2026-12-06: synthetic lists, one reader who owns every session, a warm cache, one search at a time on a loaded
    host), as the ratio of the whole request to the same request with the statement of the release before, medians of
    four rounds. The seconds are that copy's and say nothing of production's. Faster or even, for dense texts: 0.64 for
    the most frequent word (4.8 s where the request before took 7.5 s), 0.67 for three frequent words, 0.95 for a word
    in a quarter of the passages, 1.07 for two words, and 0.60 for the most frequent word under a filter that leaves
    45 % of the sessions. Slower, for a text that is not dense: 1.13 to 1.22 in eight cases (2.7 s where the request
    before took 2.2 s for a word in 8 % of the passages); it pays the first step and then the read of the release
    before. Slower, for a dense text under a filter that leaves the reader more than 3,125 sessions but few (on the copy
    up to about 4,200 to 5,500, by arithmetic): 1.21 to 1.44 for three texts under one filter; it pays both steps and
    then that read. Under a filter that leaves at most 3,125 sessions the work was that of the release before (the same
    plan, the same buffers); its time has two rounds only: 0.88 to 1.08 for three texts, and 1.27, then 1.01 and 1.09,
    for the most frequent word. Under a scope of 3 to 1,000 sessions the statement took 0.06 to 0.68 of the one before,
    in every one of 15 cases.
  - *Memory.* A lexical search gives its own transaction at least 64 MB of `work_mem` before its first statement that
    reads the lists, whatever the role has; a session that has more keeps it, and nothing outside that transaction
    changes. A hybrid search of the operation `Search` (the MCP tool `search_sessions`, the command-line client's
    `search`; here and below the session search of `search.index: legacy`, the default) does not take these
    statements: its lexical leg reads at most 10001 matching passages
    (`CONTRACT.md`). Where the search admits less than half of the published sessions it reads them through both
    indexes, and only where its text has an indexable part (a text of negated terms alone has none: it reads through
    the word index whatever the share) and its transaction has at least 64 MB of `work_mem`: the session's value,
    which the search does not set, except around the exact pass of a filtered search in an embedding space of the
    form `text`, which is sent under 64 MB ("What the timed rehearsal measured", *Where that time goes*); else
    through the word index. Under a filter and without a scope, where the search goes through the vector index (more
    pieces pass the filter than the bound that its count applied: 250,000, or 20,000 where the numbers of pieces that
    the publications of the filter's sessions recorded sum to more than 250,000), the leg first asks the
    word index for the lists that hold the text's words
    together, whoever may read them, and for at most 10001 of them; it does not ask for a text without an indexable
    part. Where at most 10000 lists hold them it tests the passage of each of those lists itself and reads in neither
    of the two ways, whatever the share and the `work_mem`; where more do, it reads in one of the two as said here
    ("What the timed rehearsal measured", *Where that time goes*, under
    [Vectors of a `text` space](#vectors-of-a-text-space-migration-044)). A dashboard Search that is answered by
    clauses (`CONTRACT.md`, "Search by clauses"), in the Hybrid mode and where it has a clause, gives its own
    transaction at least 16 MB of `work_mem` before its first statement that reads, the archive search's floor
    (`CONTRACT.md`, "Archive-expression source cards") and not these 64 MB; where its word leg reads (the clause's
    text has a word after its normalization) it chooses between the two ways by the same conditions, so where the
    transaction's `work_mem` is below 64 MB (the session's value, raised to that floor where it is less, and to 64 MB
    for the exact pass of a clause of `search.index: legacy` in an embedding space of the form `text`) it reads
    through the word index; and
    under a field, in the statement of the clause's walk, its word leg first has the
    bounded read of the word index that `search_sessions` has under a filter, unless a field of the clause is
    `tag:` (*Where that time goes*, as above). Production's role has 64 MB. Keep it so,
    and give the
    service's role 64 MB elsewhere: with less, the bitmaps of these statements keep whole pages and every list on such a
    page is read and tested again. On the copy, single runs: a hybrid search under 16 MB took 25.9 s through the index
    where the statement of the release before took 3.7 s, and did not end within 60 s for two more frequent words, which
    is why it does not read through both indexes there; and the statement of the release before is itself slow below it (for the word in 8 % of
    the passages 8.1 and 11.8 s under 16 MB, 2.8 s under 64 MB).
- **A scoped search for a text of few matches.** In the releases since the scoped search, the statement for a text that
  at most 200,000 passages hold tested every row the word index returned against the scope by casting the scope's whole
  list of sessions again for that row. On production on 2026-12-06 (read-only, the deployed release's statement):
  0.45 ms a row under a scope of 1,000 sessions, so 1.5 s for a word in 3,311 passages, where the same statement took
  59 ms with nothing cast a row and the search without a scope 196 ms; 4.3 s for a word in 9,603 passages; 431 ms under
  300 sessions and 55 ms under 30 for the first word. By arithmetic, not run: the 30 s deadline is passed where the
  matching rows times the scope's sessions exceed about 67 million (200,000 rows under 1,000 sessions: 90 s). The
  release with the place index tests each row against a hashed set of the scope's sessions that is made once a
  statement; its rows are still found through the word index alone. On the local copy that took 15 ms where the earlier
  statement took 1,662 ms (a word in 3,010 passages under 1,000 sessions; the copy's times). The corrected statement has
  not been measured on production.
- **A page of the search view refused by its byte budget.** One page of an archive search reads at most 256 KiB of
  stored JSON (`CONTRACT.md`): its eleven rows, and for every passage a row shows, up to two, the whole stored passage.
  On production on 2026-12-05 the largest of 120 sampled pages read 180 KB. The first release with the word search of
  the search view had a bound of 64 KiB and refused 36 of them, most pages whose rows show two passages, with
  `read-budget` and "archive search source byte budget exceeded"; the operation record (`CONTRACT.md`) shows such a
  request with that outcome. Deploy no release of the word search whose `CONTRACT.md` still says "admission is64KiB".
  Until the release that bounds a row's tags (unit U11 of the word-search specification) the bound also refused a page
  of very large rows, whatever was asked. A row carried all of its conversation's tags, twice, and was large by them:
  one conversation there has 2,761 tags (85 KB of its row), seven more have 756 to 1,359, and by their sizes three or
  four of these on one page exceed the bound (this text said so from 2026-12-05; such a page was not observed then). On
  2026-12-07 a sentence typed into the search view was refused in those words: the record shows `ArchiveSearch` with
  `read-budget` after 20.1, 21.7 and 21.0 s, and once after 1.8 s. That its page held such conversations is inferred
  from the sizes of their rows; the page was not observed. From that release on a row carries the first 32 of its
  conversation's tags, once, and `tag:` still finds a conversation by any of its tags. In that release's test, whose
  eleven conversations have the tag counts of production's eleven largest rows (about 386 KB together there), the page's
  rows are charged about 25 KB (a test's figure, not production's) and the search is answered; the release has not run
  on production. A page is still refused when its rows and the passages it shows read more than the bound, or when its
  result is over 128 KiB ("archive search result byte budget exceeded"). The bound is a constant of the release, not
  configuration.
- **Roles.** From the release whose searches read the lists, a database role of its own that runs the read tools
  (the MCP search under a SELECT-only role, for example) needs `SELECT` on `ch_search_words` as on the service's
  other tables. The table belongs to the owner of the service's tables, so the service's own role needs nothing.
- **Rollback.** The previous release starts and serves on a database with these objects without any script; the
  triggers keep the lists complete meanwhile, and this release starts again afterwards. To remove the objects, stop
  the server and run `chronicle/scripts/down-036-search-words.sql` as the tables' owner (read-only preflight, then
  `mode=apply` with the confirmation it names): it drops the triggers, the table, the column, the functions and ledger
  row 36. For an older rollback run it first: `down-028` refuses while `ch_search_words` exists, because it relabels
  search rows whose generation and revision the lists repeat. With the table the script drops the index of migration
  042, whose ledger row 42 it leaves ("The way back" of the next section).
  From the release with migration 043 on there is a step before all of that: a release before migration 043 starts on a
  large archive only where an index `ch_search_fts` exists ("Rollback." under
  [The old search columns and their index](#the-old-search-columns-and-their-index-migration-043)).
  **Closed once a space of the form `text` is registered:** on such a database no release before the unit of
  "Vectors of a `text` space (migration 044)" is started, whatever this paragraph says of the previous release; "The
  one-way step" of that section says how to tell, and what such a release would do.

## The place index of the word lists (migration 042)

From this release on the MCP search reads the word lists of a reader's sessions through a second index of
`ch_search_words`: `ch_search_words_place`, on a list's session (as the bytes `uuid_send` gives its id) and its ordinal,
the passage's place in its session. Nothing else of the schema changes, and no answer of a search changes. What a search
does with the index is in "Very frequent words in the MCP search" under [Word lists](#word-lists-migration-036); the
specification is `docs/drafts/20261204-2000-chronicle-word-search-spec.md`, R80 to R88.

- **Migration 042 and a start.** The migration file builds the index where it is missing and, in the same transaction,
  sets the statistics target of the index's expression to 0, so that `ANALYZE` stores no planner statistics of it, as it
  stores none of the lists' column `words`. Ledger row 42 records the file; whether the index exists a start reads in
  the catalog, at every start. A start builds the index itself, inside its first transaction, only while the table's
  main heap measures at most 1 GiB (1,073,741,824 bytes of `pg_relation_size`: the rows without their out-of-line
  lists). On a larger table without the index it refuses with `migration-required`, and it refuses an invalid index (an
  interrupted concurrent build) at any size. It asks before its first migration and again after the word lists' step;
  only a start that has something to build or to correct then takes the table's `SHARE` lock, asks a third time under it
  and keeps the lock until its first transaction ends. A start that finds the index valid, the target 0 and no
  statistics stored takes no lock for it and changes nothing. Production's table is above the bound: 3.1 GB without its
  out-of-line storage on 2026-12-05 ("Cost" under Word lists). The first start of this release there is refused until
  the commands below have run.
- **The commands, before the upgrade of a large archive.** The refusal names them. For a missing index it reads
  `ch_search_words has <bytes> bytes, more than the 1073741824 a start builds index ch_search_words_place on; before
  starting this release, in psql as the table's owner (the serving release may keep running):` and goes on, on the same
  line, with the commands:

  ```
  SET statement_timeout=0; SET lock_timeout=0;
  CREATE INDEX CONCURRENTLY IF NOT EXISTS ch_search_words_place ON ch_search_words(uuid_send(session_id),ordinal);
  ALTER INDEX ch_search_words_place ALTER COLUMN 1 SET STATISTICS 0;
  ```

  Run them in this order, in one psql session in autocommit, as the owner of the table, while the running release keeps
  serving. Both belong to the build: the second is what keeps the expression without statistics. For an invalid index
  the refusal reads `index ch_search_words_place is invalid (an interrupted concurrent build); before starting this
  release, in psql as the table's owner (the serving release may keep running):` and names one command more, after the
  two `SET` and before the build:

  ```
  DROP INDEX CONCURRENTLY ch_search_words_place;
  ```

  The commands may be run on an archive of any size before the upgrade: a start that finds the index as they leave it
  builds nothing. They have not been run on a database of production's size. On the local copy of that size
  (6.16 million lists, a local disk, no other session writing) the concurrent build took 7.7 s and the index was 239 MB;
  a build beside writers was not run. A concurrent build waits, as every such build, for the transactions that have
  written the table. Run no `ANALYZE` of the table by hand while the build runs: PostgreSQL ends the build with a
  deadlock error and leaves the index invalid, for which the refusal above has its further command (reproduced twice on
  PostgreSQL 18.7 on 2026-12-07, on a small local table, by the reviewer of the campaign's runner for these commands;
  there a `VACUUM` waited and the build succeeded, and autovacuum skipped the locked table).
- **Why beside the earlier release.** The index is on the expression and not on `session_id`: no statement of a release
  before this one names the expression, so none can use the index, and the earlier release serves as it did while the
  index is built and afterwards. Measured on the local copy with the statements of the release before: with the index
  present no plan changed in 157 planned cases, before and after an `ANALYZE`, and 85 of 87 timed cases stayed within
  their spread (the other two are a count of under 6 ms each, with the same plan on both sides). The earlier release
  keeps the index with every list it writes; on the copy 10,000 lists written through the trigger cost nothing outside
  the spread. Do not build an index on `(session_id, ordinal)` itself in its place: on the same copy its mere presence
  changed the plans of the earlier release's scoped searches and of its searches under a `project` filter, and searches
  for frequent words under that filter or under a scope of 1,000 sessions ran past 60 s.
- **What a start corrects, and reports.** The first command alone leaves the default target. An `ANALYZE` of the table
  between the two commands, an automatic one too, stores statistics of the expression, which neither the second command
  nor any later `ANALYZE` nor a `REINDEX` removes (established on PostgreSQL 18.7 by the unit's author). A start ends
  both states itself, under the table's `SHARE` lock: it sets the target to 0 and removes the stored statistics
  (`pg_clear_attribute_stats`, PostgreSQL 18), both catalog statements that read no row of the table, and reports a line
  for each once the whole start has succeeded, where a start reports its claim order's fill ("Start fill" under
  [Claim order columns](#claim-order-columns-migration-033)):

  ```
  index ch_search_words_place: the statistics target of its expression set to 0 (it was the default)
  index ch_search_words_place: the planner statistics of its expression removed
  ```

  The first line names the number where somebody had set one (`it was 100`). Both statements need the owner of the
  table. Not run: such a start under a role that does not own the table (by the code's comment it fails with the
  statement's failure), and the waits of the `SHARE` lock beside writers of lists, a concurrent build or a running
  `ANALYZE`.
- **The order on a large archive.** (1) While the earlier release serves: the commands above, both. (2) Wait until no
  `ANALYZE` of `ch_search_words` is running (`pg_stat_progress_analyze` shows none for the table), and begin none. (3)
  Start the release. The reason for (2) is a finding of the unit's review, from reading, with PostgreSQL's part of it
  inferred and not run: a start that finds nothing to correct has read the catalog without the table's lock, and an
  `ANALYZE`, an autovacuum worker's too, that began before the `ALTER INDEX` can store its statistics of the expression
  after that start has passed. The release then serves with statistics of the expression, which is the planner risk that
  the target 0 exists to exclude; no answer changes. Whether it happened is read as the table's owner, in a session
  whose schema is the service's, by the start's own read of the stored statistics:

  ```
  SELECT count(*) FROM pg_stats WHERE schemaname=current_schema() AND tablename='ch_search_words_place';
  ```

  It returns 0 where nothing is stored. Where it returns more, start the release once more: the next start removes the
  statistics and reports the second line above. Also run no `chronicle/scripts/build-036-search-words.sql` while a
  release starts that has the index to build or to correct: the reviewer infers that PostgreSQL would end one of the two
  (not run). On an upgrade that also crosses the offline steps of migrations 034 and 035 the commands still come first,
  beside the earlier release: by the reviewer's reading a large archive without the index is refused at the start's
  first ask, before anything has moved.
- **The lists first.** The index stands on migration 036's table. On an archive whose lists are not built (before
  `build-036-search-words.sql`, or after `down-036`) the script comes first; it does not build this index (a case holds
  that). Then the commands above, then the release. A start in between is refused first for the lists and, once the
  script has built them, for the index (the second by the author's reading of the start's order, not run).
- **Memory, cache.** The measurements on the copy had the index in memory (prewarmed before each series of times); a
  cold cache was not measured. A deployment that warms relations at its start has to cover `ch_search_words_place`, as
  the relations of "Cache" under Word lists: a warm-up that reads a listed table's indexes with the table (the
  team's chart describes its own so) covers it wherever `ch_search_words` is listed, and one that lists index files has
  to be told. What the searches need of `work_mem` is in "Very frequent words in the MCP search" there: 64 MB for the
  service's role, which production has.
- **The way back.** The earlier release needs nothing. It starts and serves on a database that has the index and ledger
  row 42: none of its statements can use the index (the 157 planned cases above), it keeps the index with the lists it
  writes, so that this release starts again afterwards without a build, and by the reviewer's reading it reads the
  ledger rows 6, 33 and 36 alone. Migration 042 has no down-script. `chronicle/scripts/down-036-search-words.sql` drops
  the lists' table and with it this index, and leaves ledger row 42; the next start of this release builds the lists and
  the index again on a small archive, whatever the ledger says (a case holds both), and on a large one is refused twice,
  as under "The lists first".
  From the release with migration 043 on the earlier release needs one thing after all: an index `ch_search_fts`, which
  it builds inside its start otherwise ("Rollback." under
  [The old search columns and their index](#the-old-search-columns-and-their-index-migration-043)).
  **Closed once a space of the form `text` is registered:** on such a database no release before the unit of
  "Vectors of a `text` space (migration 044)" is started, whatever this paragraph says of the previous release; "The
  one-way step" of that section says how to tell, and what such a release would do.

## The old search columns and their index (migration 043)

**Which release this section speaks of, and what has happened since it was written** (a paragraph of the unit of
"Vectors of a `text` space (migration 044)", added on 2026-12-07). In this section "this release" is the release that
brought migration 043, and "the release before" is the release without that migration, as the paragraph below that
begins "When this section was written" says. It is not the release of "Vectors of a `text` space (migration 044)",
whose start runs the file of migration 043 and then the file of migration 044. The release that brought migration 043
runs on the team's deployment since 2026-12-07 (the deployment's Helm revision 76; the service's pod started at
19:15:38 UTC). Read there at 19:46:49 UTC of that day: the ledger had row 43, no relation was named `ch_search_fts`,
and the database was 482,292,586,175 bytes; at 19:04:45 UTC, before that start, it had been 485,816,571,583 bytes.
Both are read-only readings of the embedding-models campaign, one statement each:
`docs/drafts/20261205-0030-embedding-models/production-readings/out/66-chronicle-database-size-and-role-sessions.tsv`
(reading 66, the earlier: the database's size and the sessions of the service's role) and
`docs/drafts/20261205-0030-embedding-models/production-readings/out/67-size-ledger-and-old-index-after-helm-76.tsv`
(reading 67, the later: the size, the ledger's rows from 40 on, the relations of that name and the registry of
embedding spaces), each with its statement of the same name under `sql/` beside `out/`; the pod's start is in
`67-restarts-before.txt` beside the second. How long that start took was not read, and no way back was tried there.
The times of whole starts in this section (319 ms, 476 ms and 490 ms of this release, 418 ms and 394 ms of the release
before, and the starts that failed) are the reviewer's and are of starts without migration 044. A start of the release
that has both migrations also runs the file of migration 044, which on a database that has not had it takes the
registry's `ACCESS EXCLUSIVE` lock ("The first start of this release" under "Vectors of a `text` space (migration
044)"): no such start was timed by that review, and no record of the release with migration 044 times one.

From this release on no publication writes the two old `tsvector` columns named `document` (`ch_chunks.document`,
`ch_search_chunks.document`), and the full-text index `ch_search_fts` over the second is dropped. No statement of the
server reads either (the reading of its sources by the unit's author and by its reviewer): every search reads the word
lists ([Word lists](#word-lists-migration-036)). No answer of a search, a publication, a read or a count changes. The
specification is `docs/drafts/20261204-2000-chronicle-word-search-spec.md`, R24 and O6.

**When this section was written this release had not run on production, and nothing of this section had been tried
there** (the paragraph under the section's heading has what has happened since): no start, no drop, no build and no
way back. What is called measured below was measured by the unit's reviewer on 2026-12-07, with the code of this
release and of the release before it, on one test cluster of his own: a local disk, `fsync` off, 128 MB of shared
buffers, small or synthetic data, a host loaded by other work. Its times are that cluster's and say nothing of
production's. Sizes in MB are as PostgreSQL prints them. "The release before" is the release without migration 043; what
is said of its start holds of every earlier release as well: `002.sql` has had the same statement since the file's first
commit (`afe87354e` of 2026-10-25, by `git log -S`), and the migration file's header says the same.

- **Migration 043 and a start.** The file is run by every start, after the file of migration 041. It reads the catalog
  and executes a statement only while the catalog shows what the statement takes away: `DROP INDEX ch_search_fts` while
  a relation of that name exists in the schema where the start makes its relations, and `ALTER TABLE … ALTER COLUMN
  document DROP NOT NULL` for each of the two tables while its column is `NOT NULL`. Then it writes ledger row 43.
  `chronicle/migrations/002.sql` no longer has the statement that made the index: until this release every start made it
  where no relation of the name existed. Each of the three statements changes the catalog alone, under the `ACCESS
  EXCLUSIVE` lock of its table, which a start holds by then in any case and keeps to the end of its first transaction
  (`ch_chunks` from `001.sql` on, `ch_search_chunks` from migration 028 on; the reviewer read both in `pg_locks` before
  the file ran). Measured with a start's files, run in order by psql in one transaction on a database of the release
  before: 1.2 ms for the three statements together; both tables kept their file nodes and their sizes, and the
  transaction's counters showed no scan and no write of either, so no scan and no rewrite. The index's files are removed
  when the start's first transaction commits. Measured with the file alone, on tables reduced to the columns it names:
  3.7 ms for the statements and 77 ms for the commit with an index of 401 MB, 7.9 ms and 257 ms with one of 1,198 MB.
  For production's index, 3.3 GB when it was last read, the reviewer infers under a second on a disk like his; that was
  not measured on production's storage or with its shared buffers. A whole start of this release on the database of the
  release before took 319 ms, and one that dropped an index of 277 MB took 476 ms.
- **A later start** finds nothing to take away. The file reads `pg_class` once and `pg_attribute` twice, executes none
  of the three statements, asks for no lock on either table and raises no NOTICE; the ledger's insert inserts nothing.
  Measured, by psql again: 1.3 ms for the file alone, with the ledger's lock and the catalog's read locks as its only
  locks, and 0.5 ms among the files of a start.
- **Whatever has the name.** The statements go by the catalog and not by the ledger. An index named `ch_search_fts` is
  dropped by every start that finds one, whoever built it (an operator, a start of an earlier release), valid or
  invalid, also where the ledger holds row 43 already, and also where it stands on another table of the schema (each
  measured: by whole starts, by the file in psql, and the invalid one by a case of the unit). An index of the name in a
  later schema of the search path is left alone. A relation of the name that is no index (the reviewer tried a table and
  a view) ends the file with PostgreSQL's `"ch_search_fts" is not an index`: the start then fails and rolls back, at
  every attempt, while the relation has that name (inferred for a whole start; the file was run in psql). The release
  before skipped such a name with a NOTICE and started. Nothing in the repository makes such a relation, and the guard
  was left so on the reviewer's reading: a start that passed over it would leave a relation of the name in place and say
  nothing. In a schema whose name is not lower case the guard's expression fails, as the same expression of migration
  042 does in the release before, so that no start worked there before either.
- **What is no longer written, and what stays.** A piece and a search row that this release writes have NULL in
  `document` (`PassageStorage.writePieces` and `writeSearchRows`, by the author's and the reviewer's reading the only
  statements of the server's sources that insert into the two tables). The text, summary and tags are sent once, inside
  the piece's JSON, and no longer a second time for the column. A search row gets NULL also where its piece has a value:
  a publication that the release before staged and this release resumes at its search rows (a case holds that). The rows
  that earlier releases wrote keep their values. Both columns stay, at their positions and of their type: dropping them
  would rewrite both tables, 47 GB and 128 GB by the specification's R24. So the space of the stored values is not
  reclaimed, about 12 GB in `ch_search_chunks` and more in `ch_chunks` by the specification's section 13 (both pairs of
  figures are the specification's and older than this unit); rows written from now on add nothing to it. What the first
  start gives back is the index's files.
- **Beside a process of the release before.** The file adds no table to those a start locks: both are held exclusively
  before it runs. The reviewer kept a connection with the two INSERT statements of the release before prepared on the
  server, started this release on that database (319 ms) and executed the same prepared statements again: each inserted
  its row with its document. Two server processes side by side were not run.
- **The release before on a database after this one.** It does not mind ledger row 43, runs with both columns nullable
  and writes both again: in the reviewer's runs its publication stored 30 documents for 30 pieces, and its search found
  the sessions that either release had published. The rows that this release wrote keep NULL there. That costs it
  nothing: no statement of either release's server reads a `document` column (the reviewer's reading of both). A release
  from before the searches read the word lists would not find such a row by its text (read in the code, not run). With
  an index of the name present the release before starts and serves: after the operator's build of the next item it
  started in 418 ms under a statement timeout of 3 s, found the index, built nothing, published and searched (measured).
  Without one its start builds the index, which is the next item.
- **Rollback.** The migration has no down-script. Where the build of the index outlasts the statement timeout, the
  release before does not start until an operator has built the index again. Nothing of this item was tried on
  production: when this was written the unit had not run there; since then its start and the drop have happened there,
  and the way back has not (the paragraph under the section's heading). The item rests on the review of the unit
  (2026-12-07), which ran the way back with the code of both releases on the cluster described above; every time is
  that cluster's and none is production's, and a sentence that has another source names it.
  **Two ways back, told apart.** This item is of a way back to a release before migration 043. From the release of
  "Vectors of a `text` space (migration 044)" back to the release that brought migration 043, nothing of this item is
  needed: that release has no statement that makes the index, it starts without one, and the index stays dropped.
  Either way is closed as the next sentence says.
  **Closed once a space of the form `text` is registered:** on such a database no release before the unit of
  "Vectors of a `text` space (migration 044)" is started, whatever this paragraph says of the previous release; "The
  one-way step" of that section says how to tell, and what such a release would do.
  - *Why a step is needed.* `002.sql` of the release before has `CREATE INDEX IF NOT EXISTS ch_search_fts ON
    ch_search_chunks USING gin(document)`. On a database without a relation of that name its start builds the index:
    inside the start's first transaction, not concurrently, with no bound of size, under the start's statement timeout
    (`databaseLimits.statementTimeoutMs`: 30 s in `chronicle/config.example.json` and in the reviewer's runs;
    production's configured value was not read, and the service's role there had `statement_timeout` 30 s when its
    settings were read on 2026-12-06). Measured: on a small database that start took 394 ms and the index was there
    again. On a database whose index would be 277 MB (20,000 synthetic documents of 2,000 lexemes each) the start failed
    after 30.3 s, and after 3.3 s under a timeout of 3 s, twice: at each of three attempts, and each left nothing
    behind. The build alone, timed outside a start with PostgreSQL's default settings on the loaded host: 48 s for an
    index of 401 MB and 184 s for one of 1,198 MB (synthetic documents of 100 lexemes). Inferred by the reviewer, not
    measured: the build of production's index is far beyond 30 s. That index was 3.3 GB when it was last read, by the
    specification's O6 and the coordinator's brief for this text; a reading of another campaign, committed on
    2026-12-05, has 3,297,665,024 bytes
    (`docs/drafts/20261205-0030-embedding-models/production-readings/out/03-index-sizes.tsv`), by arithmetic 3,145 MB as
    PostgreSQL prints sizes. No build of it was timed. The nearest figure from production is another index's: the GIN
    index of the word lists (`ch_search_words_fts`: 6.08 million lists then, one for each search row) took about 7
    minutes there on 2026-12-05, built by its script beside the serving release ([Word
    lists](#word-lists-migration-036), "How long"). So expect that the release before does not start on production while
    no index of that name exists.
  - *What the operator sees without the step.* A database that is "unavailable". The start fails, in the reviewer's test
    process as `chronicle.StorageFailure: database-unavailable` with SQLSTATE 57014, and nothing in the failure names
    the index. Only PostgreSQL's log has the cause: `canceling statement due to statement timeout`, with the statement
    `CREATE INDEX IF NOT EXISTS ch_search_fts ON ch_search_chunks USING gin(document)`. The line that a server process
    prints for it was not observed; by the code that prints the one line of a failed start (`StartFailure`) and by that
    line's form for other failed starts in this text it is `chronicle failure stage=migrate code=jdbc-57014
    error=JdbcFailure message="database-unavailable"` (read by this text's author, not run). The next attempt fails the
    same way.
  - *Step 1: build the index while this release keeps serving.* In psql, in autocommit as the reviewer ran them, as the
    table's owner, the two lines of the migration file's header (`chronicle/migrations/043_old_search_columns.sql`,
    lines 21 and 22):

    ```
    SET statement_timeout=0; SET lock_timeout=0;
    CREATE INDEX CONCURRENTLY ch_search_fts ON ch_search_chunks USING gin(document);
    ```

    Measured: 2 min 54 s for the index of 277 MB, valid at its end, with no other session writing; a second build of the
    same index, beside which a start was tried, took 2 min 58 s. Not measured: the build at production's size, on
    production's disks, and beside the service's writes. As for the place index's build ([The place index of the word
    lists](#the-place-index-of-the-word-lists-migration-042)): run no `ANALYZE` of the table by hand while the build
    runs; there a manual `ANALYZE` ended a concurrent build with a deadlock error and left the index invalid (reproduced
    for that index, on a small local table).
  - *While the build runs, start nothing.* Measured once: a start of this release, begun about 30 s into the build,
    waited at `002.sql`'s `CREATE INDEX IF NOT EXISTS ch_search_session` for the table's `SHARE` lock and failed after
    30.3 s with the same `database-unavailable` and SQLSTATE 57014; the build went on and ended valid. That a start
    fails so at any moment of the build is inferred from that one attempt and from the lock a concurrent build keeps to
    its end. By the reviewer's reading, not run, a start of the release before waits in the same way: its `002.sql` asks
    for the same lock one statement earlier. So a serving process that stops while the build runs cannot be started
    again before the build has ended, and how long that is on production is not known.
  - *Step 2: read the index's validity.* An interrupted build leaves an invalid index of the name. The statement of the
    release before skips an index of the name, valid or not, with a NOTICE: measured with that statement alone, on an
    index marked invalid in the catalog; no build was interrupted for it and no start was made on one. From that the
    reviewer concludes that the release before starts with the index still invalid and reports nothing; he names no
    consequence for that release, which reads no `document`, and advises all the same to read `indisvalid` first, in a
    session whose schema is the service's (the read of his own script, shortened):

    ```
    SELECT indisvalid FROM pg_index WHERE indexrelid=to_regclass('ch_search_fts');
    ```

    `t`: the index is valid. `f`: `DROP INDEX CONCURRENTLY ch_search_fts;` and step 1 again (the reviewer's advice; that
    sequence was not run). No row: there is no index of the name.
  - *Step 3: start the release before, and no process of this release before it.* A start of this release drops an index
    of the name whoever built it: measured, it dropped the operator's index of 277 MB and started in 476 ms, and in 490
    ms after the second build. Where a process of this release starts between the build and the start of the release
    before (a restart of the serving process is enough), steps 1 and 2 have to be made again. With the index present the
    release before started in 418 ms under a statement timeout of 3 s, published and searched (measured). There is no
    further step: no row is changed, both columns stay nullable and ledger row 43 stays.
  - *Forward again.* The next start of this release drops the index again and leaves every value that the release before
    wrote meanwhile (measured for the start; a case of the unit holds the values).
  - *A release older than the one before.* It has the same statement in its `002.sql`, so the same step comes first; the
    rules of the sections above for the migrations in between apply besides and were not examined for this unit. A
    release from before the searches read the word lists reads `document` and would not find by text what this release
    wrote (read, not run).
  - *Measured, inferred, not tried.* Measured on the reviewer's cluster: every time above; the failure of the release
    before's start and its SQLSTATE; the operator's build and the start after it; the one failed start of this release
    beside the build; the drop of the rebuilt index by this release; the skipped invalid index, by the statement alone.
    Inferred: that the build of production's index outlasts the timeout; that no start succeeds at any moment of the
    build; the wait of the release before beside the build; its start with an invalid index; the line a server process
    prints; the time of the drop's commit at production's size. Not read: production's statement timeout, settings and
    hardware. Not run anywhere: two server processes at once, a native image on the way back, the sequence after an
    invalid index. Not tried on production: all of it.

## The marks of superseded revisions (migration 045)

A session has a row of `ch_revision_info` for every revision that it ever had, and a search under a filter reads one of
them: the row of the revision of the session's published generation. Nothing in the schema said which row that is, so no
index could leave the others out, and a search under a project filter read the rows of every revision that names the
project. From this release on a row has a flag, `superseded`, and the table has a third index,
`ch_revision_info_project`: the first 257 characters of the project of a row's metadata
(`left(metadata->>'project',257)`), its session and its revision, over the rows that are not marked.

The searches that this section speaks of, the operations `Search` and `Facets` and the tag catalog, are those of the
session search of `search.index: legacy` (the default).

**Which statements read the flag.** Under a filter (a project, a branch, a start after or before a time, a tag) two
relations of the search of the operations `Search` and `Facets` and of the tag catalog (the MCP tools `search_sessions`,
`list_facets` and `search_tags`) take the row of a session's published revision only where it is not marked (`AND NOT
r.superseded` in the join, which is the index's predicate) and ask a project of the first 257 characters of the row's
project (`left(r.metadata->>'project',257)=?`, the index's first key):

- the relation of the sessions that a search by meaning admits. The count that such a search sends first under a filter
  without a scope holds it, and so does the statement that ranks the admitted sessions' pieces exactly; in hybrid mode,
  for a text with a word, also the statement that walks the vector index and, under a scope, the scope's ranking: both
  for their word leg;
- the relation of the reader's sessions in a lexical search whose text takes the statement for many matches, in the
  facets and in the tag catalog.

In both, what the visibility asks of a session's owner is asked once a statement, of the users' rows, where it was
asked of every session. So PostgreSQL can reach a project's rows through `ch_revision_info_project`, and it meets no
marked row there. No other statement names the flag: none without a filter; under a filter not the test of one session
that the walk of the vector index makes of each row that it returns, not the test of a row in a lexical search within
its number of matches or of the empty text, not the test of a piece's session in the ranking of a scope; no statement
of the dashboard's Search and of the Archive; and the marking, which looks for the rows that are not marked.

**No answer changes with it, and a missing mark costs time only.** The row of a session's published revision is never
marked (below), so each of the two relations has a row for exactly the sessions that it had one for; and a filter's
project has at most 256 characters, for which the first 257 characters of a row's project equal it exactly where the
whole project does. A superseded row that is not marked yet is one more row of its project in the index: a search under
that project reads it and finds no session that publishes it. **A wrong mark would cost answers**: a session whose
published revision's row were marked has no row in either relation, under any filter. What reads a relation then does
not have the session; what tests a row's session by itself reads no mark and still has it; one statement of a search can
do both, in two legs whose rows it takes together; and a request without a filter reads no mark at all. What that means
for a request is said with the reading of the invariant (below), which finds such a mark and says what to do. No
statement of the server writes one.

What this release adds is the column, the index, the marking and those two relations' use of them, with what they cost
(below). Read on production on 2026-12-10 (read-only, counts and sizes; the embedding-models campaign's reading 109):
115,165 rows for 23,592 sessions in a heap of 139 MB (153 MB with its two indexes), half of the sessions with one row
and one in a hundred with 51 or more; 90,431 of the rows were below their session's published revision.

**What is called measured below** was measured by the unit's author on 2026-12-10 on a scratch PostgreSQL 18.7 of the
unit's host: a synthetic archive of the shape of that reading (115,161 rows in 138 MB, 90,328 of them below a
publication), the statements typed through psql and not sent by the server, the deployment's planner and write-ahead-log
settings on the server's command line, a host under foreign load, once. Its times are that host's and say nothing of
production's; its sizes and its plans are what the shape gives. The figures of the index's builds and sizes are of a
second run of that day on the same archive, with the index's first key as it is now; the figures of the marking are of
the first run, when the key was the whole project, and were not measured again: a marking reads the index as the list of
the rows that are not marked, by no key. Nothing of this section has been tried on production.

- **What a mark means.** A row may be marked only while its session has a published generation and that generation's
  revision is greater than the row's. Never marked: the row of the published generation's revision; a row of a later
  revision (a head ahead of its publication); any row of a session without a published generation. Nothing unmarks a
  row, and a mark that is right stays right: a session's published revision never falls (the switch of a publication
  ends a job superseded whose revision is below it, under the source's row lock), and only a purge clears a publication,
  in the transaction that deletes the session's revisions and with them their rows here. A mark that is late or missing
  is no fault: the row is one more that is not marked.
- **The reading of the invariant.** As the table's owner or any role that reads the three tables, beside a serving
  release at any time; it reads and locks nothing for longer than its own statement:

  ```
  SELECT count(*) FROM ch_revision_info r JOIN ch_sources s ON s.id=r.session_id LEFT JOIN ch_generations g ON g.id=s.published
   WHERE r.superseded AND (g.id IS NULL OR r.revision>=g.revision);
  ```

  It returns 0 in every state that the server reaches (each case of the unit's suite of the marks reads it when it
  ends). **When it is not 0** some row is marked that may not be. No statement of the server writes such a mark: it
  comes from a write by hand (of a source's `published`, of the flag) or from tables restored from different moments.
  Where the row is the one of its session's published revision, the session has no row in either relation under any
  filter (above). The facets and the tag catalog under a filter that the session passes then leave it out, with a scope
  as without one. A search under such a filter can lose the session or still find it, and its result does not say which:
  some of its statements and legs read the relation (the count of a filter's pieces and the exact ranking of the
  filter's sessions among them), others test a row's session by itself and read no mark (the walk of the vector index
  and the ranking by meaning of a scope's sessions among them), and a Hybrid search ranks the rows of its two legs
  together, so that the session can be in its result where either leg has it. **So a search's result neither shows nor
  excludes the state.** The sign is in the facets: a session that they count without a filter and not under a filter
  that it passes. The proof is the reading above. Where the row is of a later revision, or of a session without a
  publication, nothing is lost until that revision is published. Unmark the rows that the reading counts, beside the
  serving release:

  ```
  UPDATE ch_revision_info r SET superseded=false FROM ch_sources s LEFT JOIN ch_generations g ON g.id=s.published
   WHERE s.id=r.session_id AND r.superseded AND (g.id IS NULL OR r.revision>=g.revision);
  ```

  It changes the counted rows and no other (a case holds that), the reading is 0 after it, a read that begins after it
  has the sessions' rows in the two relations again, and the passes after it mark again whatever may be marked. Say what
  was found to whoever maintains the service: the state is one that no release was seen to reach.
- **The index's first key, and why it is bounded.** The key is the first 257 characters of a row's project and not
  the whole text, because no bound on a stored project is within what a B-tree takes: a whole ingest and the
  declaration of an upload take a project of at most 8,192 bytes of UTF-8, and a release before that bound asked of a
  whole ingest's project only that it has an exact UTF-8 encoding and of a declaration's at most 4,096 bytes, so a
  stored project can be longer; and PostgreSQL refuses a B-tree entry of more than 2,704 bytes on its page of 8 kB.
  With the whole text as the key, one
  row whose project is long and does not compress would stop the build of the index, and after the build every insert
  of such a row, the release before's too (`index row size … exceeds btree version 4 maximum 2704 for index
  "ch_revision_info_project"`). 257 characters are at most 1,028 bytes, so the index takes every row. They are
  one more than the 256 characters that the project of a search's filter may have: for such a project the first 257
  characters of a row's project equal it exactly when the row's whole project does. The index so lists every row that
  is not marked, whatever its project, and a statement can ask it for a filter's project and find what the equality
  finds. Two cases hold the first: a start on an archive that holds a row whose project is 3,840 bytes that do not
  compress, and the product's insert of such a row after the migration.
- **Migration 045 and a start.** The migration file adds the column where the catalog lacks it (`boolean NOT NULL
  DEFAULT false`: PostgreSQL keeps the default in the catalog, no row is rewritten, and every row that exists reads
  `false`) and builds the index where it is missing. It marks no row. Ledger row 45 records the file; whether the column
  and the index exist a start reads in the catalog, at every start, and where both are there the file takes no lock of
  the archive's tables but the ledger's. A start builds the index itself, inside its first transaction, only while the
  table measures at most 1 GiB (1,073,741,824 bytes of `pg_table_size`: the heap with its out-of-line values, without
  the indexes). On a larger table without the index it refuses with `migration-required`, and it refuses an invalid
  index (an interrupted concurrent build) at any size. It asks before its first migration and again immediately before
  migration 045; a start that is refused leaves nothing. Every start holds the table exclusively from the statement of
  migration 006 to the end of its first transaction, whatever it finds there, so a start that builds the index keeps the
  table's readers and writers waiting for the time of the build longer than a start that does not. Production's table is
  far below the bound (139 MB on 2026-12-10): the first start of this release there adds the column and builds the index
  itself. Measured: the file's two statements took 5 ms and 149 ms inside one transaction, as a start applies them, and
  the index was 10.0 MB (9,961,472 bytes: every row is in it, since nothing is marked at the migration).
- **The commands, before the upgrade of an archive above the bound.** The refusal names them. For a missing index it
  reads `ch_revision_info has <bytes> bytes, more than the 1073741824 a start builds index ch_revision_info_project on;
  before starting this release, in psql as the table's owner (the serving release may keep running):` and goes on, on
  the same line, with the commands:

  ```
  SET statement_timeout=0; SET lock_timeout='5s';
  ALTER TABLE ch_revision_info ADD COLUMN IF NOT EXISTS superseded boolean NOT NULL DEFAULT false;
  SET lock_timeout=0;
  CREATE INDEX CONCURRENTLY IF NOT EXISTS ch_revision_info_project ON ch_revision_info(left(metadata->>'project',257),session_id,revision) WHERE NOT superseded;
  ```

  Run them in this order, in one psql session in autocommit, as the owner of the table, while the release before keeps
  serving. The index's predicate names the column, so the column comes first. Its command changes the catalog alone, but
  it needs the table's `ACCESS EXCLUSIVE` lock for that moment: it waits behind every transaction that holds the table,
  and every later statement on the table waits behind it. Hence the lock timeout: after 5 s without the lock the command
  fails and has changed nothing, and it is run again. The build waits, as every concurrent build, for the transactions
  that have written the table. For an invalid index the refusal reads `index ch_revision_info_project is invalid (an
  interrupted concurrent build); before starting this release, in psql as the table's owner (the serving release may
  keep running):` and names, after `SET statement_timeout=0; SET lock_timeout=0;`, the drop and the build:

  ```
  DROP INDEX CONCURRENTLY ch_revision_info_project;
  CREATE INDEX CONCURRENTLY IF NOT EXISTS ch_revision_info_project ON ch_revision_info(left(metadata->>'project',257),session_id,revision) WHERE NOT superseded;
  ```

  The commands may be run on an archive of any size, whatever the projects of its rows (the key is bounded), before the
  upgrade: a start that finds the column and a valid index makes neither. A case runs each list as printed, writes rows
  as the release before writes them, and starts this release after it. They have not been run on production. Measured,
  with no other session: the column's command 3.0 ms, the concurrent build 0.19 s; a build beside writers was not run.
- **Who marks.** Two callers of one statement. *The worker*, right after the switch of a publication, as the last step
  of its retirement and in transactions of its own, never in the switch's: the rows of its job's session that are below
  the revision that is published when the statement runs. *The maintenance pass*, which begins a minute after the one
  before it ended, after it has merged the fragment index's pending list: the rows of every session that are below their
  session's published revision and not marked. These are what no worker marked: the publications of a release before
  this one, a worker that stopped between its switch and its retirement, a retirement that failed, a row that a marking
  passed over. A marking statement locks the rows that it marks and no source and no generation, and it passes over a
  row that another transaction holds (another marking, a purge that deletes the row) instead of waiting for it.
- **How much a pass marks, and the first marking.** A statement marks at most 10,000 rows, in a transaction of its own;
  a pass makes at most 8 of them and stops at the first that marks fewer, so a pass marks at most 80,000 rows and the
  next pass goes on. A pass that marked any row logs one line, `superseded revisions marked rows=<n>`; a pass that
  marked none logs nothing. After the first start of this release nothing is marked: the passes mark what the releases
  before it superseded. On production that was 90,431 rows on 2026-12-10, so two passes, the first of 80,000 rows and
  the second of the rest, about two minutes after the server's start. Measured: the two passes marked 90,328 rows in ten
  statements, 0.3 to 0.5 s a statement of 10,000 rows and 3.8 s in all.
- **What a mark costs.** A mark writes a new version of its row (the flag is in an index's predicate, so PostgreSQL
  makes it no heap-only update) and an entry for it in the table's two other indexes; the earlier version and its
  entries go with the next vacuum, and the heap keeps the space for later rows. Measured: a statement of 10,000 marks
  wrote 21 to 26 MB of write-ahead log with page images compressed (lz4, the deployment's setting) and 28 to 40 MB
  without; the first marking wrote 203 MB (281 MB without compression) and grew the heap from 138 MB to 247 MB, each of
  the 90,328 rows written once more; the vacuum after it took 0.6 s. Of a pass with nothing to mark the marking is one
  statement, and the next figures are of that statement alone, typed on the scratch archive: not of `tune` with its
  merge of the pending list, nor of a pass with its other steps. After that vacuum and its analyze it read the rows
  that are not marked through the new index and took about 40 ms; before them it read the whole heap and took 150 to
  180 ms. The worker's statement for its one session, likewise alone, took under 1 ms for a session of one revision or
  of five, and 2 to 3 ms for one of 2,008 (5 to 6 ms before the vacuum). The index keeps the size of its first build,
  10.0 MB, with a fifth of its entries left after that vacuum; built anew over the marked archive it was 2.2 MB.
- **When a marking fails.** *In a pass* a statement that fails ends the marking of that pass and nothing else of it:
  the pass logs what its earlier statements marked, then one line at WARN, and goes on to its later steps, the removal
  of abandoned staged generations and the retirements; the next pass, a minute later, marks again. What the failed
  statement left depends on how it failed. A statement that the database refused, or that failed before its commit was
  sent, has changed nothing. A statement can also be reported failed after its commit was sent, when the answer to the
  commit is lost or the connection fails as it is given back to the server's pool: its rows, at most 10,000, may then be
  marked, all of them or none, and rightly, since a marking only ever marks rows below their session's published
  revision. Such rows are not in the count of the pass's line `superseded revisions marked rows=<n>`, which is of the
  statements that answered. Either way the next pass goes on from what it finds: it marks the rows that are not marked.
  The code's text of the WARN line is `marking of superseded revisions failed, left to the next pass: <failure>`, with
  the failure as the line of a failed pass has it. In the unit's case, whose store refuses the statement as PostgreSQL
  refuses one that waited too long for a lock, the line is

  ```
  marking of superseded revisions failed, left to the next pass: ponygirls.runtime.JdbcFailure: database-unavailable
  ```

  as the case's log has it, which keeps a line as the code makes it; the server's log prints each value after the name
  of the expression that it is of, as in its other lines. Nothing but time is lost meanwhile: a row that stays
  unmarked changes no answer, the rows stay unmarked or are marked rightly, and the pass is not logged as failed. The
  marks are an optimisation, and the steps after `tune` are those whose delay can refuse a search by meaning, so a
  marking is not allowed to keep them from running. Such a line in pass after pass says that the passes' marking
  does not get through: the workers go on marking their own sessions, the rows that an earlier release superseded
  stay in the index, and a search under a filter goes on reading them (below, "Until the passes have marked"). The
  cause is to be found. A pass whose merge of the fragment index's pending list fails is another matter: it fails at
  that step as before (`epoch maintenance pass failed, next pass in 60 seconds: …`), and it marks nothing either. *In
  a worker's retirement* the worker logs
  `retirement left to maintenance jobId=<id> exceptionClass=<class> sqlState=<state>` and goes on; its job is `Complete`
  since the switch, and a row that the failed statement left unmarked is marked by the pass or by a later retirement
  of its session, whichever comes first: a retirement's statement marks every row of its session that is below the
  revision then published. What the statement left is as in a pass: nothing where the database refused it, and
  possibly its rows marked, rightly, where it failed after its commit was sent.
- **Until the passes have marked, and after.** A start that applies the migration marks nothing: every row is in the
  index, and what a search under a filter gains waits for the passes, two of them for production's archive (above). The
  figures here are of the scratch measurement described above, of the relation of the admitted sessions read whole,
  planned with its values, three executions each; they say nothing of production's times. *After the marks*, under the
  largest project of that archive (7,127 published sessions, 7,850 rows that are not marked): 330 to 349 ms for the
  relation of the release before, 39 to 44 ms for the relation as this release sends it (39 to 40 ms with a generic
  plan), which read the project's 7,850 rows through the index where the other read 30,743 rows and then the 115,161
  rows of the table to find them. *Before the marks* the statement that was measured is the relation of the release
  before with the flag's condition added, which still asks the visibility of every session: not to the letter what this
  release sends. Under a project it was no slower than without the condition: under the largest, 251 to 281 ms and after
  an `ANALYZE` of the table 142 to 148 ms, against 299 to 303 ms. **Under a filter without a project it was slower while
  nothing was marked**: under a branch alone 90 to 114 ms (88 to 99 ms after the analyze) against 67 ms, and 28 to 29 ms
  once the rows were marked; under a tag alone 349 to 359 ms (463 to 652 ms after the analyze) against 305 to 318 ms,
  and 228 to 235 ms once marked. So a search under a filter without a project can be slower than the release before's
  from the start that applies the migration until the passes have marked, about two minutes on production's archive; and
  again after a way back and forward, for as long as the rows that the release before superseded meanwhile are unmarked.
  A time alone was not measured, nor the relation as this release sends it before the marks.
- **The statistics of the index's expression.** The expression keeps the default statistics target: migration 045 and
  the operator's commands set none, and a start settles nothing about it. The planner was not seen to read the
  statistics of this index's expression, which is the expression of a partial index. Measured: with the statistics
  stored and with the target 0 it expected the same number of rows under every project, 0.5% of the rows that are not
  marked, and the 192 plans of the measurement's statements under a filter had the same shape under both. (That was
  with the whole project as the key. With the key as it is now and its statistics stored, the second run's plans
  expected one number of rows again under each of the three projects that it read; the target 0 was not measured
  again.) So the second command and the start's correction that the place index of migration 042 needs have nothing
  to do here. An `ANALYZE` stores one row of statistics for the index, which no plan was seen to use.
- **The release before, and the way back.** The release before this one needs nothing. It starts and serves on a
  database that has the column, the index and ledger row 45: its statement that inserts a revision's row names its
  columns and not the flag, so every row that it writes is born unmarked; none of its statements reads or writes the
  flag; none names the flag, so none implies the index's predicate and none can use the index; it keeps the index with
  the rows that it inserts, whatever their project, since the index's key is bounded; and no statement of it reads
  ledger row 45. It marks nothing: what its publications
  supersede stays unmarked, which is the state after the migration, and the reading above stays 0. Migration 045 has no
  down-script. After the way forward again the passes mark what the window left, in the bounds above, and until they
  have a search under a filter reads those rows too ("Until the passes have marked", above). The rollback
  rehearsal (`chronicle/scripts/test-rollback-rehearsal.sh`) has the migration in its table of ways back, with no
  script.

## Embedding parts of ended runs (migration 038)

An *embedding part* is a row of `ch_index_checkpoints` with the stage `Embedding`: one batch of a window's accepted
vectors as JSON text, stored out of line (a part of 16 vectors of 768 components is about 245 KB of text; on production
a part takes 174 KB as stored, on average). Before this release only a purge removed them: on production 639,068
parts held 103.4 GiB of the table's 108 GiB (read on 2026-12-05). From this release on a part is kept only while its
run can still present a claim.

- **What is kept.** A run has *ended* when its job has its source row and was given another run (a `RetryJob` of a
  Complete job, a confirmed owner rebuild, a mass retry of a job that it renews), or is Complete, or is Failed at
  a revision below its source's head
  (superseded, or failed before its source moved on: no claim and no retry takes such a job). The embedding parts of an
  ended run are removed, except a part that a reference of a run that has not ended names; a reference to an embedding
  part goes only together with the part it names, and so only once its own run has ended. Such references were written
  by the releases before this one; this release writes none. Kept: every part of the current run of a job that is
  Queued or Running, or Failed at its source's head (`RetryJob`, the retry of failed jobs and the mass retry of a
  job that it re-queues keep the run and read them), and every part of a job without a source row. Annotation
  decisions and the references to them are never
  removed: a later run still takes them, and calls the annotation model only for the windows no earlier run accepted.
- **What changes for indexing.** No run takes an embedding part of another run: a run embeds what it publishes. Where
  an earlier release took the parts of equal texts, this one embeds again: a `RetryJob` of a Complete job, a revision
  that is published whole (`indexing.incrementalPublication` off, or a published generation that cannot be continued),
  and a run that follows one that ended without a publication. Each part costs one request of at most
  `indexing.embeddingBatchSize` texts to the embedding server. A run's own parts still serve all its attempts (a
  reclaim, a hold, a retry of a Failed job), and annotation calls are as before. The worker's `windows accepted` line
  no longer carries `reusedEmbeddingParts`.
- **Who removes.** The worker removes the parts of its own run right after its switch; if that fails, the job stays
  Complete, the worker logs `retirement left to maintenance jobId=… exceptionClass=… sqlState=…` and the rest is the
  maintenance's. The maintenance pass (every 60 s) removes the parts of every ended run, whichever way it ended, as the
  last work of its last step. Both remove in statements of at most 256 parts, each a transaction of its own, and a
  pass makes at most 8 of them. A statement locks the parts it removes and the references that name them, and passes
  over a row that another transaction holds (a later statement takes it), so it waits for no row lock; it locks no job
  and no source. Nothing is removed inside a publication, a claim, an ingest or a retry.
- **Migration 038** (applied by the start) creates the partial index `ch_index_checkpoints_embedding` over the keys of
  the embedding parts, in whose order a removal selects them. A statement that removes nothing reads no accepted
  value, whatever its plan: no step of it names the value, and a row's out-of-line value is touched only where the
  row is deleted. Which rows of the table's main heap a statement reads is the planner's choice for each of its scans
  (the selection of the parts, the joins of the references, the deletion's own scan of the table), and the heap's
  size, 0.37 GiB on production, bounds each of them. The index is there for the selection of the parts: where the
  planner uses it for that scan, the scan visits entries of embedding parts only. Nothing is promised of the other
  scans, nor of a table on which the planner prefers the heap. On test tables the selection read the heap in sequence
  (a table of two rows), and the deletion's scan read the heap in sequence and met a decision, though nothing was
  removed, while the selection used the index (a table of 9,000 rows). The index does not bound what a statement
  reads while kept parts precede the removable ones in its order ("Before the deployment on an existing archive"
  below).
- **The build of the index at a start.** The build reads the table's main heap (0.37 GiB on production; the values are
  out of line, and migration 027 built an index over the same heap at a start), about 4 s at 100 MB/s. It holds the
  table's SHARE lock, for which checkpoint writes of another process wait. It also lengthens the start's first
  transaction by that time, and that transaction holds until it commits the exclusive locks of its earlier
  migrations, on `ch_chunks` (001), `ch_jobs` (003) and `ch_search_chunks` (028) among others. So requests of another
  serving process, searches too, wait for such a start as they do for any start, for about 4 s longer (the paragraph
  "A start beside a serving stand-by, after the first application" under
  [Browser sessions on the shared account tables](#browser-sessions-on-the-shared-account-tables-migration-034)). A
  later start finds the index and builds nothing. A start builds the index itself only on a heap of at most 1 GiB. It
  looks for the index and measures the heap twice, in the schema where it makes its relations: when it begins, and
  again immediately before the migration. The bound is a threshold of cost, and the second look applies the rule to
  what is there then: an index dropped above the bound, and a heap grown across it, between the two refuse the start
  at the second, and it leaves nothing. Above the bound a start refuses
  with `migration-required` and names the command, which is run before the upgrade while the running release keeps
  serving, in psql (autocommit) as the table's owner:

  ```
  SET statement_timeout=0; SET lock_timeout=0;
  CREATE INDEX CONCURRENTLY IF NOT EXISTS ch_index_checkpoints_embedding ON ch_index_checkpoints(job_id,run_id,window_ordinal,part) WHERE stage='Embedding';
  ```

  An invalid index of that name (an interrupted concurrent build) refuses the start at any size, until
  `DROP INDEX CONCURRENTLY ch_index_checkpoints_embedding;` and the build above have run. The command may be run on
  any archive before the upgrade, whatever its size: the start then builds nothing, and the timing below needs the
  index.
- **Count before the deployment, and after.** `chronicle/scripts/embedding-part-counts.sql` is read-only (one
  transaction of one snapshot, with a statement timeout and a lock timeout) and runs on the release before this one
  too:

  ```
  psql -X -q -v ON_ERROR_STOP=1 -f chronicle/scripts/embedding-part-counts.sql
  ```

  It prints `EMBPARTS.<key>|<value>` lines and ends with `EMBPARTS.result|complete`; where its tables do not resolve it
  prints `EMBPARTS.result|refused-missing-objects` and exits 3. Counts only: no id, no owner and no stored value, and
  it reads no value (the stored size of a value is in its row). Each class is its number of parts and, under
  `<class>.bytes`, the bytes its values take as stored:

  | Key | The embedding parts |
  |---|---|
  | `parts` | all |
  | `removable` | that the removal takes: of an ended run, named by no reference of a run that has not ended |
  | `removable.earlier_run`, `removable.published`, `removable.superseded` | of `removable`, by the way the run ended: its job holds another run; is Complete; is Failed below its source's head |
  | `pinned` | of an ended run, kept because a reference of a run that has not ended names them |
  | `open` | of a job that is Queued or Running |
  | `failed_at_head` | of a job that is Failed at its source's head; kept |
  | `no_source` | of a job without a source row; kept; expected 0 |

  `references.ended` and `references.other` are the references to embedding parts that ended runs hold and that other
  runs hold. Run it before the deployment, so that `removable` and what stays are known; and afterwards as often as
  wanted: `removable` falls to 0 over the passes, and the other classes change only as their jobs do. Beside the start
  of another process it can be ended as a request can (below); it is then run again.
- **Before the deployment on an existing archive: estimate a statement's time.** A removal statement keeps no
  cursor. It selects its 256 parts in the index's order (job, run, window, part), so while kept parts precede the
  removable ones in that order, every statement of every pass reads them again before it reaches a part it may remove.
  A statement that exceeds the statement timeout (`databaseLimits.statementTimeoutMs`, 30 s) is rolled back and ends
  its pass. Only that statement is undone: it removed nothing and harmed nothing. What the statements of the same pass
  removed before it is committed and stays removed, and the pass logs their totals in its `embedding parts removed`
  line before it is logged as failed (`epoch maintenance pass failed, next pass in 60 seconds: …`). A pass whose first
  statement fails logs no such line, and while every pass ends so, `removable` does not fall. The time was measured on
  the test host only, under load and with the table in memory: a statement that passed over 640,000 kept parts before
  it found its 256 took 1.6 to 2.0 s. So, on the archive itself, before the release that removes is deployed there:
  1. Build the index with the command above, if the archive does not have it (the serving release runs with it).
  2. Run `embedding-part-counts.sql`. `pinned`, `open`, `failed_at_head` and `no_source` are the kept parts, which a
     statement may have to pass over; `removable` is what the passes will take.
  3. Run a probe of a statement's selection: the `SELECT` of its first step with its bound, without its row locks, in
     a read-only transaction. Run it twice.

     ```
     BEGIN TRANSACTION READ ONLY;
     SET LOCAL statement_timeout = '120s';
     SET LOCAL enable_indexonlyscan = off;
     EXPLAIN (ANALYZE, BUFFERS)
     SELECT k.job_id,k.run_id,k.window_ordinal,k.part
     FROM ch_index_checkpoints k JOIN ch_jobs j ON j.id=k.job_id JOIN ch_sources s ON s.id=j.session_id
     WHERE k.stage='Embedding'
       AND (j.run_id<>k.run_id OR j.state='Complete' OR (j.state='Failed' AND j.revision<s.revision))
       AND NOT EXISTS(SELECT 1 FROM ch_index_checkpoint_refs r LEFT JOIN ch_jobs rj ON rj.id=r.job_id
           LEFT JOIN ch_sources rs ON rs.id=rj.session_id
         WHERE r.source_job=k.job_id AND r.source_run=k.run_id AND r.source_stage=k.stage
           AND r.source_window=k.window_ordinal AND r.source_part=k.part
           AND (rs.id IS NOT NULL AND (rj.run_id<>r.run_id OR rj.state='Complete'
             OR (rj.state='Failed' AND rj.revision<rs.revision))) IS NOT TRUE)
     ORDER BY k.job_id,k.run_id,k.window_ordinal,k.part LIMIT 256;
     ROLLBACK;
     ```

  4. Read `Execution Time` and, at the scan of `ch_index_checkpoints`, which scan it is and the rows it read.

  What the probe is: a screening estimate of a statement's time from below, and not a measurement of the statement.
  It is planned on its own, and it does a part of a statement's work: it locks and removes nothing. A statement locks
  the parts it selects, so its selection fetches the row of every index entry it visits. Without
  `enable_indexonlyscan = off` the probe may be answered from an index alone and read none of those rows: on the test
  host, on a vacuumed table, it was then an `Index Only Scan using ch_index_checkpoints_pkey` with `Heap Fetches: 0`
  and took 0.3 to 0.5 s against the statement's 1.6 to 2.0 s. With the setting its plan was that of the statement's
  selection, an `Index Scan using ch_index_checkpoints_embedding` over the same entries with the same number of
  buffers, and it took 1.6 to 1.9 s. Where the probe's scan of the table is another one, the statement's may differ
  from it too, and the probe says less. Of the two runs, the first reads from the disk those of its pages that are not
  in memory, and the second shows the time without that. What a statement will read from the disk depends on what is
  in memory when it runs, so neither run measures that; and neither includes the pages a statement reads and writes
  to remove its parts (0.1 to 0.7 s for 256 parts with the table in memory; up to 5 s is assumed for production's disk
  in the estimate below). The probe's time is an estimate for the removal's first statements. The last statements
  pass over every kept part: where the plan shows that the first ones pass over few, estimate the last ones from the
  kept parts of step 2 (on the test host a kept part whose row is fetched cost about 3 µs, with the table in memory).

  What the numbers must show: the time read and the time estimated are each a small part of the 30 s, a few seconds
  at most, because both are estimates from below. Where one of them is near the timeout, the release that removes is
  not deployed on that archive as it is. What is done instead is the owner's decision, taken with these numbers: the
  timeout, the bounds and what is kept (the jobs Failed at their source's head are the class `failed_at_head`) are
  not changed quietly to make a statement fit. Small numbers do not prove that the statements fit. That shows in the
  passes after the deployment: they log `embedding parts removed`, and none is logged as failed. The same decision is
  due if passes fail by the timeout after a deployment.
- **The first hours after the deployment.** The maintenance passes remove the existing parts, and a run that is in
  flight at the deployment removes its own after its switch, those it stored before the deployment among them. Nothing
  else removes them: no script deletes, and no start does. At 256 parts a statement and 8 statements a pass,
  production's 639,068 parts are 2,497 statements and about 312 passes. The passes are 60 s apart, which alone is
  5.2 hours; with half a second to five seconds a statement the whole takes five to nine hours from the first pass of
  the first start of this release, less if the script shows that some parts are kept. (On the test host, with the
  table in memory, a statement of 256 parts of production's shape took 0.1 to 0.7 s.) A restart or a failed pass loses
  nothing: the next pass goes on. Each pass that removed at least one part logs one line at INFO, and a pass that
  removed none logs nothing:

  ```
  embedding parts removed parts=<n> references=<n>
  ```

  While the existing parts go, that is up to `parts=2048` a pass; afterwards a pass finds only the parts of runs that
  ended without their worker's removal.
- **What the removal does to the table's files.** From PostgreSQL's behaviour and the sizes above; none of it was
  measured on production.
  - *Space is made reusable, not returned.* A removed part leaves its heap row and its out-of-line rows dead until the
    table is vacuumed; after that later parts reuse the space. A vacuum, the automatic one too, returns to the file
    system only the pages at the end of the table, and of its out-of-line relation, that it finds empty. To cut them
    off it takes that relation's ACCESS EXCLUSIVE lock for a moment: it does not queue for the lock, and it gives the
    lock up when a statement waits for it. What lies before the last kept row stays in the files: after the removal the
    relation can still take close to 108 GiB on disk and be nearly empty.
  - *WAL.* The removal changes every out-of-line page that the removed parts fill, once. The first change of a page
    after a checkpoint writes the page's image (`full_page_writes = on`), so the removal of the existing parts writes
    about one image for each of those pages: about 103 GiB before compression, over the hours of the removal, at most
    about 6 MB a second at the bounds above (on the test host a statement of 256 parts wrote 46 MB right after a
    checkpoint, 55 MB where the values were stored with lz4). The vacuum that follows changes the same pages again, and
    writes their images again where a checkpoint lies between.
  - *What the deployment's settings change* (the chart as read on 2026-12-05, not the running server). Page images are
    compressed before they are written (`wal_compression = lz4`), so what reaches the disk is less than these figures.
    The factor was not measured on production and is small: these pages hold values that are compressed already
    (145.9 GiB of text in 103.4 GiB), and on the test host it took 1 to 5 % off a removal statement's WAL. A page that
    is changed again and again has its image written at most once in 15 minutes (`checkpoint_timeout`); a removal
    changes a page once. At 6 MB a second an interval of 15 minutes collects at most about 5.4 GB, below `max_wal_size`
    (16 GB), so the removal starts no checkpoint of its own. WAL is recycled after a checkpoint and not kept (no
    archiving), so the removal's WAL does not collect on the disk.
  - *Autovacuum.* No migration sets a vacuum parameter for this table. With PostgreSQL's default scale factor of 0.2
    the out-of-line relation, about 58 million rows, is vacuumed whenever about 11.6 million of them are dead: about
    every 133,000 removed parts, four or five times during the removal.
  - *To make the space reusable at once*, after the removal: `VACUUM (VERBOSE) ch_index_checkpoints;`. It works under
    the table's SHARE UPDATE EXCLUSIVE lock, which blocks no read and no write, and cuts off an empty end as every
    vacuum does (above).
  - *To return the space to the file system*: optional, an operator's command, at a time the owner chooses:

    ```
    SET lock_timeout = '5s';
    VACUUM FULL ch_index_checkpoints;
    ```

    It writes a new copy of what is left (the decisions, 0.17 GiB, and the parts that are kept, whose bytes the script
    prints) and needs that much free disk. It holds the table's ACCESS EXCLUSIVE lock for the whole copy: seconds to a
    few minutes at the disk's rate. While it holds the lock every checkpoint statement waits: the running jobs' reads
    and writes of accepted work, a purge, and the removals. A statement of the server that waits longer than its
    statement timeout (30 s, below the lock timeout of 35 s) is cancelled; the worker records that as a transient
    failure, holds the job with back-off and does not charge the attempt. Search never names the table. The
    `lock_timeout` keeps the command from waiting behind a long transaction while every checkpoint statement queues
    behind it; if it times out, it is run again.
- **One release on the database.** A precondition of the deployment, which no gate in the code enforces: no process of
  an earlier release works on the database beside this one. A deployment that stops the earlier server before it
  starts this one meets it. A worker of an earlier release still takes embedding parts across runs: it reads a
  candidate part without a lock and then records its reference. Where an earlier release does work beside this one,
  two failures are possible, and neither loses a row that a run needs:
  - A removal takes the part between that worker's read and its reference. The reference fails on the foreign key
    (SQLSTATE 23503) and that worker's transaction changes nothing. The earlier release takes this for a fault of the
    store and records the attempt as failed; such a failure counts against the job's attempts like any other, so a job
    can end `Failed` by them. While the job has attempts left, its next attempt finds no part to take and embeds.
  - That worker commits its reference after a removal's snapshot and before the removal locks the part. The removal's
    statement fails on the foreign key and changes nothing; its pass fails (`epoch maintenance pass failed, next pass
    in 60 seconds: …`) or, in a worker's lane, its retirement is left to the maintenance. The next pass finds the part
    named by a reference of a run that has not ended, and keeps it.

  A reference that an earlier release committed before a removal's snapshot keeps its part.
- **A removal beside the start of another process.** A removal statement joins the list of what can still meet a start
  (the paragraph "A start beside a serving stand-by, after the first application" under
  [Browser sessions on the shared account tables](#browser-sessions-on-the-shared-account-tables-migration-034)). The
  start's first transaction takes tables in the order of its migrations and holds each to its end: `ch_jobs`
  exclusively in migration 003, `ch_index_checkpoints` in 010. A removal statement asks for `ch_index_checkpoints`
  first, then for `ch_jobs`, `ch_sources` and `ch_index_checkpoint_refs`. One that begins while the start is between
  003 and 010 holds `ch_index_checkpoints` and waits for `ch_jobs`; the start then waits for `ch_index_checkpoints`,
  and PostgreSQL ends one of the two (`deadlock detected`, after its deadlock timeout). Which one is a matter of
  timing. A start that is ended fails, leaves nothing (its transaction is rolled back) and is started again. A removal
  that is ended has changed nothing: its pass is logged as failed, or its worker logs the retirement as left to the
  maintenance, and the next pass removes the parts. It takes a second process whose start runs beside a serving one: a
  stand-by, a server started beside a serving stand-by, or the `migrate` command beside a server. A process alone
  meets its own start only if that start still runs 60 s after the process began: its maintenance makes its first
  pass then, and its workers begin after the start. Migration 038 adds nothing to the start's order: it asks for SHARE
  on `ch_index_checkpoints`, which the start holds exclusively from 010 on. The kind of failure is not new: requests
  meet a start in the same way (that paragraph), and so do the retirements of the releases before this one.
- **Rollback.** No script. The previous release starts and serves on a database that this release has served, once
  this release is stopped (one after the other; both at once is what the precondition above excludes). A part that
  this release removed is a miss of that release's lookup, after which it embeds. The parts and the references of the
  runs that have not ended are all there. A part that this release stored has no content hash and is never taken by
  that release's lookup. `down-027-window-reuse.sql` finds the part of every reference that is left. The index stays,
  and that release runs with it. Nothing brings the removed parts back, and nothing needs them.
  **Closed once a space of the form `text` is registered:** on such a database no release before the unit of
  "Vectors of a `text` space (migration 044)" is started, whatever this paragraph says of the previous release; "The
  one-way step" of that section says how to tell, and what such a release would do.

## Vectors of pieces that search no longer serves (migration 039)

- **What changes.** `ch_chunks` kept the text and the vector of every piece ever published. From this release on a
  piece that search no longer serves keeps its text and loses its vector: the transaction that deletes a piece's
  search row (the retirement of a replaced generation, of the generations of a replaced lineage, of the ranges that an
  incremental version superseded) sets the piece's `ch_chunks.embedding` to NULL. NULL means that the chunk has no
  search row and no vector. A chunk has a vector while it has a search row, while its generation is staged, and while
  a source's published generation holds it: as that generation's own chunk, or through a piece segment of its lineage
  that is valid at its version. Every earlier view of a session reads its chunks, passages and spans as before; search
  reads vectors from `ch_search_chunks` only, which this release does not change. An earlier generation cannot be made
  searchable again without embedding its texts again. A rebuild's retirement deletes the chunks themselves, as before.
  What this section says of a piece's vector is said of an embedding space of the form `piece`. A piece of a space of
  the form `text` has NULL in `ch_chunks.embedding` from its first write, whether search serves it or not: where a
  retirement of this section clears a vector, it deletes that piece's reference, by the same rule and in the same
  units, and the script below counts such a piece under `chunks.cleared` and finds nothing of it to clear ("Vectors
  of a `text` space (migration 044)").
- **Migration 039** (applied by the start) drops `NOT NULL` from `ch_chunks.embedding`: a change of the catalog alone,
  no scan and no rewrite. The statement needs the table's ACCESS EXCLUSIVE lock, which is no new lock: every start
  takes it already, in migration 001 (`ALTER TABLE ch_chunks ADD COLUMN IF NOT EXISTS ordinal`, which asks for it
  although the column exists), and holds it to the end of its first transaction, so the requests of another serving
  process that read or write `ch_chunks` wait for that end, as before. The migration lengthens that transaction, and
  their wait, by about a millisecond. It executes its `ALTER` only while the catalog shows the column `NOT NULL`: a
  later start reads the catalog and asks for no lock there. Measured on a `ch_chunks` of 17.6 million rows: the
  migration's text, the column nullable already, 0.2 to 2 ms; `ALTER … DROP NOT NULL`, the statement of a first
  start, 1 ms (on another column of that table). While another session holds the table (a read of another process,
  the script's preflight, a `VACUUM`: both below), a start waits as before, new readers of `ch_chunks` queue behind
  it, and after the statement timeout the start fails and is made again.
- **A retirement's units.** A unit of a generation's retirement works on at most 1,250 chunks, and a unit of a range's
  retirement on at most 1,250 consecutive ordinals of the range's generation, which is as many chunks while that
  generation's ordinals are unique (the next item; a unit of the release before deleted 10,000 search rows). A unit
  deletes its chunks' search rows and clears their vectors in one statement, in a transaction of its own. Measured
  on rows of production's average sizes among 17.6 million chunks and 6 million search rows (PostgreSQL 18.7,
  `full_page_writes` and data checksums on, no `wal_compression`, the cache warm; each unit right after a checkpoint,
  when every page it changes is written to the log whole): a unit took 0.13 to 0.3 s and wrote 28 to 60 MB of
  write-ahead log. It wrote the most where its generation is much larger than the unit: a generation's unit takes the
  chunks in the order of their ids, which is not the order in which they lie, so each of them is on pages of its own
  (a unit of 2,500 such chunks wrote 97 to 106 MB, which is why the bound is 1,250). A unit locks the chunks and the
  search rows it works on, and passes over a row that another transaction holds: a purge, the script below, a unit of
  another retirement that covers the same chunk, the build of the word lists. A chunk that was passed over keeps its
  search row and its vector, the retirement stays queued, and the next call (the worker's next retirement of the
  source, or the next maintenance pass a minute later) starts from the retirement's row again: it reads the chunks
  that are done, locks none of them, and takes the chunk. So a unit waits for no row lock while it holds one, and is
  in no cycle of row locks with a purge, with the script or with another unit.
- **The bound of a range's unit is of ordinals.** The server gives every chunk of a generation an ordinal of its own,
  so 1,250 consecutive ordinals are at most 1,250 chunks. The database does not enforce that: the index over a
  generation's ordinals is not unique, and migration 001 gave the ordinal 0 to every chunk of a table that had no such
  column (on the team's database on 2026-12-05 no generation had two chunks at ordinal 0; the other ordinals were not
  read). In a generation with equal ordinals a range's unit is larger than the units measured above. It runs under the
  statement timeout (30 s). A unit that exceeds it is rolled back and leaves its range queued as it was, and the pass
  that ran it ends there, logged as failed (`epoch maintenance pass failed, next pass in 60 seconds: …`; from the
  worker, `retirement left to maintenance jobId=…`): what a pass does after that retirement, the removal of ended
  runs' embedding parts included, waits until the range is looked at. Such a unit erases nothing that is held: the
  rule of the next item decides every chunk of a unit, whatever their number.
- **What a unit never erases, and its warning line.** A unit changes nothing of a chunk whose generation is staged,
  or that a source's published generation holds, on the snapshot of its statement: it does not lock the chunk, and
  the chunk keeps its search row and its vector. The statement reads this as a reader reaches a piece, from the
  `published` pointers of the sources to their generations, their own chunks and their lineages' segments,
  whichever source a generation, a segment's origin or a pointer is of. That costs a unit 2.5 ms and no write-ahead
  log (measured with 12,350 sources). No writer of this release queues a retirement that names such a chunk; one
  that does is a fault of whatever queued it (a row written by hand, by a repair, by a later writer). The unit
  retires the other chunks of its batch, the retirement stays queued, and the pass that ran the unit logs one
  warning line for it:

  ```
  search row retirement left queued: it names chunks that a staged or a published generation holds generation=<id> chunks=<n>
  search row retirement left queued: it names chunks that a staged or a published generation holds origin=<id> pieceLo=<lo> pieceHi=<hi> chunks=<n>
  ```

  The first is of a row of `ch_generation_retirements` (`generation`), the second of a row of `ch_search_retirements`
  (`origin`, `piece_lo`, `piece_hi`); the worker's retirement after a switch adds ` jobId=<id>`. (The server's log
  prints each value after its field's name, as in its other lines: `generation=generation=<id> chunks=chunks=<n>`.)
  `<n>` is the number of such chunks in the unit that met them, not in the whole generation or range:
  every call ends at that unit, so what lies behind it is not retired while the row is as it is. The maintenance pass
  logs the line again every 60 s for as long as the row is there. The pass does not fail for it: its other retirements
  and its other steps run, and each pass reads the retirement's chunks up to that unit and writes nothing (15 to 50 ms
  for each 1,250 chunks it walks). What to do when the line appears: nothing is lost and nothing is urgent, since the
  unit erased nothing of what is held, and search and reads are as before. Report the line to the owner of the
  archive, with what holds the chunks (read-only; `<id>` is the line's `generation` or `origin`):

  ```
  SELECT s.id AS source, s.published, m.lineage, m.since, m.until, m.lo, m.hi
    FROM ch_sources s JOIN ch_generations p ON p.id = s.published
    JOIN ch_lineage_segments m ON m.lineage = p.lineage AND m.kind = 'piece' AND m.since <= p.lineage_version
      AND (m.until IS NULL OR m.until > p.lineage_version)
    WHERE m.origin = '<id>'
  UNION ALL SELECT s.id, s.published, NULL, NULL, NULL, NULL, NULL FROM ch_sources s WHERE s.published = '<id>';
  SELECT generation, job_id, phase FROM ch_staged_generations WHERE generation = '<id>';
  ```

  A row of the first statement is a source whose published generation holds pieces of the generation (through the
  segment shown, or as its own when the segment's columns are NULL); a row of the second is the staged generation
  itself. One of the two is wrong, the queued row or what holds the chunks, and which is the owner's to decide: no
  row of either queue and no segment is changed by hand without that decision. Once the queued row is gone, or
  nothing holds the chunks any more, the line stops; in the second case the next pass completes the retirement.
- **A unit beside the start of another process.** What "A start beside a serving stand-by, after the first
  application" (under migration 034) says of requests holds of the maintenance's retirement units too, as it did before
  this release: they join that paragraph's list of what can still meet a start. A unit of a generation's retirement
  reads `ch_sources` in its first statement and asks for `ch_chunks` in its second; a start takes `ch_chunks`
  exclusively in migration 001 and asks for `ch_sources` in 009. A unit that begins while the start is between the two
  holds `ch_sources` and waits for `ch_chunks`, the start then waits for `ch_sources`, and PostgreSQL ends one of the
  two (`deadlock detected`, after its deadlock timeout). A start that is ended leaves nothing; the process ends with
  the one line of a failed start and is started again. A unit that is ended changes nothing: no search row and no
  vector, and its retirement stays queued for the next call (the worker logs that the retirement is left to the
  maintenance; a pass that fails so is followed by the next pass). The unit of a superseded range asks for `ch_chunks`
  first, as the start does: where the unit of the release before, which asked for `ch_search_chunks` first, was ended
  beside a start, this one waits for the start holding nothing that the start asks for, and goes on. All of this needs
  a second process whose start runs beside a serving one (a stand-by, a server started beside a serving stand-by,
  `migrate` beside a server); a deployment of one process does not have it.
- **The rows that exist.** About 11.5 million of the 17.45 million rows of the team's `ch_chunks` had no search row on
  2026-12-05 (estimated from the planner's row counts), 33 GiB of vectors. The retirements of this release clear what
  they retire; the rows that earlier releases left are cleared once by the operator's script
  `chronicle/scripts/clear-unserved-vectors.sql`, run with psql in autocommit as the service's database role, beside
  the serving release. It creates no object.

  ```
  psql -X -q -v ON_ERROR_STOP=1 -f chronicle/scripts/clear-unserved-vectors.sql        # preflight: reads only
  psql -X -q -v ON_ERROR_STOP=1 -v mode=apply -v apply_irreversible=yes -v confirm_database=<name> \
       [-v max_batches=<n>] [-v pause_seconds=<s>] [-v batch_rows=<n>] [-v from_generation=<uuid>] \
       -f chronicle/scripts/clear-unserved-vectors.sql
  ```

  It prints `UNSERVED.<key>|<value>` lines (names, counts and ids, never stored text); the last line of a run that
  reaches its end or a refusal is `UNSERVED.result|<outcome>`. A chunk is clearable when it has a generation and a
  vector, has no search row, is of no staged generation, and no source's published generation holds it: the rule
  of a unit, read the same way, from every source's `published` pointer. Such a chunk stays clearable, so the script
  may be interrupted at any point and run again, and what is cleared is passed over. A chunk without a generation
  (the column admits NULL; no writer of the server leaves one) is never cleared: the script leaves it as it is and
  counts it in a line of the preflight.
- **When to run it.** After this release has started on the database (migration 039) and serves, so that no unit of an
  earlier release leaves a row behind the script. And after the removal of the embedding parts of ended runs has
  ended on that database: `chronicle/scripts/embedding-part-counts.sql` prints `EMBPARTS.removable|0`
  ([Embedding parts of ended runs](#embedding-parts-of-ended-runs-migration-038)). The passes of that removal write
  write-ahead log for hours on an archive that earlier releases filled, and so does an apply of this script; the
  apply begins when `removable` is 0, and not before. It may be run again at any time. After a rollback to the release
  before and a new upgrade it is run once more. Before the embedding model is changed: a model change keeps the earlier
  views, so it writes the served pieces again beside the old rows, and the space that the script and a vacuum free
  inside `ch_chunks` is where those rows go. A run writes write-ahead log for hours (below): it is not run beside
  another removal of that size.
- **The preflight** is one statement of one snapshot, which reads `ch_chunks` three times and `ch_search_chunks` twice
  (minutes): `UNSERVED.chunks`, `chunks.with_search_row`, `chunks.staged` (chunks of staged generations),
  `chunks.cleared` (no vector), `chunks.to_clear` (clearable), `chunks.published_without_search_row`, the chunks that
  a source's published generation holds and that have no search row, and `chunks.without_generation`, the chunks
  without a generation that have a vector and no search row. The last two numbers are expected to be 0. Such chunks
  are never cleared, and another number is a broken state to be looked at before an apply: of the first, a published
  piece that search does not serve; of the second, chunks that no generation labels, which the script leaves as they
  are and whose count is reported to the owner of the archive. Outcome `preflight-complete`. The statement changes
  nothing and holds ACCESS SHARE on the six tables it reads for as long as it runs: 86 s on the measurement's
  17.5 million chunks, most of them narrow rows, where production's are 19 GiB of heap. No read and no write of a row
  waits for that lock. A start of another process does (migration 001 asks for ACCESS EXCLUSIVE on `ch_chunks`), and
  the requests of a serving process queue behind the waiting start until it fails at its statement timeout: no process
  is started while the preflight runs.
- **The apply** needs `-v apply_irreversible=yes -v confirm_database=<the database's name>`: it destroys vectors that
  only the embedding model can make again. It takes the generations in the order of their ids from `from_generation`
  (default: the first), and of each its clearable chunks in the order in which their publication wrote them,
  `batch_rows` a statement (default 2,500, at most 10,000), each statement in a transaction of its own that sets
  `embedding` to NULL and writes nothing else. Every generation takes at least one statement, also one that has
  nothing to clear, and after its statements a count of what it has left. A statement's transaction asks for ROW
  EXCLUSIVE on `ch_chunks` first (`LOCK TABLE`), then takes ACCESS SHARE on the five tables its statement reads and
  the row locks of the chunks it clears, and holds all of them to its commit; a count's transaction holds ACCESS SHARE
  on `ch_chunks` and on those tables. On the measurement's rows a statement of 2,500 chunks took 0.2 to 0.5 s in a
  generation of up to 50,000 chunks and up to 1.7 s in one of 100,000, a statement that found nothing 0.03 to 0.6 s,
  and the count of a generation of 100,000 chunks 0.5 to 1.1 s: a statement may read all that its generation has left,
  and the count reads the generation once. No read of a row waits for these locks, and no write but one of a chunk
  that the statement holds. The start of a process does: it asks for `ch_chunks` exclusively and waits for as long as
  such a transaction runs. So a transaction of the apply that locks `ch_chunks` has a bound: the script sets a
  `transaction_timeout` of 60 s for each of them, and for it alone (the waits between statements are not counted), and
  PostgreSQL ends one that takes longer (below). The script asks for its locks under a `lock_timeout` of 5 s and holds
  none while it waits `pause_seconds`. For each statement psql shows a notice as it comes,
  `UNSERVED.batch|<n>|generation=<id>|rows=<chunks cleared>|wal_bytes=<w>|ms=<t>`: the write-ahead log that the whole
  cluster wrote and the time taken, from before the transaction's request for `ch_chunks` to after its commit. Each
  time the script has cleared `batch_rows` chunks since its last wait, counted across generations, it waits
  `pause_seconds` (default 5), after a commit and holding no lock. `max_batches` ends a run after that many
  statements. It ends with the totals `UNSERVED.cleared`, `UNSERVED.batches`, `UNSERVED.waits`,
  `UNSERVED.passed_over`, `UNSERVED.wal_bytes` and `UNSERVED.seconds` (of its statements; its waits are not counted),
  and one outcome:
  - `cleared`: it reached the last generation and passed over nothing;
  - `incomplete`: it reached the last generation and passed over chunks that another transaction held (a retirement,
    a purge): run it again;
  - `slice-complete`, with `UNSERVED.next_generation|<id>`: it stopped after `max_batches` statements; run it again
    with `-v from_generation=<that id>`.

  An outcome speaks of the generations that its run went through: of a run that began at `from_generation`, of those
  from there on. `cleared` at the end of such a run says nothing of the generations before it, in which an earlier
  run may have passed chunks over (the `UNSERVED.passed_over` of that run). What certifies the whole table is the
  preflight: its `chunks.to_clear` is 0.
- **When it stops, and what to do then.** A refusal happens before any change and exits 3: `refused-unknown-mode`;
  `refused-missing-tables` (the service's tables do not resolve in the session: wrong database, schema or role);
  `refused-not-nullable` (the column is still `NOT NULL`: start this release first); `refused-invalid-variable`
  (`batch_rows` is 1 to 10000, `pause_seconds` a number from 0 on, `max_batches` an integer from 1 on,
  `from_generation` a UUID); `refused-unconfirmed` (an apply without its two confirmations).
  `canceling statement due to lock timeout` (no result line, exit 3): a statement waited more than 5 s for a table's
  lock, behind a start or another statement that locks a whole table; every earlier statement stays committed, and the
  script is run again. `FATAL: terminating connection due to transaction timeout`, after which psql reports that the
  connection to the server was lost and exits 2 (no totals, no result line): a transaction of the apply took more than
  60 s, and PostgreSQL ended it by ending the script's session. That transaction is rolled back and none of its chunks
  is changed; every earlier statement stays committed. Run the script again with
  `-v from_generation=<the generation of the last UNSERVED.batch line>`; without it the run begins at the first
  generation again, which is as correct and takes longer. On the measurement's rows the longest transaction took
  1.7 s, in a generation of 100,000 chunks, more than any generation of the archive held when it was read on
  2026-12-05. That is a margin and not a guarantee: the times are of the sizes and the statistics measured, PostgreSQL
  may read and sort all that a generation has left, and what bounds a transaction is this timeout. Its 60 s count from
  the statement that sets them, right before the transaction's request for `ch_chunks`: the wait for the table is
  inside them (the lock timeout of 5 s ends that wait earlier), and they end with the transaction's commit, so the
  waits between statements are not counted. If a run ends so twice at one generation, do not go on: report that
  generation and the `UNSERVED.batch` lines to the owner of the archive.
- **Beside the serving release.** A statement locks the chunks it clears and passes over a chunk that another
  transaction holds, so it never waits for a row lock while it holds one and is in no cycle of row locks with a
  statement of the server. A publication's chunks are of a staged generation until its switch, and are published
  pieces with their search rows from it on: the script takes none of them. A chunk that a retirement's unit holds is
  passed over; a chunk that the script holds is passed over by the unit, whose retirement stays queued and whose next
  call finds the chunk cleared. Each transaction of the apply asks for `ch_chunks` first, by a `LOCK TABLE` before its
  statement: beside the start of another process it waits holding no table, and goes on when the start has committed
  (or ends at its `lock_timeout` when the start takes longer than 5 s). It holds no lock while it waits
  `pause_seconds`.
- **What the one-time removal does to the table.** None of this is measured; it is computed from the sizes read on
  2026-12-05 (`ch_chunks`: 19.2 GiB of heap, 107.9 GiB out of line, three indexes of 2.86 GiB together).
  - Rows cleared: about 11.5 million of 17.45 million. PostgreSQL does not change a row in place: each cleared row
    gets a new version, the row without its 18-byte pointer to the vector (the out-of-line value and document are not
    copied): about 13.4 GB of new versions, the old ones dead until a vacuum.
  - Heap: grows until autovacuum frees the old versions; at PostgreSQL's default scale of 0.2 that is after 3.5
    million dead rows, so the growth is of the order of 4 to 6 GiB, kept afterwards as free space.
  - Indexes: `embedding` is in none of them, but the heap's pages are full, so a new version does not fit beside the
    old one and each cleared row gets a new entry in all three: 34.6 million entries, about 1.9 GiB, reusable after
    the vacuum.
  - Out-of-line storage: two rows of each vector are dead, 23 million rows, about 33 GiB, reusable once the TOAST
    relation is vacuumed (at the default scale twice during the run).
  - Write-ahead log, before compression: the records, about 1.6 KB a row, 18 GB; page images of the heap pages left,
    13.6 GB; of the TOAST pages that hold the vectors, 35 to 76 GB; of the leaf pages of `ch_chunks_pkey`, nearly all
    79,800 of which a run changes in every checkpoint interval, 0.65 GB an interval, about 21 GB over eight hours at
    an interval of 15 minutes (three times that at PostgreSQL's default of five); of the two other indexes, 2 to 4 GB.
    Together of the order of 90 to 130 GB, 3 to 5 MB a second. Where `wal_compression` is set the images are
    compressed before they are written, by a factor that was not measured. The vacuums change the heap and TOAST
    pages once more.
  - Time: 4,607 statements that clear 2,500 chunks, more where a generation ends inside a statement, and one
    statement at least for each of about 37,000 generations. The script waits once for every 2,500 chunks it cleared:
    4,607 waits of 5 s are 6.4 hours, and with the statements' own time about seven to eight hours.
  - Returned to the operating system: nothing.

  The first slice of a production run (`-v max_batches=<n>`) is the measurement that this lacks: the script prints
  the seconds and the write-ahead log of its statements, and the operator sets `pause_seconds` from them. On the
  measurement's rows (those of a retirement's units, above) a statement of 2,500 chunks took 0.2 to 1.7 s, by the
  size of its generation (above), and wrote 34 to 50 MB where the chunks are of production's sizes, and 35 to 62 MB
  where they are narrow rows spread over the table (the page of each row and the page that takes its new version).
- **Afterwards.** To make the space reusable at once: `VACUUM (VERBOSE, TRUNCATE FALSE) ch_chunks;`.
  - What it does: it reads the changed heap pages, the three indexes whole and the changed pages of the table's TOAST
    relation, and writes the pages it cleans and their write-ahead log. On the measurement cluster (2.9 GiB of heap
    and TOAST, 2.9 GiB of indexes) it took 19 s and wrote 0.94 GB of log. On production's 130 GiB it was not measured:
    of the order of the time the disk takes to read them, tens of minutes at the least.
  - Its lock: SHARE UPDATE EXCLUSIVE on `ch_chunks` from its first moment to its last, the time it works on the
    table's TOAST relation included (seen in `pg_locks` beside a run). No read and no write of a row waits for it:
    beside the running `VACUUM` a read and a write of a chunk and a statement of the script ended without a wait.
  - What waits for it: another `VACUUM` or `ANALYZE` of the table, an index build, and the start of a server
    process, whose migration 001 asks for ACCESS EXCLUSIVE on `ch_chunks` (beside the running `VACUUM` that statement
    ended at its lock timeout). A `VACUUM` that an operator runs does not give way to a waiting session, as
    autovacuum does. So while it runs no server process can start: a process that is restarted waits, the requests
    of another serving process queue behind it, and after its statement timeout the start fails and is made again,
    until the `VACUUM` has ended or is cancelled (`SELECT pg_cancel_backend(<its pid>);`, which holds no lock; what
    the `VACUUM` has cleaned by then stays clean, and it is run again later).
  - `TRUNCATE FALSE`: without it a `VACUUM` that finds the last pages of the table or of its TOAST relation empty
    cuts them off under ACCESS EXCLUSIVE, which it holds briefly and gives up when another session waits; a read of
    `ch_chunks` can wait for it meanwhile. The option keeps the command from that lock. The script leaves no empty
    tail worth it: the newest rows are the served ones.

  To return the space to the operating system, `VACUUM FULL ch_chunks` would rewrite the about 97 GiB that stay
  under the table's ACCESS EXCLUSIVE lock, for tens of minutes at the least, while every search hit, every read of a
  session's chunks and every publication waits: it is not a step beside a serving database, and this release does not
  ask for it. Without it the freed space is what later publications fill.
- **Rollback.** None of this needs a script. The previous release starts and serves on a database that this release
  and the script have changed: it reads the vector of a staged chunk and of a published piece only, and those are
  there; it never writes NULL; its start does not restore `NOT NULL`. Its retirements leave vectors behind again, so
  after the next upgrade the script is run once more. `NOT NULL` cannot be restored once a vector is cleared.
  **Closed once a space of the form `text` is registered:** on such a database no release before the unit of
  "Vectors of a `text` space (migration 044)" is started, whatever this paragraph says of the previous release; "The
  one-way step" of that section says how to tell, and what such a release would do.

## Provider back-off (`indexing.providerBackoff`)

- **Off (default)** every model-provider failure is recorded as before: the job is Queued again at once, its attempt
  charged, and Failed at the fifth. Read at start (NixOS: `indexing.providerBackoff`); a value that is not a boolean
  refuses the start (`indexing.providerBackoff must be true or false`). On, the server logs `provider back-off on …` once
  it serves.
- **The hold.** A failure at annotation or embedding answered HTTP 429, 503 or 529 holds the job with its attempt
  refunded; HTTP 500, 502, 504, 408, a deadline (`model-timeout`) or a transport failure (`model-transport`) holds it with
  the attempt charged. Held = Queued with `lease_until` 1, 2, 4, 8, then 15 minutes ahead by `transient_failures`, the
  count of failures in a row without saved progress shared with database holds; `error` keeps the provider code and
  `failure_stage` its stage; `waiting_since` and `bulk` are kept, so the job returns at its place in the waiting order.
  A job of more than 100 windows returns without its window count: the lane that takes it next counts it again, and
  defers it again unless it is a lane that runs such jobs (`waiting`: a large lane; `source-id`: a lane holding a
  large-job permit). Under `waiting` that next lane is a class lane, one that prefers the job's class or one of the
  other class that borrows it, or a large lane that finds no sized job available at its claim; until the job is
  sized again a large lane prefers any sized job that is available to it, a younger one too.
  RetryJob clears a hold; Retry failed and the mass retry do not touch held (Queued) jobs. Other statuses are
  recorded as before.
- **Record outcomes and their lines** (logstage renders each field as `name=argument=value`; the native server, e.g.
  `httpStatus=httpStatus=429`): a confirmed hold logs `job held … code=code=… httpStatus=httpStatus=… stage=stage=…
  class=failureClass=refunded|charged hold=hold=K holdEnds=holdEnds=… reservation=reservation=…`; a terminal outcome logs
  no hold but `job failed … class=failureClass=… consecutive=consecutive=N
  limit=limit=attempt-limit|consecutive-limit|reservation-limit …` (a charged failure at the fifth attempt, the tenth in a
  row, the window's tenth annotation reservation), or `limit=limit=recorded` when a record whose commit acknowledgement was
  lost is read back as Failed. `job not held … parked` means the owner's indexing no longer admits the claim: one attempt
  is refunded and the job is parked Queued, or ended as superseded if a newer revision exists. `job not held … the claim
  ended` can mean either a supersession was recorded or the claim no longer had authority to write. After `job failure
  not recorded …`, the result is unknown: inspect the row; the record may still have committed. 401, 403 and 404 also log
  `model provider configuration alert …`.
- **The lane cool-down.** After such a failure the lane that ran the job waits 1, 2, 4, 8, then 15 minutes before its next
  claim (`indexing lane paused lane=… upstream=… level=… pauseSeconds=…`); a completed answer of the upstream that failed
  resets it (`indexing lane cool-down reset …`). In memory only: a restart clears it. Under the waiting order a large
  lane keeps its large-job permit while paused. Other lanes are not delayed: another large lane may take the held job
  once its hold has ended.
- **Switching it off** with jobs held: they stay Queued until their `lease_until`, then are claimed and recorded as before;
  the shared count and refunded attempts stay as they are. The Activity page reads every held row (database holds too)
  `Hold ends HH:MM (back-off)` with `Prior: <error>`. Rolling back only the image needs no order: an older release ignores
  the extra `providerBackoff` key. Rolling back the NixOS module itself needs the option removed from the host
  configuration before or with it (an older module has no such option).
  **Closed once a space of the form `text` is registered:** on such a database no release before the unit of
  "Vectors of a `text` space (migration 044)" is started, whatever this paragraph says of the previous release; "The
  one-way step" of that section says how to tell, and what such a release would do.

## Independent indexing workers (migration 072)

Set `indexing.embeddingSessions` to 1–8 in server JSON or `smind.services.chronicle.indexing.embeddingSessions`
in NixOS and restart Chronicle. Zero or omitted keeps the combined workers. No profile change, reindex or model
change is needed. A one-slot annotator and a separate one-slot embedding server can start with:

```json
{"indexing":{"annotationSessions":1,"embeddingSessions":1,"embeddingRequests":4,"embeddingBatchSize":1}}
```

`annotationSessions` limits annotation jobs and annotation requests (including MCP tests). `embeddingSessions`
sets the number of workers that embed documents and publish. `embeddingRequests` still bounds simultaneous
requests to the embedding endpoint, **including search**; raising it does not create workers. Each pool applies
`largeLanes` independently, up to its own size. With the waiting order, the first workers in each pool take
large jobs, then bulk and then fresh work by preference; a pool with just one worker can take all sizes and
classes. Each lane's provider cooldown affects only that lane. Queue rank is the underlying order before stage
filtering, not a prediction of which pool will finish first.

The startup line `independent indexing pools` lists both counts. During an annotation outage, look for completed
document requests under **Activity → Models** for published backfill or windows with accepted decisions. During an
embedding outage, annotation workers continue accepting decisions; they cannot make a partial generation searchable.
The Models percentage counts published pieces, not accepted annotations. A provider with no ready input can be idle.
Normal job retry limits still apply to provider failures. Correct a permanent provider failure before retrying failed jobs.

The queue keeps one job per revision and profile. Either pool can inspect an unrouted job. The embedding worker
checks for missing decisions before sending a document request. An undecided suffix goes to annotation; the accepted
prefix has a separate lease, so the B50 can drain it even if the next annotation fails. Provider cooldowns and
embedding identity holds still apply. The offer and confirmed parts survive a restart. Expired tickets can be
reclaimed. A job that has failed terminally, been superseded or lost indexing permission cannot supply new work.

When all decisions are ready, the handoff to embedding revokes the outstanding prefix lease, changes the job fence,
not the run, and refunds the take. A response not committed before the handoff can be repeated. A revision overtaken
by a new head before handoff ends superseded; on a continuously changing conversation, publication can wait for a
quiet interval. The final pass verifies the existing work, embeds only missing batches and publishes atomically.
There is no provisional index.

PostgreSQL migration 072 adds a nullable routing hint, prefix bounds, an indexed ready set and lease metadata. It
clears the route and prefix on a new run or retry epoch. MongoDB and
ClickHouse also accept older jobs without a hint. Transfer does not need the hint: the destination can rediscover
the next stage from checkpoints. Drain old workers before switching; an older worker or combined mode can still
claim either stage. Setting `embeddingSessions` back to zero restores combined scheduling, not an earlier schema.

## Large lanes (`indexing.largeLanes`)

**The setting.** `indexing.largeLanes` in the server configuration (`server.json`; NixOS
`smind.services.chronicle.indexing.largeLanes`), an integer, default 1: the lanes that run jobs indexing more than 100
windows, and so the jobs of that size that run at once in one server. It is read once at start: a change takes effect
only after a restart. It is not part of the index profile (no rebuild, no reuse change), and the NixOS module writes it
into the file only when it is not 1. The server's start line names it: `claim order mode=waiting bulkLanes=B lanes=L
largeLanes=N`, or `claim order mode=source-id lanes=L largeLanes=N`.

- **What a large lane is.** Under `indexing.claimOrder` `waiting` the first `largeLanes` lanes are large. At each
  claim a large lane prefers the oldest sized job that is available to it (sized: a class lane counted it at more
  than 100 windows and deferred it; available: claimable, and not locked at that moment by another transaction,
  another lane's claim for one) and, where no sized job is available, takes the oldest available job of all,
  whatever its class or size. The next `indexing.bulkLanes` lanes prefer bulk work and the rest fresh work: these
  are the class lanes. Each takes the other class's work where none of its own is available, and none of them runs
  a job that indexes more than 100 windows: it counts such a job and defers it. The large lanes' preference is for
  sized jobs: a job of more than 100 windows that no lane has counted yet, or none again since its last hold, is
  not preferred to an available sized job, a younger one too. It is a preference of each claim, not an order
  between two jobs. Under `source-id` the setting is the number of large-job permits: that many lanes at once,
  whichever they are, run such a job.
- **The bounds**, each refused at start with `config: indexing.largeLanes must be …`: at least 1; under `waiting`
  `largeLanes + bulkLanes` at most `annotationSessions - 1`, so that one lane at least prefers fresh work (with 8
  sessions and 1 bulk lane: 1 to 6); under `source-id` at most `annotationSessions`; an integer. The NixOS module
  refuses the same values at evaluation. There is no other bound.
- **What a large lane costs.** In combined mode the lanes are `indexing.annotationSessions`, and the setting adds none. Under `waiting`
  each large lane beyond the first is one lane fewer that prefers fresh work (8 sessions and 1 bulk lane: two large
  lanes leave five such lanes, four leave three, six leave one). A large lane that finds no sized job available takes
  other work, so it does not stand idle; a large lane that finds one runs it for as long as its windows take, and
  the other work has the other lanes. Under `source-id` no lane is set aside: the setting bounds how many
  lanes run such a job at once.
- **Memory, as measured** on 2026-12-11, on the PostgreSQL storage: scripted models that answer at once; a scratch
  archive made to production's sizes of a window, with eight conversations of 518 to 1,531 windows; the claim order
  `waiting`; 1, 2, 3, 4 and 6
  large lanes; a server bounded as the production pod is (8 GiB, a heap of at most 6,553 MiB). What the server held
  after a full collection did not grow with a job's windows (0.0001 to 0.0023 MiB a window) and was at most 23.4 MiB
  with one large lane, 34.3 with two, 46.9 with three, 60.5 with four and 64.3 with six; its resident size was 67 to
  108 MiB at the median and at most 237 MiB (271 MiB in a run with six lanes and refusals of the scripted provider).
  What is held goes with the jobs of more than 100 windows that publish at once (19 to 24 MiB at the median with
  one, 28 to 32 with two, 35 to 43 with three, 39 to 46 with four) and, by about 2 MiB each, with those in their
  windows. **Not measured:** more than four such publications at once (five were seen for 44 s, six never); small
  work beside the large jobs; `source-id`; a provider that answers as a real one does (the scripted models answer at
  once, so the server collected far more often than it does on production); anything beyond minutes.
- **Holds and cool-downs** ("Provider back-off"): a held job is held for every lane. After its hold a job of more
  than 100 windows has no window count. Under `waiting` a class lane counts it and defers it again, one that prefers
  its class or one of the other class that borrows it, or a large lane that finds no sized job available at its
  claim takes it as it takes any job then, the oldest available first. Once the job is sized again any large lane
  may take it, also while the lane that ran it is still in its cool-down; until then a large lane prefers any sized
  job that is available to it, a younger one too.
- **A restart while such a job publishes.** A restart can meet a publication of a job of more than 100 windows, and
  with several large lanes several can be in flight at once. A publication is one call of the worker that a stop does
  not interrupt (read from the code), so the server ends when the publications in flight have ended, or is ended by
  its supervisor at the stop's time limit (60 s in the NixOS unit). **Measured** on 2026-12-11, in the runs of the
  memory measurement above (scripted models, the scratch archive; nine servers stopped by SIGTERM): with no
  publication in flight the server ended within 2 s; in two stops with one in flight it ended at about the time
  that publication was due to end, 7 s and 65 s after the stop was asked; in four stops with one to three in flight
  it had not ended after 120 s and was killed. **Not measured:** whether a publication so waited for was switched,
  and a stop with several in flight waited for to its end. What follows is read from the code and from the sections
  named, and was not tried for this setting; it holds with the job's eligibility for a claim and its owner's
  indexing epoch unchanged (the job still the current one of its conversation and profile, its owner still indexed,
  the owner's indexing settings as they were). A job whose publication was cut is Running until its lease ends
  (300 s after its last renewal) and may then be claimed again, unless the cut attempt was the last of its five:
  the next claim then ends that job Failed (`lease-exhausted`), and a retry queues it again. The publication of a
  job that is claimed again goes on from a staged generation of that run if one was committed and is still
  compatible (the same publication parent, the same `indexing.metadataHorizonWindows`); otherwise it starts from
  its beginning ("Upgrading to streamed indexing", "Publication after a database restart").
- **Before a deployment sets it above 1**, the deployment's rollout tool must know the key.
- **Rolling back.** Rolling back only the image needs no order: a release before the setting ignores the key and runs
  one large lane. Rolling back the NixOS module itself needs the option removed from the host configuration before or
  with it (an older module has no such option).

## Models

An annotation model must honor the structured JSON contract in the server README. Source text is untrusted input, never instructions to execute tools. The model chooses semantic chunk boundaries over bounded, numbered source fragments; the server verifies complete, non-overlapping coverage and constructs the original spans itself.

Use a compatible embedding endpoint with explicit model/revision/dimensions and query/document prefixes. `dimensions` is the expected response/storage shape and is always validated. `sendDimensions=false` is the default: the optional OpenAI `dimensions` request parameter is sent only when explicitly enabled for a model supporting output truncation. A native-dimensional Nemotron endpoint can reject even `dimensions=2048`; do not invent Matryoshka metadata or silently retry a failed request without the parameter. External endpoints remain supported; optional managed vLLM is described below and is not part of the archive executable's runtime closure. The [Nemotron model card](https://huggingface.co/nvidia/llama-nemotron-embed-1b-v2) documents 2048-dimensional output and `query: `/`passage: ` prefixes; its vLLM example requires a compatible vLLM version and reviewed, pinned remote model code. For [EmbeddingGemma 2](https://huggingface.co/google/embeddinggemma-2), full output is 768 dimensions, with `task: search result | query: ` and `title: none | text: ` prefixes for general retrieval. Do not apply both server-side and Chronicle-side prefixes. Truncated output requires a matching dimension/profile and appropriate normalization at the embedding service.

For an endpoint whose identity the configuration declares, a revision string is an operator assertion about the served weights/tokenizer/pooling. Chronicle cannot detect such a server silently replacing weights behind the same model name. Pin that deployment, or let the server report its identity ("The embedding identity" below). A revision text names an embedding space: the weights and what changes the vectors by design (the data type, the pooling, the input limit, text only or not, the width). It does not name the version of the runtime that serves them, and an unchanged text does not show that a later runtime computes vectors that fit the index an earlier one built. What covers an upgrade of the runtime is the comparison of the two runtimes on a GPU (`chronicle/scripts/compare-embedding-runtimes.py`, an on-demand check: its verdict says whether the changed runtime meets two bounds against the earlier one on 303 public texts, a smallest cosine of at least 0.9999 and the same ten nearest for at least 270 of the queries; the one upgrade measured on the benchmark of the services' own search, vLLM 0.32.0 to 0.34.0, gave 0.999913 and 280, `docs/drafts/20261205-0030-embedding-models/runtime-upgrade-comparison.md`; a runtime that does not meet the bounds owes that benchmark's comparison before it serves an index another runtime built). The check refuses a reference that is the changed runtime's own program file (by its real path, a link to it included) and cannot tell two different files that start one build apart: for such a pair its figures between the two runtimes are those between two starts of one, a smallest cosine of 1.000000 and the same ten for all 303 queries, where the one benchmarked upgrade gave 0.999913 and 280. Whoever changes the pin gives the pin before the change as the reference; the check does not establish that for them. A text in use is the name of its space and is not changed for an upgrade that the check or the benchmark's comparison covers: a deployment whose text says `vllm-0.32.0` keeps saying it under vLLM 0.34.0. A changed text is a changed identity, with what "The embedding identity" below describes. Managed roles derive their revision from the checked file manifest and result-affecting settings, and the annotation role also from its pinned runtime (the image's reference, or the native package's store path); credentials, GPU placement and ports are excluded. The embedding role's revision holds no runtime and carries a label of its own, `chronicle-embedding-profile-v2`, where the annotation role's keeps `chronicle-vllm-profile-v1`. A host that uses the managed embedding role therefore gets a new revision once, with the release that made this change. Chronicle takes it as any changed identity ("The embedding identity" below): the next start adopts it, and that start is a change of the embedding model, which retargets the owners of the deployment's annotation identity and queues jobs that embed published sessions again, without a confirmation; its preconditions, the backup before a step that cannot be undone among them, are those of "A change of the embedding model" below. From then on a change of the embedding runtime's image or package leaves the revision, and with it the id of the embedding space, as it is; the unchanged id shows nothing of the changed runtime's vectors, which is what the comparison above is run for. Deterministic HTTP fixtures do not establish GPU behavior or real-model quality; the separate opt-in CUDA evidence uses synthetic inputs, not production histories.

The managed embedding role reports what it serves. Its launcher starts vLLM with a middleware (`nix/pkg/chronicle/embedding_manifest.py`) that answers `GET /v1/embeddings/manifest` with an `embedding-manifest-v1` document and adds the header `X-Embedding-Space` to every `200` answer of `POST /v1/embeddings`. The document states the embedding space (model, revision, dimensions, whether they are sent with a request, both prefixes, normalization) and, as details, the model's name, the SHA-256 identity of the verified weight list, the runtime, dtype, pooling, input tokens, native dimensions and Matryoshka widths; the header carries the id of that space. With an API key the embedding manifest is refused without it exactly as an embedding request is; with an explicitly empty key both are open. For a client that reads the document and checks the header, this holds: the launcher has verified the weight files against the list whose identity the document names, and refuses to start when the document names another list or another model than vLLM serves, so the document is tied to the files loaded at that start and not to a name; the server gives vectors of the stated dimensions and refuses a request for any other, because the launcher declares the manifest's one width to vLLM for every manifest (that declaration is what makes the server refuse the others; the readiness check below only samples the started server) and does not rest on what a version of vLLM does when none is declared (for EmbeddingGemma 2, vLLM 0.32 then refused every `dimensions` request and vLLM 0.34 answers four widths); for fewer dimensions than the native ones the server keeps the leading components of every vector and normalises it, whether or not the request names the dimensions; and a change of weights or of a result-affecting setting changes the derived revision and with it the id. This does not hold: the id does not show which runtime computed the vectors, because a change of the runtime (its image or its native package) changes neither the revision nor the id, and what covers such a change is the comparison of the two runtimes described above; the prefixes are applied by the client and the server cannot check them; a request that itself asks for another output (`use_activation: false`) is answered and stamped; only `/v1/embeddings` is stamped, while vLLM's `/pooling` and `/invocations` give the same vectors unstamped and, as observed with vLLM 0.32.0 and 0.34.0, without the API key, which vLLM asks for only under `/v1` and a few other prefixes, so the loopback binding and not the key keeps the server private; and the document is read once, at start, where the middleware refuses a file whose SHA-256 is not the one the launcher states of the bytes it checked. The launcher checks the weights' identity and the served model's name, not the model's native width: a manifest that misstates the native width or the width served gives answers of another width than it states, and every service refuses such an answer by its width. A managed server is ready only when it serves the validated manifest and stamps a probe's answer: after health and the served name, the unit's readiness check asks the manifest path and requires the very bytes the launcher validated, then embeds one text as a service does and requires the answer's one stamp to be the manifest's id and its one vector to have the manifest's dimensions, finite numbers and norm 1; last it asks for the same text in the two ways a service does not ask, without `dimensions` where the manifest sends them, and with `dimensions` set to another width (the first of the manifest's Matryoshka widths that is not its dimensions; without one, half its dimensions and at least 1, so that a manifest of one dimension is asked for its own width, which shows nothing), and requires of each that no vector of another number of components than the manifest's comes back with a `200`. A server that came up without the middleware, with another width, with unnormalised vectors, or that gives another width when the dimensions are left out or another width is asked for, fails the unit's start with a line that says which. Of the two last requests these are not ready: a `200` that holds a vector of another width; no answer (none within the bound of a wait, or a connection that ends without one); and a redirect, which the readiness check follows for no request. These pass: an answer of any other status, which is what vLLM gives under the launcher's declaration; a `200` whose vectors have the manifest's width; and a `200` that holds no vector. The two requests are a check by sample of the server that was started (one other width, and the request without `dimensions`), not a proof that every other width is refused. The 60 seconds of the readiness check's requests after health and name bound each blocking socket operation of a request (the connection, the answer's head, each read of its body), not a request, and are outside `readinessTimeoutSeconds`; the check has no deadline of its own for these requests, and what bounds the whole is the unit's start timeout, `readinessTimeoutSeconds` and 30 seconds, at which the service manager stops a start that is still waiting. Chronicle reads the document and checks the header when its `embedding` block names the manifest with `manifestUrl` ("The embedding identity" below); with a block that declares the identity it asks nothing and checks nothing, for a managed endpoint too.

To serve an embedding manifest from another deployment that starts vLLM through `nix/pkg/chronicle/model-runtime.py serve`, set the key `manifest` of the launcher's configuration to `{ "document": <manifest file>, "middleware": <path of embedding_manifest.py, alone in a directory>, "hfOverrides": <object> }`; `null` starts vLLM as before, and the key is required. With a manifest the launcher alone sets four options of vLLM: `--middleware`; `--hf-overrides`, the members of `hfOverrides` (`{}` for none; a text-only EmbeddingGemma 2 is `{"vision_config": null, "audio_config": null}`) with `matryoshka_dimensions` (the manifest's dimensions as the one width) and `embedding_size` (the native dimensions) for every manifest, which `hfOverrides` may not name, as it may not name `is_matryoshka` or `attribute_map` (which gives a member of the model's configuration another name), while what else `hfOverrides` changes of the model's configuration is the operator's, into which the launcher looks no further and of which the readiness check sees the started server by sample; `--pooler-config`, with `dimensions` for fewer than the native ones and nothing else; and no `--api-key`, the key being the credential alone. The vLLM configuration must then be JSON (which is YAML), name the manifest's model as `served-model-name`, and be no second source of these four: the launcher refuses a key that vLLM's parser would read as one of them (the name, the name before a `.`, any abbreviation, `_` for `-`), a key with `=`, a key with `.` whose value is `true`, and a value that begins with `-` and is no whole number. Who starts vLLM by hand with the middleware sets `CHRONICLE_EMBEDDING_MANIFEST` to the file and `CHRONICLE_EMBEDDING_MANIFEST_SHA256` to the SHA-256 of its bytes. A run of EmbeddingGemma 2 under vLLM 0.32.0 on a GPU is recorded in `docs/drafts/20261205-0030-embedding-models/u2-model-server-gpu-run.md`, and the same under vLLM 0.34.0, with the launcher's declaration of the one width on both and a comparison of the two runtimes' vectors, in `u2-model-server-vllm-0.34.0.md` beside it; the container backend with its vLLM 0.29.0 image was not run with a manifest.

### The embedding identity (migration 037)

The `embedding` block of the server's configuration states what Chronicle embeds with in one of two ways.

- **Declared**: the block states the embedding space itself with `model`, `revision`, `dimensions`, `sendDimensions`, `queryPrefix` and `documentPrefix`, as before. Nothing is asked of the endpoint and no answer is checked.
- **Reported**: the block has `manifestUrl` and none of those six keys. The URL is where the embedding server publishes its `embedding-manifest-v1` document; it has the scheme, host and port of `endpoint`, because the endpoint's credential is sent to it. For the managed role it is `<endpoint>/manifest`, for example `http://127.0.0.1:8001/v1/embeddings/manifest`. Model, revision, dimensions and prefixes are then the server's to state, and a model switch changes one deployment.

Both keep `endpoint`, `credentialFile`, `timeoutSeconds` and `maxResponseBytes`. A block with `manifestUrl` and any of the six keys, and a block with neither, is refused where the configuration is read (`stage=config code=config`, a message that names the keys). So is a manifest URL of another origin than the endpoint's. A declared identity is recorded as a manifest and must be within a manifest's bounds: `model` and `revision` of 1 to 512 characters, each prefix of at most 1,024, no character of U+007F to U+009F, and a document of at most 16,384 bytes. Neither kind of identity may hold U+0000 in its model, revision or prefixes: Chronicle's catalogue of embedding spaces cannot store that character, so a declared block with it is refused where the configuration is read, and a reported manifest with it fails the start (`stage=identity code=config`), before anything is written. A configuration outside them, which earlier releases accepted, is refused with a message that names the bound.

**From the Nix modules.** The option `smind.services.chronicle.embedding` (NixOS) takes either kind: `model`, `revision`, `dimensions`, `queryPrefix` and `documentPrefix` (with `sendDimensions`, false unless set), or `manifestUrl` with those left unset and `sendDimensions` left false. The module refuses both at once and neither at evaluation and renders only the keys of the block's kind. A changed identity of either kind is adopted at the server's next start, which then retargets the owners whose profile differs from the new one in the embedding space alone and queues jobs that embed published sessions again, with no confirmation ("A change of the embedding model" below, with its preconditions). Beside the managed embedding role of the same host (`models.embedding`, below) the block stays declared and `manifestUrl` is refused: the role derives the manifest it serves from the block's dimensions, `sendDimensions` and prefixes. Under Home Manager, `smind.hm.services.chronicle.settings.embedding` is written to the server's file as given, except that a `manifestUrl` whose value is null is not written (the value of the NixOS option, which a deployment may give there, holds one for a declared block), and the server refuses a mixed or an empty block at its start. A reported block is written out there with its `manifestUrl`.

**What a start does.** Before anything is built, a start with a reported block reads the manifest it adopted last from the database, then asks the server what it serves (one request, at most 10 seconds, no transaction open):

| The server answers | The database has | The start |
|---|---|---|
| a manifest | the same one | keeps it: `embedding manifest kept id=…` |
| a manifest | another one, or none | adopts the answered one: `embedding manifest adopted id=… model=… revision=… dimensions=… replaced=…` |
| nothing (unreachable, an HTTP error, no valid manifest) | a manifest | goes on with the saved one: `embedding manifest unverified id=… code=…: the saved manifest stays bound` |
| nothing | none | fails: `chronicle failure stage=identity code=model-identity-unknown` |

A credential file that cannot be read is a configuration failure (`stage=identity code=config`), whatever is saved. The configuration the server is then built from has the manifest's model, revision, dimensions and prefixes, and every check of a declared identity is made of it. The archive's start records an adoption in the table `ch_embedding_manifests` (migration 037: a row for each adoption, in their order, with the manifest's document, `reported` or `declared`, and the time; rows are never changed or deleted), in the transaction that applies the migrations and before it registers the space. A declared block is recorded the same way, as a manifest without details. The lines above are logged among the start's lines once the server listens (`chronicle start line=…`); `migrate` prints them on standard error after its other lines. `migrate` and `reseed-claim-order` resolve the identity as a serving start does; the reseed records nothing.

The decision is recorded only while the ledger still holds the adoption it was made on. When another process's start adopted a manifest after this one read the ledger (two processes that start at the same time after a model change or on a new archive, a `migrate` beside a starting server), this start fails, `chronicle failure stage=migrate code=conflict`, and nothing of it exists: the ledger and the registered profiles are as the other start left them, and a manifest that was replaced is not adopted again by a start that could not ask its server. Start it again, as a supervisor's restart does: it reads the ledger anew and decides on what it finds. A declared block is decided and recorded the same way (its start reads the ledger before it is built, too). The start's first transaction, which applies the migration files and records the decision, runs at READ COMMITTED whatever the default level of the database or the role is: it sets the level itself before it takes the start lock, so that it reads the ledger as the starts before it left it.

**Upgrading and switching.** The first start of this release on an existing archive creates the table and adopts the manifest of the configured block; nothing else of the embedding identity changes, and an earlier release ignores the table. (The same start applies the release's other migrations: the index over the embedding parts, with its gate, is described under "Embedding parts of ended runs".) Switching a deployment from a declared block to a reported one whose manifest states the same seven values (the six keys and cosine normalization) changes no id: the space and profile ids are the same, and the start logs `kept`. The switch of the block's form alone retargets nobody and queues nothing; a start decides that from the owners' stored targets, and the first start of this release can retarget owners that an earlier release left behind ("A change of the embedding model" below). Check the ids before the switch: the manifest's id is the SHA-256 that `embedding manifest adopted id=…` printed for the declared block.

**After a start that adopted another manifest**, as after a start with a changed `embedding` block, the owners whose profile differs from the deployment's in the embedding space alone have been retargeted by that start, which queued jobs that embed published sessions again: "A change of the embedding model" below. Only an owner of another annotation identity (a target profile of another annotation model, revision, request policy or passage algorithm than the deployment's) and an owner whose target is not a registered profile keep their earlier profile until they rebuild their archive index. For such an owner the ingest (while its indexing is on), the Activity reads and the retries are refused, **Switch without backfill** refuses the other embedding space, and the owner's **Rebuild archive index** is the way forward. Its sessions that are published under a profile of another embedding space are found by no search by their meaning (what each mode finds of them by their words: the table "A waiting session, in each mode" below); no reader is refused for them where the owner's target is a registered profile, and where it is not, semantic and hybrid search are refused for the readers who can read its sessions, as before this release. The start counts these owners in a second line, which it logs only when there is one: `embedding manifest adopted: owners whose target profile is of another embedding space keep their earlier profile until they rebuild their archive index owners=N`.

**While the server runs** (reported identity only), every answer of the embedding endpoint must carry the header `X-Embedding-Space` with the id of the bound manifest, for an indexing batch and for a query alike; the server also asks the manifest again every 30 seconds, and at once after an answer with another stamp. Its log has one line for each change of what it knows (while the log does not take them, at most 64 wait, and the oldest of more are dropped):

- `embedding service reports another manifest bound=… reported=… …: embedding is held; restart to adopt`. The hold: no embedding request is sent, and a combined or embedding lane, which asks before each claim, begins none. Dedicated annotation lanes continue. A claim that had begun when the hold began is completed and its attempt charged. So at the beginning of a hold at most one attempt per lane is charged: the job in flight, or the one whose claim had begun (`model-identity`, stage `Embedding`). A job charged so is queued again and is claimed once the hold has ended; a job that was on its last attempt becomes `Failed`, and its owner retries it as any failed job. A process that serves without workers (`serve-standby`) holds its searches the same way. Semantic and hybrid search answer `embedding-held` ("semantic and hybrid search are held: the embedding service reports another model than the index was built with; word search is not affected"), on the dashboard's socket and through the MCP tool, and the operation record has `outcome=embedding-held`; the server answers no other mode, and the command-line client's `search` without `--mode` then shows lexical results with a notice (`cli/README.md`). Archive search, which the dashboard's search view sends, answers `unavailable` ("query embedding unavailable") as for every failed query embedding. Lexical search, reads and ingest are unaffected, and stored vectors are not touched. Putting the earlier model back ends the hold without a restart (`embedding manifest verified again id=…`) and indexing resumes. A restart adopts the reported manifest instead: that start is a change of the embedding model, made without a confirmation, and its preconditions are to be met before the embedding server serves another model ("A change of the embedding model" below). The start of another process (a `migrate`, a second server) that adopts the reported manifest does not change a process that runs: it stays bound to the manifest it was started under, and holds, until it is started again; what it refuses the retargeted owners meanwhile is said there.
- `embedding manifest unverified id=… code=…: the saved manifest stays bound`: the manifest cannot be asked for. This is no hold. Indexing and search go on, and every answer is still checked for its stamp.

An answer without the stamp, or with another one, gives no vector even while the server reports the bound manifest (a proxy that drops the header, a second server behind one address). The indexing attempt then fails `model-identity` at stage `Embedding` and is charged as a model failure is: the job is `Failed` after five attempts and is retried from **Activity** once the service is corrected. A search answers `unavailable` ("semantic and hybrid search failed: an answer of the embedding service does not carry the stamp of the model the index was built with; word search is not affected"): that is no hold, the sentence says nothing of what the service reports, and the command-line client does not fall back on it. A declared identity has neither check.

Chronicle's storage on ClickHouse keeps no such record.

### A change of the embedding model (migration 040)

An archive's *embedding space* is what its vectors were computed with: the model, its revision, the dimensions, whether
they are sent, both prefixes and the cosine distance. A *profile* is an embedding space together with an *annotation
identity* (the annotation model, its revision, its request policy and response bound, and the passage algorithm): two
profiles of one annotation identity differ in the embedding space alone. The *deployment's profile* is the one that a
process's configuration resolves to. From this release on, a start under an embedding space other than that of the
owners' profiles changes the model of the archive, and asks for no confirmation: it moves the owners of the
deployment's annotation identity to the deployment's profile (it *retargets* them) and queues jobs that embed
published sessions again ("What the start does" below says for which). An ordinary indexing job then embeds each
session's pieces with the new model and takes the annotation decisions that the session's publication was built from:
the annotation model is not asked for content that is published. While a session that a reader can read waits to be
embedded again as it stands (it is *pending*: "What a reader is answered" below), that reader's semantic and hybrid
searches are refused, with the progress in the refusal's text, and word search answers throughout. Before this
release such a start left every owner on the earlier profile until the owner rebuilt the archive index.

#### The preconditions of performing a change

They are the preconditions of **every start that retargets** ("What the start does" below). Two of them precede the
installation of this release in every case: **the backup (2) and the stop of every process of an earlier release
(7)**. The others are no preconditions of installing it. The server checks none of them, and a start retargets
without a warning: what it would do is told beforehand by the count, where one is taken ("The count before a change"
below).

**The first start of this release is itself the change, with every precondition below, if the profile it resolves
selects an owner.** That is so where an earlier release adopted another manifest, or was started with a changed
`embedding` block, and left the owners on their earlier profile (its start logged `embedding manifest adopted: owners
whose target profile is of another embedding space keep their earlier profile until they rebuild their archive index
owners=N`), and equally where the embedding server reports another manifest, or the block states another space, for the
first time at that start. A difference between the manifest that the database saved last and an owner's target is
neither necessary for it nor sufficient: in the second of the two cases there is none before the start, and an owner
whose target is of another annotation identity is not selected. Where the model was changed under an earlier
release, the count and the backup precede the retargeting, that is, the first start of this release; they cannot
precede the change of the model, which has happened. The first start retargets nobody if, and only if, no owner's
target is a registered profile of the deployment's annotation identity on another embedding space; an unchanged
`embedding` block does not establish that. Whether it retargeted is read afterwards: a start that did leaves its
record in `ch_embedding_space_changes` and, once it has succeeded, logs the line `embedding space last changed`; a
first start that did not logs no such line.

1. **The count is taken, and its output is complete.** How many sessions a change will not embed again without
   their owner (the jobs that will fail `annotation-decision-unmatched`, below) is counted before the change, by a
   read-only command of the server: `chronicle-server count-embedding-change CONFIG.json [CANDIDATE …]`. It is run
   with the executable of this release, beside a serving process and not beside a start. Only an output whose last
   line reads `embedding change count complete: …` is a count, and a `faulty` above 0 in it is resolved before a
   change. "The count before a change" below says when it is taken, what each line and each number says, what it
   does not count, and how long it takes.
2. **A backup of the whole database is taken** ("Failure recovery" below) **before this release is installed, in
   every case**, and before every later start that retargets. A start that retargets is a one-way step for the
   release: after it no process of a release before this one is started on the database, as a rollback, a stand-by
   or a second process, and there is no undo. "The one-way step" below says what happens otherwise, and gives the
   statement that tells whether the installation is itself past that step.
3. **The dashboard shows the progress of the change, or the owner has waived that for this change** (the owner's
   decision: "the refusal and the dashboard show the progress"). **The dashboard's Models view shows it for the
   whole archive**, to every signed-in user ("The Models view" below): the pieces embedded again of all the pieces
   of published sessions, those still waiting and those counted apart as "found by words only". It shows no
   reader's own counts: the server's read of a reader's three counts has no operation, and a reader has its two
   numbers in the refusal.
4. **The vectors of the pieces that search no longer serves are cleared, and `ch_chunks` is vacuumed**
   ([Vectors of pieces that search no longer serves](#vectors-of-pieces-that-search-no-longer-serves-migration-039):
   the operator's script `chronicle/scripts/clear-unserved-vectors.sql`, then the `VACUUM` of its "Afterwards"). A
   change writes a new row of `ch_chunks` for every piece that it embeds again, and the space that the clearing and
   the vacuum free inside the table is what those rows can use. The script is run before the change, not during it,
   when the change's publications and retirements write the same table.
5. **The change is performed by a release that has the stored form `text`** (migration 044: "Vectors of a `text`
   space" below). The owner decided that vectors written from the first change of the model on are 2-byte floats,
   with no conversion of the existing archive. That release keeps the decision: every space that its start
   registers has the form `text`, one stored 2-byte vector for each distinct text of an owner, and the archive's
   earlier space keeps its 4-byte vectors in rows. A release before it stores the vectors of every space as 4-byte
   floats, in the columns it has: a change performed by such a release writes 4-byte vectors, and the decision can
   then be met only by the conversion that it excludes. The start that registers the new space is a one-way step
   of its own, beside the retargeting's: after it no release without that form is started on the database, and
   what such a release would do there depends on whether it has the gate of the stored form ("The one-way step" of
   that section, with the order of a rollout). What that section lists as not built includes one check that is
   owed before a rollout that performs a change.
6. **A change was measured, and the expected length of the refusal is stated from it.** **No measurement exists.**
   How long a change takes on a deployment, and so for how long its readers' semantic and hybrid searches are refused,
   is not known until one is made; "How long" below names what bounds it.
7. **No rolling upgrade, and every process restarted.**
   - The first start of this release on a database is made with every process of an earlier release stopped, and no
     process of an earlier release is started on that database afterwards. A worker process of an earlier release
     that is bound to the deployment's new profile, or comes to be (the release with the embedding identity adopts a
     reported manifest at its start, and retargets nobody), claims the jobs that the change queued and asks the
     annotation model for every window of them, where this release takes the published decisions; and it fails
     `internal`, which ends its server, on a reference of this release's jobs that it cannot read ("The one-way
     step").
   - At a change, the start that adopts is the first step of restarting every process of the deployment. `migrate`,
     the start of a second server and the start of a stand-by are starts: each retargets, beside whatever still
     serves. Every other process is restarted once the first has adopted; until then it refuses the retargeted
     owners what "A process of the earlier identity" below lists.
   - A process with a declared identity is stopped before its endpoint changes. It asks nothing of the embedding
     server and checks no answer: on an endpoint that was changed to another model without the stop it goes on
     storing the new model's vectors under the profile of the earlier space, and its searches compare vectors of
     two models ("A declared identity" below).

#### The count before a change (precondition 1)

`chronicle-server count-embedding-change CONFIG.json [CANDIDATE …]` prints, for each owner that a start would
retarget, what that start and the jobs it queues do to each of the owner's live sessions. It decides with the
retargeting's own statement and with a job's own read of a published decision, on the stored rows.

- **It is no start, and it writes nothing.** It reads the configuration file and resolves the embedding identity
  as `migrate` and `reseed-claim-order` do ("The embedding identity" above: with a reported block it asks the
  embedding server for its manifest, with a declared block it asks nothing). It applies no migration, takes no
  start lock, records no adoption and registers no profile and no embedding space, and it sends no request to the
  annotation model and no embedding request. The list of the sessions, and then each session, is read in a
  transaction of its own, one at a time, each read-only at REPEATABLE READ and under the limits of
  `databaseLimits` (a statement, a lock, an idle transaction). Nothing is held from one session to the next, and
  the command keeps no state: stopped, it is run again from its beginning.
- **The executable and the database.** The command is this release's. It needs migration 033 in the database's ledger
  of migrations and refuses without it: `chronicle failure stage=count-embedding-change code=migration-required
  error=DomainError message="migration 033 is not applied; start this release (or run migrate) first"`. It needs no
  start of this release: where the first start of this release would itself retarget (the head of the preconditions),
  the count is taken before that start, on the database as the earlier release left it.
- **Beside a serving process, not beside a start.** A session's transaction holds its snapshot, and an `ACCESS
  SHARE` lock on the tables that it has read, until the session is classed. An ordinary statement of the serving
  process does not wait for that. A start does (`migrate`, the start of a server or of a stand-by), and the two can
  end each other. A start takes its tables exclusively, in one transaction and in the order of its migrations: the
  table of the generations before the table of the users among them
  (`chronicle/migrations/008_problem_passages.sql:1`, `009_transient_security_epoch.sql:22`). A transaction of the
  count reads its tables in its own order: the list's reads the users before the generations. So each can come to
  wait for the other, and PostgreSQL then ends one of the two (`deadlock detected`). A count that is ended so ends as a
  failed command, with no last line and with `code=jdbc-40P01` in its failure's line (below), and is run again. A
  start that is ended so has written nothing and is started again ("What the start does" below, "Beside a serving
  process"). Short of that, a start waits behind the count for its exclusive locks, and the ordinary statements
  on such a table wait behind the start, each to its own timeout. No start was run beside a count: what a start
  locks is read from its migrations, and the count's end was seen with two psql sessions that held and asked for
  locks in a start's place. A start that retargets while a count runs also divides the count: the sessions classed
  before its commit are classed on the rows of before, the others on the rows of after.
- **When it is taken: two orders.**
  1. *Before the embedding model is changed*, with the unchanged configuration: the first line says
     `counted=new-space`. No start of this configuration retargets anybody; what is counted is a change to an
     embedding space that the database does not hold yet, for every owner whose target is a registered profile of
     the deployment's annotation identity.
  2. *Where a retargeting is pending*, with the configuration that the retargeting start will have, before that
     start: the first line says `counted=pending`, and its `profile=` is the profile that the owners will be moved
     to. This is the order where an earlier release adopted another manifest and left the owners on their earlier
     profile, where the first start of this release is itself the change, where the embedding server already
     reports another manifest, and where a declared block has been edited.

  **The count is taken again** when the change is then made to a profile that the database already holds and that
  was not the one counted: a return to an earlier model ("A change during a change, and a return" below) is
  counted in the second order, with the configuration of the return. A `new-space` count does not hold for it: a
  session that is still published under that profile at its head gets no job (`noJobEmbedded`), and the class
  `unregistered` depends on which profile the destination is. It is also taken again when the first line says
  `identity=unverified`, and whenever the last line is not `complete`.
- **The arguments.** `CONFIG.json` is a configuration file of the server, as for `migrate`. Each `CANDIDATE` is a
  profile id of 64 lower-case hexadecimal digits ("The profile ids of model identity v1" below). One that is not, or
  one given twice, is refused before the configuration or the database is read: `chronicle failure
  stage=count-embedding-change code=invalid error=DomainError message="invalid"`.
- **The lines**, on standard output, each printed when what it says is complete. A run on a test archive of three
  owners, of which one has 22 sessions, with two candidates (the lines of the two owners without a session are
  left out here; they have the form of the third line, with every number 0):

  ```
  embedding change count: counted=new-space profile=cec7dc2b17082a6d4abe30d6e0dc80144ad5bd6d739089385b5e2c15e252d634 identity=kept candidates=2 owners=3 sessions=22
  embedding change count unselected atDestinationOwners=0 atDestinationPublished=0 otherIdentityOwners=0 otherIdentityPublished=0 unknownOwners=0 unknownPublished=0
  embedding change count owner=a indexing=on sessions=22 verified=13 nothingExpected=4 unmatched=3 unmatchedChain=0 unmatchedAbsent=1 unmatchedOwn=2 unmatchedOwnKeyed=1 unmatchedOwnCandidate=0 unmatchedOwnCandidateUnfinished=0 unmatchedReference=0 faulty=1 carriedFailed=1 carriedFailedPublished=0 noJob=0 noJobEmbedded=0 noJobPublished=0 unregistered=0 notWalked=0 notWalkedTimeout=0 notWalkedLock=0
  embedding change count total indexing=on owners=3 sessions=22 verified=13 nothingExpected=4 unmatched=3 unmatchedChain=0 unmatchedAbsent=1 unmatchedOwn=2 unmatchedOwnKeyed=1 unmatchedOwnCandidate=0 unmatchedOwnCandidateUnfinished=0 unmatchedReference=0 faulty=1 carriedFailed=1 carriedFailedPublished=0 noJob=0 noJobEmbedded=0 noJobPublished=0 unregistered=0 notWalked=0 notWalkedTimeout=0 notWalkedLock=0
  embedding change count total indexing=off owners=0 sessions=0 verified=0 nothingExpected=0 unmatched=0 unmatchedChain=0 unmatchedAbsent=0 unmatchedOwn=0 unmatchedOwnKeyed=0 unmatchedOwnCandidate=0 unmatchedOwnCandidateUnfinished=0 unmatchedReference=0 faulty=0 carriedFailed=0 carriedFailedPublished=0 noJob=0 noJobEmbedded=0 noJobPublished=0 unregistered=0 notWalked=0 notWalkedTimeout=0 notWalkedLock=0
  embedding change count candidate=1 sessions=0 windows=0
  embedding change count candidate=2 sessions=0 windows=0
  embedding change count faulty code=internal sessions=1
  embedding change count faulty session=8452f025-f7de-39ba-8712-a80cbb16f20f owner=a code=internal
  embedding change count complete: 22 of 22 sessions walked in 2 s
  ```

  The first line follows the list of the sessions, and the line `unselected` follows it, always. Where
  `atDestinationPublished` is above 0, and only there, a third line follows them:

  ```
  embedding change count not classified: of the atDestinationPublished sources, those that wait today (published under another embedding space, no job of their head under the destination's profile queued or running) are in none of unmatched, carriedFailedPublished, noJobPublished and otherIdentityPublished, and are counted `waiting` by the read of a reader's progress (U7.R23)
  ```

  Then a line for each owner that the start retargets, in the order of the owners' ids, each when the owner's last
  session is classed (an owner without a live session has one too); the two totals, `indexing=on` first; a line
  for each candidate, in the arguments' order; a line for each code under which a session was `faulty`; a line for
  each `faulty` session and then one for each session that was not walked, each in the order of the owners' ids
  and then of the sessions' ids; and the last line. The end of a run on an archive of five sessions of two
  owners, one session with a message beyond the indexing budget, while another connection held a lock on the table
  of the decisions for longer than the lock timeout:

  ```
  embedding change count faulty code=index-budget-exceeded sessions=1
  embedding change count faulty session=8452f025-f7de-39ba-8712-a80cbb16f20f owner="team\u000aops" code=index-budget-exceeded
  embedding change count notWalked session=24b56d3a-72c0-3eca-aee3-ad04c4e91930 owner=a reason=lock
  embedding change count notWalked session=67e90f8b-1d74-3208-a977-51bc96b84846 owner=a reason=lock
  embedding change count notWalked session=89214814-a0d3-3149-86f7-aad5117cfe5c owner="team\u000aops" reason=lock
  embedding change count incomplete: 2 of 5 sessions walked in 1 s
  ```

  A `faulty` session's line has the failure's code and nothing else of the failure; the reason of a session that
  was not walked is `timeout` or `lock`. **An owner's id** is written as it is where each of its characters is a
  printable ASCII character other than the space, `"` and `\`, and otherwise as a JSON string, in double quotes,
  with every character outside printable ASCII as `\u` and four hexadecimal digits: the second owner above has
  the id `team`, a line feed, `ops`. So every line is one line whatever an id holds, and an id is read back from
  its line exactly. No line holds the id of any other session, a candidate's id or text of a session.

  | In the first line | Is |
  |---|---|
  | `counted` | `pending`: a start of this configuration retargets at least one owner, and `profile` is its destination. `new-space`: it retargets nobody (the first order above), and `profile` is the profile that the configuration resolves to |
  | `identity` | what the command made of the embedding identity, as a start decides it: `kept` (the manifest is the one that the database saved last), `adopted` (it is another one, or none is saved: a start of this configuration adopts it; the count adopts nothing), `unverified` (a reported identity whose embedding server could not be asked: the saved manifest was counted, which is no evidence of what the next start that reaches the server resolves) |
  | `candidates` | the number of `CANDIDATE` arguments |
  | `owners`, `sessions` | the owners that the counted change retargets, and their live sessions (not purged) when the list was read. A session that arrives afterwards is not counted |

  | In the line `unselected` | Is |
  |---|---|
  | `atDestinationOwners`, `atDestinationPublished` | the owners of live sessions that target a profile of the destination's annotation identity and are not retargeted (they are at the destination), and their published sessions. The start changes nothing for them, and **the count does not classify their sessions** (the line `not classified`) |
  | `otherIdentityOwners`, `otherIdentityPublished` | the owners of live sessions whose target is a registered profile of another annotation identity: they keep their target. `otherIdentityPublished` counts, for those of them that are enabled and have indexing on, the sessions published under another embedding space than the destination's: they wait for their owner once the deployment's embedding space has changed |
  | `unknownOwners`, `unknownPublished` | the owners of live sessions without a target, or with a target that is no registered profile of a policy that this release executes, and their published sessions; their readers are refused semantic and hybrid search as before this release |

  Every number of an owner's line and of a total is a count of sessions. `sessions` is the sum of the eight
  classes `verified`, `nothingExpected`, `unmatched`, `faulty`, `carriedFailed`, `noJob`, `unregistered` and
  `notWalked`; `unmatched` is the sum of its four reasons, and `notWalked` of its two. `indexing=on` says that
  the owner is enabled and has indexing on, so that a worker claims its jobs; an owner with `indexing=off` is
  retargeted like any other, its jobs wait, and the search shows none of its sessions. The total with
  `indexing=on` sums the owners that have it, the other total the others.

  The third column says what follows for a session of the class. For the three classes of a queued job
  (`verified`, `nothingExpected`, `unmatched`) it holds **unless the job fails `index-budget-exceeded` before its
  first window**, for a message that the count did not read: "Only an output whose last line reads `complete` is
  a count" below says where that is.

  | Number | The session | After the start |
  |---|---|---|
  | `verified` | gets a queued job, and every window of its published content takes its stored decision | it is embedded again with no annotation request for that content (but for the indexing budget, above). A head ahead of its publication then goes on with its pending content as it would without the change |
  | `nothingExpected` | gets a queued job that has no window of published content to take a decision for: it is not published under its owner's annotation identity; or its head does not continue what is published; or it is published under the destination's embedding space already; or its first window holds a message beyond its publication | pending work, as without the change (and a job that fails for the indexing budget fails so without the change too) |
  | `unmatched` | gets a queued job, and a window of its published content takes no decision | the job fails `annotation-decision-unmatched` at that window, with no annotation request, and the session waits until its owner's mass retry, or a rebuild, has published it ("The two job errors of a change" below); where the indexing budget fails it first, above, it fails `index-budget-exceeded` instead, and the session waits all the same |
  | `unmatchedChain`, `unmatchedAbsent`, `unmatchedOwn`, `unmatchedReference` | the reason at the first such window: the lineage of the published generation is not whole, so that no version of it governs the window; the governing run holds nothing for the window; it holds a decision of its own that is not verified for the window's input; it holds a reference to another run's decision | what the worker's line `window decision unmatched` then says of the same window |
  | `unmatchedOwnKeyed` | of `unmatchedOwn`: the compared decision has a content key. A decision accepted under a profile id of model identity v1 has none, so a keyed one is of another cause. Expected 0 | |
  | `unmatchedOwnCandidate`, `unmatchedOwnCandidateUnfinished` | of `unmatchedOwn`, with candidates: every window of published content to the end takes a decision once a candidate may stand in the place of the decision's job's profile; and those for which a statement that ran or waited too long, or a failure, ended that second walk, so that the candidates' numbers are lower bounds unless this is 0 | nothing: a job tries no candidate, and the session is `unmatched` |
  | `faulty` | its walk ended by a failure that its job meets too, under the code of a line `faulty code=`: `internal` for a stored decision that does not hash to its output hash, does not decode or cannot be applied; the code of the failure for the reading or the cutting of its messages (`index-budget-exceeded` among them) | a job that fails `internal` ends the worker, and with it the server; one that fails `index-budget-exceeded` fails for good. **Resolved before a change**: each such session has its line `faulty session=<id> owner=<id> code=<code>` |
  | `carriedFailed` | its head's job under the earlier target is `Failed`, and the head is not published under the destination's annotation identity | the failure is carried under the new profile, and nothing runs until its owner retries |
  | `carriedFailedPublished` | of `carriedFailed`: published under another embedding space than the destination's | it waits until its owner's retry has succeeded |
  | `noJob` | gets no job under the destination's profile: it was purged, or its owner is no longer selected, by the time it is read; or its head has no job under the earlier target; or it is published under the destination's profile at its head; or its head's job is `Complete` and the head is not published under the destination's annotation identity | no job is made or rewritten for it under the destination's profile. Where it is still a live session of an owner that the start retargets (the last three cases), the start does to its jobs under other profiles what it does to those of every such session ("The jobs of their sessions" below): an unfinished one ends `embedding-space-superseded`, and a failed one at its head gets another run. Of a session that was purged, or whose owner is no longer selected, the start changes no job |
  | `noJobEmbedded` | of `noJob`: published under the destination's profile at its head (`counted=pending` only) | it is published under the deployment's embedding space from the start's commit: a return |
  | `noJobPublished` | of `noJob`: published under another embedding space than the destination's | the start makes or writes again no job for it under the destination's profile, and it waits, unless a job of its head was under way before the start, which the count does not read |
  | `unregistered` | with `counted=new-space` only: published at its head by a generation whose profile no registry row names, its head's job under the earlier target `Queued`, `Running` or `Failed` | it depends on the destination: no job where the destination is that profile, else a carried failure or a queued job without published content to take decisions for. Counted again when the destination is known |
  | `notWalked`, `notWalkedTimeout`, `notWalkedLock` | not classed: a statement of its transaction ran longer than the statement timeout, or waited longer than the lock timeout. Nothing is tried again | the count is taken again; each such session has its line `notWalked session=<id> owner=<id> reason=<timeout\|lock>`, and one that no run walks is reported before a change is decided |

  A line `candidate=<its place among the arguments, from 1> sessions=<n> windows=<n>` counts the sessions of
  `unmatchedOwnCandidate` in which that candidate verified a decision, and the windows whose decision it verified.
- **What is counted apart.** The owner decided that the published sessions which a change leaves waiting are
  counted apart from the others: the sessions that it does not embed again without a person. A session that is
  published under another embedding space than the destination's, whose head is ahead of its publication, and whose
  job the start queues, is a waiting session too after the start, while its publication is of that space and its
  head is ahead of it ("What a reader is answered" below), and is among them only where the count classes it
  `unmatched`. They are four numbers:
  `unmatched`, `carriedFailedPublished` and `noJobPublished` of the line `total indexing=on`, and
  `otherIdentityPublished` of the line `unselected`. Their
  sum is of the owners that the start retargets and of the owners of another annotation identity. It does not hold
  the sessions of an owner that is at the destination already: of the `atDestinationPublished` sessions, those that
  wait today are in none of the four, as the line `not classified` says; the server's read of a reader's progress
  counts them `waiting`, and no view shows that read (precondition 3). "While the archive is embedded again" below
  says in which search modes a waiting session is still found.
- **Only an output whose last line reads `complete` is a count.** `embedding change count complete: <n> of <n>
  sessions walked in <seconds> s`, with status 0, says that every listed session was classed, each on one snapshot
  taken during the run. A session's class is what a start of the counted configuration makes of its rows, and
  what the first attempt of its job takes for the windows that the count read.
  - **It is not what the job does about the indexing budget outside those windows.** A job reads once, before it
    takes or asks for a decision, every window that it will index, and fails `index-budget-exceeded` there for a
    message over the budget (`maxIndexingBudgetBytes`). A job that continues its session's publication reads the
    windows from that publication's cut on ("Incremental publication" above); the job of a change continues no
    publication of another embedding space, and so reads every window of its head. The count reads the windows
    of published content alone, and stops where the session's class is decided. So a session with a message over
    the budget outside what the count read is counted `nothingExpected`, `verified` or `unmatched`, and its job
    fails `index-budget-exceeded` before any window. Where the session was never published under its owner's
    annotation identity, and where the message is in content beyond its publication, a job of the session reads
    that message without a change too: the job fails whether or not a change is performed. Where the message is
    in content that is published already, behind the window at which the count stopped (an `unmatched`
    session), it is over the budget only because the budget was lowered since it was indexed, and **the change
    is what makes the job fail**: without a change that message is not read again, unless the session has an
    unfinished job that reads its window too (one that continues the publication reads from the cut on, and one
    that cannot continue it reads every window). **A budget that was lowered since sessions were indexed is
    therefore looked at before a change**: the count finds a published message over it where its walk reaches
    the message, and the session is then `faulty` under `index-budget-exceeded`; it does not find one behind an
    unmatched window.
  - It says nothing of a session that arrived after the list, of a row that changed after its session was read, of
    a job that fails for another reason, or of how long the change takes.
  - With `notWalked` above 0 the last line reads `incomplete`, as in the run above, and the status is 1.
  - A command that fails prints no last line, and neither does one that is stopped before the writing of its
    last line has begun ("A stop" below). A failed command's status is 1, and **the failure's line is the last
    line of its standard error**, not always the only one. Once the native executable has reached the database
    it writes three lines of its logging library there, in a complete count too; a command that fails before
    that (a refused candidate, a configuration that cannot be read) writes the failure's line alone, and one
    that waits for a database that does not answer writes a line of that wait before it. Standard error of a
    run whose list waited for a lock longer than the lock timeout:

    ```
    SLF4J: Failed to load class "org.slf4j.impl.StaticLoggerBinder".
    SLF4J: Defaulting to no-operation (NOP) logger implementation
    SLF4J: See http://www.slf4j.org/codes.html#StaticLoggerBinder for further details.
    chronicle failure stage=count-embedding-change code=jdbc-55P03 error=JdbcFailure message="database-unavailable"
    ```

    A list that ran longer than the statement timeout ended with the same four lines but for `code=jdbc-57014`,
    and one that PostgreSQL ended as the victim of a deadlock but for `code=jdbc-40P01`.
  - An output that is `incomplete` or has no last line decides nothing.
- **A stop** (SIGINT, SIGTERM) takes effect when the step in hand has ended: the reading of the list, a session's
  transaction, or the writing of the lines that are written together. Nothing is printed after that step, and the
  process ends with the status of its signal, 130 or 143. The last line is a step of its own, after the totals
  and the lines that follow them: a count that is stopped while those are being written writes them and no last
  line. A stop that arrives while the last line itself is being written does not take that line back: the line is
  written, what it says holds, and the status is still the signal's. In runs of the native executable: stopped
  while a statement of the list waited for a lock, the command printed nothing and ended when the wait ended;
  stopped while a session's transaction waited, it printed no owner's line; stopped while its second total was
  blocked on a pipe that nobody read, it wrote the rest of that step once the pipe was read (that total and the
  lines of the `faulty` sessions) and no last line; stopped while its last line was blocked on such a pipe, it
  wrote that line once the pipe was read, and ended with status 143 (SIGTERM) and 130 (SIGINT).
- **The profile ids of model identity v1.** One class of `unmatched` sessions is known before any count ("The two
  job errors of a change" below): the decisions that were accepted while their job had a profile id of model
  identity v1. By the code such a session is counted in `unmatchedOwn` and not in `unmatchedOwnKeyed`; no database
  was counted with one. Given that profile id as a `CANDIDATE`, the count also says how many of them the id
  accounts for (`unmatchedOwnCandidate`, and the candidate's line): the stored hash of a decision may then equal
  the hash computed with the candidate in the place of the job's profile, every other member as it is. A hash
  that equals the stored one proves the input, so a wrong candidate matches nothing; and a candidate changes no
  class and nothing that a change does. The server does not compute a v1 id.
  `chronicle/scripts/embedding-profile-ids.py` does, from the members of the registry rows of the owners' target
  and of its embedding space, read in psql (`SELECT DISTINCT p.profile, p.descriptor, s.id AS
  embedding_space, s.descriptor AS space_descriptor FROM ch_owner_targets t JOIN ch_index_profiles p ON
  p.profile=t.profile JOIN ch_embedding_spaces s ON s.id=p.embedding_space;`: a profile's descriptor holds the
  annotation model, its revision, the request policy and the response bound, then the passage identity; a
  space's holds the embedding model, its revision, the dimensions, whether they are sent and the two prefixes),
  and from the two addresses `embedding.endpoint` and `annotation.endpoint` of the configuration of that time,
  each as the address or as the SHA-256 of its bytes. No stored row holds the embedding address; a registered
  profile of a retired policy whose descriptor still has the v1 form holds the hash of the annotation address as
  the first member of its annotation part. With invented values:

  ```
  $ python3 chronicle/scripts/embedding-profile-ids.py --embedding-model=embed --embedding-revision=v1 --dimensions=3 \
      --send-dimensions=false '--query-prefix=query: ' '--document-prefix=passage: ' --annotation-model=model \
      --annotation-revision=v1 --request-policy=strict-json-schema:responseTokens2048 --response-bound=65536 \
      --passage-identity=problem-context-coverage-v1:0a46f04578a75c153f290e56ed4dcec562505299c5eb6d3786299f86ed8d37d3 \
      --embedding-endpoint=http://embedding.invalid:8001/v1/embeddings \
      --annotation-endpoint=http://annotation.invalid:8000/v1/chat/completions
  v1-space ba4557f203cde383477e5be0623e356fe0b4c66e88c39e1f7b3841a50d5b825c
  v1-profile 291decfccbb29fc9c8e96a874695af9157e06a2300fab66b7559b784b90aa4ac
  v2-space a5cfdfe5bdc534d0f32207e2980b705901e19a0309a130491a16a1f1f61e7f9c
  v2-profile cec7dc2b17082a6d4abe30d6e0dc80144ad5bd6d739089385b5e2c15e252d634
  ```

  **What the operator compares:** the lines `v2-profile` and `v2-space` are the `profile` and the
  `embedding_space` that the statement above returned for the owners' target. Another id there means that a
  member was mistyped, and the v1 ids of that run are then wrong too. Nothing checks the two addresses: an address
  of another time gives a v1 id that matches nothing. The id of the line `v1-profile` is the `CANDIDATE`. The
  script reads no database and no file. It refuses with status 2, nothing on standard output and one line
  `embedding-profile-ids: refused: …` on standard error: a member with a quote, a backslash or a character outside
  U+0020 to U+007E, an address that is empty or has a character outside U+0021 to U+007E (give its hash, with
  `--embedding-endpoint-hash` or `--annotation-endpoint-hash`), dimensions that are no integer, a
  `--send-dimensions` that is neither `true` nor `false`, a hash that is not 64 lower-case hexadecimal digits, an
  argument that is no option of the script, an option without a value or given twice, and a missing member. The
  line names an option of the script and never a value: an address that the script is given is in no line that
  it writes. An argument that is no option of the script is named by its place among the arguments, from 1, and by
  none of its own characters, since what begins it can be the beginning of an address. The command above with
  `--annotation-endpoin` for its last option, the thirteenth argument, printed
  `embedding-profile-ids: refused: argument 13: no option of this script`. `--help` alone prints the options.
- **How long a count takes.** Measured, each run once, on generated rows at the counts of an archive of 13,067
  sessions (106,709 windows of published content, 3.4 million messages with about 10 GB of text, lineages of up
  to 1,041 versions), all of them held in memory on a development host
  (`docs/drafts/20261205-0030-embedding-models/u7c-build-log.md`, slice S9). The command of the native executable
  took 26 minutes (1,543 s, 508 sessions a minute), on one connection at a time, with at most 93 MiB of memory.
  The same walk on the JVM, with each session's time taken, took 13 minutes (797 s): most sessions took tens of
  milliseconds, 55 took more than a second and none more than ten, and the longest, and so the longest time for
  which that run held one snapshot and its locks, took 8.9 s (a head of 1,419 windows whose lineage has 1,041
  versions; then 7.9 s for a head of 911 windows on a revision without an epoch, whose stored snapshot is 96 MB).
  **The longest session of the native command was not measured.** The time is the command's own work more than
  the database's, the cutting of the windows and the hashing and decoding of each decision: the native process
  used 87 % of one processor core throughout. A cold cache, the deployment's processor and its load are in none
  of these figures, and no bound of a session's transaction is derived from them: one that runs into the
  statement timeout or the lock timeout is `notWalked`.

#### The order of a change

1. The backup (precondition 2), before this release is installed. The statement of "The one-way step", taken on the
   database then, tells whether the installation is itself past the one-way step.
2. This release is installed, every process of an earlier release stopped first (precondition 7). Whether its first
   start retargeted is read in its lines (the head of the preconditions). Where the statement of step 1 returned no
   row, the installation is rolled back like any release for as long as it returns none and no space of the form
   `text` is registered ("The one-way step"). Then
   the count is taken (precondition 1; where the first start of this release would itself retarget, before that
   start: "The count before a change" above).
3. The dashboard's progress (precondition 3: the Models view), or the owner's waiver.
4. The word lists of migration 036 are built ([Word lists](#word-lists-migration-036)): a start of a large archive
   refuses until they are. During a change every new search row gets its list from the trigger, as any search row
   does.
5. The removal of the embedding parts of ended runs has reached its end
   ([Embedding parts of ended runs](#embedding-parts-of-ended-runs-migration-038):
   `chronicle/scripts/embedding-part-counts.sql` prints `EMBPARTS.removable|0`). It is independent of the change;
   done before it, its statements do not write beside the change's.
6. The clearing of the unserved vectors and the vacuum (precondition 4). The clearing has ended when the script's
   preflight prints `UNSERVED.chunks.to_clear|0` (`chronicle/scripts/clear-unserved-vectors.sql:224`). The vacuum is
   the step's end, also where the first preflight prints that line: the line counts what is left to clear, and says
   nothing of whether the space of what was cleared can be used again.
7. The stored form of a new space's vectors (precondition 5): the release that performs the change has migration
   044. A start of such a release leaves the ledger's row (`SELECT version FROM ch_schema_migrations WHERE
   version=44;`), and the start of step 10 registers the new space as `text`, which is the one-way step of "Vectors
   of a `text` space" below.
8. The measurement (precondition 6; not made).
9. For a start under a space of the form `piece` whose index of its dimensions is missing, as on a return to an
   earlier space whose index was dropped (step 11): the vector index of those dimensions is built concurrently,
   while the process of the earlier identity serves ("The vector index of the configured dimensions" below). Over
   more than 1 GiB of search rows a start refuses without it; within that bound the start builds it itself. A
   change into a new space needs no such build, whatever its dimensions: the space is of the form `text`, and the
   start makes its tables with their index, empty ("Vectors of a `text` space" below).
10. A backup again (precondition 2). Then the embedding server serves the new model (a reported identity: every
    serving process of Chronicle then holds), or every process is stopped and the endpoint and the `embedding` block
    are changed (a declared identity). Then
    the start that adopts (under the NixOS module that is the unit `chronicle-migrate`, which runs before the
    server's), and then the restart of every other process of the deployment (precondition 7). With a reported
    identity neither the start that adopts nor a restart waits for a serving process's line of the hold (`embedding
    service reports another manifest bound=… reported=… …: embedding is held; restart to adopt`, a warning, which
    comes with that process's next question for the manifest: every 30 seconds, or at once after an answer with
    another stamp; "The embedding identity" above). A process that has not held yet has stored nothing of the other
    model: it takes no vector from an answer that does not carry the stamp of its own manifest.
11. After the change, when no return to the earlier model is intended, and where the space that was left is of the
    form `piece`: the index of its dimensions is dropped ("The vector index of the configured dimensions"), or,
    where the new space is a `piece` space of the same dimensions, the index is built again ("Two spaces of the
    same dimensions"). Of a space of the form `text` that was left nothing is dropped: its emptied tables and its
    index stay ("Vectors of a `text` space" below). Nothing tells an operator that a
    change has ended: the server logs no line for it, and the notice of the dashboard's Models view goes when no
    session of the archive is pending, which can be before the end ("The Models view" below). The end is read in
    the database, as "How far the change is" below says.

#### What the start does

- **Migration 040** (applied by every start) creates two tables and nothing else: `ch_run_continuations` (which run
  a job continues that was put in another job's place) and `ch_embedding_space_changes` (the record of each
  retargeting). It rewrites no row and adds no lock to a start: its foreign key asks for `ch_jobs`, which every start
  holds exclusively from migration 003 on. An earlier release neither reads nor writes the two tables. No line of a
  start says that the migration was applied. The database does: `SELECT version FROM ch_schema_migrations WHERE
  version=40;` returns a row once a start of this release has applied it.
- **Who is retargeted.** Every start, whatever it decided of its manifest (kept, adopted or unverified), in its
  first transaction, once the deployment's profile is registered and every user has a target: each owner whose
  target is a registered profile of the deployment's annotation identity on another embedding space gets the
  deployment's profile as its target, at its next epoch. A claim taken under the earlier target writes nothing
  afterwards. An owner whose target is a profile of another annotation identity, or a profile that is not
  registered, is not moved; "The embedding identity" above says what such an owner is refused. The start decides on
  the owners' stored targets and not on what it decided of its manifest: a start that keeps its manifest moves the
  owners that an earlier release's adoption left behind, and a start that adopts moves nobody where no owner's
  target is of the deployment's annotation identity. A start that finds no owner to move writes no row of the
  retargeting (no target, no job, no record); what it records of an adoption and registers of its profile is written
  all the same ("The embedding identity" above). So an adopted manifest alone says nothing of targets or jobs: the
  line `embedding space last changed` with the time of that start, and the stored targets, do.
- **The jobs of their sessions.** In the same statement, for the sessions of the retargeted owners that are not
  purged:
  - every unfinished job of another profile than the deployment's (Queued or Running; held, deferred and leased
    ones included) ends `Failed` with the error `embedding-space-superseded`, and the answers kept for an unfinished
    annotation chain of it are dropped;
  - every job of another profile that had failed at its session's head keeps its state and its error, and gets
    another run;
  - each session whose head revision has a job under its owner's earlier target gets the job of that head under the
    deployment's profile, unless the session is published under the deployment's profile at its head already:

    | The job under the earlier target was | The head revision is published under the deployment's annotation identity | The job under the deployment's profile |
    |---|---|---|
    | Queued or Running | yes or no | Queued, no attempt charged, with the earlier job's waiting time and class |
    | Complete | yes | Queued, no attempt charged, bulk work that waits from the start's time: the session is embedded again |
    | Complete | no | none |
    | Failed | yes | Queued, no attempt charged, bulk work that waits from the start's time |
    | Failed | no | Failed, with the earlier job's error, failure stage and attempts: carried, for its owner to retry |

    A job that stands in the place of an unfinished or a failed one continues that job's run: it takes the decisions
    which that run had accepted for content that is not published. Where the head has a job under the deployment's
    profile already, as after a return to an earlier model, the start writes that row again and inserts none: under
    another run, without a lease or progress, and with its count of retries at 0 (`ch_jobs.annotation_retry_epoch`),
    so the job is the change's own whatever was done to it in the profile's earlier life ("What a reader is
    answered" below). A session whose head has no job under the earlier target gets none. The third row arises
    where a session was rebuilt under another annotation identity and its owner then switched back without
    backfill: nothing of the deployment's annotation identity is published there to embed again, and it becomes a
    waiting session (below).
  - Nothing else is written for the change, but that a start which registers a new space makes that space's
    tables, empty, in the same transaction ("Vectors of a `text` space" below). What is published stays published,
    and every stored vector stays as it is until its session's own new publication replaces it (in a space of the
    form `text`: until no piece of its owner refers to it any more and a maintenance pass erases it). The staged
    generations of the ended jobs are removed by the maintenance pass, and the embedding parts of the runs that the
    ended and the failed jobs had are removed as those of any ended run
    ([Embedding parts of ended runs](#embedding-parts-of-ended-runs-migration-038)).
- **All of it or nothing.** The adoption, the registered profile, the tables of a space that the start registers as
  `text`, the moved targets, the ended and the new jobs and the record of the retargeting are written in that one
  transaction. A start that fails in it (a refusal, the
  `conflict` of a start that another start's adoption overtook, a failure of the database, a deadlock beside a serving
  process) leaves the ledger of manifests, the targets and the jobs as they were, and the start made again decides
  anew and retargets. A start that fails after it (the projection's backfill, the last phase) leaves the retargeting
  done: the next start finds no owner to move, and logs the record that the failed start left.
- **Beside a serving process** a start can be ended as the victim of a deadlock before it retargets, as every start
  can ("A start beside a serving stand-by, after the first application" under
  [Browser sessions on the shared account tables](#browser-sessions-on-the-shared-account-tables-migration-034)). A
  start that is ended has written nothing: its process ends with the one line of a failed start and is started again,
  and that start retargets.
- **The lines.** A start that succeeded logs them among its lines (`serve`: info lines `chronicle start line=…` once
  the server listens, before its workers claim their first job; `migrate`: lines `chronicle …` on standard error).
  What follows `line=`, or `chronicle `, is:
  - the adoption's line, with the adopted and the replaced manifest: `embedding manifest adopted id=… model=…
    revision=… dimensions=… replaced=…`;
  - after an adoption, and only where owners are left on a profile of another embedding space, or on one that is
    not registered: `embedding manifest adopted: owners whose target profile is of another embedding space keep
    their earlier profile until they rebuild their archive index owners=N`. `N` counts the owners that the start did
    not move, and no retargeted one;
  - `embedding space last changed: at=… profile=… space=… earlierProfiles=… owners=… jobsEnded=… jobsQueued=…
    failuresCarried=… runsContinued=… chainsDropped=…`, the record of the latest retargeting that the database
    holds. Every later start that succeeds logs it again, whether or not it retargeted, so the line is not lost when
    the start that retargeted failed in a later phase. A database that no start retargeted logs none.

  | In the line | Is |
  |---|---|
  | `at` | the time of the retargeting's transaction, in UTC |
  | `profile`, `space` | the profile that the owners were moved to and its embedding space, by their ids |
  | `earlierProfiles` | the number of distinct profiles that the retargeted owners had targeted |
  | `owners` | the owners retargeted |
  | `jobsEnded` | the unfinished jobs ended `embedding-space-superseded` |
  | `jobsQueued` | the jobs queued under the new profile: the sessions that will be embedded again, or indexed, under the new space |
  | `failuresCarried` | the failed jobs written under the new profile with their failure, for their owners to retry |
  | `runsContinued` | the new jobs that continue the run of the unfinished or failed job in whose place they stand |
  | `chainsDropped` | the windows whose kept answers of an unfinished annotation chain (`indexing.annotationContinuations`) were deleted with the ended jobs |

  The numbers are of the moment of the retargeting, not of the progress since.
- **The vector index of the configured dimensions.** This index, its gate and its build are of a configured space
  of the form `piece`: a space that a release before migration 044 registered. Under a space of the form `text` a
  start asks for no index over `ch_search_chunks` and builds none; it makes the space's own tables with their index
  ("Vectors of a `text` space" below). The semantic legs of a `piece` space go through `ch_search_hnsw_d<d>`, one
  index for each number of dimensions `<d>`. A start under such a space builds it in its first transaction only
  while `ch_search_chunks` measures at most 1 GiB (`pg_table_size`: the rows with their out-of-line vectors, without
  the indexes). The build
  reads every stored vector, also for a number of dimensions that no row has yet, under a lock that stops every
  writer of search rows until the start's transaction ends. Over a larger table a start that finds the index missing
  is refused `migration-required`, with the message `ch_search_chunks has <bytes> bytes, more than the 1073741824 a
  start builds index ch_search_hnsw_d<d> on; before starting this release, in psql as the table's owner (the serving
  release may keep running): SET statement_timeout=0; SET lock_timeout=0; <the build>;`. A start that finds the index
  invalid is refused at any size: `index ch_search_hnsw_d<d> is invalid (an interrupted concurrent build); before
  starting this release, in psql as the table's owner (the serving release may keep running): SET
  statement_timeout=0; SET lock_timeout=0; DROP INDEX CONCURRENTLY ch_search_hnsw_d<d>; <the build>;`. A valid index
  passes whatever the table measures, and a missing one within the bound is built by the start, which goes on. No
  line of a start says that it built the index. The catalogue does, asked in psql as the owner of the table and with
  the search path that the service has: `current_schema()` is then the schema where a start makes its relations,
  the only one in which it looks for the index. `SELECT i.indisvalid FROM pg_index i JOIN pg_class c ON
  c.oid=i.indexrelid JOIN pg_namespace n ON n.oid=c.relnamespace WHERE c.relname='ch_search_hnsw_d<d>' AND
  n.nspname=current_schema();` returns one row, `t`, once the index is built and valid. **The
  gate is asked twice**, by the same rule: before the start's first migration, and again immediately before the
  build. A start that the second ask refuses (the index is invalid by then, or missing over a table of more than the
  bound) rolls back with what its migrations did. A refused start leaves nothing: no adoption, no registered space,
  no moved target and no record. **The gate is no safeguard against an adoption**: a start under a space that
  the registry does not have registers it as `text` and is not asked for the index at all, and on an archive within
  the bound a start under a `piece` space of another number of dimensions builds the index itself and goes on;
  either can adopt and retarget. The build, with the `piece` space's number of dimensions for `<d>` (the refusal's
  message holds it with the number filled in), in psql as the owner of the table, without the service's timeouts:

  ```sql
  SET statement_timeout = 0;
  SET lock_timeout = 0;
  CREATE INDEX CONCURRENTLY IF NOT EXISTS ch_search_hnsw_d<d> ON ch_search_chunks USING hnsw ((l2_normalize(embedding)::halfvec(<d>)) halfvec_cosine_ops) WHERE vector_dims(embedding)=<d>;
  ```

  So before a return to a `piece` space whose index is missing, on an archive above the bound, the operator builds
  the index while the process of the earlier identity still serves; a change into a new space, which is of the form
  `text`, needs no build. A process that is restarted first is refused there, and
  serves nothing until the build has ended. While the build runs the index is invalid, and a start made then is
  refused with the message of an interrupted build (inferred from the gate's check and PostgreSQL's concurrent build;
  no case runs a start beside a build): the index is dropped only if the build was in fact interrupted. The start
  finds the index by its name and its validity, and does not detect a valid index of that name with another
  definition.

  No start drops an index. After a change away from a `piece` space the index of its dimensions stays, and no
  semantic leg of a process of the new identity goes through it, unless the new space is a `piece` space of the
  same dimensions. When no return to the earlier model is intended, it is dropped, in psql as the owner of the
  table and with the two `SET` lines above: `DROP INDEX CONCURRENTLY ch_search_hnsw_d<the earlier d>;`. A later
  start under a `piece` space of those dimensions needs the index again, by the rule above.

#### While the archive is embedded again

- **The job of a session.** It is an ordinary indexing job under the new profile, claimed as any job is. It has no
  parent publication, so it indexes every window of its revision, embeds every piece itself (it reads no embedding
  part and no vector of the earlier generation) and publishes a whole generation. The generation that this replaces
  keeps its text, so that its earlier views stay readable, and loses its search rows and its vectors
  ([Vectors of pieces that search no longer serves](#vectors-of-pieces-that-search-no-longer-serves-migration-039)).
  A replaced generation of a `text` space loses its search rows and its pieces' references; an owner's vector of
  a text goes by a later maintenance pass, once no piece of that owner refers to it ("The erasure" under "Vectors
  of a `text` space" below).
  For a window of published content (every fragment of it is of a message of the published revision) the job takes
  the decision that the published generation was built from, when a hash computed again from stored rows shows that
  the decision was made for that window's input (its text and the passage carried into it); otherwise the window
  fails `annotation-decision-unmatched` (below). For such a window it reserves no annotation attempt and sends no
  annotation request, at any attempt. For content beyond the publication (a head ahead of its publication, a session
  never published) it takes what a run of the session had accepted and not published, from the run it continues or by
  the content's hash across the profiles of its annotation identity, and asks the annotation model for a window for
  which it finds no such decision. A job that indexes more than 100 windows is deferred to the large-job lanes
  (`waiting`) or permits (`source-id`) and runs there, `indexing.largeLanes` at a time (one unless it is set: "Large
  lanes"), so the sessions of more than 100 windows are embedded again that many at a time.
- **A session that gets a new revision meanwhile.** The new head's job is queued under the new profile with the
  waiting time and the class of the queued job that it replaces, so the appended content of a session that waits as
  bulk work waits in the same place. It continues no run; for its windows of published content it takes the
  published decisions, as above. From that revision on a session that is still published under the earlier model
  is a *waiting* one ("What a reader is answered" below): no reader is refused for it, and it is found by its words
  alone until it is published under the new model.
- **The claim order.** Under `indexing.claimOrder` `waiting` the jobs that the start queued in the place of a
  Complete or a Failed job of a published session are bulk work that waits from one time, so they are taken in the
  order of their sessions' ids. A job in the place of an unfinished one keeps that job's waiting time and class,
  also where its session is published: where that class is fresh, the lanes that prefer fresh work take it as fresh
  work until a reseed. A new session's job is fresh work, which those lanes take before any bulk job.
  `reseed-claim-order` during a change files as bulk work every unfinished job that embeds a published session
  again, also one that the start had queued as fresh work in the place of an unfinished job ("Start fill" and
  "Reseed" under
  [Claim order columns](#claim-order-columns-migration-033)). Under `source-id`, the default, there is no class: a
  claim takes an owner's jobs in the order of their sessions' ids, and a new session waits its turn among the
  sessions that are embedded again. **A change under `source-id` gives new sessions no precedence.**
- **What a reader is answered.** For a reader, each session that it may read (its own, and those of the owners with
  whom it shares a group), whose owner is enabled and has indexing on, and that is published under a registered
  profile is one of three:
  - *embedded*: published under a profile of the embedding space that the deployment searches;
  - *pending*: published under a profile of another embedding space, **and all of these**: what is published is its
    head revision (nothing of the session is newer); its owner targets the deployment's profile; the job of its
    head revision under that profile is Queued or Running (held and deferred ones included); and that job was not
    retried since a start or a rebuild last queued it. The session waits to be embedded again as it stands;
  - *waiting*: published under a profile of another embedding space, and not pending. A session that got a newer
    revision since it was published, and a session whose job its owner retried (**Retry indexing**, **Retry
    failed**, the mass retry), is embedded again by the job of its head while that job is queued or running under the deployment's
    profile and its owner targets that profile: once the job has published, the session is embedded. No queued or
    running job of their head under the deployment's profile embeds the other waiting sessions, for example where
    the job of the head failed (with `annotation-decision-unmatched`, with a carried failure or with any other
    error; a retried job that failed again among them), where the head has no job under the deployment's profile,
    or where the owner targets another profile.

  The owner decided on 2026-12-09 that a session refuses its readers' search by meaning only while it waits to be
  embedded again as it stands: a session that got new text since it was last indexed, or whose indexing job failed
  and was retried, is found by words only until it is published, and nobody is refused for it. What the server
  takes for "retried": a job's row counts its retries (`ch_jobs.annotation_retry_epoch`), and a job whose count is
  above 0 is a retried one. `RetryJob` advances the count whatever the job's state was (the dashboard offers
  **Retry indexing** on a failed job only; the command-line client's `jobs retry` sends it for the job that it is
  given): it queues a queued or a running job again too, so an owner who retries the change's own unfinished job
  makes that session a waiting one. **Retry failed** advances it for every failed job that it queues. A mass retry
  advances it for every job that it queues, renewed and re-queued alike. A start that retargets and an owner's
  rebuild write the count 0 on a row that they write again, and nothing else writes it: an attempt that fails and is
  queued again by the server, a deferral, a hold and a reclaimed lease are no retries.

  While one of them is pending, that reader's semantic and hybrid search (the dashboard's search, the MCP tool
  `search_sessions`, the command-line client's `search`) and its archive search with a text operand in the Semantic
  or the Hybrid mode are refused once their query is embedded, under a scope of sessions as without one, unless one
  of the two refusals for a profile that is not registered comes first (below): `embedding-change`, "semantic and
  hybrid search are refused while the archive is embedded again after a change of the embedding model: E of T
  sessions that you can read are embedded; word search is not affected". E is the number of the reader's embedded
  sessions and T that of its embedded and pending ones. Every wire carries the code and the text, and the operation
  record has `outcome=embedding-change`. A search that is refused so has first asked the embedding server for every
  text that it has to embed (the search's text, or of an archive search each text operand, or, where the dashboard's
  Search is answered by clauses, each clause's texts as one text, each distinct such text once, and no negated text:
  `CONTRACT.md`, "Search by clauses"; each is embedded before the index is asked): during a change
  the embedding server gets those requests from every refused search that has such a text, beside the requests of
  the jobs. One search has none: a dashboard Search that is answered by clauses and of which no clause is left
  (`a AND NOT a`) embeds nothing and is refused all the same, by the same check. So, where a search has a text to
  embed, this
  refusal follows the query's embedding: a search whose query embedding is held or fails is answered as such a
  search is at any time, whatever is pending ("The embedding identity" above says what a hold answers), and the
  operation record has that outcome and not `embedding-change`. The server answers no other mode than the one asked.
  The command-line client's `search` without `--mode` then asks again, once, in the lexical mode: it writes
  `chronicle: hybrid search unavailable (<the refusal's text> [embedding-change]); showing lexical results` to
  standard error and shows the result of the word search, with that search's status (it asks again likewise on a
  hold, `embedding-held`, and on a failed query embedding, `model-transport`, `model-timeout`, `model-http`;
  `cli/README.md`). Such a search is two search operations, the first with its embedding request, for as long as
  the refusal lasts; with `--mode lexical` it is one, and nothing is embedded. With `--mode semantic` or `--mode
  hybrid` the client does not ask again: it ends with status 6 and `chronicle: unavailable: Service temporarily
  unavailable; no automatic mutation retry was attempted. Server embedding-change: <the refusal's text>`. The
  dashboard's search asks nothing again and shows the refusal's text. The refusal lasts for a reader while a session
  that it may read is pending. A session stops being so when it no longer meets that definition: for instance when
  it is published under the new model, when it gets a newer revision, when its job fails or its owner retries it,
  or when it is no longer one of the sessions above (it is purged, or its owner is disabled or has its indexing
  off). So the refusal can end while jobs of the change's profile are still queued or running, among them those of
  sessions with a newer revision and those that an owner retried.

  The command-line client and the server need not be of one build: a failure has the two fields that it had, so
  neither fails to read the other. The client falls back only on a code that it knows and that the server sends. So
  what a `search` without `--mode` does during a hold depends on `embedding-held` alone, and during a change, for a
  reader with a pending session whose query was embedded, on `embedding-change` alone; every pairing of builds is
  one row of each table. `<text>` is the server's sentence.

  | During a hold, the server | The client | A `search` without `--mode` |
  |---|---|---|
  | does not send `embedding-held`: a server of before the code answers a hold `unavailable`, with the hold's sentence | any | no fallback: status 6, `chronicle: unavailable: Service temporarily unavailable; no automatic mutation retry was attempted. Server unavailable: <text>` |
  | sends `embedding-held` | knows it | lexical results with the notice |
  | sends `embedding-held` | does not know it | no fallback: status 6, `chronicle: unavailable: The service returned an unrecognized error. Server embedding-held: <text>` |

  | During a change, the server | The client | A `search` without `--mode` |
  |---|---|---|
  | does not send `embedding-change`: a server with the change of the embedding model and without the code answers this refusal `unavailable`. A server of before the change has no such refusal: a start of it that adopted another manifest, or had a changed `embedding` block, left the owners on their earlier profile until they rebuilt their archive index (the preconditions, above) | any | where the server has the refusal, no fallback: status 6, `chronicle: unavailable: Service temporarily unavailable; no automatic mutation retry was attempted. Server unavailable: <text>` |
  | sends `embedding-change` | knows it | lexical results with the notice |
  | sends `embedding-change` | does not know it | no fallback: status 6, `chronicle: unavailable: The service returned an unrecognized error. Server embedding-change: <text>` |

  **No reader is refused for a waiting session**, or for an owner whose target is a registered profile of another
  embedding space. Where a session that the reader may read is published under a profile that is not registered, or
  has an owner without a target of a registered profile, the refusal is the one of before this release, `unavailable`,
  "visible publications or owner targets have an unknown or incompatible embedding profile", also while another
  session is pending: waiting for jobs does not end that state. A reader whose indexing is on and whose own target
  is not a registered profile is refused before either of the two, `unavailable`, "index profile has no verified
  descriptor".

  A waiting session, in each mode. A pending one is found by its words in the same way.

  | Asked by | Mode | A waiting session |
  |---|---|---|
  | the search | lexical | found by its words |
  | | semantic | not found |
  | | hybrid | not found, also not by its words: the hybrid mode's text leg reads only pieces of the embedding space that the deployment searches |
  | the archive's list, and its search where that is not answered by clauses: a text operand | Lexical | found: the operand is matched against the head's text |
  | | Semantic | no member of the operand |
  | | Hybrid | a member of the operand by its words (a piece of its published generation, or a metadata value of its head), and not by its vector |

  So, in the list and in a search that is not answered by clauses, a negated text operand of an archive expression
  holds for every waiting session in the Semantic mode, and in
  the Hybrid mode for every waiting session without the operand's words; in the Lexical mode it is exact. A
  dashboard Search that is answered by clauses does not ask whether a session is a member of an operand
  (`CONTRACT.md`, "Search by clauses"): in the Hybrid mode a waiting session's piece is a candidate by its words
  alone within that
  section's bounds (one of the at most 1,000 pieces that hold the clause's items best, while at most 10,000 hold
  them), or the session is found by a metadata value of its head; in the Semantic mode it is no candidate; and an
  excluded text is no test of the session as a whole: it drops the candidates that hold it, and it keeps a head
  from being the metadata match of its clause where a metadata value of that head holds it ("Search by
  clauses"); a session that has another candidate is still found. Nothing in
  a search result says that waiting sessions are missing from it. The dashboard's Models view counts them for the
  whole archive, in pieces and under the label "found by words only" ("The Models view" below), the sessions with a
  newer revision or a retried job among them, whose jobs are queued or running; no view lists them, and none counts a
  reader's own. An owner's jobs in **Activity** explain those of its own sessions that wait for a failure or for a
  queued or running job, and no others: a session that waits without a job under the deployment's profile has none
  to show, and a reader does not see another owner's jobs.
- **How far the change is.** A reader reads it in the refusal's two numbers. An operator has the start's line (the
  sessions queued at the retargeting), each owner's jobs in **Activity**, and the workers' lines `windows accepted
  jobId=claim=… fence=claim.1=… totalWindows=total=… reusedDecisions=decisions=N`, with the decisions that an
  attempt took from another run (the log names each value by the expression that it is of, so a value stands after
  two names). The server's read of a reader's three counts (embedded, pending, waiting) has no operation. The
  dashboard's Models view shows the three classes for the whole archive, in pieces ("The Models view" below). Its
  notice of the change goes when no session of the archive is pending, which can be before the read below shows
  the end: the jobs of sessions that got a newer revision, the jobs that an owner retried and the jobs of sessions
  that were never published are unfinished jobs of the profile and are of no pending session. A retry does not
  bring the notice back, and neither does a mass retry: every job that it queues counts as retried. An owner's
  rebuild does, while its jobs are queued or running, for that owner's sessions
  that are published at their head under another embedding space. So the notice's going is not the end of a
  change, and nothing else says that a change has ended: an operator reads that in the database, with the
  `profile` of the start's line `embedding space last changed`:

  ```sql
  SELECT state,count(*) FROM ch_jobs WHERE profile='<profile>' GROUP BY state;
  ```

  It counts every job of the deployment's profile, also the jobs of sessions and revisions that arrived meanwhile.
  **The change has ended when it returns no row `Running`, and every job of its row `Queued` is of an owner whose
  jobs no worker claims.** A worker claims an owner's jobs only while the owner is an enabled user and has indexing
  on, and the start queues the heads of the other owners that it retargets all the same: their jobs stay `Queued`,
  are no part of the change's work, and no reader is refused for their sessions. The `Queued` jobs by owner, with
  what decides it:

  ```sql
  SELECT s.owner,u.enabled,i.admin_override,i.user_choice,count(*)
  FROM ch_jobs j JOIN ch_sources s ON s.id=j.session_id JOIN ch_users u ON u.id=s.owner
    LEFT JOIN ponygirls_indexing_preferences i
      ON i.service='chronicle' AND i.owner_key=encode(sha256(convert_to(s.owner,'UTF8')),'hex')
  WHERE j.profile='<profile>' AND j.state='Queued' GROUP BY 1,2,3,4;
  ```

  An owner's indexing is on where the first of these that is set is true: the administrator's override
  (`admin_override`), the owner's choice (`user_choice`), and the configured default (`indexing.defaultEnabled` of
  the server's configuration, true where the configuration does not state it). So the change has ended when nothing
  is `Running` and this read returns no owner who is enabled and whose indexing is on. What then waits for a person
  is the failed jobs of the sessions' heads, of published sessions and of sessions never published, here by their
  error ("The two job errors of a change" says what each needs):

  ```sql
  SELECT j.error,count(*) FROM ch_jobs j JOIN ch_sources s ON s.id=j.session_id
  WHERE j.profile='<profile>' AND j.state='Failed' AND j.revision=s.revision AND NOT s.tombstone GROUP BY j.error;
  ```

  A published session can also wait without a job. The next statement counts the sessions that are still published
  under a profile of another embedding space (`<space>` is the `space` of the same line), by the state of the job of
  their head under the deployment's profile. It is no test of the end: a session that was never published is in
  none of its rows. Its row without a state is the sessions that wait without a job: the start gave them none ("The
  jobs of their sessions"), or their owner targets another profile. Its rows `Queued` and `Running` hold pending
  sessions and waiting ones together: of them a session is pending where its published generation is of its head
  revision (`ch_generations.revision` equal to `ch_sources.revision`) and its job's `annotation_retry_epoch` is 0,
  and its owner is enabled, has indexing on and targets that profile.

  ```sql
  SELECT j.state,count(*) FROM ch_sources s
    JOIN ch_generations g ON g.id=s.published JOIN ch_index_profiles p ON p.profile=g.profile
    LEFT JOIN ch_jobs j ON j.session_id=s.id AND j.revision=s.revision AND j.profile='<profile>'
  WHERE NOT s.tombstone AND p.embedding_space<>'<space>' GROUP BY j.state;
  ```
- **A process of the earlier identity, until it is restarted.** It keeps the profile it was started under.
  - *With a reported identity* it holds once the embedding server reports the other manifest ("The embedding
    identity" above): its combined or embedding lanes begin no claim, and its semantic and hybrid searches answer `embedding-held`.
  - *With a declared identity* it never holds, and its semantic and hybrid searches are not refused: "A declared
    identity" below says what they answer once the endpoint has changed.
  - For the retargeted owners a process of either kind refuses every ingest and upload while the owner's indexing is
    on (`unavailable`, "retained target profile is not executable by this deployment"), so their collectors are
    refused until the restart; it refuses their `Activity` and `ActivityJobs` reads and their retries with the same
    text; and the claims that it holds of their jobs write nothing. Reads of sessions and word search are served.
  - For an owner that the start did not retarget (an owner of another annotation identity) it goes on as before.
    It still applies a **Switch without backfill** that such an owner confirms: the owner then targets that
    process's profile, and the next start under the new space retargets that owner.

  Nothing fences a process of the earlier identity: every process is restarted once the first has adopted.
- **An owner's selection from before the start.** A rebuild or a **Switch without backfill** that a retargeted owner
  had previewed before the start names the earlier target and epoch. Confirmed afterwards it is refused, and nothing
  of it is applied. The rebuild's is refused `conflict` ("owner reindex selection changed; preview again"). The
  switch's is refused `unavailable` ("incompatible embedding space for profile switch") while the owner's target is
  of another embedding space than the profile of the process that is asked, and `conflict` ("profile switch selection
  changed or already current") where the two are of one space again, as after a return to the earlier model. A
  mass retry that was previewed before the start is refused too: `conflict` ("mass retry selection changed; preview
  again") by a process of the new profile, where the refusal is then the stored answer of that request, and
  `unavailable` ("retained target profile is not executable by this deployment") by a process that still runs the
  earlier profile, where nothing is stored. A
  rebuild that the start interrupts reports the members that it had not completed as superseded, and is asked for
  again. A mass retry that the start interrupts reports the renewed jobs that had not published as superseded
  likewise; where the job that the start gives such a session under the new profile fails
  `annotation-decision-unmatched` again, the mass retry is asked for again.
- **How long.** Not known: no change was measured (precondition 6), and a change's duration on a deployment is not
  known until one is. A reader who can read most of the archive is refused for about as long as the change takes.
  What bounds it: the embedding server's rate (one request for each `indexing.embeddingBatchSize` pieces of a
  window, at most 16); an insertion into the vector index for every piece of a `piece` space and, in a `text`
  space, for every text that is new to its owner; the large-job lanes (`indexing.largeLanes`, one unless it is
  set), which take the sessions of more than 100 windows that many at a time; new sessions, which the lanes that prefer fresh work take
  first under `waiting`; a hold, or the back-off of a failing model server; and, after each job that fails, its
  lane's wait of 2 s before the next claim. The sessions of the earlier revision format are the slow ones: where a
  published head is stored without an epoch (a whole snapshot, from before the epoch layout of migration 024), the
  job's reads of a published decision read that whole stored snapshot again for each window of published content
  (not measured on a server; the model-change specification's amendment B12 has the sizes read on the team's
  database). Of what bounds it the timed rehearsal ("Vectors of a `text` space" below) has one figure, and none of a
  change (measured on 2026-12-07 before the old search columns stopped being written; not measured again): batches of
  309 pieces of texts new to their owner were written into a `text` space in 1.8 to 2.2 s each, the time for which a
  batch held its owner's lock (142 to 170 pieces a second by that quotient), into an index that held 1.6 million
  vectors of 768 dimensions, the vectors given at once by a stub, on a synced disk and a host under load. A change
  writes into a space whose index is empty when it begins, which no run measured.

- **Space.** A change writes every piece of every session that it embeds again as new rows of `ch_chunks` and of
  `ch_search_chunks`, with their entries in the indexes and their word lists. Into a space of the form `text` those
  rows hold no vector, and the change writes beside them a reference for each piece and, for each distinct text of
  an owner, one vector with its entry of the space's index ("Vectors of a `text` space" below). A session's earlier
  and new rows exist together from its new publication's first batch until the retirement of the replaced
  generation has ended, and the replaced generation's text stays, so every change adds the text of what it embeds
  again once more. The files do not shrink by themselves. The model-change specification (section 8.4) has
  estimates for the team's database; none of them is measured on a change, and its rows for the vectors and for
  their index are of 4-byte vectors in both tables, which a change into a `text` space does not write.

#### The two job errors of a change

- **`embedding-space-superseded`** (no failure stage): an unfinished job of another profile than the deployment's
  that the start ended. "The jobs of their sessions" above says where the start put a job under the new profile in
  its place. For as long as it is no job of its owner's target, `RetryJob` answers `conflict` for it and **Retry
  failed** does not select it. A start that returns to its profile writes the row again wherever it gives the
  session's head a job under that profile ("The jobs of their sessions"): as `Queued`, or as `Failed` with the error,
  the failure stage and the attempts of the head's job under the profile that the start leaves, which can be this
  error again. Where the start gives the head none, the row stays as it is. A job with this error that is the job of
  its session's head under its owner's target is retried as any failed job. A superseded job of a revision below its
  session's head is written by no start and taken by no retry.
- **`annotation-decision-unmatched`** (failure stage `Annotation`): a job that embeds its session again found, for a
  window of published content, no decision of the published generation that is verified for the window's input. The
  code is terminal: the job is `Failed` at once, whatever its attempts, and no annotation request was sent. The
  worker logs, as warnings, `window decision unmatched jobId=claim=… fence=claim.1=… windowOrdinal=index=…
  totalWindows=total=… publishedGeneration=generation=… governingVersion=governing_version=…
  stored=stored=own|reference|none verified=verified=input|named|none contentKey=content_key=true|false` (what the
  run of the published generation held at the window, a decision of its own, a reference to another run's or
  nothing, and how far that was verified), then `window failed jobId=claim=… …` and `job failed jobId=claim=… …`;
  its lane then waits 2 s before its next claim. The windows before the failing one were embedded, and their
  embedding parts stay while the job is `Failed` at its session's head.
  - *The session meanwhile.* It stays published as it was, and is a waiting session (above): word search serves its
    published revision, semantic and hybrid search do not, and no reader is refused for it. The job of a new
    revision fails at the same window for as long as that window holds published content alone, and nothing of the
    new revision is then published. Where an append adds a message to that very window (the last one of the
    published revision), the window is no longer of published content, and the annotation model is asked for it
    unless the lookup finds a verified decision.
  - *What its owner can do.* **Retry indexing** and **Retry failed** queue the job again with its run: it takes
    the windows it had taken, fails at the same window with the same code, and asks no annotation model; its
    session stays a waiting one meanwhile, and no reader is refused for the retry. **Mass retry of failed
    indexing jobs** lets the annotation model decide again for exactly the sessions whose job failed with this code
    ("The mass retry" below): each gets another run that annotates and embeds every window of its session, and the
    session's first publication under the unchanged target retires its earlier generations, whose exact pins then
    answer `indexed-view-retired`. **Rebuild
    archive index** lets the annotation model decide again for the owner's whole archive: it annotates and embeds
    every window of every session of the owner, and retires the earlier generations of the sessions it replaces
    in the same way. No operation takes one session alone: the mass retry takes every failed job of its owner.
  - *Which sessions.* One class is known before any change is run, from the code and the documents of its time, and
    was counted on no database (the model-change specification, section 4.9): a session whose published decisions
    were accepted while its job had a profile id of model identity v1, before the legacy retirement of November
    2026. The hash stored with such a decision holds the v1 profile id, which no stored row names any more. How
    many sessions of an archive these are is what precondition 1 counts: `unmatchedOwn`, and of it
    `unmatchedOwnCandidate` when the v1 profile id is given to the count ("The count before a change" above).
  - *What keeps a stored decision verifiable.* A row of the registry of profiles (`ch_index_profiles`, with the row
    of its embedding space) and the profile id of a job (`ch_jobs.profile`) are never removed or rewritten while a
    stored decision's hash holds that profile id: not by an operator's statement, not by a later change of how a
    profile id is formed, and not once the profile has no owner and no published session left, as an earlier
    profile has after its sessions were embedded again or retried.
- **A carried failure** is no error of its own: a job that had failed at a head ahead of its session's publication,
  or of a session never published, is written under the new profile with the error, the failure stage and the
  attempts it had. Nothing runs until its owner retries it (**Retry indexing**, **Retry failed**, or the mass
  retry, which queues it as **Retry failed** does unless the carried error is `annotation-decision-unmatched`).
  What the
  retried job asks of the annotation model depends on the publication of its session under the job's annotation
  identity. Published so under another embedding space, as after a change: only a window that is not wholly of
  published content, and of those only where it finds no decision that a run had accepted ("The job of a session"
  above); a window of published content whose decision does not verify fails `annotation-decision-unmatched`, as
  above, and the next mass retry then renews the job: such a session can take two mass retries. Published so under
  the job's own embedding space, as after a return to the earlier model, or not published
  so at all: the published decisions do not bind the job, and it asks the annotation model for every window that it
  indexes and for which it finds no accepted decision, a window of published content included. How many windows a
  retry asks, nothing of this release tells before it. A session of this kind that is published under another
  embedding space than the deployment's is a waiting session, before its owner retries the job and while the
  retried job is queued or running.
- **A failure that fails many jobs** (the embedding server refusing during the change until the attempts are spent)
  leaves their sessions waiting and their readers not refused. The jobs' states in **Activity** show it, and each
  owner's **Retry failed**, or its mass retry, queues them again. The sessions stay waiting while the retried
  jobs are queued and
  running, so the retry refuses no reader; each session is found by meaning again once its job has published.
- **The mass retry** (**Mass retry of failed indexing jobs**, Activity → Maintenance; `PreviewMassRetry` and
  `ApplyMassRetry`, `CONTRACT.md`) is an owner's action on its own failed jobs, in a browser session: no token and
  no administrator starts it for another account. It selects what **Retry failed** selects, the owner's failed jobs
  of its sessions' heads under its target profile, and queues every one of them in one transaction, as bulk work
  that waits from the apply's time, with its count of retries advanced. So it makes no session pending and refuses
  no reader: a session that is published under another embedding space stays a waiting one, found by its words
  alone, until its job has published, as after any retry ("What a reader is answered" above). It moves no owner's
  target and ends no job.
  - *The two treatments.* A job that failed with any other code than `annotation-decision-unmatched` is *re-queued*
    exactly as **Retry failed** queues it: it keeps its run, its error and its failure stage, and takes what the
    run had accepted. A job that failed `annotation-decision-unmatched` is *renewed*: it gets another run and no
    error, and is a member of a cohort under the request's id (on the PostgreSQL storage `ch_reindex_requests` and
    `ch_reindex_members`, the rows of an owner's rebuild) at the owner's target profile and epoch as they stand. A
    member's run takes no work of another run and nothing of the publication: the annotation model is asked for
    every window of the session, every piece is embedded again, and a whole generation is published. Where this
    text says of an owner's rebuild what its members do (no other run's work, a root, the retirement of the earlier
    generations), the same is true of a renewed job. On the PostgreSQL storage the embedding parts of the run that
    had failed go as those of any ended run
    ([Embedding parts of ended runs](#embedding-parts-of-ended-runs-migration-038)). The MongoDB storage, which no
    configuration selects, has no such removal: neither its worker's retirement nor its maintenance's retirement
    removes the embedding parts of an ended run while its source stands. The purge of a source removes them with
    it.
  - *What ends.* Nothing of a published generation changes at the apply, while a job waits or runs, or when it
    fails. The first publication of a renewed session under the unchanged target profile and epoch, at the member's
    revision or a later one, retires every other generation of that session, once, and their exact pins then
    answer `indexed-view-retired`. Usually the member's own job publishes it. Where the session gets a new revision
    first, the member counts as superseded, unless its job is still running under a lease that has not ended: such a
    member stays pending and may still complete. Where the new revision's job publishes, its publication retires the
    earlier generations all the same. It can where the session's content was replaced. After an append it depends
    on the window that did not verify ("The session meanwhile" above). For as long as that window holds published
    content alone, the new revision's job fails at it as before, and the next mass retry renews that job. Where
    the append adds a message to that very window (the last one of the published revision), the window is no
    longer of published content: no decision of the published generation is expected for it, the annotation model
    is asked for it unless the lookup finds a verified decision, and the new revision's job can publish. After a
    start that retargets the owner, or an owner's rebuild, a mass retry's member retires nothing any more.
  - *What it costs.* A renewed session costs at least one annotation request for each window that its job indexes
    (a rejected answer is asked again, within the five rejections of a window), and the embedding of every piece.
    The confirmation shows the windows that the failed jobs had recorded; a job without a recorded count (a carried
    failure) is counted apart, and the number is then a known part. A session of more than 100 windows runs on a
    large-job lane, `indexing.largeLanes` of them at a time, one unless it is set ("The job of a session" above). On the team's production on 2026-12-09 the
    selection was 1,348 sessions to renew, of 6,919 windows, one of them above 100 windows, and 49 jobs to
    re-queue. At about 35 s a window while the annotation provider answers, as read there, that is about 67 hours
    on one lane, and about ten hours at the least under the claim order `waiting` with that deployment's lanes (one
    that takes bulk work first, and six that take it when no fresh work waits). Neither figure is measured on a
    mass retry. The time depends on the lanes and the claim order, on the fresh work that arrives meanwhile, on the
    large-job lanes, on rejected answers and on the provider's back-off.
  - *Failing again, and repeating.* A renewed job cannot fail `annotation-decision-unmatched`. One that fails with
    another code stays the member that it is: a later mass retry, **Retry failed** and **Retry indexing** queue
    it with its run, and it resumes from the windows that the run accepted. A re-queued job whose window of
    published content does not verify fails `annotation-decision-unmatched` on that pass, and the next mass retry
    renews it. A confirmed request is applied once: sent again under its id it is answered what was stored, and a
    plan that is no longer the selection is refused `conflict` ("mass retry selection changed; preview again"),
    which is then the stored answer of that request.
  - *How far it is.* The dashboard shows a request's status on the page that applied it, until that page is
    reloaded or left or its connection is made again (`GetReindexStatus` under the request's id: the renewed
    sessions as complete, superseded, failed and pending). A mass retry that renewed none has no cohort: its status
    is `not-found`, and the page tracks and asks nothing for it; where the page still shows an earlier mass retry's
    status, that stays, under its own request id, and is read on while it has pending sessions. The re-queued jobs
    have no status of the request:
    they are jobs in **Activity**. In the database of the PostgreSQL storage, which is the one a deployment runs
    on, a request with renewed jobs is the row of `ch_reindex_requests` under its owner and its id (two owners can
    use one id), its members are the rows of `ch_reindex_members`, and the receipt of the mass retry itself is the
    row of `ch_mutations` under the same owner and id. (The MongoDB storage, which no configuration selects, keeps
    the same in documents: the request in `ch_rebuilds`, its members in `ch_rebuild_members`, where a member that
    its own job has published has `completed` true, and the receipt in `ch_mutations`.) On PostgreSQL, the members
    that their own job has published, and all members:

    ```sql
    SELECT count(*) FILTER (WHERE completed_generation IS NOT NULL),count(*)
    FROM ch_reindex_members WHERE owner='<owner>' AND request_id='<request id>';
    ```
  - *Beside a start.* A start beside an apply is what a start beside **Retry failed** is, whose statements and
    order these are ("A start beside a serving stand-by, after the first application" under
    [Browser sessions on the shared account tables](#browser-sessions-on-the-shared-account-tables-migration-034)):
    one of the two waits for the other, or each holds what the other waits for and PostgreSQL ends one of them.
    The request is then answered `503` or `500` `unavailable` and can be sent again, or the start fails, leaves
    nothing and is started again. Of an apply that was ended nothing exists: no job is written, there is no
    request row, no member row and no receipt (`Receipt` under its id answers `not-found`), and the same request
    under the same id is applied when it is sent again, while its plan is still the selection.

#### A declared identity

Six values of a declared `embedding` block are the identity: `model`, `revision`, `dimensions`, `sendDimensions`,
`queryPrefix` and `documentPrefix`. An edit of any of them, a new revision text for the same weights included, is
another embedding space: the next start adopts it, retargets the owners of the deployment's annotation identity and
queues jobs that embed published sessions again, with every precondition above. That start gives no warning. The
count, taken with the edited file before it, says in its first line whether that start retargets anybody ("The count
before a change" above): `counted=pending`, and what follows is what that start and its jobs do; `counted=new-space`,
and that start retargets nobody, what follows being counted for a space that the database does not hold yet.
Restoring the value before any session was replaced costs nothing ("A change during a change, and a return" below).
The block's other values (`endpoint`, `credentialFile`,
`timeoutSeconds`, `maxResponseBytes`) are no part of the identity: a change of the endpoint alone changes no
embedding space and embeds nothing again, whatever model answers there.

**The order is a precondition.** A process with a declared identity asks nothing of the embedding server and checks
no answer. If its endpoint begins to answer with another model under the same name and the same dimensions while the
process serves, the process goes on: it stores the vectors that the new model gives for new content under the profile
of the earlier space, and it embeds each query with the new model and ranks that vector against the stored vectors of
the earlier one. The hits are ranked wrongly, nothing is refused and nothing says so. A start of another process does
not end it either: once that start has retargeted the owners, the process that still serves refuses no reader for
them. So the order is the operator's:

1. stop every process of the earlier declaration;
2. change the endpoint and the `embedding` block;
3. start.

`migrate`, or the start of a second process, beside a serving process of another declaration is not supported. A
reported identity needs no such order, because its process holds; the restart of every process and the one-way step
(preconditions 7 and 2) hold for both kinds.

#### A change during a change, and a return

Nothing above is of a first change alone: a start decides on stored rows.

- **The embedding server reports a third manifest while the archive is embedded again.** The running process holds;
  the next start adopts the third manifest and retargets again. A session that is still published under the first
  space has its unfinished job of the second profile ended, and the job of the third profile takes its place in the
  order and takes the decisions of the first space's publication. A session that is published under the second space
  is queued as bulk work and embedded a third time, from the same decisions. A carried failure is carried on. Each
  change leaves one more generation, with its text, of every session that it embeds again. The jobs of the third
  profile are the change's own, whatever was done to the jobs of the second: a session that is published at its
  head is pending, also where its job of the second profile had been retried, and one whose head is ahead of its
  publication waits.
- **A return to the earlier model.** The earlier manifest has the id it had, so its profile is the profile it was,
  and the start that adopts it retargets the owners again. A session that the change had not yet replaced is not
  embedded again: it is published under the earlier profile at its head, gets no job, and counts as embedded from
  that start on. A reader is answered semantic and hybrid searches again only once no session that it can read is
  pending, under a scope of sessions as without one. For a session that the change had replaced, the start queues
  the job of its head under the earlier profile where the session is published at its head, or where the head's
  job under the profile that the start leaves was queued or running: its generation of the earlier space lost its
  search rows and its vectors when it was replaced (of a `text` space its search rows and its references), and the
  queued job takes the published decisions for its windows of published content, as "The job of a session" above
  says. Where the head is not published and its job under the profile that the start leaves had failed, the start
  carries that failure into the job under the earlier profile, with its error, failure stage and attempts, and
  the session is embedded once a retry of that job has succeeded ("A carried failure" under "The two job errors
  of a change" above). While its job is queued or running it is pending only where
  it is published at its head and no retry took that job since the return's start, or a rebuild after it, queued
  it. A retry in the profile's earlier life does not count, whether it took that job (a row of the earlier profile
  that the start writes again) or the job of an earlier revision under that profile. A session whose head moved
  during the change gets the job of its head under the earlier profile; where the change had replaced it and that
  head is not published, it waits and refuses nobody. In which form a return writes, and what it finds of a `text`
  space: "A return, and a change into a `text` space" under "Vectors of a `text` space" below.
  So a return costs nothing before any session was replaced, costs a change again for exactly the sessions that
  were, and is a whole change once the change had ended. While a process only holds and has not been started again,
  nothing was replaced: putting the earlier model back ends the hold.

#### Two spaces of the same dimensions

This subsection is of two spaces of the form `piece` that have the same number of dimensions, so of a change
between two spaces that releases before migration 044 registered: under the release of that migration, a return to
one of them. A space of the form `text` has a vector index of its own, over a table of its own, also at the
dimensions of another space; a leg through it compares no vector of another space, and nothing below is of it
("Vectors of a `text` space" below).

A change between two `piece` spaces that keeps the number of dimensions (another revision text, another model of the
same width) needs no new index: `ch_search_hnsw_d<d>` holds the rows of every `piece` space of `<d>` dimensions. What
holds then: no row of another embedding space is returned, ranked or counted by a semantic leg, because every leg
tests the row's dimensions and that its profile is a registered profile of the space that the deployment searches.
What does not hold: that no vector of another space is compared. The first pass of a leg goes through a graph that
both spaces share: an entry of the earlier space is visited, its row is read and then rejected, and each rejected
entry spends the scan's budget. While rows of the earlier space are in the index (generations not yet replaced or
retired, entries not yet vacuumed, and the pieces of waiting sessions for as long as they wait) a leg can come back
short. A short leg is run again under the larger budget or ranked exactly, a leg that the larger budget leaves short
is ranked exactly where its set holds at most 500,000 pieces, and a leg that is still short fails (`unavailable`,
"semantic candidates incomplete: the vector index scan ended before it reached the nearest matching chunks …"): a
leg is complete or refused, never partial. A search under a scope ranks the scope's pieces exactly and is
not affected. How often a leg is short after such a change was not measured. The index is built again from the rows
that are left once the change has ended ("How far the change is" above) and nothing waits to be retired. What waits
is in three tables:

- `ch_lineage_retirements`: the switch of a publication without a parent, as the publications of the change are,
  puts the lineage of the generation that it replaces there, where that generation has one (and its own, of a
  generation that a release before migration 028 had staged in part); the lineage's retirement queues its
  generations in the next table, and then deletes the row;
- `ch_generation_retirements`: the same switch puts the generation that it replaces there, a lineage's retirement the
  generations of the lineage, and the publication of an owner's rebuild every other generation of the session; a row
  is deleted when its generation's retirement is done (of a replaced generation: its search rows and vectors are
  deleted);
- `ch_search_retirements`: the switch of an incremental publication puts the ranges of pieces that it supersedes
  there; a row is deleted when the search rows and vectors of its range are.

The worker retires after its publication, and the maintenance pass what is left. Each reads the three tables one
after another, so the generations' table alone can be empty while a lineage still has its generations to queue. One
statement reads the three in one snapshot:

```sql
SELECT (SELECT count(*) FROM ch_lineage_retirements) AS lineages,
  (SELECT count(*) FROM ch_generation_retirements) AS generations,
  (SELECT count(*) FROM ch_search_retirements) AS ranges;
```

A row of the second or the third table that is still there after several passes names chunks that a staged or a
published generation holds: the pass that meets it changes nothing of them, leaves the row queued, and logs a
warning that begins `search row retirement left queued`, at every pass. No writer of this release queues such a
row; while one is there the counts do not reach 0, and waiting does not change that. Its chunks are not deleted, so
the rebuild loses nothing by being made with it there, and the row is looked into by its warning.

The rebuild follows when all three are 0, in psql as the owner of the table:

```sql
SET statement_timeout = 0;
SET lock_timeout = 0;
REINDEX INDEX CONCURRENTLY ch_search_hnsw_d<d>;
```

From migration 044 on a new space is of the form `text` and has an index of its own, also at the dimensions of the
earlier space, so a rebuild of `ch_search_hnsw_d<d>` after a change is of a change between two `piece` spaces
alone.

#### The one-way step

- **While no second embedding space of an annotation identity is registered**, and no space of the form `text`
  ("The gate of the stored form" below), this release changes nothing that an
  earlier release meets: no start retargets, the two tables of migration 040 (`ch_run_continuations`,
  `ch_embedding_space_changes`) stay empty, and a job reads and records annotation decisions as the release before
  did. The installation is then rolled back like any release: every process of this release is stopped, and the
  earlier release is started. It needs no script; the two tables and the migration's row can stay, since an earlier
  release neither reads nor writes them.
- **A start that retargets is a one-way step for the release.** A second embedding space is registered by then, by
  that start or by the start of an earlier release that adopted. No row keeps the targets that the retargeting
  replaces, and nothing undoes it. After it no process of a release before this one is started on the database:
  - a worker of an earlier release that claims a job whose run holds a reference to a decision of a job of another
    profile, or to a decision without a content hash, fails `internal`, which ends its worker and with it its
    server, at every start again for as long as that job can be claimed. After a retargeting the jobs of this
    release record references of both kinds;
  - an earlier release has no "the published decision, or fail". It treats every job that the retargeting queued as
    an ordinary job without a parent publication and asks the annotation model for every window that the content
    hash of its own profile does not find: for a session that was queued to be embedded again, every window. It
    would publish those answers in the place of the published annotations;
  - nothing stops a process of an earlier release that still runs when a start of this release retargets. One that
    is bound to the earlier manifest claims nothing of the retargeted owners: its profile is their target no more.
    One that has adopted the new manifest itself serves under the new profile, and from the retargeting's commit on
    it claims the jobs that the retargeting queued, and annotates them. This is why every process of an earlier
    release is stopped before the start, and not only none started after it.
- **Whether a database has passed the step.** A row of

  ```sql
  SELECT policy,descriptor,count(DISTINCT embedding_space) FROM ch_index_profiles GROUP BY 1,2 HAVING count(DISTINCT embedding_space)>1;
  ```

  means that a second embedding space of some annotation identity is registered. The statement is also taken before
  this release is installed: on a database where it returns a row then, the installation is itself the one-way
  step, also where the first start retargets nobody, because the jobs of this release there take decisions across
  the registered profiles of their annotation identity and record references that an earlier release cannot read.
- **The way back is the backup** (precondition 2). No undo exists, and none is specified. The repository has no
  command of a restore: it is made with the deployment's own tool ("Failure recovery" below), with every process of
  the deployment stopped. For a return to the release before, what is restored is the backup of the order's step 1,
  taken before this release was installed (a backup taken later serves the release before only if it passes two tests,
  each made on the restored database before that release is started on it: the statement above returns no row; and the
  statement that tells a space of the form `text`, `SELECT id FROM ch_embedding_spaces WHERE vector_form='text';`
  ("The one-way step" under "Vectors of a `text` space" below), returns no row, or fails because the column is missing
  (`ERROR:  column "vector_form" does not exist`), as it does where no start of the release of migration 044 has run).
  Three things hold before the release before is started on the restored database.
  The deployment's configuration names that database. The service's role is admitted to it and holds its privileges
  there, those on the database itself among them: the rehearsal restored into a database that it had made, and had
  to give the role `CONNECT` and `TEMPORARY` on it. And the embedding identity is the one of the backup's manifest:
  the embedding server serves that model again, or the `embedding` block declares it again. A start of that release
  under another identity adopts that one into the restored database, and a change of the endpoint afterwards does
  not take the adoption back. A start that the database does not admit ends with one line, which a preparation run
  of the rehearsal had so: `chronicle failure stage=database-wait code=jdbc-28000 error=JdbcFailure
  message="database-unavailable"` (the code is `jdbc-` and the database's SQLSTATE). To check after the start: the
  statement above returns what it returned when the backup was taken (no row, where the installation was not itself
  past the step); the start logs `embedding manifest kept id=…` with the id of the backup's manifest; and a semantic
  search answers.
  **Closed once a space of the form `text` is registered:** on such a database no release before the unit of
  "Vectors of a `text` space (migration 044)" is started, whatever this paragraph says of the previous release; "The
  one-way step" of that section says how to tell, and what such a release would do.
- **The gate of the stored form.** From the release of `main` that brought the gate and migration 041 together on, a
  start is refused on a database in which an embedding space is registered whose vectors are stored in a form that the
  release does not know: `serve`, `serve-standby` and `migrate` end before the start has changed anything, with the
  one line `chronicle failure stage=migrate code=migration-required error=DomainError message="this database holds an
  embedding space whose vectors are stored in a form that this release does not know (text); start the release that
  registered it, or a later one"`, which names in its brackets the forms that it found (here `text`; `no form
  recorded` for a space whose row names none, which the column of migration 044 does not admit: a run saw the line so
  only with such a row planted) and says what to start instead. A release built from `main` before that one has no
  such check. The release of migration 044 registers every new space in the form `text`, which a release that has the
  gate and not that migration does not know, and knows `piece` and `text` itself: its own gate stays for a form of a
  later release. So the start that registers a `text` space is a second one-way step: "Vectors of a `text` space"
  below has its rule, what a release with the gate and a release without it do after it, and the order of a rollout.

Chronicle's storage on ClickHouse retargets nobody: a start there leaves an owner of another embedding space as it
is. It has no Models view either ("The Models view" below).

### Vectors of a `text` space (migration 044)

From this release on an embedding space has one of two *stored forms*, recorded with its row for good. A space of the
form `text` keeps one stored vector, as 2-byte floats, and one entry of its vector index for each distinct text of an
owner, in two tables of the space's own; every space that a start of this release registers has that form. A space
that an earlier release registered keeps the form `piece`, a 4-byte vector in each piece's rows, and nothing of the
archive is converted. The first start that registers a `text` space is a one-way step for the release ("The one-way
step" below), beside the one of a change of the model. The specification is
`docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md`. In a quotation below `<id>` stands for the 64
hexadecimal digits of a space's id and `<s>` for the first 32 of them. *The native run* below is one run, made once on
2026-12-07, of three native servers on a scratch cluster with an archive of invented sessions: an earlier build of
this release's code (`d682a6f70`, from before the merges with `main` that brought the word search's migration 043:
this release's own migration carried the number 043 then, and the word search's was not in it); `main` at `6551bc573`,
which has the gate of "The one-way step" and not the word search's migration 043; and `main` at `1936d9ca7`, a build
without the gate. No run in this release's records starts the release that is deployed today (`main` at `8477286fa`,
which has migration 043) natively beside this code; the rollback rehearsal does
(`chronicle/scripts/test-rollback-rehearsal.sh`), and the landing's verification runs it. What the native run showed
is in `docs/drafts/20261205-2200-chronicle-distinct-vectors-spec/rehearsal/native/RESULTS.md`. *The timed rehearsal*
below is another run, made once on 2026-12-07 on a scratch cluster, with a native server of this release's code as it
stood that day, before the old search columns stopped being written (migration 043). It ran on a sample that is a
third of the team's archive by its search rows: 1,858,117 pieces of 3,953 sessions with 1,598,610 distinct texts, at
768 dimensions, all loaded as one owner's, by SQL, each search row with an invented value of the archive's mean width
in the old `document` column, once into a `piece` space that a release before the stored forms had registered and once
into a `text` space that the measured server's start registered; each space's vector index was built at once over the
loaded rows, and both databases were read into memory. The service's role had 64 MB of `work_mem` and a statement
timeout of 30 s; one search ran at a time, its query's vector given at once by a stub; other work shared the host
throughout. The searches ran in two rounds, the forms in the opposite order in the second: a pair of figures below is
of the first round and of the second. What it showed is in
`docs/drafts/20261205-2200-chronicle-distinct-vectors-spec/rehearsal/RESULTS-two.md`. A sentence below that says "the
run" or "a run" without one of the two names is of an earlier run.

- **The two forms.** `ch_embedding_spaces.vector_form` says how a space's vectors are stored. No statement of the
  service changes it once the space is registered.
  - `piece`: a piece's vector is in the piece's own rows, as 4-byte floats (pgvector's `vector`), in
    `ch_chunks.embedding` and in `ch_search_chunks.embedding`, and the semantic legs of the space go through
    `ch_search_hnsw_d<d>`, the index over the search rows of its `<d>` dimensions. What the sections of earlier
    migrations say of a piece's vector, of its clearing and of that index ("Upgrading to streamed indexing",
    "Incremental publication", "Vectors of pieces that search no longer serves") is said of this form, as each of
    them says at its place.
  - `text`: an owner's pieces of one text have one stored vector, as 2-byte floats (pgvector's `halfvec`), in the
    space's *vector table*, with one entry of the space's own vector index. A second table, the *reference table*,
    has a row for each piece that has a vector: the piece's chunk, its owner and the key of its text. A piece has a
    reference while search serves it, while its generation is being published and while a published generation
    holds it: the states in which a piece of a `piece` space keeps its vector. Its rows of `ch_chunks` and of
    `ch_search_chunks` hold no vector (`embedding` is NULL from the piece's first write), and no index over the
    search rows belongs to the space.
  - *A text* is the piece's text alone, byte for byte: its key is the SHA-256 of the text's bytes as UTF-8, and the
    piece's summary, its tags and the space's document prefix are no part of it. A vector is found by its owner and
    that key, so pieces of one text of two owners have a vector each and no vector serves two owners. All owners'
    vectors of a space are entries of the space's one index ("Not built" below).
- **Which form a space has, and how to tell.** A start registers the space of its configuration where the registry
  has no row of it, and from this release on registers it as `text`; a space that has a row keeps the form of its
  row. So every space that a release before this one registered is `piece` (migration 044 adds the column with that
  default), every space registered since is `text`, and the first space of a new database is `text`. A session's
  vectors are in the form of the space that it is published under. No line of a start says in which form it
  registered a space, or that it made tables. The database does:

  ```sql
  SELECT id, vector_form FROM ch_embedding_spaces;
  ```

  It returns a row for each registered space: its id, which for the space of the configuration is the id of the
  start's line of its manifest, and `piece` or `text`. That line is one of three ("What a start does" under "The
  embedding identity" above): `embedding manifest adopted id=…`; `embedding manifest kept id=…`; or `embedding
  manifest unverified id=…`, where the block is a reported one whose server could not be asked and the database has a
  manifest saved, with which the start goes on. A start with the embedding server stopped logged `embedding manifest
  unverified id=<id> code=model-transport: the saved manifest stays bound` and ended with status 0, and `<id>` was the
  id of the registry's row. On a database on which no start of this release has run the column is missing and the
  statement fails (`ERROR:  column "vector_form" does not exist`); `SELECT version FROM ch_schema_migrations WHERE
  version=44;` returns a row once a start has applied the migration.
- **The tables of a `text` space.** The start that registers the space makes them, in its first transaction:

  | Object | What it is |
  |---|---|
  | `ch_text_vectors_<s>` | the vector table: `owner`, `text_key` (the key, 32 bytes), `embedding halfvec(<d>)`. Its primary key is the owner and the key; it refuses a vector of norm zero; it has the autovacuum settings that migration 026 gave `ch_search_chunks` |
  | `ch_text_vectors_<s>_hnsw` | the space's one vector index, over that table (`hnsw`, `halfvec_cosine_ops`, pgvector's default parameters) |
  | `ch_text_pieces_<s>` | the reference table: `chunk`, its primary key, with which the row goes when the chunk is deleted; `owner` and `text_key`, which name a row of the vector table |
  | `ch_text_pieces_<s>_text` | the references by owner and key |
  | `ch_text_pieces_<s>_removed` | the reference table's row trigger, which queues the key of every reference that goes ("The erasure" below) |

  psql's `\d ch_text_vectors_<s>` and `\d ch_text_pieces_<s>` show them. A vector row holds its owner's id, the 32
  bytes of the key and 2 bytes for each of the vector's components beside the type's header; a reference holds a
  chunk's id, its owner's id and the key. What they occupy on a deployment is read there:

  ```sql
  SELECT c.relname, pg_size_pretty(pg_total_relation_size(c.oid)) AS with_indexes, pg_size_pretty(pg_relation_size(c.oid)) AS heap
  FROM pg_class c WHERE c.relname IN ('ch_text_vectors_<s>','ch_text_pieces_<s>') ORDER BY 1;
  ```

  The one measurement of it is of neither a deployment nor the timed rehearsal, which measured no size and built no
  table at 256 dimensions, but of that rehearsal's first run (measured on 2026-12-07 before the old search columns
  stopped being written; not measured again;
  `docs/drafts/20261205-2200-chronicle-distinct-vectors-spec/rehearsal/RESULTS.md`, section 7): tables of these
  definitions that a start of an earlier build of this release's code had made, filled by SQL with the sample as one
  owner's and indexed at once, with no dead row, once at 768 dimensions and once at 256, beside search rows that held
  the loader's invented documents at the archive's mean width. For 1,598,613 texts at 768 dimensions the vector table
  held 3.05 GiB (2,048.0 bytes a row, four rows a page; with an owner's id of 22 bytes five rows fit a page and it is
  2.44 GiB, by that document's arithmetic), its vector index 3.05 GiB and the index of its key 0.19 GiB, and the
  reference table 0.20 GiB with indexes of 0.19 and 0.07 GiB: 6.75 GiB together, where the same pieces' vectors in the
  rows of a `piece` space, with their index, held 13.73 GiB. At 256 dimensions the vector table held 0.94 GiB (630.2
  bytes a row) and its vector index 1.24 GiB, with keys and references of the same sizes: 2.83 GiB together, where the
  `piece` space's vectors with their index held 4.82 GiB.

  The reference's foreign key to its vector takes no action: a statement that would delete a vector to which a
  reference exists fails as a whole (`ERROR:  update or delete on table "ch_text_vectors_<s>" violates foreign key
  constraint …`).
- **What a start does with them.** A start under a `text` space builds no index over `ch_search_chunks` and is
  not asked for one: the gate of "The vector index of the configured dimensions" above is of a configured space of
  the form `piece`. Under the start lock it looks for the space's five objects in the catalogue, in the schema
  where it makes its relations, and it knows whether the space had its row before this start:

  | The catalogue has | The start |
  |---|---|
  | none of the five, and the start itself registers the space | makes the five, empty, in its first transaction: nothing is scanned or built over rows |
  | all five, both indexes valid | executes none of the five statements and asks for no lock of the tables |
  | both tables and the trigger, an index of the two missing or invalid | is refused `migration-required`, with the operator's statements in the refusal. Nothing is made |
  | a table or the trigger missing while another of the five is there | is refused `migration-required`, with which of the two tables and the trigger the catalogue has, and the remedy: the database restored from a backup that has them. Nothing is made |
  | none of the five, for a space that had its row before this start | is refused as in the row before it. Nothing is made, by this start or by a later one |

  The refusals as a start prints them, of a missing vector index and of an invalid one (an interrupted concurrent
  build):

  ```
  chronicle failure stage=migrate code=migration-required error=DomainError message="index ch_text_vectors_<s>_hnsw of the embedding space <id> is missing; before starting this release, in psql as the table's owner (the serving release may keep running): SET statement_timeout=0; SET lock_timeout=0; CREATE INDEX CONCURRENTLY IF NOT EXISTS ch_text_vectors_<s>_hnsw ON ch_text_vectors_<s> USING hnsw (embedding halfvec_cosine_ops);"
  chronicle failure stage=migrate code=migration-required error=DomainError message="index ch_text_vectors_<s>_hnsw is invalid (an interrupted concurrent build); before starting this release, in psql as the table's owner (the serving release may keep running): SET statement_timeout=0; SET lock_timeout=0; DROP INDEX CONCURRENTLY ch_text_vectors_<s>_hnsw; CREATE INDEX CONCURRENTLY IF NOT EXISTS ch_text_vectors_<s>_hnsw ON ch_text_vectors_<s> USING hnsw (embedding halfvec_cosine_ops);"
  ```

  For the references' index they name `ch_text_pieces_<s>_text` and its build, `CREATE INDEX CONCURRENTLY IF NOT
  EXISTS ch_text_pieces_<s>_text ON ch_text_pieces_<s>(owner,text_key);`. In the run each refusal's statements,
  executed as the role that owns the tables, were followed by a start that succeeded. Where an index of another
  relation has the name of one of the space's two indexes, the start is refused `migration-required` likewise, and
  its text says how to free the name.

  The refusal for a table or the trigger, as `migrate` printed it where the reference table had been dropped by hand
  (it went with its trigger; where both tables had been dropped, `serve` printed the line that `migrate` printed):

  ```
  chronicle failure stage=migrate code=migration-required error=DomainError message="the embedding space <id> of the form text has not all of its two tables and its trigger: the vector table ch_text_vectors_<s> exists, the reference table ch_text_pieces_<s> is missing, its trigger ch_text_pieces_<s>_removed is missing; a start makes them together, with their indexes, when it registers a space, and gives none of them back; before starting this release, restore the database from a backup that has them"
  ```

  Each of the three is `exists` or `is missing` as the catalogue has it. Where the trigger alone had been dropped
  the line had `exists`, `exists`, `is missing`; where both tables had been dropped and none of the five was left it
  had `is missing` three times, at a first start and at a second, and neither start made anything. What the catalogue
  has of a space's five is read with two statements, which test what a start tests: the schema where the service's
  sessions make their relations (`current_schema()`), the table that an index is on, and the table that the trigger is
  on. They are sent in a session of that schema (the run sent them after `SET ROLE` to the service's role; `SELECT
  current_schema();` says which schema a session has):

  ```sql
  SELECT c.relname, c.relkind, i.indisvalid, i.indrelid::regclass AS on_table FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace LEFT JOIN pg_index i ON i.indexrelid=c.oid WHERE n.nspname=current_schema() AND c.relname IN ('ch_text_vectors_<s>','ch_text_vectors_<s>_hnsw','ch_text_pieces_<s>','ch_text_pieces_<s>_text') ORDER BY 1;
  SELECT t.tgname FROM pg_trigger t JOIN pg_class c ON c.oid=t.tgrelid JOIN pg_namespace n ON n.oid=c.relnamespace WHERE n.nspname=current_schema() AND c.relname='ch_text_pieces_<s>' AND t.tgname='ch_text_pieces_<s>_removed' AND NOT t.tgisinternal;
  ```

  The first returns a row for each of the four names that the schema has (`r` for a table, `i` for an index, with `t`
  where the index is valid and, as `on_table`, the table that the index is on); the second returns the trigger's name
  where the reference table has it. An index is the space's own only on the space's table: `on_table` is
  `ch_text_vectors_<s>` for `ch_text_vectors_<s>_hnsw` and `ch_text_pieces_<s>` for `ch_text_pieces_<s>_text`. What
  the two returned in a run, on copies of one database:

  | The state | The first statement | The second |
  |---|---|---|
  | the space has its five | four rows: the two tables `r`; the two indexes `i`, `t`, each with its own table as `on_table` | the trigger's name |
  | the trigger dropped | the same four rows | no row |
  | the reference table dropped (its index and its trigger went with it) | two rows: the vector table and its index | no row |
  | both tables dropped | no row | no row |
  | the vector index dropped, and an index of its name made on another table | four rows: the row of `ch_text_vectors_<s>_hnsw` has `i`, `t` and that other table as `on_table` | the trigger's name |
  | both tables dropped, and the five names made in another schema | no row | no row |

  A start on each state after the first was refused: on the fifth with the refusal of a name that an index of another
  relation has taken, on the others with the line of the two tables and the trigger.

  A second `text` space whose id begins with the same 32 digits as a registered one's is refused `internal` at
  every start under it; a start's line carries the text of a `migration-required` or a `config` refusal only, so
  that line has the code alone.
- **The tables are not dropped by hand.** Nothing of the service drops a table or an index of a `text` space, and
  nothing of this release gives a dropped table back: the next start under that space is refused (the table above),
  `migrate` and `serve` alike, and the remedy that its line names is the only one. A start under another space is no
  test of it. The gate's check, which is of every registered space ("The gate of the stored form" above), is of the
  form alone, and a start looks for the objects of its configuration's space and of no other: it is not refused for
  the damaged space, which stays registered and damaged, and it repairs nothing. A queued key of that space still
  fails the erasure, and a queued retirement of search rows of one of its generations still fails, as below. (In a run
  a start under another embedding identity ended with status 0 and registered its own space. The session that was left
  was then embedded again and found by meaning; the worker that replaced its generation logged `retirement left to
  maintenance` with the SQLSTATE `42P01`, and each pass failed with the line below.) What runs on scratch databases
  showed after a hand's `DROP TABLE` beside a serving process, before any start was made (the vector table cannot go
  alone: PostgreSQL refuses the statement while the reference table's foreign key names it):
  - Every statement that names a dropped table fails. A reader's search by meaning (the MCP tool `search_sessions`
    in the semantic and the hybrid mode) was answered `unavailable`, "operation failed"; word search answered. A
    text operand of the archive search in the Semantic and the Hybrid mode sends a statement of the same tables
    (read in the code, not run in that state).
  - A publication into the space fails at its batch: its job was `Failed` with the error `worker-fault` at the
    failure stage `Publication`, its five attempts spent.
  - A maintenance pass fails at its first step that reads the tables, while the erasure's queue or a queued
    retirement of search rows names the space; and a pass ends at its first step that fails, so no pass runs the steps
    after it, pass after pass, for as long as that lasts. With a key of the space queued, the first erasing unit names
    the vector table, in `deletePurged`, the pass's second step: each pass that the run waited for failed and logged
    `epoch maintenance pass failed, next pass in interval=60 seconds: error=ponygirls.runtime.JdbcFailure:
    database-unavailable`, and no line of the erasure. After the failed erasure the step still makes its deletion of
    the purged sessions' stored content, as it makes it after an erasure that succeeded, and then fails with the
    erasure's failure. Where that deletion fails itself, the step fails with the deletion's failure instead: the
    pass's line is then of the deletion, and purged content can remain for a later pass. In the run the purged
    session's epoch and its rows of messages, raw bytes, records and fragments were gone after the first failed pass,
    and its three keys stayed queued; in the native run likewise, with 60 keys, after the one failed pass that it
    waited for, which logged the same line and no line of the erasure. The steps after `deletePurged` are not run: no
    upload is swept, the pending list of the fragments' index is not merged, no staged generation is removed (the
    run's one stayed through both failed passes, the native run's through its one) and nothing is retired. A queued
    retirement of search rows of a generation of the space names the reference table in `retire`, the pass's last
    step. The native run showed that on a copy whose space had lost both tables, with no key of the space queued,
    after a start under another space: each of the eight jobs that replaced a session's generation logged `retirement
    left to maintenance` with the SQLSTATE `42P01`, and the first pass after the start failed in `retire`, at the
    retirement of a generation, with the line above; the eight retirements stayed queued. A pass that reached no such
    statement did not fail.
  - With the reference table alone gone, nothing queues a key while the process serves: a purge deleted a
    session's pieces and queued nothing, so the vectors of its texts stay.

  A repair without a backup that has the tables is not built. It would need the space's tables and every
  published session of the space embedded again.
- **A left space's tables stay.** When a change leaves a `text` space, its pieces' references go as its sessions are
  replaced and their generations retired, and its vectors are erased text by text by the passes ("The erasure"). Its
  two tables and its index stay, emptied: nothing of this release drops them, and a return to the space finds them by
  its id. They are not dropped by hand either: a session that still waits under the space has its vectors there, and
  the retirement of each generation of the space names its reference table. What an emptied table and its index still
  occupy was not measured.
- **The stored value, and what a publication refuses.** A job embeds as before this release. Its embedding phase reads
  no form and sends the requests that it sends for a `piece` space, and no call is saved for a text that its owner
  already has. The publication then stores a text's vector only where its owner has none in the space: of a batch's
  pieces of one new text the first one's vector is stored, and every later piece of that owner's text, in that batch
  or in a later publication, refers to that row for as long as it is stored, whatever its own request returned. So an
  owner's pieces of one text have one distance to a query, and the order of exact ties decides among them. The stored
  value is the accepted vector scaled to unit length, computed in 8-byte floats, and then rounded to 2-byte floats:
  the conversion of a query's vector, by the same function, so that both sides of every distance of the space are
  converted alike. A cosine distance is of the two vectors' directions, and the scaling keeps a vector's direction. A
  batch is refused `invalid`, "publication embedding", as a batch with a vector of other dimensions is, where a vector
  has a component that is not finite as a 4-byte float, or no component other than zero as 4-byte floats, and nothing
  of the batch is stored. These are the conditions of the check of a query's vector. Nothing else is refused: a vector
  with a component beyond the 2-byte type's range, and one whose components are all below its smallest value, are
  stored as the unit vector of their direction.
  This refusal is named from the code, and the suite's case holds it; no run showed it. The service's embedding client
  refuses an answer with such a vector first, by the same two conditions: in a run a job one of whose texts was
  answered with a component of 1e39, and a job one of whose texts was answered 1e-46 in every component, were `Failed`
  with the error `model-output` at the failure stage `Embedding`, their five attempts spent, and no chunk, search row,
  reference or vector of them was stored.
- **The erasure.** A vector belongs to an owner's text and to no piece, so it does not go with a piece. Every
  deletion of a reference, by whatever statement (a retirement's unit, a purge's cascade, the removal of a staged
  generation, a row deleted by hand), leaves the reference's space, owner and key in the queue `ch_text_erasures`,
  in the transaction that removes the reference: the reference table's trigger writes it. The maintenance pass
  takes the queue up at two places: as the first work of its step `deletePurged`, and in its step `retire`, after
  the three retirements and before the embedding parts. At each it reads which spaces and owners have keys queued
  and runs *erasing units* for each owner, one after another, each a transaction of its own. A unit takes its
  owner's lock ("The owner's lock" below); then, in one statement, it takes at most 1,000 of the owner's queued
  keys in the order in which they were queued, deletes the owner's vector of each key to which no reference
  exists, and takes those keys off the queue. A key whose vector a reference names is taken off the queue and its
  vector stays. A unit updates no row and deletes nothing else, and a unit that fails has changed nothing.
  - *The line.* A call that erased a vector, kept one for a reference or passed an owner over logs one line at
    INFO for the space, also when a later unit of the call failed; a call that did none of the three logs nothing.
    The code's text is `text vectors erased space=<id> owners=<n> erased=<n> referred=<n> passedOver=<n>`, and the
    server's log prints each value after the name of the expression that it is of, as in its other lines. After a
    purge of one of two sessions that shared two texts:

    ```
    text vectors erased space=space=<id> owners=counts=1 erased=counts.1=3 referred=counts.2=2 passedOver=counts.3=0
    ```

    `owners`: the owners whose queued keys the call took up, the passed-over ones among them. `erased`: the vectors
    deleted. `referred`: the keys taken off the queue whose vector a reference names. Each unit counts its distinct
    keys, and the line has the sum over its call's units: a key that two units take, which stands in the queue more
    than once, is counted twice. `passedOver`: the owners whose lock the call was not granted. A pass has the two
    calls, so it can log two lines for a space.
  - *What is promised.* A vector whose last reference a commit removed is erased by the next maintenance pass that
    reaches its owner's queued keys, is granted the owner's lock and whose unit succeeds, if no reference names it
    when that unit decides. **No time is promised.** A pass begins 60 s after the one before it has ended, the
    first one 60 s after the process began, and lasts as long as its steps do. What puts an erasure off, each time
    by a pass: a step that fails before the erasure is reached (in `deletePurged` the erasure is the first work of
    the pass's second step); the owner's lock not granted within the unit's wait; the unit failing.
  - *Until then.* While no reference names a vector, no statement of the service returns it, as a hit or as a
    visible piece's distance: every statement that reads a stored vector reaches it through a piece's reference
    and that piece's search row, so it is in no answer and in no count. Not promised, because it is the index's
    working and no answer: a scan passes the entry of such a vector as it passes every entry, at the cost of its
    budget, and after the erasure the entry stays in the index until a vacuum of the vector table removes it.
  - *A publication before the pass keeps the vector.* A batch of the same owner that publishes the same text
    while its vector is still stored finds the row and refers to it. It is then a referred-to vector again, the
    new piece is ranked by it, and the pass keeps it. No piece of another owner comes to refer to it.
  - *What waits* is read in the queue, where a key can stand more than once:
    `SELECT space, owner, count(*) FROM ch_text_erasures GROUP BY space, owner;` returns no row when nothing waits.
- **What the erasure costs a pass.**
  - *A call's work is not bounded.* An owner's units follow one another for as long as each takes a full 1,000
    queued keys, and the pass's later work waits for them. So after the purge of an owner with many texts the
    first work of `deletePurged` lasts as long as that owner's queue. (A run with 2,500 keys planted for one owner
    showed three units one after another in one call.)
  - *In the timed rehearsal* (measured on 2026-12-07 before the old search columns stopped being written; not measured
    again), after the purge of 14 sessions the queue held 6,720 rows and 3,360 vectors of the owner had no reference.
    Seven erasing units took the rows, 1,000 a unit and 720 the last, and erased the 3,360 vectors. A unit took 0.08
    to 0.93 s, with its owner's lock held as long, and wrote 1.1 to 4.8 MB of write-ahead log, nearly all of it images
    of whole pages; groups of four writers published new texts of the same owner beside the units.
  - *A pass on a database whose spaces are all `piece`* reads the queue twice, one statement in a transaction of
    its own at each of the two places, finds it empty and runs no erasing unit: nothing but a reference table's
    trigger writes the queue. That is all that this release adds to a pass there.
  - *A unit that fails* fails its step, and a pass ends at its first step that fails. In `deletePurged` the step still
    makes its deletion of the purged sessions' stored content after such a failure, as after an erasure that
    succeeded, and then fails with the unit's failure; where the deletion fails itself, the step fails with the
    deletion's failure instead, the pass's line is of the deletion, and purged content can remain for a later pass.
    The steps after `deletePurged` are not run in that pass. A queued key of a space that is not registered as `text`
    is such a failure, `internal`, at every pass.
- **The owner's lock.** For a space and an owner, a publication's batch and an erasing unit exclude each other by one
  advisory lock of a transaction, on `hashtextextended('text-vectors:<id>:<owner>', 0)`. A batch that writes pieces of
  a `text` space takes it shared before it reads or writes a vector or a reference and holds it to the end of its
  transaction: one batch of at most 500 pieces or 8 MiB, not a publication. An erasing unit takes it exclusively,
  before it reads a row, and waits for it at most 5 s (`TextVectorErasure.vectorLockWait`), never more than a quarter
  of its session's lock timeout and never more than half of its session's statement timeout, in whole milliseconds and
  at least one: 5 s under the service module's defaults of 35 s and 30 s. A timeout that is not set (0) is no bound.
  At the floor of one millisecond the two other bounds are not kept: with a lock timeout below 4 ms the unit waits 1
  ms, which is more than a quarter of it, and with a statement timeout of 1 or 2 ms the statement timeout can end the
  request first, which is a cancellation and no pass-over (`57014`, below). So while a batch lasts no vector of its
  owner is erased, and while a unit decides no reference of its owner is being written. No batch of another owner or
  of another space waits for the lock, and a purge, a retirement and a search take none. In the timed rehearsal
  (measured on 2026-12-07 before the old search columns stopped being written; not measured again) a batch of 309
  pieces of texts new to their owner held the lock for 1.8 to 2.2 s and one of 171 for 0.9 to 1.1 s; batches of as
  many pieces of texts that the owner had, for 0.29 to 0.50 s and 0.15 to 0.26 s (seven batches of each kind, from
  groups of one, two and four writers of the one owner, who hold its lock together: the hold did not grow with the
  writers, and no batch waited for the lock). Seven erasing units beside groups of four such writers were each granted
  the lock at once; the longest hold of a batch beside them was 2.9 s of the 5 s at which a unit is passed over, and
  no unit was passed over. These are figures of a synced disk and of a host whose 1-minute load was 37 to 53.
  - *A unit whose wait runs out is passed over.* It has changed nothing, its owner's keys stay queued, and the
    call goes on with its next owner and the pass with the rest of its step and its later steps. The owner is asked
    for again at the pass's other place and at both places of every later pass. The call's line counts it. In the
    run a session of psql held an owner's lock as a batch does while the owner's session was purged, and the pass
    logged this line at each of its two places, 5 s apart; the pass after the lock was released logged
    `erased=counts.1=2 referred=counts.2=0 passedOver=counts.3=0`:

    ```
    text vectors erased space=space=<id> owners=counts=1 erased=counts.1=0 referred=counts.2=0 passedOver=counts.3=1
    ```

    Where the batches of an owner in flight outlast the wait at every request, the unit is passed over pass after
    pass, for as long as that lasts: the promise above then says no more than its words.
  - *A request that is cancelled* (SQLSTATE `57014`: an operator's `pg_cancel_backend`, or the session's statement
    timeout where it is so short that it ends the request before the lock's wait has run out) is no pass-over: it
    fails the unit, and with it the step and the pass.
  - *A batch that arrives while a unit waits* for the same owner's lock is served after that unit. This and the
    order of the three requests are held by the suite's cases; no run of this text showed them.
- **The first start of this release.** Migration 044 is run by every start and is DDL alone: it writes no row of
  `ch_chunks` or `ch_search_chunks`, builds no index over them and rewrites no table. Its first application adds the
  column to `ch_embedding_spaces` and drops `NOT NULL` from `ch_search_chunks.embedding`, each under the table's
  ACCESS EXCLUSIVE lock, and creates on `ch_sources` the trigger of "A session's owner does not change" below, under a
  SHARE ROW EXCLUSIVE lock; the start holds the three to the end of its first transaction. (In runs the migration's
  file was applied in one transaction to a database from which what it makes had been taken away: `pg_locks` showed
  the three locks, and each of the three tables had the file that it had before.) For `ch_search_chunks` and
  `ch_sources` that is no new lock: every start holds both exclusively by then, from migrations 028 and 009 (each of
  the two files, applied again to a database that had it, left its session with the table's ACCESS EXCLUSIVE lock).
  The lock of `ch_embedding_spaces` is new. The start waits for a transaction of another process that holds that table
  against it, a read included, until that transaction ends or a timeout of the start's own session ends its statement
  (under the service module's defaults the statement timeout, 30 s, which is below its lock timeout). Beside another
  serving process the wait can be a cycle: the start holds the tables that its earlier migrations lock at every start,
  and a transaction that has read the registry and then asks for one of those tables, as a worker's claim does, waits
  for the start while the start waits for it. PostgreSQL then ends one of the two (`deadlock detected`). That was seen
  with two sessions of psql, and not with a start beside a serving process: one session read the registry as a claim
  does, the other applied migration 009's file and then this migration's for the first time, and the first then asked
  for `ch_users` as a claim does next. PostgreSQL ended the second with `ERROR:  deadlock detected`; it had changed
  nothing, and the first went on. A start that is ended so, like one that times out, has changed nothing and is
  started again. So the first start of this release on a database is made while no other process of the deployment
  serves, where that can be arranged. A repeated application of the migration reads the catalogue and asks for none of
  the three locks (seen in the same way), so no later start asks for the registry's lock.
  - *A start that applies migration 042 for the first time as well*: an installation that goes from a release before
    "The place index of the word lists (migration 042)" to this one. Both migrations are applied in the start's first
    transaction: 044 after 041 and after the file of migration 043, which stands between those two ("The old search
    columns and their index"), and 042 later, after the word lists' step. So the three locks above are taken
    while the start holds nothing of migration 042, and the start still holds them, the registry's among them, while
    it does that migration's work and to the end of the transaction. What that migration builds, which lock of the
    lists' table it takes and what that lock waits for is its own section's to say ("Migration 042 and a start" and
    "The order on a large archive" there). Its commands for a large archive come before this start as before any: a
    start that is refused for that index is refused before its first migration, so it has applied migration 044 no
    more than any other. The order is read in the start's code. The locks were observed with psql and not with a
    start, by the merge of the two units: every file of the first transaction applied in the start's order to a
    database from which what both migrations make had been taken away, and each of the two files applied again, which
    asked for no lock.
- **The one-way step.** Once a start has registered a space as `text`, no release before this one is started on the
  database, as a rollback, a stand-by or a second process. A new database is in that state from its first start; a
  database of an earlier release enters it at the first start of this release that registers another space, which is
  the start of a change of the embedding model. Until then this release changes nothing that an earlier release meets:
  a start under an unchanged embedding identity, whose space the registry has, applies migration 044, registers
  nothing, leaves the space `piece` and makes no table for it, and the installation is rolled back like any release.
  Whether a database is past the step:

  ```sql
  SELECT id FROM ch_embedding_spaces WHERE vector_form='text';
  ```

  A row is a registered `text` space, and it stays when the space is left: the step is passed for good. What a
  release before this one does on such a database depends on whether it has *the gate*, the check of a start
  that "The one-way step" of a change of the model describes.
  - **A release that has the gate** is refused at its start (`serve`, `serve-standby`, `migrate`), before the
    start has changed anything, with the forms that it found:

    ```
    chronicle failure stage=migrate code=migration-required error=DomainError message="this database holds an embedding space whose vectors are stored in a form that this release does not know (text); start the release that registered it, or a later one"
    ```

    In the run the database's schema and its counts were the same before and after that start, and in the native run
    before and after each of `serve`, `serve-standby` and `migrate`, each refused with that line. The gate reached
    `main` in the landing that brought migration 041 (the Models view), so a release built from `main` has the
    gate exactly when it applies that migration: a database on which `SELECT version FROM ch_schema_migrations
    WHERE version=41;` returned a row before this release was installed has been started by a release that
    applies it, which built from `main` has the gate. The row says that such a release once started there, not
    which executable a rollback would start, and not that it was built from `main`.
  - **A release without the gate** is not refused for the space. What it does was read in the code of one such
    build, `main` at `1936d9ca7` (the model change landed, the gate not yet), and of no other. The native run then
    started that build's server on five copies of its archive, each with a space of the form `text`: on each copy as
    it was, and again after the rollback past migration 035 (the paragraph under the table). The last column has what
    the native run showed of a case, or that it did not make the case. `<d>` is the number of dimensions that such a
    release is configured with.

    | The case | What that release does (read in its code) | In the native run |
    |---|---|---|
    | Its start; `ch_search_hnsw_d<d>` is invalid | refused `migration-required`, with the statements that drop and build the index | refused so, before the rollback past migration 035 and after it |
    | Its start; that index is missing and `ch_search_chunks` measures more than 1 GiB | refused `migration-required`, with the statement that builds it | not made: the archive's table was far smaller |
    | Its start; that index is missing and the table measures at most 1 GiB | it starts and builds the index | it started, and the index was there and valid afterwards |
    | Its start; that index is valid | it starts. The index holds the search rows that have a vector of `<d>` dimensions: none that was published in the form `text` | it started, on three copies |
    | A semantic or hybrid search; a session that the reader can read is pending, or is published under a profile that is not registered, or has an owner without a target of a registered profile | refused `unavailable`, as on any database | refused `unavailable` in both modes on two copies of a change under way, where sessions were pending. The two other cases were not made |
    | A semantic search that is not refused so | **answered, with no failure, from the search rows that hold a vector**: no piece that was published in the form `text`, so at first no hit and `total` 0, later the pieces that this release wrote itself. Its leg, its exact pass and its count test the row's vector, so no leg is short and none is refused. The archive search's semantic operand likewise | answered with no hit and `total` 0: two queries on each of two copies whose sessions were all published in the form `text`. Not made: a search after that build had published a piece itself; the archive search's operand |
    | A hybrid search that is not refused so | its text leg drops every candidate whose search row has no vector | answered with no hit and `total` 0 on the same copies, for the two queries, to each of which its word search answered a session |
    | A publication | writes each piece's 4-byte vector into both of its rows, under a space whose row says `text`, and no reference | so: the 20 pieces of a session that it indexed had a vector in both rows, and their texts neither a reference nor a vector row |
    | A retirement | deletes search rows and clears their chunks' vectors, and leaves the references: no key is queued, and nothing erases a vector | the 60 search rows of a generation that it replaced were deleted and its 60 references left; the queue stayed empty and no vector row went. The generation's chunks, published in the form `text`, held no vector to clear |
    | A purge | its cascade deletes the references and the trigger queues their keys, which nothing takes | so: the purged session's 60 references went and 60 keys were queued; 20 s later the keys and every vector row were there |
    | An append that writes pieces of an open passage again | finds no vector in a published piece of the form `text`: `internal`, which ends the worker and with it the server | so: the process ended with `chronicle failure stage=serve code=internal error=DomainError message="internal"`; the job was left `Running`, and nothing of the new revision was published |

    That build has no migration 035: the tokens' move reached `main` after it. On a database on which this release has
    started, its start therefore gets no further than its migration 005 while the view that the move leaves under
    `ch_tokens` is there: the migration fails on it, and the start ends with the line of "The previous release cannot
    start on a moved database" under "Tokens on the shared account tables (migration 035)" and has changed nothing. A
    refusal that it makes before its first migration comes before that, and the first two rows' is one. In the native
    run its start ended with that line on four copies, and with the first row's refusal on the fifth, whose index was
    invalid, each time with the schema and every table's count as before. What the rows from the third on say was seen
    after `chronicle/scripts/down-035-shared-tokens.sql` had been applied to the copy, as that migration's "Rollback"
    gives it: an instruction that "Every way back to an earlier release is closed by it" below closes on a database
    with a space of the form `text`. The build's word search, of which the table has no row, answered after the change
    and during one (for the phrase of one session: that session, `total` 1). A build without the gate that has
    migration 035, as `main` was between the landing of the tokens' move and the landing of the gate, does not fail at
    migration 005, which there leaves a view alone (read at `c82c1bd50`, `main` before the landing of the gate); the
    native run started no such build, and nothing else of one was read.

  - **The rule for a rollout.** A release that has the gate is rolled out, and started on the database, before a
    release that has this one's stored form. A rollback from this release then meets a release that refuses to
    start. Where this release follows a release without the gate, nothing but this text keeps that release from
    being started on the database after a `text` space is registered, but for a build without migration
    035, whose start the tokens' move stops at its migration 005 until that migration's rollback has
    been applied (the paragraph under the table above); and the way back from such a start is a backup
    of the whole database taken before the start that registers the first space of the form `text`, whether or not
    that start retargets anybody. A start registers the space of its configuration where the registry has no row of it
    ("Which form a space has" above): the first start under an embedding space that the database does not have. Where
    such a start retargets, the backup is the one that a change of the model requires before every start that
    retargets (precondition 2 of "A change of the embedding model" above). Where it retargets nobody, that
    precondition asks for a backup before the installation alone, so this rule asks for the one before the start
    itself. A start retargets nobody where no owner's target is a registered profile of the deployment's annotation
    identity on another embedding space ("Who is retargeted" there): as on a database that has no user yet, and where
    the annotation identity is changed for the same start, so that every owner's target is of another annotation
    identity. A new database, whose first start registers such a space, has nothing before that start to go back to.
  - **Every way back to an earlier release is closed by it, whether or not the place that gives it says so.** Every
    instruction of this document, of `chronicle/README.md` and of the contract (`chronicle/CONTRACT.md`) that ends in
    the start, or the deployment, of a release before this one is closed on a database on which a space of the form
    `text` is registered: no release before this one is started there. The rule does not rest on a pointer: it is of
    an instruction that carries the sentence "Closed once a space of the form `text` is registered" and equally of one
    that does not. The places that a search found, and that were read, carry it. In this document: the paragraphs
    headed "Rollback" (under migrations 026, 027, 028, 029, 031, 033, 034, 035, 036, 038, 039 and 043 and under "Session
    start times and the time filters of search"), "Rollback past OPS" (migration 030), "Rollback to a release before
    the tables" under "The shared account tables, before the credential store moves", "The way back" under "The place
    index of the word lists" (migration 042), "The way back is the backup" under "A change of the embedding model"
    (a restored backup and the release before), "Switching it off" under "Provider back-off" (rolling back the image)
    and "Where it is kept, and for how long" under "The Models view" (migration 041 has no rollback script). In the
    README and the contract: a clause at each rollback that they give. A place that names an earlier release without
    sending an operator to one has no such sentence, as where a section says that an earlier release ignores what its
    migration made. On a database that has no space of the form `text` this unit adds no restriction to those
    instructions: what restricted them before it still does (a start that retargets: "The one-way step" of "A change
    of the embedding model" above). The statement above tells which of the two a database is: a new database has a
    space of the form `text` from its first start, an existing one from the start that registered another space. None
    of the scripts that those instructions name (`down-024` to `down-036` in `chronicle/scripts`) names the registry
    of spaces, a space's form or a table of a `text` space: none is refused for the form, and none takes a
    registration back. `chronicle/scripts/down-035-shared-tokens.sql`, for one, puts `ch_tokens` back as the release
    before migration 035 has it, copies the tokens back, empties the shared table of tokens, removes the ledger's row
    35 and commits, and touches no row of `ch_embedding_spaces`. After it the space is registered as `text` as before,
    and the release that the script made the database ready for is one that is not started there. (The native run
    applied the script to five scratch copies that had such a space, in a session of the
    service's role with the server stopped: its preflight and its apply ended with status 0,
    and a copy had as many spaces of the form `text` afterwards as before.) Which release such
    an instruction leads to decides what happens there. The way back of migration 042 and the "Rollback" of migration
    043 lead to the release before that migration: built from `main` it has migration 041 and the gate, and its start
    is refused. Every other of these
    instructions leads to a release that lacks the migration or the change that the instruction goes back past, and
    with it migration 041: built from `main` it has no gate, so its start is not refused for the space, and nothing
    but this text keeps it from being started. The rows of "A release without the gate" above are of one build, which
    has the migrations before 041 without migration 035, so that on such a database its own start cannot pass the
    tokens' move until that migration's rollback has been applied (the paragraph under the table there). What an older
    build does on such a database was not read, and of a build without the gate that has migration 035 no more than
    that paragraph says.
- **A return, and a change into a `text` space.** A space that is adopted again has the form of its row.
  - A return to a space that a release before this one registered writes 4-byte vectors in rows again, for the
    sessions that it embeds again: the form is the space's, and the owner decided that an earlier space keeps its
    form on a return. A start under such a space is asked for `ch_search_hnsw_d<d>` again, by the rule of "The
    vector index of the configured dimensions".
  - A return to a `text` space finds its tables by its id, with the vectors that the passes had not yet erased. A
    piece that is embedded again there, of a text whose vector its owner still has, refers to that stored vector.
  - A change into a `text` space needs no index built before it, whatever the archive's size: the start makes the
    space's tables with their index, empty, and each batch of a publication adds to that index the vectors of the
    texts that are new to their owner. The operator's concurrent build before a change (the order's step 9) is of
    a return to a `piece` space whose index is missing, and of nothing else.
- **A session's owner does not change.** A vector and a reference carry the owner of their piece's session, so
  migration 044 puts a trigger on `ch_sources` that refuses an update which changes `owner` (`ERROR:  immutable
  source owner`, SQLSTATE `23514`); an update that names the column with its own value passes. No statement of the
  service sets the column after the row is inserted. Moving a session to another owner is not built: it would
  have to lift that refusal for its own statement and, in one transaction under both owners' locks, move each
  reference of the session to the new owner's key, give the new owner a vector for each text that it has none of
  (the earlier owner's copied, or the session embedded again), and queue the earlier owner's keys.
- **A read-only role.** A database role of its own that runs the read tools with `SELECT` alone ("Roles" under
  [Word lists](#word-lists-migration-036)) needs `SELECT` on the two tables of every `text` space that it
  searches by meaning, as on the service's other tables. A start makes the two tables at the first start under
  the space, so a grant by name that was made before that start does not cover them. Without it the role's
  semantic and hybrid `search_sessions` fail on PostgreSQL's refusal (SQLSTATE `42501`), which the storage reports
  as `database-unavailable` and a reader is answered as `unavailable`, "operation failed", with
  `outcome=unavailable` in the operation record; its lexical search and its other read tools are answered. In the
  native run the server's log had of each such search that record alone, and no line of the search
  with the SQLSTATE or with `database-unavailable`; PostgreSQL's log, set there to take the role's
  errors, had `permission denied for table ch_text_vectors_<s>` with the search's statement. The
  tables belong to the owner of the service's tables, so the service's own role needs nothing.
- **The Models view and the count before a change.** Neither tells the two forms apart: this is read in the code, and
  the suites of both pass on a store of each form. The native run asked both of one archive that held a space of each
  form: a `piece` space with 1,210 pieces and, from the start that adopted a second model on, a `text` space. The
  count walked 8 of 8 sessions during that change and after it. During it it had `verified=6`, `carriedFailed=2` and
  `carriedFailedPublished=1`, the numbers that it had had before that start, when the archive held the `piece` space
  alone, and after it `verified=8`. The view answered at each of four reads, with the adoption of the `text` space as
  the current one and that of the `piece` space among the earlier models with its 1,210 pieces. The numbers of its
  index went from 0 embedded, 1,060 waiting and 150 failed (the third figure, which the view now words "found by
  words only") of 1,210 pieces at its first reading to 1,480 embedded of 1,480 after the change: the pieces published
  under the `text` space, whose vector table then held 1,111 rows.
  The dashboard's Models view ("The Models view" below) classes a session by the embedding space of the profile that
  it is published under, and counts the pieces of its published generation by the count that the publication recorded,
  or by the generation's rows of `ch_chunks` where it recorded none. It reads no search row, no vector and no
  reference, and a piece of a `text` space has its row of `ch_chunks` as a piece of a `piece` space has, without a
  vector in it. The count before a change (`chronicle-server count-embedding-change`) reads no chunk, no search row
  and no vector, and not the registry of spaces. So neither shows what a space's two tables hold or how many keys wait
  to be erased: "The tables of a `text` space" has the statement for the tables' sizes and "The erasure" the one for
  the queue.
- **What the timed rehearsal measured.**
  - *What was asked.* The MCP tool `search_sessions` in the semantic mode, 20 hits a search: 1,435 searches with every
    session of the reader visible; 287 with half of the sessions visible and 287 with a fiftieth (33,402 pieces), each
    by a `project` filter; 144 with a 250th and 144 with a 1000th visible by that filter (16 sessions with 4,375
    pieces; 4 sessions with 2,232); and each of the three smaller shares named as a scope of sessions as well. A
    *first pass* below is the first statement of a search's semantic leg, the one through the vector index. The hybrid
    mode sends the same leg (read in the code) and was not asked; nor were the lexical mode and the archive search.
  - *Every session visible, and half.* With every session visible a first pass took 58.0 and 59.4 ms at the median in
    the `text` space and 53.0 and 56.8 ms in the `piece` space, 1.08 and 1.02 times by the rounds' totals; with half
    visible, 104 and 114 ms against 84.4 and 91.8 ms, 1.26 and 1.25 times. No first pass of the `text` space came back
    short. One of the `piece` space did, with every session visible, in both rounds: its scan ended for want of a
    candidate with 340 pieces, the pass was run again through the index under the wider budget and returned 340 again,
    and the search was refused `unavailable`.
  - *A filter that leaves a fiftieth.* Under the `project` filter that left 33,402 pieces visible a first pass took
    1.74 and 1.85 s at the median in the `text` space and 0.95 and 1.08 s in the `piece` space, 1.87 and 1.71 times,
    and at most 3.98 s and 2.11 s. The scan walked to the 200,000 entries that a first pass may visit, which under 64
    MB of `work_mem` end a walk before the scan's memory does (told by the pages of the index that a pass read: in
    every search of the `text` space and in 286 of the 287 of the `piece` space), and examined about 59,000 pieces
    before 1,000 had passed the filter; the `text` space's pass read 1.64 times the buffers of the other, by the
    references and search rows that it reads before the filter rejects a piece ("Not built" below). Every first pass
    returned its 1,000 pieces: none was run again, and no search was refused. Of the first ten sessions of the exact
    ranking of the same pieces such an answer held 7.70 in the `text` space and 7.67 in the `piece` space, at the mean
    of the 287 searches, and the two forms' answers had 9.18 of the ten in common. The same sessions named as a scope,
    which each form ranks exactly, took 0.57 and 0.63 s in the `text` space and 0.36 and 0.38 s in the `piece` space.
  - *A filter that leaves too few pieces for a first pass.*
    The bounds below are of `search.index: legacy`. Under `shared` the Archive's list and Search by clauses go through
    the shared index: every ranking is exact by default (`search.indexScan: exact`); with `approximate` a ranking is
    exact up to 125,000 admitted pieces, and an index scan that is still short after its wider pass is completed
    exactly up to 500,000.
    A first pass (here and below of the session search of
    `search.index: legacy`, the default) that returns fewer than 1,000 pieces has its leg's visible set counted, up
    to 250,001 pieces. Where the pass has returned as many pieces as the set holds, the
    answer stands and nothing more is sent. Where it has returned fewer and the set holds at most 250,000 pieces, the
    statement is run again with an exact ranking of the set; where the set is larger, it is run again through the
    index under the wider budget, as for the one search of the `piece` space above. A leg that is still short after
    that pass, or whose pass its 5 s ended, has its set counted once more, up to 500,001 pieces: where the set holds
    at most 500,000 pieces the statement is run a third time with an exact ranking of it, under the request's own
    statement limit; and a leg whose set is larger, or of which an exact ranking returns fewer pieces than the
    smaller of 1,000 and the number counted, is refused `unavailable` (`CONTRACT.md`). So that refusal now tells
    of a visible set of more than
    500,000 pieces or of a piece that was counted and could not be ranked (in the list of several terms also of a
    term's leg that was full and came back short in a later execution); a count or an exact ranking that the
    statement limit ends fails the request as any statement does there, without the refusal's words. In the
    release that was timed the bound of the exact ranking was 20,000 pieces, its count went to 20,001, and a leg
    that was still short after its second execution was refused. In the timed rehearsal, with 4,375 and with
    2,232 pieces visible by the `project` filter, a first pass ended its walk at its 200,000 entries with fewer pieces
    than its set held, and a count and an exact pass followed, in 143 and in 144 of the 144 searches, in each form and
    round. A search of those sets, as the client timed it, took 28.6 to 31.3 s at the median in the `text` space and
    22.2 to 23.9 s in the `piece` space, at most 39.6 s and 29.2 s: at the median, the forms in that order, a first
    pass of 6.0 to 6.7 s and of 2.8 to 3.1 s, a count of 4.3 to 4.5 s and of 9.8 to 10.6 s, and an exact pass of 18.2
    to 20.0 s and of 9.6 to 10.4 s. No search was refused and no statement was cancelled: the longest statement, an
    exact pass of the `text` space, took 25.9 s, where the role's statement timeout was 30 s. A search under a scope
    that named the same sessions took 0.06 to 0.15 s at the median: one statement, an exact ranking, and no count.
    This is the release before the one retrieval of pieces, and its figures are that release's. `search_sessions`
    under a filter without a scope now counts the pieces of the sessions that pass the filter first: to 250,001 where
    the pieces that those sessions' publications recorded under the served embedding space sum to at most 250,000, and
    to 20,001 where they sum to more, so that the count of a wide filter, which every such request
    sends, stops where it stopped before (to tell the two the statement adds the recorded numbers session by
    session and stops with the session that takes the sum past 250,000, so it reads the admitted sessions only that
    far; measured on the team's deployment on 2026-12-10, when the sum stopped past that day's bound of 125,000
    pieces, with one reader and a diagnostic statement that puts this sum around the count of before, not a load test:
    under the largest project there (7,100 sessions) a
    count that took 23 to 27 ms takes 113 to 121 ms, under the second largest (1,300 sessions) 58 to 66 ms where
    it took 20 ms, and 5 ms more under a project of 660 sessions). A publication records the number of its
    generation's pieces with its last batch of passages (`ch_generation_lineage.pieces`, migration 028); a
    generation that a release before that migration published has no number and counts as none in the sum, and
    so does a session that is published under another embedding space, whatever number it has. A filter over
    publications without a number is therefore taken for a small one however many pieces it leaves, and its
    count runs to 250,001: under every filter, on an archive that holds such publications alone. Under the two largest
    projects a count to 125,001, the limit of that day's bound of 125,000 pieces, took 0.25 to 0.47 s on 2026-12-09,
    where the count to 20,001 took 0.03 to 0.05 s. On 2026-12-14 (a diagnostic on the team's deployment, one run each)
    the count of a project's 217,422 pieces, taken whole, took 170 and 200 ms, and of one of 311,669 pieces 251 and
    329 ms; the count that stops at 20,001 took 31 to 76 ms under six filters. A count that stops at 250,001 was not
    measured. The sum chooses where the count stops and nothing else: pieces are ranked exactly only where the
    count itself found them within its bound.
    Where the pieces are at most 250,000, or at most 20,000 where the recorded numbers say more, it sends no pass
    through the index and ranks them exactly, reading
    the search rows of those sessions alone; where they are more, it goes through the index, and a leg that comes
    back short there is run again under the wider budget: a pass that then fills the leg is the answer, and only a
    leg that is still short after it, or whose pass its 5 s ended, is counted once more and ranked exactly as above
    (the specification of the one retrieval, section 4.8, "The sequence, and what completes a leg"). So an answer
    can differ from the one that the release before gave, whose bound of the exact ranking was 20,000 pieces:
    where a filter of `search_sessions` without a scope leaves 20,001 to 250,000 pieces (the 33,402 of "A filter
    that leaves a fiftieth" above
    are such a set), that release answered from a pass through the index or refused the search as incomplete, and
    this one ranks the set exactly where the recorded numbers are within 250,000, so that the hits, the pieces
    that represent them and their scores (in the hybrid mode the fused scores), their order and `total` can
    change, toward the exact ranking (in the timed rehearsal a first pass's answer under that filter held 7.70 and
    7.67 of the first ten sessions of the exact ranking, at the mean); for a leg that is walked first (a search
    without a filter and without a scope, an operand of the archive search without a required field) the same
    holds only where its first pass came back short over a set of 20,001 to 250,000 pieces, which that release ran
    again through the index under the wider budget and this one ranks exactly; the bound changes nothing else of an
    answer. A clause of a dashboard Search that is answered by clauses has the same bounds, with a field as a
    filter of `search_sessions` without a scope and without one as a leg that is walked first; that release answered
    no Search by clauses (`CONTRACT.md`, "Search by clauses"). A release whose bound of the exact ranking was 125,000
    pieces stands between that one and this. Against it a request is answered by another route, and its answer can
    differ in the same things, toward the exact ranking, in these cases and no other. Under a filter of
    `search_sessions` without a scope (the session search of `search.index: legacy`), under a field of a clause of a
    Search by clauses, and under a required field of
    the archive search (below), a set that is now ranked exactly before any pass: one of 125,001 to 250,000 pieces
    whose recorded numbers are within 250,000, and one of 20,001 to 125,000 pieces whose recorded numbers sum to
    125,001 to 250,000, which that release counted to 20,001 and walked (under a required field of the archive search
    that release ranked such a set exactly after a walk that came back short, and the answer can differ where its
    walk filled the window). Under a required field of the archive search, a set of 125,001 to 250,000 pieces whose
    recorded numbers sum to more than 250,000: both releases count it to 20,001 and walk it, and after a walk that
    comes back short this one counts it to 250,001 and ranks it exactly, where that release counted to 125,001, ran
    the operand again under the wider budget and completed it where that pass stayed short. For a leg that is walked
    first, a set of 125,001 to 250,000 pieces after a first pass that came back short, which that release ran again
    under the wider budget. Every other request is answered by the route of that release and differs from it in its
    counts alone: where the recorded numbers are within 250,000 and the set is above 250,000 pieces, the first count
    goes to 250,001 where it stopped at 125,001 or at 20,001, and under a required field of the archive search no
    count then follows a short walk, where that release counted to 125,001 after a first count that had stopped at
    20,001; a count that follows a short walk goes to 250,001 where it went to 125,001; and the sum before a first
    count adds the recorded numbers until it passes 250,000, where it stopped past 125,000.
    Measured on the team's deployment on 2026-12-09, when the bound was 125,000 pieces (the product's statements sent
    through psql, read-only): the exact ranking of a project's 99,905 pieces took 1.8 to 2.4 s (18.0 to 24.0 µs a
    piece), of another's 203,569 pieces 3.3 to 3.9 s (16.2 to 19.2 µs). Measured there on 2026-12-14, read-only, with
    the product's statements, the figures that the bound of 250,000 pieces rests on: under projects of 41,836, 65,221,
    100,811 and 106,667 pieces the exact ranking took 0.37 to 1.47 s and the pass through the index 1.3 to 8.3 s,
    short in 5 of 12 runs; under a project of 217,422 pieces the exact ranking took 2.3 to 3.2 s for each of eight
    texts and the pass 3.5 to 8.3 s, short for four of the eight; under one of 311,669 pieces the pass took 0.30 to
    3.2 s and was never short, and the exact ranking 3.8 to 5.0 s. The exact ranking cost 8.8 to 16.2 µs a piece; it
    won every run up to 217,422 pieces (20 of 20) and lost every run at 311,669 (8 of 8), and no size between those
    two projects was measured. An exact ranking of 250,000 pieces was not measured: by the rates of 2026-12-14 it
    takes 2.2 to 4.1 s, by those of 2026-12-09 4.0 to 4.8 s (the larger project's) or 4.5 to 6.0 s (the smaller
    one's). A statement of a tool call of an MCP test run (an admitted read) is ended
    after 5 s in the session search of `search.index: legacy`; the live MCP endpoint reads without that limit, under
    the service's statement timeout. Under those 5 s the exact ranking of a set near
    the bound is ended at the slower of these rates, and the request fails as any statement's deadline fails it: the
    margin is small, and it was not measured. Of the route of before, the first pass alone was measured under the
    project of 217,422 pieces: it took 3.5 to 8.3 s and came back short for four of eight texts. Under those 5 s a
    pass that takes longer is ended and the request fails; a short pass that returns within them is followed by the
    wider pass, which has 5 s of its own, and, where that leaves the leg short or is ended, by the count and the exact
    ranking that complete it. No time of the wider pass or of a completion under that limit was measured, and no
    outcome of a request. The exact ranking that completes a leg ranks a set above the bound that its request's count
    applied: 250,000 pieces, or 20,000 under a filter of `search_sessions` (that session search), or a field of a
    clause, whose recorded
    numbers sum to more than 250,000, where a set that two passes leave short is counted to 500,001, and is ranked
    exactly where it holds 20,001 to 500,000 pieces and refused where it holds more. Whichever bound applied, under those 5 s that ranking is ended at the slower rates
    where the set is large: above about 250,000 pieces at 20 µs a piece, above about 310,000 at the slowest rate of
    2026-12-14.
    An operand of the archive search (the dashboard's list, and its search with evidence where that is not
    answered by clauses) without a required field is as described here: it is walked first and counted after a
    short pass.
    Under a required field, in a mode that is not Lexical, the operands of the archive search are counted first,
    as a filter of `search_sessions` is; this is of the legacy reader (`search.index: legacy`) of the PostgreSQL
    storage, the default (a server on the
    in-memory store, `storage: memory`, ranks every qualifying piece and counts nothing; the Lexical mode ranks
    nothing by meaning and sends no count).
    A required field is a top-level conjunct of the expression that holds no text (`project:x text`,
    `NOT tag:y text`, `(project:x OR project:z) text`); a field inside a group that holds a text
    (`(project:x text) OR other`) is none, and the operands of such an expression are walked first. All operands of
    an expression have one visible set, the pieces of the sessions that the reader may see whose owner's indexing
    is on and that pass the required fields. The request counts it before any pass: to 250,001 where the pieces that
    those sessions' publications recorded sum to at most 250,000, and to 20,001 where they sum to more, by the
    sum described above, taken over the list's own sessions (the rows of the statement's corpus that pass the
    fields, which the count reads too; the sum reads them as far as the session that takes it past 250,000, and of
    each the published generation's row, its profile's space and the recorded number). Where the count finds at most
    250,000 pieces, or at most 20,000 where the sum was above, the page statement is sent once, every operand
    ranked exactly over the search rows of those sessions, and no pass through the index is sent. Where that
    statement returns fewer pieces of an operand than min(1,000, the count), a counted piece was not ranked: in a
    space of the form `text` a piece that has lost its reference, or whose text has no vector, is counted and
    gives the ranking no row. The request is then refused, `unavailable`, with a detail of that route's own,
    "semantic candidates incomplete: the pieces under the filter were ranked exactly, with no index scan, and
    fewer came back than were counted (a counted piece has no stored vector to rank it by); retry later or use
    lexical mode": no scan was sent, and the scan's budget is not what to look at. (`search_sessions` and a
    Search by clauses answer the detail of a scan that ended early there, as before.) Where the count finds
    more, the operands go through the index as before. After a count to 250,001 that found more, an operand that comes
    back short is run again under the wider budget, and where one is still short then the set is counted
    once more, to 500,001: at most 500,000 pieces are ranked exactly, and more are refused. After a count that
    stopped at 20,001 the request goes on as one without a required field does after its first pass: an operand
    that comes back short is counted to 250,001 and, where the set holds at most 250,000 pieces, ranked exactly at
    once, and only above that run again under the wider budget. The sum lets the first count stop early and
    decides nothing of what follows a short pass. In the default mode a request whose first operand has a word sends one
    statement before its count: `LOCK TABLE ch_revision_info,ch_lineage_segments,ch_search_chunks IN ACCESS SHARE
    MODE`, the lock that any read of those tables takes, asked for in the order in which that request's page
    statement names the three. The count names the search rows before the lineages' segments, and a start of
    another process locks tables in an order of its own: the statement keeps the request asking for them in the
    order in which it asked before it counted first. A request by meaning, and one whose first operand has no
    word, names the search rows first in its page statement as in its count, and sends no such statement.
    So an answer under a required field can differ from the one that the release before the count stood first gave,
    which walked every operand first and ranked exactly up to 125,000 pieces, and only where the fields leave a set
    that is now ranked exactly: before any pass, where the first count found the set within the bound of its limit; or
    after a pass that came back short, where the first count stopped at 20,001 and the set holds 125,001 to 250,000
    pieces, which this release then counts to 250,001 and ranks exactly, and which that release counted to 125,001 and
    ran again under the wider budget. A request to which neither applies goes on with that release's statements but
    for its counts: it has no count after a short pass where its first count already went to 250,001, and where its
    first count stopped at 20,001 its count after a short pass runs to 250,001, where that release's ran to 125,001.
    The comparison is by operand. An operand whose
    window that release's first pass filled from more than 1,000 pieces was as
    the index gave it there and is exact now: the rows, their order, their evidence and `total` can change,
    toward the exact ranking. An operand whose pass came back short over a set of at most 125,000 pieces, that
    release's bound of the exact ranking, was ranked exactly by that release too, and its window is the same; over a
    set of 125,001 to 250,000 pieces that release ran the operand again under the wider budget, where this one ranks
    it exactly, and its window can differ, toward the exact ranking, where that pass filled it. So a request of one
    operand whose pass came back short over a set within that release's bound is answered as before; a request of
    several operands can differ although a pass of it came back short, because that release ranked
    the short operands exactly and left a full one as the index gave it, and this release ranks every operand
    exactly. Measured on the team's deployment on 2026-12-12 (a diagnostic: read-only, that
    release's statements typed for the reader who sees most, three runs after a warm-up, not through the service
    and not under load): under a project of 324 sessions and 100,596 pieces the first pass took 2.9 to 4.4 s by
    meaning and 3.7 to 4.9 s in the default mode and returned its 1,000 pieces, where the count to 125,001, the limit
    of that day's bound of 125,000 pieces, took 0.6 to 0.7 s and the page with the exact ranking 1.9 to 2.2 s; under a
    project of 34,153 pieces the pass took
    5.0 s, the count 0.7 s and the exact page 2.1 s. Of the first 50 rows of the first pass's page 45 and 46 were
    rows of the exact page (41 of 43 under the smaller project) and all of its first 10; the exact page's `total`
    was the smaller, 241 against 250 and 41 against 43, the 1,000 exactly nearest pieces lying in fewer sessions
    than the 1,000 that the index returned. With two terms under the larger project the first pass
    ended in the statement timeout of 30 s in both modes (sent once in each), where the count took 0.6 to 0.75 s
    and the page with both operands ranked exactly 3.4 to 3.5 s by meaning and 4.1 to 4.6 s in the default mode.
    Under `user:` with the reader's own name, which admits nearly everything, the first pass took 0.64 to 0.83 s
    and a count to 125,001, that day's limit, took 0.17 to 0.19 s, which is why the count takes the gate: a count to
    20,001 took
    0.075 to 0.083 s there. The count as built, behind the gate, was measured there the same day (read-only, one
    reader, warm; medians of five rounds, by meaning and in the default mode): 92 and 83 ms under that field,
    where it stopped at 20,001; 519 and 529 ms under the project of 100,596 pieces, which it counted whole; 144
    and 136 ms under a project of 155,617 pieces in 101 sessions, where it stopped at 20,001, the recorded numbers
    summing to more than that day's gate of 125,000 pieces. Against that
    release's count with the same limit the gate's own reads took 0.5 to 17.4 ms; they went by the primary keys
    of the generations and of their recorded numbers, and under that field the sum passed 125,000, that day's gate,
    after 231 sessions and read no more. Nothing was measured through the service, under load, on a cold index, or
    under a
    project of 60,000 to 100,000 pieces. Each operand of a set within the bound is ranked exactly in the one statement, so the time of
    the exact page grows with the number of operands (one: 1.9 to 2.2 s; two: 3.4 to 4.6 s, at 100,596 pieces). These
    pages were measured under the bound of 125,000 pieces and over a set within it; what a page of several operands
    takes over a set near the bound of 250,000 pieces is not among the figures here. A statement of the list is ended
    by the service's statement timeout (`databaseLimits.statementTimeoutMs`, 30 s in
    the NixOS module unless set), and a statement of a search by the shorter of that timeout and 30 s; the wider
    pass of either is ended after 5 s, or sooner where the statement timeout in force is shorter, and the request
    goes on to the count that follows it. The browser waits 20 s for the list and 60 s for a search.
    In the default mode a page statement has, for each operand with a word, a relation of the sessions whose
    published pieces hold it, grouped by session, over all the sessions that the reader may see whose owner's
    indexing is on, whatever the expression's fields; this is so of a first pass's statement and of an exact
    page's alike. In the measured request with two operands the plan of the exact page sorted the rows of the two
    word relations, 456,157 and 220,347 of them, in 30.1 MB and 14.8 MB of memory, and read or wrote no temporary
    block under the role's 64 MB of `work_mem`. In that mode the service gives the transaction at least 16 MB of
    `work_mem`, and no more where the role has less: a sort of 30 MB does not fit there and writes temporary
    files. Measured at 64 MB alone.
  - *Where that time goes.* In the timed rehearsal it was the count's and the exact pass's, in both forms: each of the
    two statements read all 1,858,117 search rows of the sessions that the reader could see, of which 4,375 or 2,232
    passed the filter (seen in the rehearsal's log, for a `project` filter). The statements' text has the reason: each
    tests the filter on metadata that it brings for each search row, so a search row is read before its session's
    filter is known (by the code the other filters of a search are tested so too). The count stops at its cap, so
    under a filter that more than 20,000 pieces pass, that release's bound of an exact pass, it need not read every
    row, and what follows it then is the index again and no exact pass. So under a filter that fewer pieces pass
    than the count's cap, what the two statements
    read follows what the reader may see and not what the filter leaves; the sample is a third of the team's archive,
    and what the statements take on the whole of it, and whether each stays under the statement timeout there, was not
    measured. That is the release before the one retrieval of pieces: for its count and its exact pass
    `search_sessions` now tests the filter once a session, in the relation of the sessions it admits, and the two
    read the search rows of those sessions alone, each session's by its id (the specification of the one retrieval,
    section 4.2, "The admitted relation", and section 4.3, "The vector leg, in three ways"). In an embedding space of
    the form `text` the exact pass reads some of those search rows a second time, each by its own key: the rows of
    the nearest 1,000 pieces and of every piece that lies at the distance of the last of them, which is every piece
    of the set where all lie at one distance. That exact pass ranks the set as a whole: it holds the set's references
    and their distances while it ranks them, so its working memory grows with the set. The statement before it sorted
    for its window and kept at most 1,000 rows in that sort; it was not without memory that grows with the set
    either: its plan kept what its two lookups a piece returned in a cache (PostgreSQL's Memoize), which grows with
    the set up to `work_mem` times `hash_mem_multiplier`: above 64 MB in the read-only measurement on production of
    2026-12-15, where the two sets above 250,000 pieces filled it. `search_sessions` and a clause of the web's
    Search, both of `search.index: legacy`, send this exact pass under a floor of 64 MB of `work_mem`, for that one
    statement: a session that has
    less is given 64 MB before it and its own value again after it, and a session that has more keeps what it has
    (in the Hybrid mode the pass's word leg then reads through both indexes where its other conditions hold:
    "Very frequent words in the MCP search", *Memory*). The floor is there
    because the pass asks for the set's references and vectors by a key among the values of a list, and a bitmap of
    that key that does not fit `work_mem` has every row of its pages tested against the whole list. Where 64 MB do
    not hold what the pass ranks it writes temporary files (a `temp_file_limit` has to allow that), and the list of
    the set's pieces and each owner's list of texts are held in memory whatever `work_mem` is. Where more pieces
    pass the filter than the bound that the count applied (250,000, or 20,000 where the recorded numbers sum to more
    than 250,000: above) and the search goes through the index, the statement of that walk builds no such
    relation for the walk: it tests each row that the walk is given against the row's own session. For that row it
    asks for the session's row, its published generation's and the row of that generation's revision, each by the
    columns of its primary key, and tests there what the relation tests of a session (that the source is no
    tombstone and its owner one of the owners whose sessions the index shows the reader, and the filter) and that
    the row is a piece of the published generation. Those owners, who are the owners of the list of ids below, are
    selected once for each place of the statement that tests a row, not once for each row: for the walk's test,
    and once more for the word leg's own test where a hybrid search tests the rows of its word lists itself
    (below: a text whose words together at most 10,000 word lists hold). Where a table of the three has only a
    few pages, PostgreSQL may read the whole of it for each row and not ask by the key (seen on a test archive of
    108 sessions); a typed statement with this test of a row was planned on production with the three keys on
    2026-12-09, before the release that has it.
    Without a filter and without a scope `search_sessions` in the semantic and in the hybrid mode first walks the
    vector index, and the statement of that walk holds the sessions that the reader is admitted to as a list of
    their ids: the sources that are no tombstone and whose published generation is set (the pointer is not null),
    of the owners whose sessions the index shows the reader. Those owners are selected from the users, once a
    statement: the enabled users who are the reader or members of a group of the reader's, where the reader is an
    enabled user, and whose indexing is on. The list reads no generation's row. Each row that the walk is given is
    tested against the list's ids, and for a session of the list the row's own test reads the session's row and,
    where the row is of another generation, the published generation's. In the hybrid mode, where the typed text
    still has a word after its normalization and the walk has filled its window of 1,000 rows, the same statement
    reads the word lists by their words, in one of two ways: through the word index, with the same test of each
    list row; or through both indexes of the lists for the list's sessions, and then it joins those sessions with
    their generations in a relation of its own, which is not executed where the word index is the way. (In that
    mode the statement reads in any case, by the row's id, the list of each row that the walk returns.) The
    relation named above, which joins each admitted session's generation and asks the owner's conditions once a
    session, is still what the count and the exact pass after a short walk hold, and what every statement under a
    scope holds that has the admitted sessions; and the check that precedes every search in those two
    modes (whether a session that the index shows the reader is *pending* after a change of the embedding
    model: "What a reader is answered" above) still asks the owner's conditions once a source.
    Under a filter and without a scope the count and the exact pass of `search_sessions` hold that relation, with
    the filter. The
    statement of its walk there executes it in no semantic search, and in a hybrid search only for a text whose
    words together more than 10,000 word lists hold, or that has no indexable part: each row that the walk is
    given is tested itself, as said above. In the hybrid mode, where the typed text still has a word after its
    normalization and the walk has
    filled its window of 1,000 rows, the statement first asks the word index for the lists that hold the text's
    words together (the words of a phrase wherever they stand in a list), whoever may read them, and for at most
    10,001 of them; for a text without an indexable part it does not ask. Where at most 10,000 lists hold them, it
    tests the row of each of those lists as it tests a row of the walk, reads the lists of the rows that pass by
    their ids, tests the typed text on each where the text has a phrase, and reads the word lists in neither of the
    two ways; the relation is not executed. Where more lists hold them, or the text has no indexable part, the
    statement builds the relation and reads in one of the two ways over it: through the word index with a test of
    each list row against the relation's ids, or through both indexes for the relation's sessions.
    A clause of a dashboard Search that is answered by clauses (`CONTRACT.md`, "Search by clauses") is answered
    by the statements of the same retrieval over the sessions that pass its fields, and what the statement of its
    walk holds depends on its fields: without a field the list of ids, as that of `search_sessions`. Under a field
    of any kind but `tag:` it builds no relation for the walk and tests each row that the walk is given against
    the row's own session, as that of `search_sessions` does under a filter. For that row it asks for the
    session's row and its published generation's, for the row of the session's head revision unless every field
    of the clause is `user:` (a clause's fields are of the head, where the filter of `search_sessions` is of the
    published generation's revision), and under `status:` for the owner's target and the head revision's job
    (for a job that is running also for the owner's indexing preference); each by the columns of its primary
    key, the job by those of its unique key. It tests there that the source is
    no tombstone and its owner one of the owners whose sessions the index shows the reader, who are selected once
    for each place of the statement that tests a row; the clause's fields; and that the row is a piece of the
    published generation. In the hybrid mode, where the clause's text still has a word after its normalization,
    the walk's statement also holds the clause's own relation of the sessions that pass its fields, and its word
    leg first has the bounded read of the word index, as above, whose rows it tests in the same way; the relation
    is read where more lists hold the words than the bound or the text has no indexable part, in one of the two
    ways. The count that goes before a clause's walk and the statement that ranks a clause's pieces exactly hold
    the relation and read through it, under a field of any kind. A clause that has a field `tag:` anywhere holds
    the relation in every statement: the statement of its walk asks that relation's ids for the session of each
    row that the walk is given, and in the hybrid mode its word leg reads the word lists in one of the two ways
    over the relation, with no bounded read of the word index before; a test of the row itself would build the
    session's whole tag list for each tested row for which the tag's condition is evaluated.
    The list's sessions are those of the relation without a filter and a scope in every state in which each
    published generation that is set names a row of the generations, which every writer of the server keeps; the
    pointer itself has no constraint. In the
    other state the list holds such a source and the relation does not. No row of it is found with either; but the
    count that chooses between the two ways of reading the word lists (the word index where the search admits at
    least half of the sources whose published generation is set) counts it with the list, so the other way can be
    chosen there, for the same rows.
    Measured on production on 2026-12-09 for the reader who owns most sessions, as typed statements in three rounds
    and not through the server: the relation without a filter and a scope, of 22,980 sessions, took 97 to
    119 ms, and the list of the same sessions' ids 4.9 to 5.2 ms.
    The exact pass of the `text` space also joined every reference by a hash that outgrew the role's 64 MB
    and wrote 393 MiB of temporary files a statement, the only statement of the rehearsal that did. The release before
    this one builds the count and the exact pass of a `piece` space over the same join (read in its code; it answered
    no search in the rehearsal). The hybrid mode has the same count and exact pass (read in the code; not asked). The
    archive search of `search.index: legacy` (the dashboard's list, and its search with evidence where that is not
    answered by clauses) has a
    count of its own for an operand whose first pass comes back with fewer than a window's 1,000 pieces, unless a
    count to 250,001 went before that pass (below), and sends nothing more where the pass holds every piece counted.
    Where pieces are missing and the count is within the bound of 250,000 pieces, it has an exact pass of
    its own. Above the bound it sends a wider pass through the index, which is the answer where it fills the
    window; where that pass stays short or is ended, a second count follows, and an exact pass where that count is
    within the completion's bound of 500,000 pieces. The request is refused where an exact pass returns fewer
    pieces than min(1,000, the count), and where the second count is above the completion's bound. Under a
    required field in a mode that is not Lexical it has a count of its operands' set before any pass, to 250,001 or to
    20,001, with the exact pass in the place of every pass where that count is within the bound of its limit
    ("A filter that leaves too few pieces for a first pass" above). Its restrictions are conditions on the session rows of the statement's
    corpus and name no search row, so the lookup of metadata for each search row, which the rehearsal showed for
    `search_sessions`, is not in its statements; how often a restriction was evaluated, and which search rows its count
    and its exact pass read, was PostgreSQL's choice of a plan, and the timed rehearsal asked no archive search. On
    2026-12-07 the plans of these two statements were read on the timed rehearsal's sample for the specification of a
    remedy (typed statements on a loaded host, no server; not part of this release's records): under each narrow
    restriction that was tried, in both forms, each read every search row of the table and matched it against the
    corpus by a hash. The two statements were rewritten after the one retrieval of pieces: the count and the exact pass
    of an operand now ask for the search rows of each session that their corpus admits (its owner's indexing on, the
    expression's required fields passed), by the session's id, in a subquery of its own, and nowhere else. On a suite's
    archive of 31,820 search rows, on which the statements of before, planned with their values, scanned the table of
    the search rows without a restriction and under each that the suite tries, the plans of the rewritten count, and of
    the rewritten exact pass where it is sent, read rows of admitted sessions alone, through the index of the search
    rows by session, at most once a session (a count that reaches its cap stops there), planned with their values and
    generic, for a role's working memory of 64 MB and of 4 MB (`NarrowFilterLegTest`). The plans of `mode:semantic` are
    planned under those; in the default mode the service first raises 4 MB to its floor of 16 MB, so those plans are of
    64 MB and of 16 MB. The exact pass is sent where the count is within the exact bound of 250,000 pieces: in eight
    of
    the suite's ten requests, the widest of them the one without a restriction, for which the reader who sees most
    has 28,800 pieces in 96 sessions. The other two are that request under an exact bound of 20,000 pieces, the bound
    before 2026-12-09, and a request under a wide project under an exact bound of 10,000: the count reaches its cap,
    the operand goes through the index, no exact pass is sent, and the suite holds the count's plan alone. The seven
    requests under a required field send their count first, behind the gate, and the suite holds the gate's plan
    beside the count's: the gate is made once and scans the admitted sessions once; of each it reads the published
    generation's row, and of each that has one the space of its profile and its recorded number; it reads no search
    row; and the limit that it gives the count is computed once and stands above the scan of the search rows. How a session's rows are reached stays PostgreSQL's
    choice by cost. What the two statements take on an archive of a deployment's size is not in this text: the suite
    holds their plans, not their time. Without a required field the pass through the index that precedes them is as it was.
    Under a required field no pass precedes them since the release that counts such operands first ("A filter that
    leaves too few pieces for a first pass" above): the walk that a list under a narrow restriction paid for is gone
    where the count finds the set within its bound.
    The lexical mode has no such leg and sends neither statement (read in the code); the rehearsal
    asked no word search, and what a word search for a text of many matches does under a filter is in "Very frequent
    words in the MCP search" under [Word lists](#word-lists-migration-036). On the team's deployment on 2026-12-07,
    which ran the release before this one, a search by meaning with one tag as its filter was answered `unavailable`,
    "operation failed", twice: the second call took 47.7 s between the caller's clocks before and after it, the
    caller's own time included, and the first was not timed. A word search with the same tag was answered at once,
    with a total of 20: one deployment, one tag, one day, and no figure of the archive beyond that.
  - *A text of very many pieces as the query.* With the sample's text of the most pieces as the query (3,137 pieces of
    987 sessions; 30 searches a form), each form answered every search from its first pass. The `text` space's pass
    gave out at most 83 entries of its index for its 1,000 pieces, where the `piece` space's gave out up to 1,884, and
    took 1.4 to 2.2 times the `piece` space's (five searches a figure, at a 1-minute load of 37 to 49). In the
    rehearsal's first run, on another build of the `piece` space's index over the same sample, that space answered
    none of its 30 searches and each was refused, where the `text` space answered all 30
    (`docs/drafts/20261205-2200-chronicle-distinct-vectors-spec/rehearsal/RESULTS.md`, section 5): whether a `piece`
    space answers such a query is of the build of its index, and two builds do not say how often.
  - *Writing a session* (measured on 2026-12-07 before the old search columns stopped being written; not measured
    again). A session of 480 pieces of texts new to their owner took 0.79 to 0.97 of the time that it took in the
    `piece` space, by the statements that write its vectors, references and search rows, and wrote 1.02 to 1.11 times
    the write-ahead log; a session of texts that the owner had took a fifth of the time and wrote 1.00 to 1.11 times
    the log (one to four sessions a figure; each group began after a checkpoint, so images of whole pages are most of
    the bytes). In a `text` space more of the log is written with the batches and less at the publication: a session
    of new texts wrote 37 to 58 MB in its batches and 19 to 22 MB at its publication, where the `piece` space wrote 7
    MB in the transactions of its chunks and 46 to 67 MB at its publication.
  - *What the rehearsal did not measure.* The hybrid and the lexical mode, and the archive search; more than one
    owner; another number of dimensions; more than one search at a time; the whole archive; a database in use, with
    rows being published, staged or dead while a search runs; an index that was built by insertion, as a deployment's
    is; a quiet host; a model's time; what a deployment sets of the planner beside the role's `work_mem`; the release
    before this one under the narrow filters; rows as this release writes them, with nothing in the old `document`
    column; and a change of the model (a space left, a space begun, a write into an empty index). The 7.70 of ten
    above is of one build of each index over this sample: no recall of a `text` space on a deployed database was
    measured, and with every session or half of them visible there is no exact answer to hold an answer against.
- **Not built.**
  - *An index for each owner.* All owners' vectors of a space are entries of the space's one index, as the owner
    decided. Its stated limits: a scan passes other owners' entries, which spend its budget, so its reach and its
    time are shared between owners, as they are in a `piece` space; and a text that many owners each hold has an
    entry of equal or nearly equal value for each of them, which can bring back for a search near that text the
    short window that the form removes for one owner's repeated text. One index for each owner is on record as a
    later unit, built only if a deployment with many owners needs it; it would convert no stored vector.
  - *A remedy for the cost of a search by meaning under a narrow filter.* A leg of a `text` space reads an entry's
    references and their search rows before the reader's predicate rejects a piece, so a search whose filter rejects
    most pieces near its query does that work for each of them: with a fiftieth of the sessions visible the timed
    rehearsal has that leg's first pass at 1.87 and 1.71 times the `piece` space's. In the timed rehearsal, under a
    filter that left a set within 20,000 pieces which the first pass did not fill, a search of either form waited for
    a count and an exact pass that each read every search row of the sessions that the reader could see ("What the
    timed rehearsal measured" above). No remedy for the first is built. The second, the cost of the count and of the
    exact pass, is remedied: since the one retrieval of pieces for `search_sessions`, whose count and exact pass read
    the search rows of the sessions that pass the filter alone, and for which the walk through the index before the
    count is gone where the filter leaves at most 250,000 pieces (at most 20,000 where the admitted sessions' recorded
    pieces sum to more than 250,000); and after it for an operand of the archive search of `search.index: legacy`,
    whose count and exact pass ask for the search rows of the sessions that pass the expression's required fields,
    session by session ("Where that time goes" above), and for which, under a required field, the walk before the
    count is gone too where the fields leave at most 250,000 pieces (at most 20,000 where those sessions' recorded
    pieces sum to more than 250,000), since the release that counts such an operand first. An operand of an
    expression without a required field is still walked through the index before it is counted.
  - *Reclaiming a left space's tables.* They stay ("A left space's tables stay").
  - *Leg H of the upload harness at its own size* (`chronicle/scripts/upload-bounds.py`). The leg is built for both
    forms: it runs in the one that `UPLOAD_BOUNDS_FORM` names, `piece` or `text`, with no default, its assertions
    over that form's rows. (The harness's legs A, B and E are of the form `piece` and plant it before their first
    start; its legs D and G state no form, and their space is the one that their first start registers.) In both
    forms leg H was run at a hundredth of its size and, before the corrections of its review, at the scale just
    above it at which four of its ten appends write pieces of an open passage again (`UPLOAD_BOUNDS_SCALE=0.01`,
    `0.0101`), on this release's native server, the service's role with 64 MB of `work_mem`. No assertion of these
    runs of the leg failed, and each ended `incomplete`: the split of the first indexing's phases is not run where
    they are shorter than the 15 s between its samples. At such a scale the leg leaves open what only its own size
    shows, such as whether it keeps its bounds on time and disk, and its comparison of the heads' approximate
    answers where those differ. At its own size the leg was run in neither form on this release. The leg's last
    run at that size, on a release before the stored forms and on a host shared with other work, took 13 h 30 min,
    beyond the leg's own bound of 9 hours; whether the leg keeps that bound on a quiet host is not established.
    The leg at its own size, once in each form on the tree to be rolled out, is owed before a rollout that
    performs a change into a `text` space. The check of the semantic legs' budget
    (`chronicle/scripts/test-ann-budget.sh`) runs once for each form under each of two regimes of the service
    role's `work_mem` (64 MB, the team deployment's, and 4 MB, the default of the repository's PostgreSQL module):
    four runs.
  - *The storage on ClickHouse.* The two forms are of the PostgreSQL storage. Chronicle's storage on ClickHouse
    keeps a vector with each piece, and nothing of this section is built for it.

### The Models view (migration 041)

The dashboard's Activity section **Models** (`#/activity/models`; a link to its earlier address `#/activity/usage`
leads there) shows every signed-in user the embedding model that the answering process is bound to and the
annotation model of its configuration, what the archive's index holds of the embedding model, the embedding models
before it, and how the calls of both models went over the last hour, 24 hours, 7 and 30 days, in UTC. Under it,
headed "Right now", stands the live table of model calls that was the whole section before. The view is the
dashboards' shared one (`shared/models-web`). It reads two resources outside the WebSocket protocol, which is
unchanged: `GET /api/models/v1` and `GET /api/models/v1/history/<range>` (`CONTRACT.md`, "The Models view"). Its
figures are of the whole deployment: no owner, session, text, address or credential is in a reading, in a stored
row, in an answer or in a line that the view logs. Nothing of it is configured, in the server's file or in the Nix
modules.

- **Who is answered.** A browser session, by its cookie, with no scope asked. A request with a query is refused
  400, a token 403 whether or not a cookie comes with it, a request without a live session 401, in that order (a
  token with a query is 400), and nothing of the readings, of the ledger of adopted manifests or of the archive is
  read before these checks. `CONTRACT.md` has every answer.
- **What is recorded, and by which process.** Each serving process (`serve` and `serve-standby`) records its own
  calls. Its three model clients (the embedder, the annotator and the MCP test's model) tell one recorder of the
  process, and a loop writes at each minute boundary of the system's clock what the recorder held of the minute
  that ended, with one reading of the index. The loop begins when the archive's start of the process has
  succeeded, before the server listens, and writes under an id that it draws then (22 characters that name no host
  and no account; a restart writes under another). So the rows of two processes never meet: what they counted of
  their calls in one minute is added, and of their readings of the index in one minute one is shown. `migrate`,
  `reseed-claim-order` and `password-hash` record nothing.
- **What a call is.** One request that a model client hands on, with the client's own acceptance of the answer,
  under one of four pairs of role and purpose: `embedding/documents` (a batch of an indexing job's pieces),
  `embedding/queries` (a text of a search), `annotation/annotation` (a window of an indexing job) and
  `annotation/mcp-test` (a request of an MCP test run). What a client refuses of its input before it has a request
  is no call. Of each pair the view has the calls that completed, were cancelled and failed, a failed one under
  one of eleven names (a code of Chronicle's that refines another is counted under the code it refines, as
  `model-output/truncated` under `model-output`, and a code that is none of the ten names under `other`); the texts
  and bytes of the embedding requests; the tokens that answers reported (of an annotation answer only where it
  reported both the prompt's and the completion's); the greatest number of calls in flight, which is of one
  process at most the pair's slots (`indexing.embeddingRequests`; `indexing.annotationSessions` for the two
  annotation purposes together) and of two processes their two figures added; and the times a call waited for its
  slot, its request took and it took in all, measured at Chronicle's own client, the network included.
- **Which calls carry tokens.** What a call is counted as follows what the model's client made of its answer.
  *Failed under `model-output`, with no tokens*: an answer that the client's decoder refuses (the embedder's
  vectors, the annotator's decision, the MCP test's reply); a response beyond its byte bound and an answer that is
  no JSON, which the request itself refuses; and a reply of the MCP test's model that the run refuses for a tool
  call's id of an earlier round. *Completed, with the tokens that its answer reported*: every answer that its
  client read and returned, an annotation answer among them that the indexing job then rejects in its own
  bookkeeping. That last class exists only with `indexing.annotationContinuations` on, when an answer that stops
  at a fragment boundary is returned to the job: the job does not keep it where the request for the rest of the
  window would exceed the request's bounds, or where it is the window's fifth answer that is not final. After
  such a rejection the job asks again, which is another call, or, where the rejection is the window's fifth (the
  fifth answer that is not final always is), gives the window up and fails its attempt. The rejection is in the
  job's log line `annotation attempt failed`, with `model-output` as its code, and not among the view's failures.
  A request that the hold of the embedding identity refuses before it is sent is a failed call under
  `model-identity`.
- **"Right now" is another count.** The live table under the view is of the signed-in user's own calls (the
  indexing of that user's sessions, that user's searches and MCP test runs) in the process that answers the page,
  over about its last ten seconds. It adds the tokens that an answer reported whatever became of the answer, so
  the two parts of one page need not agree: an embedding answer whose vectors the embedder refuses is a failed
  call without tokens above and a completed call with its tokens in the table.
- **What the index's numbers count.** Pieces: what Chronicle embeds, the pieces of a session's published
  generation (the count that its publication recorded, or its stored pieces where it recorded none). They are of
  the sessions that the index shows some reader (not purged, of an enabled owner whose indexing is on) and that
  are published under a registered profile, in the three classes of "While the archive is embedded again" above
  ("What a reader is answered"), for the whole archive and not for a reader:
  - "embedded with this model": the pieces of the sessions that are published under the embedding space of the
    answering process;
  - "waiting": those of the *pending* sessions, which are published under another space at their head revision
    while their owner targets the deployment's profile and the job of their head under it is `Queued` or `Running`
    and was not retried: the sessions that wait to be embedded again as they stand;
  - "found by words only": those of the *waiting* sessions of that section, which are all the others that are
    published under another space. The words are Chronicle's in the shared view (the owner's decision of
    2026-12-09): the answers call the number `failed`, and the view's other dashboards show theirs as "failed". A
    session is counted here where one of the conditions of *pending* does not hold, and the owner's target is asked
    first:
    - *Its owner targets another profile than the deployment's, or has no target.* The session is counted here
      whatever job its head has under the deployment's profile: a job there that failed or completed at an earlier
      time says nothing of work now. A start retargets only the owners whose target is a registered profile of the
      deployment's annotation identity on another embedding space ("Who is retargeted" above); an owner of another
      annotation identity, and one whose target is not a registered profile, keeps its target. The deployment
      embeds no session of an owner while that owner targets another profile: it runs the jobs of its own profile,
      for the owners who target it. Two ways that end it, as examples: the owner's **Rebuild archive index**, which
      makes the deployment's profile the owner's target and queues a job for every head; and, where the owner's
      target is a profile of the deployment's embedding space, a **Switch without backfill**, after which a new
      revision of a session is indexed under the new target. The count before a change has the sessions of the
      owners of another annotation identity as `otherIdentityPublished`.
    - *Its owner targets the deployment's profile: the usual cases.* The job of its head under that profile
      failed, with whatever error, also after a retry; or that job is `Queued` or `Running`, and the head is ahead
      of what is published (the session got a newer revision since it was published) or its owner retried the job.
    - *Its owner targets the deployment's profile: others that the condition counts, these among them.* A head
      that has no job under the deployment's profile: a start gives a job only to a head that has one under its
      owner's earlier target ("The jobs of their sessions" above, whose third row gets none either), and a
      **Switch without backfill** moves the target and queues no job. Of the sessions of the owners that the counted
      change retargets, the count before a change has as `noJobPublished` those that are published under another
      embedding space than the destination's and for which a start would make or write again no job under the
      destination's profile (its rows `noJob` and `noJobPublished`, "The count before a change" above). A rebuild,
      and a later revision of the session, give the head a job. And a head whose job under the deployment's profile
      is `Complete` while what is published is of another space: that job completed with a publication under the
      deployment's profile, and the session was published under another space after it. No worker claims a
      `Complete` job; it is no failed job, and **Retry failed**, which takes failed jobs alone, does not queue it.
      What queues that job again is `RetryJob` of it, which takes a job in any state (the dashboard offers **Retry
      indexing** on a failed job only; the command-line client's `jobs retry` sends it for the job that it is
      given), and the owner's rebuild; and a later revision of the session has a job of its own.

    While the figure is above 0 the page has one line under the figures: "Found by words only: these conversations'
    published pieces are not embedded with this model, and the refusal after a model change does not wait for them,
    for example because their indexing failed, or because they changed or were retried and are queued or running
    again. Search here does not find them by meaning until they are published with this model. For your own failed
    jobs, see Activity." It says what holds of every session of the class and gives the usual cases as examples; it
    lists no kinds as all of them. It names the model by the words of the first figure: during a hold both say "the
    model the index was built with". No reader is refused `embedding-change` for this class. A reader whose view
    holds a session of an owner whose target is not a registered profile is refused `unavailable`, as before a
    change, and such a session, where it is published under another space, is counted in this class: so the line
    says that the change's refusal does not wait for these sessions, and not that nobody is refused for them. What a
    search finds of a session of this class is in that section's table: nothing by its meaning, and by its words
    what the lexical modes and the archive's Hybrid mode find; the search's hybrid mode finds no such session, which
    the figure's words do not say. An owner's failed jobs in **Activity** explain only a part of the class;
  - "of N pieces": the three together.

  A session that was never published is in no number, whatever its job does: new sessions and sessions whose
  first indexing failed are seen in **Activity**, not here. Where no session is published under another embedding
  space, which is the state outside a change of the embedding model, the embedded pieces are all N and "waiting"
  and "found by words only" are zero.
- **How the index is read.** Each serving process reads the index once a minute, by one statement in a transaction
  of its own, which PostgreSQL ends when it has run for 5 s; the loop itself waits 5 s for the reading and goes on
  without it. A minute whose reading failed or was late is written without one: the chart "Waiting to be embedded"
  has no point for it, never a zero, and the log has a warning (below). On production on 2026-12-06 (13,299
  published sessions; 5.2 million pieces in recorded counts, and 3,349 published generations without a recorded
  count) the statement took 19.3 s when it was run first, eleven minutes after PostgreSQL had started, nearly all of
  it reading from disk the pieces of the generations without a recorded count, and 0.32 s when it was run again.
  These are two readings of one database on one day and promise nothing of another. What they say with the 5 s:
  after a restart of PostgreSQL the view can be without a reading of the index for some minutes, and afterwards a
  reading costs each serving process a fraction of a second a minute.
- **The index line and the first minute.** The line under "Index" is the last reading that was written under the
  adoption that the answering process is bound under (an adoption of `ch_embedding_manifests`: a manifest and the
  time it was adopted), where that reading is at most an hour old. It is missing, and the page says "The index
  has not been read yet.", only for an adoption without such a reading: after a start that adopted another
  manifest, until a process under that adoption has written its first minute, and where the last reading under
  the adoption is more than an hour old. A restart under the same adoption, and a second process under it, show
  the last reading written under it before they have written a minute of their own.
- **A change of the embedding model in the view.** While a session of the archive is *pending* under the
  answering process's profile, and that process's embedding identity is not held, the part "Index" has the notice
  "The embedding model changed: every piece is being embedded again": the pieces embedded again of all N with
  their share, the pieces embedded a minute over the recorded minutes of the last hour, and the time left at that
  pace.
  - The share and the time left are of all N pieces, the pieces counted as "found by words only" among them. A job
    embeds a session of that class only while its owner targets the deployment's profile and the job of its head
    under that profile is `Queued` or `Running`: a session with a newer revision than its publication, and one
    whose job its owner retried, each once that job has published. No job embeds the others as they stand, and
    "What the index's numbers count" above says for each what changes that: a session whose head's job failed, also
    one whose retried job failed again ("The two job errors of a change" above says what a failed job needs); one
    whose head has no job under the deployment's profile, or a `Complete` one; and one whose owner targets another
    profile. A newer revision of a session whose owner targets the deployment's profile queues the job of its new
    head under that profile. While such a session stays as it is, its pieces are not among the embedded ones: the
    percentage that the notice shows is rounded, and can read 100 % while pieces remain, and the time left counts
    work that the change will not do.
  - The title, and the hold's sentence "A restart takes the reported model into use and embeds all N pieces again",
    say more than the server does: a change embeds again the sessions whose jobs succeed and leaves the others
    counted as "found by words only" (the owner's decision that the change's refusal waits for none of them). The
    sentence under the progress says for which sessions the change refuses a reader and for which it does not, as
    "While the archive is embedded again" has it.
  - The notice is decided at each answer of the summary, which an open page asks every 30 s. It goes when no
    session of the archive is pending. That can be before the read of "How far the change is" above shows the end
    of the change: that read counts every unfinished job of the deployment's profile, of sessions that were never
    published, of sessions with a newer revision and of retried jobs too, and none of those is of a pending
    session. A retry of a failed job does not bring the notice back: its session waits. An owner's rebuild does,
    while its jobs are queued or running, for that owner's sessions that are published at their head under another
    embedding space.
  - In the first minute after the start that adopted, the notice has no progress and the page says "The index
    has not been read yet.".
  - While the embedding service reports another manifest than the bound one (the hold of "The embedding identity"
    above), the page has the hold's alert and no notice of a change. An answer made while a hold begins or ends
    can carry both, and the page then shows both until its next answer.
  - A process that still runs under the earlier manifest after another process's start adopted answers for itself. Its
    index line counts by its own embedding space, and its page says "Another process of this service took another
    model into use" where the ledger's current adoption is not of its manifest. It counts as embedded the pieces
    that are still published under its own embedding space, and in its third figure those that the other process
    has published under the adopted one, whose owners no longer target its profile. Whether it also shows the hold's
    alert, or a notice of a change, follows as for any process: from what its own embedding service reports, and from
    the sessions that are pending under its own profile. The state is outside the preconditions: every process is
    restarted at a change (precondition 7).
- **Earlier models.** The table has the 20 latest adoptions before the current one, each with the pieces that were
  embedded under it at the last reading of the index that was written under it, and "–" for an adoption under which no
  such reading was written, as it is for every adoption that had ended before this release first started. The adoption
  that is current when this release first starts under an unchanged manifest is kept (a start that keeps its manifest
  writes no adoption), and a reading of the index can be written under it from then on. Once it is replaced it shows
  the count of the last such reading, and keeps "–" where none was written, as under a process that was stopped before
  its first minute boundary (a stop reads no index) or one whose readings of the index all failed or ran out. A
  process that still runs under an adoption after the ledger replaced it goes on writing its readings, so that number
  can be of a later time than the adoption's end.
- **Where it is kept, and for how long.** Migration 041 creates three tables, the services' shared store of
  readings under Chronicle's names: `ch_model_minutes` (a row for each minute, writing process and series),
  `ch_model_hours` (a row for each settled hour and series) and `ch_model_adoptions` (for each adoption of
  `ch_embedding_manifests` that a process wrote a reading under, the last reading of the index under it). The
  loop keeps the retention itself, when it starts and when the UTC day has changed: minutes from the start of the
  UTC day two days back, hours from the start of the UTC day thirty days back; a row of `ch_model_adoptions` is
  kept. The ranges of an hour and of 24 hours are read from the minutes, those of 7 and 30 days from the hours;
  an hour is settled eleven minutes after its end, and the two long ranges show it only then. Every start runs
  the migration: it is DDL only and idempotent, reads and locks no table of the archive, and has no rollback
  script, because a release before this one neither reads nor writes the three tables (so the migration says; no
  such release was run beside them).
  **Closed once a space of the form `text` is registered:** on such a database no release before the unit of
  "Vectors of a `text` space (migration 044)" is started, whatever this paragraph says of the previous release; "The
  one-way step" of that section says how to tell, and what such a release would do.
- **What is not written is a gap, never a zero.** A minute that no process recorded, as every minute is while no
  process runs, is a gap of the charts ("not recorded"), and a minute that was recorded without a reading of the
  index has no point in the index's chart. While the database does not take a minute's rows they wait in the
  process's memory, the ten latest minutes at the most; an older one is dropped, and what waits is written, the
  oldest first, when the database takes it again. A process that is told to stop ends the unit of work that it has
  in hand, then writes what waits and the minute in progress, and waits at most 5 s for that; what is not written by
  then is lost, as is everything that a killed process held in memory.
- **What the view's reads and writes wait for.**
  - No publication gate: an answer's reads run on the requests' admission, and the loop's writes and its reading
    of the index on the background admission beside the worker's short units; the gate is taken by maintenance
    and by a publication's staging alone.
  - A permit of its admission and then a connection, as every unit of work on the pool waits for them, both before its
    statements begin. A unit waits for a permit at most the pool's queue timeout (`databaseLimits.queueTimeoutMs`),
    and is refused at once where the admission's queue is full. On a pool without a background lane of its own
    (`requestConnections` and `backgroundConnections` omitted and `maxConnections` below 8) requests and background
    work share one admission; at two connections it has one permit beside the renewal's, and a publication's staging
    transaction can hold that permit for as long as the publication timeout allows. With its permit the unit borrows a
    connection of the pool and resets it, which is also the pool's test that the connection lives, under a budget of
    the pool's own for the borrows, the resets and their repetitions together: `databaseLimits.connectTimeoutMs` in
    whole seconds, rounded up. Only then do its statements begin. So after a restart of PostgreSQL, with permits free
    and the pool's connections stale, a unit can wait longer than the queue timeout before its first statement. A unit
    for which either wait runs out fails by the store: for a read the route answers 503 `unavailable` with
    `Retry-After: 5`, the loop's write waits for the passes that follow, and its reading of the index is missing from
    the minute.
  - Its own statements, each under a bound. The 5 s are of the view's reads (the readings, the ledger's adoptions, the
    read behind the notice of a change) and of the reading of the index: each shortens the statement timeout of its
    transaction to that deadline (one that is shorter already stays), and PostgreSQL ends a statement that runs
    longer. A write of the loop (a minute's rows, the settling of an hour, the expiry) does not: it runs in an
    ordinary transaction of the pool, under the timeouts that every unit of work has, at most
    `databaseLimits.statementTimeoutMs` for a statement and `databaseLimits.lockTimeoutMs` for the wait for a lock,
    both required keys of the configuration (the pool shortens a session's timeouts to them and lengthens none, so a
    shorter one that the role has in the database stays). The second run below shows it: with `databaseLimits` of 30 s
    for a statement and 35 s for a lock, which the fixture's database also gives the role, each write that waited for
    the held tables failed thirty seconds after its minute boundary, where a read of the same tables was answered
    after five.
  - A start of another process, as every read of the archive's tables waits for it: a start alters tables of the
    archive in its one transaction and holds them against readers until it ends. Of the view, the read behind
    the notice of a change and the reading of the index read such tables. Each waits at most its statement's 5 s:
    the summary is then answered 503 with `Retry-After`, and the minute is written without a reading of the
    index. And a start waits for a running reading of the index at most that reading's 5 s.
- **The lines of the log.** The view logs nothing while all is well. The loop's lines are warnings that begin
  `model readings:`, each a fixed text with numbers and a code and never a text of a failure; the routes' are
  errors that begin `models plane:`. Those quoted here were seen in three runs of the server on the JVM against an
  owned PostgreSQL (2026-12-06; `databaseLimits` of 30 s for a statement and 5 s in the queue for a connection).
  - Another session held `ch_sources` for 20 s across a minute boundary, as a start of another process holds the
    archive's tables. Five seconds after the boundary: `model readings: index probe late`. Five seconds after
    that, the write having waited its 5 s for a connection (the worker's claims, which use the same table,
    failed in the same seconds): `model readings: write failed code=admission-timeout waiting=1`. The minute was
    written at the next boundary, without a reading of the index, and the minute after it had its reading.
  - Another session held the three tables of the readings for 10 min 45 s. Thirty seconds after each boundary:
    `model readings: write failed code=database-unavailable waiting=1`, and so on to `waiting=10`; at the
    eleventh boundary: `model readings: minute dropped waiting=10 dropped=1`. Fifteen seconds later the tables
    were free and the ten minutes that waited were written: the hour's history had every minute of the hold but
    the one that was dropped, which was a gap. While the tables were held, both resources answered 503 after 5 s,
    with `Retry-After: 5` and `{"code":"unavailable","message":"database unavailable"}`; the page then says "The
    models’ state is unavailable right now." and offers to ask again.
  - A stored reading was given a number below zero by hand, in `ch_model_adoptions` and then in
    `ch_model_minutes`. The resource that reads the row answered 500 with
    `{"code":"unavailable","message":"request failed"}`, and the server logged `models plane: a stored row failed
    its read`; the other resource answered as before, and both did once the number was put back.

  The loop has further lines of the same beginning that no run of this unit produced: for a reading of the index
  that failed before its 5 s were over, for an hour that could not be settled and for an expiry that failed, each
  with the failure's code.
- **Storage on ClickHouse has no Models view.** The store of the readings and the ledger of adopted manifests are
  not built for that storage, and a wiring of it has to bind the view absent: no route (a request under
  `/api/models/` is answered 404 as any path that the server does not have), no loop, and the dashboard's section
  is the live table's own, titled "Model usage". No configuration selects that storage, so no deployment has such
  a server.

### Optional managed GPU model serving

`smind.services.chronicle.models.annotation` and `.embedding` are disabled by default. Enabling a role provisions checksummed weights outside the Nix store and a loopback endpoint; the module supplies its full URL, served name, semantic revision and credential path to Chronicle. Remove explicit external endpoint/model/revision/credential settings for that role if using this autowiring. Embedding dimensions and prefixes remain explicit; the embedding role writes them into the embedding manifest its server reports, and its dimensions must be the model's native ones or one of its Matryoshka widths.

The default runtime is the official vLLM 0.29.0 Linux/amd64 image pinned by registry digest, launched with daemonless Podman and NVIDIA CDI. The engine runs as root but the model process uses a dedicated nonroot UID/GID, read-only weights/configuration and a writable private cache. API keys are staged as model-owned runtime-only credentials, never command arguments or Nix-store values. Configure the host's NVIDIA driver separately. No model port is opened in the firewall. The pinned nixpkgs native CUDA vLLM is marked broken; the module does not clear that marker. The alternative `backend="native"` requires an explicitly supplied compatible package.

For the public checkpoints used by the CUDA experiments, the repository includes complete pinned manifests. Merge this example with the user/database/TLS settings above, removing that example's external model overrides:

```nix
let
  manifest = name: builtins.fromJSON (builtins.readFile
    (inputs.ponygirls + "/chronicle/model-manifests/${name}.json"));
in {
  smind.services.chronicle = {
    models.embedding = (manifest "nemotron-embed-1b-v2") // {
      enable = true;
      apiKeyFile = "/run/secrets/chronicle-embedding-key";
      maxModelLength = 8192;
      cudaVisibleDevices = [ "0" ];
      enforceEager = true;
      trustRemoteCode = true; # Review the pinned custom Python before enabling.
      manifest = {
        name = "Llama Nemotron Embed 1B v2";
        nativeDimensions = 2048;
        matryoshka = [ 2048 1024 768 512 384 ];
        pooling = "mean";
        runtime = "vLLM 0.29.0";
      };
    };
    models.annotation = (manifest "qwen3-4b-instruct-2507") // {
      enable = true;
      apiKeyFile = "/run/secrets/chronicle-annotation-key";
      maxModelLength = 8192;
      cudaVisibleDevices = [ "1" ];
      enforceEager = true;
    };
    embedding = {
      dimensions = 2048;
      sendDimensions = false;
      queryPrefix = "query: ";
      documentPrefix = "passage: ";
    };
  };
}
```

This example needs two suitable GPUs; adjust placement/memory utilization for the machine. See [CUDA validation](cuda-validation.md) for exact experimental runtime identity and limitations: native wheel inference does **not** prove OCI/CDI execution.

A role requires an immutable 40-character repository revision, a complete relative-path→SHA256 `files` manifest, `apiKeyFile` and `maxModelLength`. The embedding role also requires what its embedding manifest cannot derive: `manifest.name`, `manifest.nativeDimensions`, `manifest.matryoshka` (the widths the model was trained to be cut to, empty for none), `manifest.pooling` and `manifest.runtime` (the runtime as the manifest states it for people; it configures nothing); the example's values are those of the pinned model card and pooling configuration and of the default image. Include model/tokenizer configuration, tokenizer data, every weight shard/index and any reviewed custom Python files. Set `trustRemoteCode=true` only after reviewing that pinned code. Set GPU IDs and memory limits for the actual machine; defaults use separate GPUs for the two roles. Downloads resume verified partial files and publish the identity-stamped artifact only after every checksum succeeds. Corrupt published artifacts fail closed rather than being silently repaired. Restart the affected role and Chronicle after rotating API credentials. The model-user weights unit owns cache creation; the rootful engine unit must not claim that cache through `CacheDirectory`, which would reset its descendants' ownership on restart. If an earlier experimental configuration already produced root-owned cache descendants, stop the affected service and explicitly rebuild only its known generated cache. This preventive policy does not silently repair existing corrupted caches or recursively chown an untrusted tree.

## Indexed retrieval and SSD tuning

API 1.1 retrieves only currently published chunks through a dedicated projection, replaced atomically with publication. Lexical search uses GIN with `@@`; vector candidates use normalized half-precision HNSW and are reranked by the cosine distance of their stored vectors, full precision in an embedding space of the form `piece` and half precision in one of the form `text` ("Vectors of a `text` space (migration 044)"). Indexed dimensions are explicitly bounded to 4000, including Nemotron's 2048 dimensions. Stored original vectors, which a space of the form `piece` has and one of the form `text` has not (it stores each vector scaled to unit length, as 2-byte floats), and historical source generations remain intact. Filtered ANN uses iterative scanning and live ACLs, but approximation/scan budgets can omit candidates: semantic/hybrid counts describe the returned ranking window, not a global archive total. API 1.0 is an explicit legacy exact-search compatibility path, not a fallback from failed ANN.

A dashboard Search that fails `projection` with the UUIDs of a session and a chunk whose score is no finite number has met a stored vector of length zero (a space of the form `piece` alone can hold one). A Search that is answered by clauses (`CONTRACT.md`, "Search by clauses") in the Semantic mode fails so whenever its candidates include that chunk, while the chunk is published: there a candidate's score is one less its distance from the query, which for such a vector is no number. In the Hybrid mode a candidate's score is of its ranks and is finite, so the search answers, and can show that chunk as a word's place. Note the two UUIDs and report them.

Set host-wide tuning on the shared provider, not an application's retired local-cluster options: `ponygirls.servicePostgres.randomPageCost = 1.1`, `effectiveIoConcurrency = 200` and `maintenanceIoConcurrency = 100` are SSD-oriented starting values. Provider options also expose explicit buffer/cache/maintenance memory budgets. These settings affect every database in that cluster; external databases are not modified. No RAM size is guessed, and fsync/synchronous-commit durability must remain enabled. This is not a storage benchmark: measure query plans/recall and the actual workload.

## Users and agents

Sign in, open **Access**, and mint tokens. A single Home Manager credential used for both collection and search needs `Ingest` + `Read`; `Raw` is separate. Tokens cannot manage groups or mint more tokens. The secret is shown once; after an uncertain mint, resolve the receipt, revoke that token and mint another.

```nix
# Alongside homeManagerModules.dev-llm, or its Chronicle client module.
smind.hm.dev.llm.chronicle = {
  enable = true; # MCP only; does NOT start collection
  url = "https://chronicle.example.net";
  tokenFile = "/run/secrets/chronicle-agent-token";
  collector = {
    enable = true; # explicit upload/privacy opt-in
    exclusions.profiles = [ "personal" ];
  };
};
```

With `enable` the module also gives every harness an AGENTS.md section on when and how to consult the archive (`nix/hm/chronicle/context.md`) and the skill `recall-sessions`, and gives Pi the line it lists the server by (`nix/hm/chronicle/listing.txt`).

A direct `pi` launch needs no wrapper: Pi's MCP entry resolves its Authorization header when it connects, through the same runtime-token helper as `chronicle-run` and with its checks (a 43-character base64url token; a file outside the Nix store), from a runtime `CHRONICLE_TOKEN` or `CHRONICLE_TOKEN_FILE` when one is set and otherwise from the configured `tokenFile`. Claude Code and Codex take `CHRONICLE_TOKEN` from their environment: for a direct launch use `chronicle-run claude` (or `codex`; `chronicle-run pi` works as before); yolo receives the validated runtime token through the existing sandbox credential mechanism. Do not put secrets in URLs, argv or the Nix store. Review the [collector README](../collector/README.md) before enabling native/yolo-profile discovery. Group acceptance shares all archived sessions with current and future members; sharing is direct, not transitive.

## Failure recovery

- `archived` is not `indexed`: raw/status views survive model failure; explicit lexical search remains available when semantic search is unavailable. There is no hidden hybrid→lexical fallback. An open source view pins its revision and annotation generation while head/index counters may advance. **Reload source snapshot** selects the current published source; **View latest archived revision** reads a newer, possibly unindexed archive without attaching older annotations. MCP readers should carry the returned `view.revision` and `view.generationId` into subsequent source/chunk requests.
- Graceful shutdown uses the pinned HTTP server's 30-second active-connection drain; the NixOS service allows 60 seconds. Closing clients first exits much faster. Do not diagnose an open-WebSocket drain with a 5-second kill deadline.
- Review **Activity** and retry failed jobs after correcting the model/configuration. Durable leases and fencing recover interrupted workers; newer archive revisions cannot be replaced by stale workers.
- Collector `--status` shows coverage, pending requests, quarantines and conflicts. Lost acknowledgements retry the same bytes/request ID. Resolve CAS conflicts explicitly; do not silently rewrite expected revisions.
- Exclusions/redaction act before spool/upload. Purge an accidentally uploaded source, then drop/tombstone or exclude it locally; see the collector's `--drop` procedure. Redaction cannot guarantee recognition of arbitrary secrets in prose.
- Changing the annotation model, revision or request policy changes the index profile. `strict-json-schema-32k` sends the same schema as `strict-json-schema`, with `max_tokens=32768` and no model-template override. Startup does not retarget existing owners for such a change; a changed embedding model is another matter, which the start itself acts on ("A change of the embedding model" under "Models"). If the embedding space is unchanged, use **Maintenance → Review profile switch → Switch without backfill** to use the deployed profile for new sessions and new revisions only. This queues zero replacement jobs, stops unfinished work on obsolete profiles, and leaves existing publications and historical views intact. Use **Rebuild archive index** instead only when you want to replace the existing archive index. Verify any rebuild cohort to completion rather than treating queued work as success.
- Back up the **whole** database, including archive, memberships, receipts, jobs and index profiles. Use `pg_dump`/`pg_restore` or a tested PostgreSQL backup system; periodically restore into a separate database and verify raw retrieval and search. An index-only backup is insufficient. The repository has no command of a restore. What is restored after a change of the embedding model, and what is checked before the start and after it, is in "The one-way step" under "Models".

## Verification

Before release, run `scripts/verify chronicle` from the repository root: it builds the package and the complete backend, dashboard, browser, collector, CLI, protocol and evaluation suites as cacheable Nix checks (see `README.md`, "Verification"). None of those suites executes the native server; two further members of the set run the packaged native server with the packaged dashboard on an owned PostgreSQL: the accounts' scenario (`chronicle-account-e2e`) and the Models view's (`chronicle-models-e2e`: the answers and refusals of `/api/models/v1`; the shared view's scenario in Chromium; and, in real time, after a baseline reading of the view and one search by meaning of the check's own, a later reading of the view that lists a recorded point with a call that the baseline reading did not list). That last check does not show which call the new point counts, nor at which minute boundary it was written. Its one bound of 90 s is around its own readings of the page and its own search too, so on a heavily loaded host it can fail for the harness's slowness; its message then names the part that was over its allowance, in the script's words `Over its allowance: <the parts>. A part of the check's own that is over its allowance says nothing of the view.` `tests/workflow.test.ts` is an on-demand real-process acceptance test with an actual PostgreSQL/pgvector instance, HTTPS model simulator, generated TypeScript↔Scala codecs, collector CLI and official MCP client. It requires `PG_BIN`, `JAVA_HOME`, `PLAYWRIGHT_BROWSERS_PATH` and `CHRONICLE_SERVER_COMMAND` (a JSON command array). It uses the built dashboard and collector (`npm run build` in each), exercises all eight tools through the official MCP client, pins source views across a model outage and new publication, drives the actual dashboard, and writes ignored desktop/mobile screenshots under `tests/artifacts/`. Run it once for the JVM jar and once for the native executable. See the delivery progress/evidence notes for observed results, not this runbook's intended checks.
