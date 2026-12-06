# Chronicle operations

## Deployment

Chronicle is separate from Haystack and Manure. The server is Linux-native; the collector CLI supports Linux/macOS discovery, but the managed collector daemon is currently Linux/systemd-user only. Nothing collects sessions until explicitly enabled.

```bash
nix develop .#chronicle
nix build .#chronicle .#chronicle-collector
```

The Linux build uses GraalVM's supported fully-static musl target. This avoids the pinned glibc 2.44 mixed static-libm/dynamic-libc linker defect (`_dl_x86_cpu_features`), independently reproduced with a C `log2` program. It is still a native image, not a JVM fallback. The server uses Scala 3.9.0 with `-Yretain-trees`; Baboon 0.0.200 codecs compile in an isolated Scala 2.13.18 library because that generator's runtime is not Scala-3-source-compatible. See the server README for build probes.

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
  the whole index.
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
  epoch layout) run this script first, then `down-025`, then `down-024`.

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
unchanged profile: it annotates and embeds every window again — use it to replace accepted annotations. A replacement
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
  annotator closes them; nothing bounds their length.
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
- **Migration 030** (applied by the start) adds `ch_tokens.operate_jobs` and `ch_mutations.token` (metadata-only, no
  rewrite): the OperateJobs grant of a token and the token that executed a mutation first (job operations for tokens,
  CONTRACT.md). Since migration 035 the tokens are rows of the shared account table and the grant is the scope
  `OperateJobs` of a token's row there; the column is added only on a database whose `ch_tokens` is still a table.
- **Rollback past OPS.** Remove `"OperateJobs"` from configured tokens' `scopes` (the earlier release refuses a configuration
  that names it), then deploy the earlier release. No data step and no down script: the earlier release ignores both
  columns. Issued tokens with OperateJobs act with their typed scopes and regain OperateJobs if OPS returns; revoke them
  first if that is unwanted. For an older rollback, 030 needs nothing: run `down-029`, then `down-028`.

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

## Claim order columns (migration 033)

- **Migration 033** (applied by the start and by `migrate`) adds `ch_jobs.waiting_since` (when a job began waiting) and
  `ch_jobs.bulk` (bulk work: a retry-failed apply or an owner rebuild), nullable without a default (no rewrite), and four
  partial indexes (`ch_jobs_class`, `ch_jobs_age`, `ch_jobs_sized`, `ch_jobs_running`). The server writes both on every
  insert and re-queue that starts a wait, whatever the claim order configured: a revision switch keeps its queued
  predecessor's, RetryJob starts the job now as fresh work, a retry-failed apply or a rebuild starts all its jobs at one
  time as bulk work; claims, deferrals, holds, failures and preference changes keep them. No authority check reads them.
- **An offline step.** Adding the columns takes ACCESS EXCLUSIVE on `ch_jobs` and holds it until the start transaction
  commits (index builds and the start fill included): every reader and writer of `ch_jobs` waits meanwhile. Stop or replace
  the serving release before the first start of this release on a database without 033; never run `migrate` beside a
  serving image for it. Later starts skip the physical column and index work but still issue `ADD COLUMN IF NOT EXISTS`,
  so they still take ACCESS EXCLUSIVE on `ch_jobs` until the start transaction commits, including the start fill, which runs before
  that commit: an applied 033 does not make an online `migrate` safe.
- **Start fill.** Every start fills the NULLs of unfinished jobs (Queued, Running) in its transaction, all with that
  transaction's time, and reports `claim order start fill rows=N` (`serve`: an info line `chronicle start claim order
  start fill rows=N` once the server listens; `migrate`: a stderr line `chronicle claim order start fill rows=N`), only
  after the whole start succeeded. A failed start does not report a fill count. The fill rolls back if its own transaction
  fails; a later startup failure does not undo a committed migration or fill. A job is filed bulk when it is a member of its
  owner's current rebuild cohort (the member's run and target epoch still the job's) or was ever retried
  (`annotation_retry_epoch` > 0: single retries before 033 are filed bulk once); every other job fresh.
- **Reseed.** `chronicle-server reseed-claim-order CONFIG.json`, with the server stopped (it takes the start lock
  71393721), gives every unfinished job one new time and the class above and prints `claim order reseed rows=N bulk=B
  fresh=F`. It is MANDATORY after any period in which a release older than 033 served a migrated database and retried or
  rebuilt jobs (a rollback window), even when the next start fill reports `rows=0`: those releases re-queue jobs without
  touching the columns, leaving stale non-NULL values the fill cannot see. The ages before the reseed are lost. It
  refuses (`migration-required`) on a database without 033.
- **Rollback.** The previous release starts on a database migrated to 033: its inserts name their columns (NULLs, filled
  by the next start of this release), it never reads them, and claims in its own order. Then reseed as above before serving with this release again. To drop the 033 objects
  (full revert only), stop the server and run `chronicle/scripts/down-033-claim-order.sql` (read-only preflight, then
  `mode=apply` with the confirmation it names); a later start migrates again (ages lost). Before an older rollback run it
  first.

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
  a second and ended one authenticated request of each concurrent caller.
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
  A start states no isolation level for its transactions: where `default_transaction_isolation` is repeatable read
  or serializable for the server, the database, the role or the connection, its first transaction reads the tokens
  (and, at migration 034, the sessions) as they were at its first statement, before it holds their table, so that
  what an earlier server committed in between would be carried as it was before (a token revoked then, as active)
  or lost with the table (a token issued then), and the stop of the earlier release, not the migration's lock, is
  then what the move rests on.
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
  count was read. A start that changes nothing sends no more statements than before (80 where it sent 94 with three
  configured tokens, and 80 without any, as before): it reads the shared token table once, whole, where the
  reconciliation locked `ch_tokens` and read and wrote each configured token. Measured on the test host with one caller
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
- **Very frequent words in the MCP search.** A search whose text matches more than 200,000 passages is answered by a
  statement of its own that finds and counts every matching session and ranks each by its first 8 matching passages
  (`CONTRACT.md`). On production on 2026-12-06, with 6.2 million passages in 13,100 sessions, it took 2.4 to 2.6 s for
  a word in 8 % of the passages, 5 to 6 s for one in 25 %, 5 to 9 s for one in 39 % and 7 to 10 s for the most
  frequent word tried (74 %); the release before took 3 to 4 s, 6 to 9 s, 8 to 13 s and 12 to 16 s in the same rounds.
  The statement deadline is 30 s. Its time still grows with the passages that match (about a second a million) and
  with the sessions that hold the word, so with the archive: when such searches come near the deadline, nothing in
  the configuration widens the margin. How long they take is in the server's log: a line `client operation
  transport=mcp operation=search_sessions … millis=…` for every search of a second or more. What the statement needs:
  it keeps the matching passages' rows in a temporary file, 0.3 GB for the most frequent word then (a
  `temp_file_limit` has to allow that), and it sorts each session's matches among its first 64 passages in memory,
  58 MB for that word: a `work_mem` of 64 MB for the service's role holds that today, and under a smaller one, or in a
  larger archive, the sort goes to disk, which is slower and not wrong.
- **A page of the search view refused by its byte budget.** One page of an archive search reads at most 256 KiB of
  stored JSON (`CONTRACT.md`): its eleven rows, and for every passage a row shows, up to two, the whole stored
  passage. On production on 2026-12-05 the largest of 120 sampled pages read 180 KB. The first release with the word
  search of the search view had a bound of 64 KiB and refused 36 of them, most pages whose rows show two passages,
  with `read-budget` and "archive search source byte budget exceeded"; the operation record (`CONTRACT.md`) shows
  such a request with that outcome. Deploy no release of the word search whose `CONTRACT.md` still says "admission
  is64KiB". What the bound still refuses is a page of very large rows, and a row is large by its tags, which it
  carries twice: one conversation there has 2,761 tags (85 KB of its row), seven more have 756 to 1,359. Three or
  four of these on one page are refused. The bound is a constant of the release, not configuration.
- **Roles.** From the release whose searches read the lists, a database role of its own that runs the read tools
  (the MCP search under a SELECT-only role, for example) needs `SELECT` on `ch_search_words` as on the service's
  other tables. The table belongs to the owner of the service's tables, so the service's own role needs nothing.
- **Rollback.** The previous release starts and serves on a database with these objects without any script; the
  triggers keep the lists complete meanwhile, and this release starts again afterwards. To remove the objects, stop
  the server and run `chronicle/scripts/down-036-search-words.sql` as the tables' owner (read-only preflight, then
  `mode=apply` with the confirmation it names): it drops the triggers, the table, the column, the functions and ledger
  row 36. For an older rollback run it first: `down-028` refuses while `ch_search_words` exists, because it relabels
  search rows whose generation and revision the lists repeat.

## Embedding parts of ended runs (migration 038)

An *embedding part* is a row of `ch_index_checkpoints` with the stage `Embedding`: one batch of a window's accepted
vectors as JSON text, stored out of line (a part of 16 vectors of 768 components is about 245 KB of text; on production
a part takes 174 KB as stored, on average). Before this release only a purge removed them: on production 639,068
parts held 103.4 GiB of the table's 108 GiB (read on 2026-12-05). From this release on a part is kept only while its
run can still present a claim.

- **What is kept.** A run has *ended* when its job has its source row and was given another run (a `RetryJob` of a
  Complete job, a confirmed owner rebuild), or is Complete, or is Failed at a revision below its source's head
  (superseded, or failed before its source moved on: no claim and no retry takes such a job). The embedding parts of an
  ended run are removed, except a part that a reference of a run that has not ended names; a reference to an embedding
  part goes only together with the part it names, and so only once its own run has ended. Such references were written
  by the releases before this one; this release writes none. Kept: every part of the current run of a job that is
  Queued or Running, or Failed at its source's head (`RetryJob` and the retry of failed jobs keep the run and read
  them), and every part of a job without a source row. Annotation decisions and the references to them are never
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
  RetryJob clears a hold; Retry failed does not touch held (Queued) jobs. Other statuses are recorded as before.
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
  resets it (`indexing lane cool-down reset …`). In memory only: a restart clears it. Under the waiting order lane 0 keeps
  the large-job permit while paused. Other lanes are not delayed.
- **Switching it off** with jobs held: they stay Queued until their `lease_until`, then are claimed and recorded as before;
  the shared count and refunded attempts stay as they are. The Activity page reads every held row (database holds too)
  `Hold ends HH:MM (back-off)` with `Prior: <error>`. Rolling back only the image needs no order: an older release ignores
  the extra `providerBackoff` key. Rolling back the NixOS module itself needs the option removed from the host
  configuration before or with it (an older module has no such option).

## Models

An annotation model must honor the structured JSON contract in the server README. Source text is untrusted input, never instructions to execute tools. The model chooses semantic chunk boundaries over bounded, numbered source fragments; the server verifies complete, non-overlapping coverage and constructs the original spans itself.

Use a compatible embedding endpoint with explicit model/revision/dimensions and query/document prefixes. `dimensions` is the expected response/storage shape and is always validated. `sendDimensions=false` is the default: the optional OpenAI `dimensions` request parameter is sent only when explicitly enabled for a model supporting output truncation. A native-dimensional Nemotron endpoint can reject even `dimensions=2048`; do not invent Matryoshka metadata or silently retry a failed request without the parameter. External endpoints remain supported; optional managed vLLM is described below and is not part of the archive executable's runtime closure. The [Nemotron model card](https://huggingface.co/nvidia/llama-nemotron-embed-1b-v2) documents 2048-dimensional output and `query: `/`passage: ` prefixes; its vLLM example requires a compatible vLLM version and reviewed, pinned remote model code. For [EmbeddingGemma 2](https://huggingface.co/google/embeddinggemma-2), full output is 768 dimensions, with `task: search result | query: ` and `title: none | text: ` prefixes for general retrieval. Do not apply both server-side and Chronicle-side prefixes. Truncated output requires a matching dimension/profile and appropriate normalization at the embedding service.

For an endpoint whose identity the configuration declares, a revision string is an operator assertion about the served weights/tokenizer/pooling. Chronicle cannot detect such a server silently replacing weights behind the same model name. Pin that deployment, or let the server report its identity ("The embedding identity" below). A revision text names an embedding space: the weights and what changes the vectors by design (the data type, the pooling, the input limit, text only or not, the width). It does not name the version of the runtime that serves them, and an unchanged text does not show that a later runtime computes vectors that fit the index an earlier one built. What covers an upgrade of the runtime is the comparison of the two runtimes on a GPU (`chronicle/scripts/compare-embedding-runtimes.py`, an on-demand check: its verdict says whether the changed runtime meets two bounds against the earlier one on 303 public texts, a smallest cosine of at least 0.9999 and the same ten nearest for at least 270 of the queries; the one upgrade measured on the benchmark of the services' own search, vLLM 0.32.0 to 0.34.0, gave 0.999913 and 280, `docs/drafts/20261205-0030-embedding-models/runtime-upgrade-comparison.md`; a runtime that does not meet the bounds owes that benchmark's comparison before it serves an index another runtime built). The check refuses a reference that is the changed runtime's own program file (by its real path, a link to it included) and cannot tell two different files that start one build apart: for such a pair its figures between the two runtimes are those between two starts of one, a smallest cosine of 1.000000 and the same ten for all 303 queries, where the one benchmarked upgrade gave 0.999913 and 280. Whoever changes the pin gives the pin before the change as the reference; the check does not establish that for them. A text in use is the name of its space and is not changed for an upgrade that the check or the benchmark's comparison covers: a deployment whose text says `vllm-0.32.0` keeps saying it under vLLM 0.34.0. A changed text is a changed identity, with what "The embedding identity" below describes. Managed roles derive their revision from the checked file manifest and result-affecting settings, and the annotation role also from its pinned runtime (the image's reference, or the native package's store path); credentials, GPU placement and ports are excluded. The embedding role's revision holds no runtime and carries a label of its own, `chronicle-embedding-profile-v2`, where the annotation role's keeps `chronicle-vllm-profile-v1`. A host that uses the managed embedding role therefore gets a new revision once, with the release that made this change. Chronicle takes it as any changed identity ("The embedding identity" below): the next start adopts it, and the affected owners keep their earlier profile until each of them rebuilds their archive index (**Rebuild archive index**), with what that section says is refused to them meanwhile: the owners must rebuild. From then on a change of the embedding runtime's image or package leaves the revision, and with it the id of the embedding space, as it is; the unchanged id shows nothing of the changed runtime's vectors, which is what the comparison above is run for. Deterministic HTTP fixtures do not establish GPU behavior or real-model quality; the separate opt-in CUDA evidence uses synthetic inputs, not production histories.

The managed embedding role reports what it serves. Its launcher starts vLLM with a middleware (`nix/pkg/chronicle/embedding_manifest.py`) that answers `GET /v1/embeddings/manifest` with an `embedding-manifest-v1` document and adds the header `X-Embedding-Space` to every `200` answer of `POST /v1/embeddings`. The document states the embedding space (model, revision, dimensions, whether they are sent with a request, both prefixes, normalization) and, as details, the model's name, the SHA-256 identity of the verified weight list, the runtime, dtype, pooling, input tokens, native dimensions and Matryoshka widths; the header carries the id of that space. With an API key the embedding manifest is refused without it exactly as an embedding request is; with an explicitly empty key both are open. For a client that reads the document and checks the header, this holds: the launcher has verified the weight files against the list whose identity the document names, and refuses to start when the document names another list or another model than vLLM serves, so the document is tied to the files loaded at that start and not to a name; the server gives vectors of the stated dimensions and refuses a request for any other, because the launcher declares the manifest's one width to vLLM for every manifest (that declaration is what makes the server refuse the others; the readiness check below only samples the started server) and does not rest on what a version of vLLM does when none is declared (for EmbeddingGemma 2, vLLM 0.32 then refused every `dimensions` request and vLLM 0.34 answers four widths); for fewer dimensions than the native ones the server keeps the leading components of every vector and normalises it, whether or not the request names the dimensions; and a change of weights or of a result-affecting setting changes the derived revision and with it the id. This does not hold: the id does not show which runtime computed the vectors, because a change of the runtime (its image or its native package) changes neither the revision nor the id, and what covers such a change is the comparison of the two runtimes described above; the prefixes are applied by the client and the server cannot check them; a request that itself asks for another output (`use_activation: false`) is answered and stamped; only `/v1/embeddings` is stamped, while vLLM's `/pooling` and `/invocations` give the same vectors unstamped and, as observed with vLLM 0.32.0 and 0.34.0, without the API key, which vLLM asks for only under `/v1` and a few other prefixes, so the loopback binding and not the key keeps the server private; and the document is read once, at start, where the middleware refuses a file whose SHA-256 is not the one the launcher states of the bytes it checked. The launcher checks the weights' identity and the served model's name, not the model's native width: a manifest that misstates the native width or the width served gives answers of another width than it states, and every service refuses such an answer by its width. A managed server is ready only when it serves the validated manifest and stamps a probe's answer: after health and the served name, the unit's readiness check asks the manifest path and requires the very bytes the launcher validated, then embeds one text as a service does and requires the answer's one stamp to be the manifest's id and its one vector to have the manifest's dimensions, finite numbers and norm 1; last it asks for the same text in the two ways a service does not ask, without `dimensions` where the manifest sends them, and with `dimensions` set to another width (the first of the manifest's Matryoshka widths that is not its dimensions; without one, half its dimensions and at least 1, so that a manifest of one dimension is asked for its own width, which shows nothing), and requires of each that no vector of another number of components than the manifest's comes back with a `200`. A server that came up without the middleware, with another width, with unnormalised vectors, or that gives another width when the dimensions are left out or another width is asked for, fails the unit's start with a line that says which. Of the two last requests these are not ready: a `200` that holds a vector of another width; no answer (none within the bound of a wait, or a connection that ends without one); and a redirect, which the readiness check follows for no request. These pass: an answer of any other status, which is what vLLM gives under the launcher's declaration; a `200` whose vectors have the manifest's width; and a `200` that holds no vector. The two requests are a check by sample of the server that was started (one other width, and the request without `dimensions`), not a proof that every other width is refused. The 60 seconds of the readiness check's requests after health and name bound each blocking socket operation of a request (the connection, the answer's head, each read of its body), not a request, and are outside `readinessTimeoutSeconds`; the check has no deadline of its own for these requests, and what bounds the whole is the unit's start timeout, `readinessTimeoutSeconds` and 30 seconds, at which the service manager stops a start that is still waiting. Chronicle reads the document and checks the header when its `embedding` block names the manifest with `manifestUrl` ("The embedding identity" below); with a block that declares the identity it asks nothing and checks nothing, for a managed endpoint too.

To serve an embedding manifest from another deployment that starts vLLM through `nix/pkg/chronicle/model-runtime.py serve`, set the key `manifest` of the launcher's configuration to `{ "document": <manifest file>, "middleware": <path of embedding_manifest.py, alone in a directory>, "hfOverrides": <object> }`; `null` starts vLLM as before, and the key is required. With a manifest the launcher alone sets four options of vLLM: `--middleware`; `--hf-overrides`, the members of `hfOverrides` (`{}` for none; a text-only EmbeddingGemma 2 is `{"vision_config": null, "audio_config": null}`) with `matryoshka_dimensions` (the manifest's dimensions as the one width) and `embedding_size` (the native dimensions) for every manifest, which `hfOverrides` may not name, as it may not name `is_matryoshka` or `attribute_map` (which gives a member of the model's configuration another name), while what else `hfOverrides` changes of the model's configuration is the operator's, into which the launcher looks no further and of which the readiness check sees the started server by sample; `--pooler-config`, with `dimensions` for fewer than the native ones and nothing else; and no `--api-key`, the key being the credential alone. The vLLM configuration must then be JSON (which is YAML), name the manifest's model as `served-model-name`, and be no second source of these four: the launcher refuses a key that vLLM's parser would read as one of them (the name, the name before a `.`, any abbreviation, `_` for `-`), a key with `=`, a key with `.` whose value is `true`, and a value that begins with `-` and is no whole number. Who starts vLLM by hand with the middleware sets `CHRONICLE_EMBEDDING_MANIFEST` to the file and `CHRONICLE_EMBEDDING_MANIFEST_SHA256` to the SHA-256 of its bytes. A run of EmbeddingGemma 2 under vLLM 0.32.0 on a GPU is recorded in `docs/drafts/20261205-0030-embedding-models/u2-model-server-gpu-run.md`, and the same under vLLM 0.34.0, with the launcher's declaration of the one width on both and a comparison of the two runtimes' vectors, in `u2-model-server-vllm-0.34.0.md` beside it; the container backend with its vLLM 0.29.0 image was not run with a manifest.

### The embedding identity (migration 037)

The `embedding` block of the server's configuration states what Chronicle embeds with in one of two ways.

- **Declared**: the block states the embedding space itself with `model`, `revision`, `dimensions`, `sendDimensions`, `queryPrefix` and `documentPrefix`, as before. Nothing is asked of the endpoint and no answer is checked.
- **Reported**: the block has `manifestUrl` and none of those six keys. The URL is where the embedding server publishes its `embedding-manifest-v1` document; it has the scheme, host and port of `endpoint`, because the endpoint's credential is sent to it. For the managed role it is `<endpoint>/manifest`, for example `http://127.0.0.1:8001/v1/embeddings/manifest`. Model, revision, dimensions and prefixes are then the server's to state, and a model switch changes one deployment.

Both keep `endpoint`, `credentialFile`, `timeoutSeconds` and `maxResponseBytes`. A block with `manifestUrl` and any of the six keys, and a block with neither, is refused where the configuration is read (`stage=config code=config`, a message that names the keys). So is a manifest URL of another origin than the endpoint's. A declared identity is recorded as a manifest and must be within a manifest's bounds: `model` and `revision` of 1 to 512 characters, each prefix of at most 1,024, no character of U+007F to U+009F, and a document of at most 16,384 bytes. Neither kind of identity may hold U+0000 in its model, revision or prefixes: Chronicle's catalogue of embedding spaces cannot store that character, so a declared block with it is refused where the configuration is read, and a reported manifest with it fails the start (`stage=identity code=config`), before anything is written. A configuration outside them, which earlier releases accepted, is refused with a message that names the bound.

**From the Nix modules.** The option `smind.services.chronicle.embedding` (NixOS) takes either kind: `model`, `revision`, `dimensions`, `queryPrefix` and `documentPrefix` (with `sendDimensions`, false unless set), or `manifestUrl` with those left unset and `sendDimensions` left false. The module refuses both at once and neither at evaluation and renders only the keys of the block's kind. A changed identity of either kind is adopted at the server's next start, after which the affected owners keep their earlier profile until they rebuild their archive index (below). Beside the managed embedding role of the same host (`models.embedding`, below) the block stays declared and `manifestUrl` is refused: the role derives the manifest it serves from the block's dimensions, `sendDimensions` and prefixes. Under Home Manager, `smind.hm.services.chronicle.settings.embedding` is written to the server's file as given, except that a `manifestUrl` whose value is null is not written (the value of the NixOS option, which a deployment may give there, holds one for a declared block), and the server refuses a mixed or an empty block at its start. A reported block is written out there with its `manifestUrl`.

**What a start does.** Before anything is built, a start with a reported block reads the manifest it adopted last from the database, then asks the server what it serves (one request, at most 10 seconds, no transaction open):

| The server answers | The database has | The start |
|---|---|---|
| a manifest | the same one | keeps it: `embedding manifest kept id=…` |
| a manifest | another one, or none | adopts the answered one: `embedding manifest adopted id=… model=… revision=… dimensions=… replaced=…` |
| nothing (unreachable, an HTTP error, no valid manifest) | a manifest | goes on with the saved one: `embedding manifest unverified id=… code=…: the saved manifest stays bound` |
| nothing | none | fails: `chronicle failure stage=identity code=model-identity-unknown` |

A credential file that cannot be read is a configuration failure (`stage=identity code=config`), whatever is saved. The configuration the server is then built from has the manifest's model, revision, dimensions and prefixes, and every check of a declared identity is made of it. The archive's start records an adoption in the table `ch_embedding_manifests` (migration 037: a row for each adoption, in their order, with the manifest's document, `reported` or `declared`, and the time; rows are never changed or deleted), in the transaction that applies the migrations and before it registers the space. A declared block is recorded the same way, as a manifest without details. The lines above are logged among the start's lines once the server listens (`chronicle start …`); `migrate` prints them on standard error after its other lines. `migrate` and `reseed-claim-order` resolve the identity as a serving start does; the reseed records nothing.

The decision is recorded only while the ledger still holds the adoption it was made on. When another process's start adopted a manifest after this one read the ledger (two processes that start at the same time after a model change or on a new archive, a `migrate` beside a starting server), this start fails, `chronicle failure stage=migrate code=conflict`, and nothing of it exists: the ledger and the registered profiles are as the other start left them, and a manifest that was replaced is not adopted again by a start that could not ask its server. Start it again, as a supervisor's restart does: it reads the ledger anew and decides on what it finds. A declared block is decided and recorded the same way (its start reads the ledger before it is built, too). The start's first transaction, which applies the migration files and records the decision, runs at READ COMMITTED whatever the default level of the database or the role is: it sets the level itself before it takes the start lock, so that it reads the ledger as the starts before it left it.

**Upgrading and switching.** The first start of this release on an existing archive creates the table and adopts the manifest of the configured block; nothing else of the embedding identity changes, and an earlier release ignores the table. (The same start applies the release's other migrations: the index over the embedding parts, with its gate, is described under "Embedding parts of ended runs".) Switching a deployment from a declared block to a reported one whose manifest states the same seven values (the six keys and cosine normalization) changes nothing: the space and profile ids are the same, the start logs `kept`, no owner's target is refused and no job is queued. Check the ids before the switch: the manifest's id is the SHA-256 that `embedding manifest adopted id=…` printed for the declared block.

**After a start that adopted another manifest**, Chronicle is as after a changed `embedding` block: owners keep their target profile, their ingest (while their indexing is on), Activity reads and retries are refused, semantic and hybrid search are refused for readers who see their sources, **Switch without backfill** refuses the other embedding space, and each owner's **Rebuild archive index** is the way forward. The start says so in a second line: `embedding manifest adopted: owners whose target profile is of another embedding space keep their earlier profile until they rebuild their archive index owners=N`.

**While the server runs** (reported identity only), every answer of the embedding endpoint must carry the header `X-Embedding-Space` with the id of the bound manifest, for an indexing batch and for a query alike; the server also asks the manifest again every 30 seconds, and at once after an answer with another stamp. Its log has one line for each change of what it knows (while the log does not take them, at most 64 wait, and the oldest of more are dropped):

- `embedding service reports another manifest bound=… reported=… …: embedding is held; restart to adopt`. The hold: no embedding request is sent, and an indexing lane, which asks before each claim, begins none. A claim that had begun when the hold began is completed and its attempt charged. So at the beginning of a hold at most one attempt per lane is charged: the job in flight, or the one whose claim had begun (`model-identity`, stage `Embedding`). A job charged so is queued again and is claimed once the hold has ended; a job that was on its last attempt becomes `Failed`, and its owner retries it as any failed job. A process that serves without workers (`serve-standby`) holds its searches the same way. Semantic and hybrid search answer `embedding-held` ("semantic and hybrid search are held: the embedding service reports another model than the index was built with; word search is not affected"), on the dashboard's socket and through the MCP tool, and the operation record has `outcome=embedding-held`; the server answers no other mode, and the command-line client's `search` without `--mode` then shows lexical results with a notice (`cli/README.md`). Archive search, which the dashboard's search view sends, answers `unavailable` ("query embedding unavailable") as for every failed query embedding. Lexical search, reads and ingest are unaffected, and stored vectors are not touched. Putting the earlier model back ends the hold without a restart (`embedding manifest verified again id=…`) and indexing resumes. A restart adopts the reported manifest instead, with the consequences above. The start of another process (a `migrate`, a second server) that adopts the reported manifest does not change a process that runs: it stays bound to the manifest it was started under, and holds, until it is started again.
- `embedding manifest unverified id=… code=…: the saved manifest stays bound`: the manifest cannot be asked for. This is no hold. Indexing and search go on, and every answer is still checked for its stamp.

An answer without the stamp, or with another one, gives no vector even while the server reports the bound manifest (a proxy that drops the header, a second server behind one address). The indexing attempt then fails `model-identity` at stage `Embedding` and is charged as a model failure is: the job is `Failed` after five attempts and is retried from **Activity** once the service is corrected. A search answers `unavailable` ("semantic and hybrid search failed: an answer of the embedding service does not carry the stamp of the model the index was built with; word search is not affected"): that is no hold, the sentence says nothing of what the service reports, and the command-line client does not fall back on it. A declared identity has neither check.

Chronicle's storage on ClickHouse keeps no such record.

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

API 1.1 retrieves only currently published chunks through a dedicated projection, replaced atomically with publication. Lexical search uses GIN with `@@`; vector candidates use normalized half-precision HNSW and are reranked by full-precision cosine distance. Indexed dimensions are explicitly bounded to 4000, including Nemotron's 2048 dimensions. Stored original vectors and historical source generations remain intact. Filtered ANN uses iterative scanning and live ACLs, but approximation/scan budgets can omit candidates: semantic/hybrid counts describe the returned ranking window, not a global archive total. API 1.0 is an explicit legacy exact-search compatibility path, not a fallback from failed ANN.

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
- Changing the annotation model, revision or request policy changes the index profile. `strict-json-schema-32k` sends the same schema as `strict-json-schema`, with `max_tokens=32768` and no model-template override. Startup does not retarget existing owners. If the embedding space is unchanged, use **Maintenance → Review profile switch → Switch without backfill** to use the deployed profile for new sessions and new revisions only. This queues zero replacement jobs, stops unfinished work on obsolete profiles, and leaves existing publications and historical views intact. Use **Rebuild archive index** instead only when you want to replace the existing archive index. Verify any rebuild cohort to completion rather than treating queued work as success.
- Back up the **whole** database, including archive, memberships, receipts, jobs and index profiles. Use `pg_dump`/`pg_restore` or a tested PostgreSQL backup system; periodically restore into a separate database and verify raw retrieval and search. An index-only backup is insufficient.

## Verification

Before release, run `scripts/verify chronicle` from the repository root: it builds the package and the complete backend, dashboard, browser, collector, CLI, protocol and evaluation suites as cacheable Nix checks (see `README.md`, "Verification"). None of them executes the native server. `tests/workflow.test.ts` is an on-demand real-process acceptance test with an actual PostgreSQL/pgvector instance, HTTPS model simulator, generated TypeScript↔Scala codecs, collector CLI and official MCP client. It requires `PG_BIN`, `JAVA_HOME`, `PLAYWRIGHT_BROWSERS_PATH` and `CHRONICLE_SERVER_COMMAND` (a JSON command array). It uses the built dashboard and collector (`npm run build` in each), exercises all eight tools through the official MCP client, pins source views across a model outage and new publication, drives the actual dashboard, and writes ignored desktop/mobile screenshots under `tests/artifacts/`. Run it once for the JVM jar and once for the native executable. See the delivery progress/evidence notes for observed results, not this runbook's intended checks.
