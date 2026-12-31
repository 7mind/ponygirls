# Haystack — current Scala/native operations

[Exact required configuration and CLI](../server/README.md), [current API](api.md),
[assertion/migration register](port-contract-inventory.md). The former Node server
and import-dependent tests are retired. All examples below operate only on
operator-selected/disposable state; no live activation, migration or rotation is
implied by this documentation.

## Token provisioning and rotation

Tokens are 32 random bytes, canonical unpadded base64url (43 chars).
Generate outside the Nix store (example on a trusted machine):

```sh
node -e "process.stdout.write(require('crypto').randomBytes(32).toString('base64url'))" > agent.token
chmod 600 agent.token
sha256sum agent.token | cut -d' ' -f1 > agent.sha.tmp   # the complete digest, beside the live file
mv agent.sha.tmp agent.sha                              # publish: rename over the live digest file
```

Generating a digest and publishing it are two steps. A redirect straight onto the live digest file truncates it
first; a reload in that moment refuses every request that needs the credentials until the next reload.

- Agent bearer tokens live as raw-token files per account
  (`clients.<account>.tokenFile`, e.g. agenix `/run/secrets/...`).
  Human browser tokens are provisioned the same way and pasted once at login.
- Server digests (`users.<id>.tokens.<tid>.tokenHashFile`) hold SHA-256 hex;
  deliver them via the module's `LoadCredential` mapping (root-owned,
  service-inaccessible otherwise). Never commit tokens or digests to git,
  never pass them in argv, never log them.
- Rotation without downtime: add a second token ID with its digest file,
  distribute the new raw token, restart/reload, verify `whoami` on the new
  token, then remove the old token ID and restart/reload again. Overlapping
  IDs are the mechanism; there is no in-place token edit.
- Revocation: remove the token/user from configuration and restart/reload.
  Committed operations are unaffected; in-flight requests finish with the
  identity they started with. Cookie sessions revalidate on every request.

## Backend outages and browser sessions

The NixOS nginx proxy serves the public UI shell and assets directly from
the Haystack package. `/api/` and `/mcp` go to the backend, including
WebSocket upgrades. With `proxy.enable = false` (external edge: TLS
terminates elsewhere and forwards Host-intact), the edge must reproduce
this contract itself — UI shell from the package's `web/dist` with
`Cache-Control: no-cache`, `/api/` and `/mcp` proxied with upgrades,
caching and buffering off, and the same 503 behavior on backend outage;
`publicUrl` still drives the server allowlists. Forward `Accept`, `Content-Type`
and binary messages unchanged. A stopped backend or gateway timeout produces
HTTP 503 with `Cache-Control: no-store` and no cookie changes. The `/api/`
proxy sends an empty body, not a fabricated UEBA failure. `/mcp` keeps its
JSON outage response. Application authentication failures remain 401. The frontend reports
service unavailability without discarding the persistent session cookie.
Restarting the backend with the same token configuration restores access
on refresh or retry, within the cookie's normal lifetime.

The standalone preview serves its own assets. If that whole process is
stopped, the browser cannot load the page until it restarts. `quick-ui.sh`
retains private per-port state under `debug/haystack-ui/<port>/`: the PostgreSQL
database, independent browser sessions, `password.txt`, and `password.hash`.
It prints username `op` and the generated password for local testing. The
existing `token.txt` is retained only as the API seed credential, never as a
browser cookie or password. An old token-only preview needs a fresh password
sign-in once; its token cannot migrate an old browser cookie.

Restarting with the same port preserves signed-in sessions and edited demo
records. Ctrl-C stops the owned server and database without deleting state;
the directory is private and ignored by git. To deliberately reset the preview,
stop it first, then remove only that port's state directory. Unrecognized
existing databases, linked credentials, mismatched password/hash files, and
stale launcher locks fail closed for operator inspection, never automatic
replacement or deletion. Do not expose this non-TLS preview to untrusted users.
The independent outage screen requires the nginx proxy.

The browser restart regression runs a real backend process and nginx over
HTTPS with a disposable certificate, using the module's location policy.
After building the Scala assembly/native executable and UI, run from `haystack/` with PostgreSQL,
Chromium, nginx, Nix, OpenSSL, and PostgreSQL tools available:

```sh
HAYSTACK_SERVER_COMMAND=/absolute/path/haystack-server \
HAYSTACK_TEST_PG=postgresql://postgres@127.0.0.1:5432/haystack_test \
HAYSTACK_CHROMIUM=/path/to/chromium HAYSTACK_NGINX=/path/to/nginx \
npm run test:browser -w web
```

This uses dedicated `haystack_browser` and `haystack_restart` databases,
recreated by the test. The launcher regression also runs its own disposable
PostgreSQL instance on a separate port. Full release verification must execute all cases with zero skips; missing prerequisites fail the gate, not a successful release.

## Account asset freshness

The fixed `/account.js` and `/account.css` entrypoints are served unconditionally
with `Cache-Control: no-store` by the direct HTTP server, including when old
validators match a same-length replacement with a normalized Nix timestamp.
Content-fingerprinted bundles retain their existing immutable caching policy.

The pinned NixOS nginx package uses the Nix store root hash in ETags and omits
normalized Last-Modified values; changing the asset package therefore changes
its content identity. External edges serving unpackaged files must provide an
equivalent content-aware validator or unconditional fresh responses for these
two fixed entrypoints, not modification-time/length validation alone.

## Selecting or moving storage

Use `storage: postgresql` (the default) and `database` for PostgreSQL, `storage: clickhouse` and `clickhouse`
for ClickHouse, or `storage: mongodb` and `mongodb` for a MongoDB replica set. `storage: memory` has no store
section and loses items, accounts, index and manifest history at shutdown. See the [configuration reference](../server/README.md#selecting-a-store).
MongoDB and memory are executable options; the Nix deployment modules do not render those configurations here.

To move PostgreSQL to MongoDB, stop every process serving the source, retain a PostgreSQL backup, and prepare a
configuration with the source `database` section and a dedicated empty `mongodb` target. Set `storage: mongodb`
so the same file selects the target when serving (without `storage`, `serve` defaults to PostgreSQL). Preserve the
activity project and keep both configurations for rollback.

```sh
haystack-server check-config /runtime/transfer.json
haystack-server migrate-store /runtime/transfer.json
# After successful verification and cut-over, serve with storage: mongodb.
haystack-server serve /runtime/transfer.json
```

The command copies immutable revisions, recorded write outcomes and accounts. It verifies the target before retiring
PostgreSQL and marking the target complete. After interruption, rerun with the same unchanged source and target;
do not start a server on either store until the transfer has completed. The index is rebuilt on startup. The old
PostgreSQL model readings are not copied. To return to PostgreSQL, stop the target service (including its collector)
and wait for every standalone `collect-store` to finish. Do not start collection during revert. Run
`haystack-server revert-store /runtime/transfer.json` with the same target configuration. This does not carry any
writes made after cut-over; keep a target backup if those writes are needed. Never serve a target left by rollback.

## Backup and restore

Automated `pg_dump -Fc` runs on `backup.schedule` into `backup.directory`
with `retentionDays` pruning (see `nix/nixos/haystack.nix`). Secret
configuration (digest/token files) is backed up through the operator's
secret manager, never alongside item exports.

Restore into a fresh instance (verified 2026-10-08 on disposable PG 18.6):

```sh
pg_restore -d haystack_restored trial.dump
# then boot the BUILT package (not a source checkout) against it:
haystack-server check-config /runtime/config.json
haystack-server serve /runtime/config.json
```

Verified post-restore: current items, full history with authors/token IDs,
links, activity namespace, CAS conflicts on stale revisions, write+replay
convergence. `store_metadata.activity_project_id` mismatch fails startup —
a namespace change needs a reviewed migration, never a fresh database.

## Upgrades

- Item revisions are immutable. `haystack-op-scala-v1` is the only replay digest
  format; the historical JS replay rows were deleted by the legacy data retirement.
  See model.md cutover.
- Schema changes ship as ordered `migrations/*.sql` with ledger +
  advisory lock; a failed migration fails startup without partial apply.
  Never auto-upgrade the PostgreSQL major version; never recreate data.
- The 2026-10-08 JSON codec correction preserves `__proto__` fields that
  the previous parser/canonicalizer discarded. Previously discarded values
  cannot be reconstructed from stored revisions. Replaying an old request
  containing such a field may now conflict because its exact canonical
  document differs; use a fresh request ID and the current revision to
  explicitly write the intended value.
- Upgrade procedure: backup → deploy new package → restart (migrations
  run before listen) → verify `/api/v1/health` (send `Accept: application/x-baboon-ueba`)
  + `whoami` + a replayed
  write → keep the old package generation until verified.

**PostgreSQL lexical upgrade (retrieval v6).** Stop old readers and workers and take a tested pre-upgrade
backup. The first `serve` rebuilds the `haystack` retrieval namespace after schema migration and before
projection and listen; the schema-only `migrate` command does not do this rebuild. It logs the count or that
there was nothing to do. Interruption leaves the namespace refused until a new start resumes it. It sends
nothing to the embedding endpoint and retains publications and vectors. Expect different lexical and hybrid
results. An owned-server rehearsal with the legacy HNSW index rebuilt 10,000 chunks in 9.699 s (1,031/s) and 100,000 in 81.273 s (1,230/s),
excluding DDL and normal startup. Size the window and disk space on a backup copy of your corpus.

Do not roll back only the package: old `tsvector` and parked token values are no longer maintained. The old
binary can only search still-retained legacy values and cannot write new chunks to v6. Restore the pre-upgrade
backup and replay any subsequent authoritative writes under the old layout, or use a separately rehearsed
old-layout rebuild. See the [adapter runbook](../../shared/retrieval-postgres/README.md#offline-upgrade-from-v1v5).

## Resource tuning

Role/database-scoped settings via `tuning` (applied by `haystack-setup`
as `ALTER ROLE ... IN DATABASE`): SSD/NVMe planner profile, bounded JDBC admission
(default config example 8 connections/32 queued: one pool of 6 kept open, 3 for requests and the auth reload, 3 for the
indexing worker, `shared/service-runtime/README.md`; a request that gets no connection answers 503 `unavailable`), per-operation `work_mem`, statement/lock/idle timeouts, JIT
off for short interactive queries. Cluster-wide settings
(`shared_buffers`, WAL/checkpoint, IO) need an explicit operator-approved
cluster profile — the module never retunes unrelated databases.
Durability stays on: `fsync`, `full_page_writes`, commits, autovacuum.

Measured baselines (5k synthetic docs, loopback, `docs/query-perf.md`):
id 0.09 ms indexed; text-GIN 5.4 ms; broad negation + pure-JSON scans
disclosed. No latency promises: agree performance targets separately
before treating any number as a delivery gate.

## The Models view

The dashboard's user menu offers "Models" to every signed-in user: the embedding model the server is bound to, what
the index holds of it, the models before it, and how the calls went, for the last hour, 24 hours, 7 and 30 days,
in UTC. The figures are of the whole server. An API token cannot read them. Details: the server's README, "The
Models view".

- The readings are kept in the server's PostgreSQL database, in three tables of the shared retrieval adapter that
  a serving start creates: minutes from the start of the UTC day two days back, hours from the start of the UTC day
  thirty days back, and one row for each adopted manifest. The server expires them itself; nothing is configured
  and no Nix option exists for it.
- "of N records" on the page counts the records the index is to hold: not those whose creator or last author
  refuses indexing, and whatever model they were last prepared for. After a change of model a record is "waiting"
  unless its current revision is already embedded with the new model; the line itself is absent until the
  restarted server has taken its first reading, within a minute of its start, and the count under the earlier
  model stands beside that model.
- A server without `retrieval.embedding` shows "Not configured" and records nothing. Readings left from a time with
  the block then stay as they are: only a server with the block runs the expiry, which keeps minutes from the start
  of the UTC day two days back and hours from the start of the UTC day thirty days back.
- **A server whose `storage` is `clickhouse` or `mongodb` has no Models view**: those stores do not keep the readings, the menu has no entry, and the server says `haystack: models view: not on this store` at its start.
  After `migrate-store` the readings stay in the retired PostgreSQL store and are not carried.
- What is not written is a gap on the page ("not recorded"), never a zero. While the database does not take a
  minute's readings they wait in the server's memory, the ten latest minutes at the most; an older one is dropped,
  and the server says so (`haystack: model readings: minute dropped …`). They are written when the database takes
  them again. A server that is killed loses what its memory held: the minute in progress, and the minutes that
  waited if the database was away, up to those ten.
- A server that is told to stop finishes the unit of work it has in hand, then attempts once to write the minutes
  that wait and the minute in progress, and waits 5 s for that. A write that is inside its transaction when the
  5 s end is not waited for and can still commit, since the server lets a transaction that has begun finish before
  it closes its database pool; what has not begun by then is lost. The 5 s are the wait for that last write, not a
  bound of the stop.

## Known bounds (disclosed, never silent)

1 MiB documents, depth 64, 256 links, 64 tags (each ≤ 128 chars), 256 KiB
string leaves, number exponents ±999999, 100-item search pages, live
(non-snapshot) keysets, 4k-char/512-token/128-node/16-deep queries.
Terminal replay outcomes are retained durably (no TTL) in v1.

The browser live channel uses per-nonce heartbeat deadlines, overlapping
replacement connections (maximum three), a 10-second connect timeout,
15-second stale grace, and jittered exponential backoff capped at 30 seconds.
After 12 failed attempts, or a permanent protocol/session close, automatic
reconnection stops and the connection panel offers **Try again**. Reconnects
defer while hidden; lifecycle events and time jumps proactively recheck or
replace connections. The server sends correlated protocol pings every 30
seconds and defers stale-peer termination until after I/O handling.

The header indicator reports heartbeat-verified state and deadline budgets;
its panel shows the active connection, RTT windows, missed heartbeat ratio,
retry state, last close, and a bounded event log. The tab title mirrors its
state. Browser timers remain on the main thread: hidden-tab throttling can
delay heartbeat handling; visibility/resume and time-jump detection recover
on return. No uninterrupted background-delivery guarantee is made.

The NixOS reverse proxy enables WebSocket upgrades. An external proxy must
also forward upgrades for `/api/v1/live` and its binary UEBA messages; otherwise the panel reports failed
connection attempts and eventually stops. Ordinary API reads and writes
still report their own outcomes independently of live-channel health.

## Incident recovery

- Wrong-identity writes: tokens are the identity; find the token ID in
  history, revoke it, and repair data with explicit CAS writes (history
  shows exactly what changed).
- Dead server: launches are NOT gated (user decision) — agents report
  memory failures at call time. Check `systemctl status haystack`,
  PostgreSQL, then backup freshness.
- Suspected secret leak: rotate the affected token IDs (above), clear
  browser cookies (logout), and check proxy/application logs for the
  allowlisted schema (no bodies/keys/credentials should be present —
  verify with canary greps as in the test suites).

## Port acceptance commands and evidence

Use the pinned Chronicle shell. `bash haystack/scripts/test-postgres-scala.sh`
starts an owned PostgreSQL18+pgvector and requires every discovered suite (the
in-memory legs and the real-PG ones, see server/README "Storage ports")
with exact inventory/XML equality and zero failures/skips.

`haystack/scripts/test-current.sh` is the bounded actual executable HTTP/MCP/WS,
proxy/restart/SIGTERM/model-provider gate, with official SDK, full static inventory,
TAP+JUnit+source and exact ELF/JAR hashes. See server/README for all required env,
least-privilege provision/drop helper and deadlines. It is not a health smoke.

No Node or JVM fallback counts as native acceptance. Browser harnesses launch the
selected actual executable, seed through generated current public API, preserve
all original security/UI/editor/connection assertions, and require independent
full browser evidence. A successful build is not proof of these behavioral legs.

SQL0001–0005 and store activity reconciliation run before listen. Startup rebuilds
current search/shared retrieval projections in bounded128-key batches, locking
and rereading each source before transactional projection, never rewriting item
text/history/replays. Metadata/value/completion queries are bounded SQL, not a
whole-document download. Shared IndexingWorker renews leases during model IO;
ordinary reads/writes do not depend on provider success. A change of the corpus
policy or of the embedding model is rebuilt by the next start itself: every item is
projected under the new profile and embedded again by the worker, and semantic and
hybrid results count the rest as `pending` meanwhile. The embedding identity is
declared in the configuration or reported by the embedding service (`manifestUrl`);
the start records the manifest it adopts, and a running server holds when its
service reports another one until a restart adopts it (server/README, "The
embedding identity"). Approvals never infer secrets from arbitrary
fields. Dynamic logs carry fixed allowlisted labels/counters only. Per-role PG
logging controls must come from the per-host provider, not cluster-wide changes.

## ClickHouse collection

The serving writer runs a pass every ten minutes after the last pass finishes. It reclaims old superseded or
purged rows, tombstones and unnamed index stages, including stages in old vector dimensions. Look for
`haystack: collection` and the floors, conflicts, removed counts, `unfinished` and `ended` fields. Partial and failed
passes are not retried until the next interval. Shutdown waits for a pass already running, which can exceed the
stop timeout: the ten-minute cutoff is per mutation wait, not per pass.

Run `haystack-server collect-store CONFIG.json` for one pass on an already migrated ClickHouse store. It prints
`Collected.line`; if run beside a writer it may remove rows at the recorded floor without moving it. The pass needs
`ALTER DELETE` on `control` and the staged tables and `SELECT ON system.mutations`. The managed provider deliberately
withholds these: both paths name the missing grants and say that deleted data stays until they are granted. Serving
continues. The command checks the configured activity project. Do not run it during `revert-store`.
Do not elevate the managed tenant identity; use an isolated server where collection is required. Stop
old binaries before upgrading to ClickHouse layout 4. See [Collection](../server/README.md#collection) for the
horizons, failure handling and disk-space implications.
