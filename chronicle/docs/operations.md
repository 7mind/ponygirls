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

The backend remains loopback-only. The module does not open firewall ports. Without `proxy.acmeHost`, arrange TLS at the existing edge; the configured `publicUrl` must remain the exact browser Origin. Deliberately trusted private-network HTTP requires `allowInsecureHttp = true` and an `http://` `publicUrl`; it exposes credentials/data on the wire, keeps the backend loopback-only, and does not open firewall ports (see the server README). Standalone server JSON configuration is in `config.example.json`. All model endpoints are **full operation URLs**, not just `/v1` base URLs.

## Upgrading to the epoch layout

From the release with the epoch layout (migration 024) on, every revision switch of a source finds the source's previous
search candidates through the index `ch_archive_fragments_session_candidates`. Its start builds that index itself only while `ch_archive_fragments` is at
most 1 GiB (`pg_relation_size`); on a larger archive it refuses with `migration-required` until the index exists, and it
refuses an invalid one (left by an interrupted concurrent build) at any size. Build it before the upgrade while the
running release keeps serving (a concurrent build blocks neither reads nor writes; it waits for transactions already
writing the table), in psql as the owner of the table, without the service's timeouts:

```sql
SET statement_timeout = 0;
SET lock_timeout = 0;
CREATE INDEX CONCURRENTLY IF NOT EXISTS ch_archive_fragments_session_candidates ON ch_archive_fragments(session_id) WHERE head_candidate;
```

If the build is interrupted, run `DROP INDEX CONCURRENTLY ch_archive_fragments_session_candidates;` and build it again.
The down-script of 024 (`chronicle/scripts/down-024-epoch-layout.sql`) drops the index.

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
  during its publication). Earlier generations' chunk and passage rows stay, as before; those an explicit rebuild
  retires are deleted after its switch in bounded statements (`ch_generation_retirements`), no longer inside it.
- **Rollback.** Stop the server and run `chronicle/scripts/down-026-staged-generations.sql` (read-only preflight, then
  `mode=apply` with the confirmation it names) **before** starting the previous release: it deletes every staged
  generation, completes the retirements still running (search rows; a rebuild's retired rows), resets the two autovacuum
  settings and drops the tables. Without
  it the previous release fails the publication of a job whose run staged a generation (its chunk ids are the staged
  ones) until the source's next revision. Generations published by this release are ordinary rows to the previous one;
  jobs too large for its estimate end `index-budget-exceeded` again there. Before an older rollback (part uploads,
  epoch layout) run this script first, then `down-025`, then `down-024`.

## Window reuse (migration 027)

A job annotates and embeds only the windows no earlier run of the same source and index profile accepted for the same
input: after an append, the windows from the previous revision's last one on (a window's input is its source fragments
with their message positions and the passage carried into it). Each reused decision or embedding part is recorded as a
reference to the exact checkpoint it took (`ch_index_checkpoint_refs`); the publication and a resumed job read those
references, never a new lookup. A `RetryJob` of a Complete job is a cached republication: its new run reuses every
window of its revision (no model call). A confirmed owner rebuild ("Rebuild archive index") reuses no earlier run's
work, also into an unchanged profile: it annotates and embeds every window again — use it to replace accepted
annotations. A replacement reuses a decision only where the source and its positions are unchanged. Purge removes jobs,
checkpoints and references together.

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
- **How long.** Measured on production on 2026-12-05 (read-only, the functions' bodies written out): the work of
  2,000 search rows took 10.3 to 11.3 s in one session and 7.3 to 8.0 s in each of six concurrent sessions, 85 % of it
  waiting for reads of the chunk's row and its out-of-line JSON. So one session needs about 9 hours for 5.9 million
  search rows, and six sessions over disjoint ranges about 1.1 hours each; more sessions were not measured. The ids are version-3 UUIDs, so ranges by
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
  0.95 ms a row on the test host, so about 0.4 to 0.6 s for a statement of 500 search rows. Estimates for an archive
  of 5.9 million search rows, from measurements on a loaded test host and not on production: 3 to 4 minutes for the
  index, about 18 GB of disk and write-ahead log of the same order while it runs (step 3's duration: "How long"
  above). A batch's row locks write each listed search row's page once more: besides the lists' own write-ahead log
  expect up to the search table's heap again (3.9 GB) in page images per checkpoint interval; an estimate, not
  measured.
- **Roles.** From the release whose searches read the lists, a database role of its own that runs the read tools
  (the MCP search under a SELECT-only role, for example) needs `SELECT` on `ch_search_words` as on the service's
  other tables. The table belongs to the owner of the service's tables, so the service's own role needs nothing.
- **Rollback.** The previous release starts and serves on a database with these objects without any script; the
  triggers keep the lists complete meanwhile, and this release starts again afterwards. To remove the objects, stop
  the server and run `chronicle/scripts/down-036-search-words.sql` as the tables' owner (read-only preflight, then
  `mode=apply` with the confirmation it names): it drops the triggers, the table, the column, the functions and ledger
  row 36. For an older rollback run it first: `down-028` refuses while `ch_search_words` exists, because it relabels
  search rows whose generation and revision the lists repeat.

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

For external endpoints, a revision string is an operator assertion about the served weights/tokenizer/pooling. Chronicle cannot detect a server silently replacing weights behind the same model name. Pin that deployment. Managed roles derive their revision from the checked file manifest, pinned runtime and result-affecting settings; credentials, GPU placement and ports are excluded. Deterministic HTTP fixtures do not establish GPU behavior or real-model quality; the separate opt-in CUDA evidence uses synthetic inputs, not production histories.

The managed embedding role reports what it serves. Its launcher starts vLLM with a middleware (`nix/pkg/chronicle/embedding_manifest.py`) that answers `GET /v1/embeddings/manifest` with an `embedding-manifest-v1` document and adds the header `X-Embedding-Space` to every `200` answer of `POST /v1/embeddings`. The document states the embedding space (model, revision, dimensions, whether they are sent with a request, both prefixes, normalization) and, as details, the model's name, the SHA-256 identity of the verified weight list, the runtime, dtype, pooling, input tokens, native dimensions and Matryoshka widths; the header carries the id of that space. With an API key the embedding manifest is refused without it exactly as an embedding request is; with an explicitly empty key both are open. For a client that reads the document and checks the header, this holds: the launcher has verified the weight files against the list whose identity the document names, and refuses to start when the document names another list or another model than vLLM serves, so the document is tied to the files loaded at that start and not to a name; the server gives vectors of the stated dimensions and refuses a request for any other (for fewer than the native ones it keeps the leading components of every vector and normalises it, whether or not the request names the dimensions); and a change of weights, runtime or a result-affecting setting changes the derived revision and with it the id. This does not hold: the prefixes are applied by the client and the server cannot check them; a request that itself asks for another output (`use_activation: false`) is answered and stamped; only `/v1/embeddings` is stamped, while vLLM's `/pooling` and `/invocations` give the same vectors unstamped and, as observed with vLLM 0.32.0, without the API key, which vLLM asks for only under `/v1` and a few other prefixes, so the loopback binding and not the key keeps the server private; and the document is read once, at start, where the middleware refuses a file whose SHA-256 is not the one the launcher states of the bytes it checked. The launcher checks the weights' identity and the served model's name, not the model's native width: a manifest that misstates the native width or the width served gives answers of another width than it states, and every service refuses such an answer by its width. A managed server is ready only when it serves the validated manifest and stamps a probe's answer: after health and the served name, the unit's readiness check asks the manifest path and requires the very bytes the launcher validated, then embeds one text as a service does and requires the answer's one stamp to be the manifest's id and its one vector to have the manifest's dimensions, finite numbers and norm 1; a server that came up without the middleware, with another width or with unnormalised vectors fails the unit's start with a line that says which. Chronicle does not read the document yet: its configured revision is what it works with, for a managed endpoint too.

To serve an embedding manifest from another deployment that starts vLLM through `nix/pkg/chronicle/model-runtime.py serve`, set the key `manifest` of the launcher's configuration to `{ "document": <manifest file>, "middleware": <path of embedding_manifest.py, alone in a directory>, "hfOverrides": <object> }`; `null` starts vLLM as before, and the key is required. With a manifest the launcher alone sets four options of vLLM: `--middleware`; `--hf-overrides`, the members of `hfOverrides` (`{}` for none; a text-only EmbeddingGemma 2 is `{"vision_config": null, "audio_config": null}`) with `matryoshka_dimensions` and `embedding_size` as the manifest's dimensions need them, which `hfOverrides` may not name; `--pooler-config`, with `dimensions` for fewer than the native ones and nothing else; and no `--api-key`, the key being the credential alone. The vLLM configuration must then be JSON (which is YAML), name the manifest's model as `served-model-name`, and be no second source of these four: the launcher refuses a key that vLLM's parser would read as one of them (the name, the name before a `.`, any abbreviation, `_` for `-`), a key with `=`, a key with `.` whose value is `true`, and a value that begins with `-` and is no whole number. Who starts vLLM by hand with the middleware sets `CHRONICLE_EMBEDDING_MANIFEST` to the file and `CHRONICLE_EMBEDDING_MANIFEST_SHA256` to the SHA-256 of its bytes. A run of EmbeddingGemma 2 under vLLM 0.32.0 on a GPU is recorded in `docs/drafts/20261205-0030-embedding-models/u2-model-server-gpu-run.md`; the container backend with its vLLM 0.29.0 image was not run with a manifest.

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

A role requires an immutable 40-character repository revision, a complete relative-path→SHA256 `files` manifest, `apiKeyFile` and `maxModelLength`. The embedding role also requires what its embedding manifest cannot derive: `manifest.name`, `manifest.nativeDimensions`, `manifest.matryoshka` (the widths the model was trained to be cut to, empty for none) and `manifest.pooling`; the example's values are those of the pinned model card and pooling configuration. Include model/tokenizer configuration, tokenizer data, every weight shard/index and any reviewed custom Python files. Set `trustRemoteCode=true` only after reviewing that pinned code. Set GPU IDs and memory limits for the actual machine; defaults use separate GPUs for the two roles. Downloads resume verified partial files and publish the identity-stamped artifact only after every checksum succeeds. Corrupt published artifacts fail closed rather than being silently repaired. Restart the affected role and Chronicle after rotating API credentials. The model-user weights unit owns cache creation; the rootful engine unit must not claim that cache through `CacheDirectory`, which would reset its descendants' ownership on restart. If an earlier experimental configuration already produced root-owned cache descendants, stop the affected service and explicitly rebuild only its known generated cache. This preventive policy does not silently repair existing corrupted caches or recursively chown an untrusted tree.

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
