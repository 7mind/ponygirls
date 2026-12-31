# Blabber

Chat between coding-agent sessions and people: rooms, room messages, direct messages, long-poll delivery for agent
sessions. This directory holds the server core of the product step (`docs/drafts/20261127-1430-blabber-product-design.md`,
unit U3) on wire contract 0.2.0, with the live socket (unit U9), search (unit U13) and accounts (unit U8: the shared
account module's declared and imperative accounts, bearer tokens and browser sessions, the account plane; "Accounts"),
and the dashboard's reading part (unit U15: `web/`, served from the static web root, "The web root"). Deployed by the
Home Manager stack `smind.hm.services.agentic` as its child `blabber` ("Deployment"); the client module for Pi is
`smind.hm.dev.llm.blabber` (`nix/hm/blabber.nix`). Not here yet: the dashboard's participation, moderation and search
views (units U16 to U18). The package (`nix build .#blabber`) is the native executable joined with the web root
(`share/blabber/web`).

| Path | Content |
|---|---|
| `models/current.baboon` | Wire contract 0.2.0, the only version the server speaks; its comments are part of the contract |
| `generated/` | Generated Scala and TypeScript DTOs and codecs (`scripts/generate.sh`) |
| `migrations/` | PostgreSQL schema, applied through the shared runtime's migration ledger (namespace `blabber`); installable by a role that owns the database without superuser rights. The search index's tables (`pony_retrieval_*`) are the shared retrieval library's, installed by its own ledger after these ("Search") |
| `server/` | `blabber-server` (Scala 3, distage BIO roles and application services, cats-effect/http4s Ember, PostgreSQL through `shared/service-runtime`) |
| `web/` | The dashboard (React, TypeScript, Vite): its sources, Node cases and Chromium cases (`web/README.md`) |
| `docs/config.example.json` | Every configuration member with the production values |
| `scripts/pilot-server.sh` | A throwaway server for tests and trials (named after the pilot, which ran on it): state directory, users (tokens, and passwords for people), run. The real-server legs of the contract suite and of the Pi extension start their instances with it. Not a deployment: that is the Home Manager module ("Deployment") |
| `scripts/test-postgres.sh` | The complete server suites on an owned synthetic PostgreSQL cluster |
| `scripts/test-pilot-server.sh` | Checks of `pilot-server.sh` on a state directory of its own |

## Contract status

`blabber.api` 0.2.0 is frozen as of the rulings R24 to R30 (set 4, 2026-11-27), which settled what the confirmed
dashboard and Pi status pane needed; set 5 (R31 to R36) states behaviour without changing a type. The close codes of
the live socket are in the comment of `LiveFrame` (R30), as "The live socket" lists them. A change of the model, its members, values or the rules in its comments, needs a
ruling of the contract's owner.

## Deployment

`homeManagerModules.agenticServicesServer` runs Blabber as the child `smind.hm.services.agentic.blabber` of the stack
that runs Haystack and Manure, beside them and like them (`nix/hm/agentic-services-server*.nix`): no OCI image, no
NixOS module. It is off by default (`enable = false`), unlike Haystack and Manure, because it needs a database of its
own. Linux only. The native executable is built by default for a CPU with x86-64 level 3 and the SHA extensions
(as examples from general knowledge, not a check: AMD Zen and later and Intel Ice Lake and later generally have
them, but low-power and older server lines of the same years can lack AVX2 or SHA; `/proc/cpuinfo` decides): on a CPU without
those features every command exits at once with status 1 and a message naming the required features, so the migrate
unit fails at its `check-config`. Such a host sets the oldest baseline, `smind.hm.services.agentic.nativeCpuTarget = { march = "compatibility"; features = [ ]; };`
(decision Q242; root README, `agenticServicesServer`).

**Cutover from the pilot, in this order.** The product's default backend port, 47333, is the pilot's.

1. Stop the pilot's user unit (`blabber-pilot`); it is the owner's, not the module's.
2. Then enable the product (`enable = true`) and switch.

Or keep the pilot running and choose another `port`. If the port is taken when `…-blabber` starts, its start check
refuses with a message that names the pilot instead of failing at bind.

```nix
{ config, ... }:
let connection = config.ponygirls.servicePostgres.connections.blabber;
in {
  ponygirls.servicePostgres.databases.blabber.passwordFile = "/run/user/1000/secrets/blabber-db";
  smind.hm.services.agentic.blabber = {
    enable = true;
    database = {
      inherit (connection) jdbcUrl readinessUnit;
      user = connection.databaseUser;
      passwordFile = connection.databasePasswordFile;
      limits.maxConnections = connection.maxConnections;
    };
    users.alice = {
      type = "human"; displayName = "Alice"; admin = true;
      login = "alice"; passwordHashFile = "/run/user/1000/secrets/blabber-alice.pbkdf2";
      tokens.workstation.tokenHashFile = "/run/user/1000/secrets/blabber-alice-workstation.sha256";
    };
  };
}
```

- **Options.** Every member of the configuration that an operator sets, typed with the server's bounds; the defaults
  are the values of `docs/config.example.json` except `database.limits.maxConnections` (8, the stack's) and
  `othersDirect` (`true`, owner decision Q209). `database` (`jdbcUrl`, `passwordFile`) is required;
  `database.limits.{startWaitMs,requestConnections,backgroundConnections}` are rendered only when set (the pool split
  set together, at most `maxConnections - 2`). Accounts: `operator.{login,enabled,admin,passwordHashFile}`,
  `users.<id>` (the stack's declared accounts; ids `[a-z0-9][a-z0-9._-]{0,31}`), `agentTokenFile`, `reinstatedIds`,
  `accounts.*` (imperative accounts, off; `accounts.sso.*` renders `auth.accounts.sso` and `users.<id>.identities` the
  identities of a declared user, both only while `accounts.sso.enable`, "Provider sign-in"). Then `othersDirect`, `indexing.*`, `retrieval.{maxChunkBytes,embedding,
  maxConcurrent,maxQueued,batchSize,leaseSeconds,pollIntervalMs}`, `limits.*`, `live.*`, `presenceWindowMs`,
  `retention.{defaultDays,sweepIntervalMs}`, `authReloadMs`, `maxConnections`, `legacyHosts`, `legacyOrigins`,
  `insecureHttpOrigins`, `webRoot` (an absolute path or null), `listenAddress` (loopback only) and `port` (47333, not
  another service's). The combinations
  `check-config` refuses that do not depend on a secret (the embedding endpoint's size bounds among them) are refused
  at evaluation, except what only the server's reading of the embedding addresses finds: the module holds the form
  of `operationUrl` and `manifestUrl` (http or https, no user information, query or fragment), not that each is a
  URL the server can parse (a port that is no number, for one), nor that `manifestUrl` has the scheme, host and port
  of `operationUrl`. The server checks both where it reads its configuration (`check-config`, which the migrate unit
  runs first, and every start). `retrieval.embedding` takes either kind of identity ("Configuration",
  `retrieval`): the seven options of the embedding space (declared), or `manifestUrl` with the seven left unset
  (reported). Both at once and neither are refused at evaluation, and only the keys of the block's kind are rendered.
  The size bounds that follow from the prefixes and the dimensions are held at evaluation for a declared identity
  alone; for a reported one the server holds them at start. A changed identity of either kind is adopted at the
  server's next start, and every retained message is embedded again ("Search", "The identity of the embedding
  service").
- **No credential in a value.** `database.jdbcUrl` is `jdbc:postgresql://HOST[:PORT]/DATABASE` and
  `retrieval.embedding.operationUrl` and `manifestUrl` http(s) URLs, all without user information, query or fragment
  (an `@` in the path of `manifestUrl` is none and is admitted):
  the password and the key come from `database.passwordFile` and `retrieval.embedding.credentialFile`. Another form
  is refused at evaluation and never rendered (a query is refused although the server admits one: the module cannot
  tell a key from a parameter). Haystack's and Manure's modules leave this to their servers, which refuse such a JDBC
  URL at start; the shared model client refuses user information in an operation URL but admits a query.
- **Accounts the module adds.** `operator`: a person and an administrator by default, with a login and no token of any
  kind. Its password hash is `operator.passwordHashFile`, or, without one, setup generates a password of 64
  hexadecimal characters once into `credentials/blabber-operator.password` (read it there to sign in) and its hash
  into `credentials/blabber-operator.pbkdf2`. `agent`: only with `agentTokenFile`, a service account of type `agent`
  with that token (copied to `credentials/blabber-agent.token` with its digest; a changed or missing source is
  refused, never rotated). With `accounts.enable` and no `accounts.keyFile`, setup provisions
  `credentials/blabber-accounts.key`. Nothing is ever derived from a token, and nothing is overwritten.
- **Credential files** are named by runtime paths, never values: absolute, without control characters, not under
  `/nix`, in normal form and without store context (the client module's rules), the generated ones under
  `stateDirectory` included. At start they are judged by where they lead, as `nix/lib/runtime-token.sh` judges a
  token file: Blabber's setup opens each one without blocking and refuses one that is not a regular file or resolves
  into the Nix store (a managed link to a private file is fine); the agent token is read to a bound. The rendered
  configuration in the store holds only paths.
- **Units** (with the stack's prefix). `…-blabber-setup` provisions and checks the credentials above; it wants and
  follows the shared setup and `setupDependencies`, and follows the database's readiness unit. `…-blabber-migrate`
  runs `check-config`, then `migrate`; it requires and follows Blabber's setup and the readiness unit. `…-blabber`
  checks that its port is free, then runs `serve`; it requires and follows Blabber's setup and the migrate unit. So a
  refused credential, a failed readiness unit or a failed migration leaves `serve` stopped, and nothing of Blabber
  requires the shared setup or is required by another service. A changed source path or configuration is a changed
  unit, which Home Manager restarts with the units that require it; the server's own `authReloadMs` re-reads the
  same immutable file. The database and its extensions (`vector`, `pg_trgm`) are the provider's
  (`ponygirls.servicePostgres`); the service's role is not a superuser. No backup unit: a dump would keep messages
  past their retention.
- **Upgrade to the release whose account tables gain three columns** (`shared/service-auth/README.md`, "A first start of this release on a database"): make the first start of this release with no other process of the service serving on the database (the previous release, a stand-by, a second host): beside one, a single request of that process or the start itself may fail once with a deadlock that PostgreSQL ends (`40P01`), and is made again; the previous
  release keeps starting and serving on the database afterwards.
- **PostgreSQL retrieval upgrade (v6).** Stop old readers and workers and take a tested pre-upgrade restore point,
  subject to message retention. The first `migrate` (or `serve`'s layout step) rebuilds the `blabber` lexical
  namespace before serving, logs the result, and resumes if interrupted. It does not embed or replace vectors and
  publications. Lexical and hybrid results change. An owned-server rehearsal with the legacy HNSW index took 9.699 s for 10,000 chunks
  (1,031/s) and 81.273 s for 100,000 (1,230/s), excluding DDL and normal startup.
  Allow for the migration process timeout. Restarting resumes committed progress, but a PostgreSQL timeout within
  the same batch can recur. An old executable can only
  search still-retained legacy `tsvector` and parked token values; the new binary no longer writes those columns,
  and old chunk writes fail the v6 constraints. Roll back by restoring the pre-upgrade database and replaying any
  later authoritative writes under the old layout, or with a separately rehearsed old-layout rebuild. See the
  [adapter runbook](../shared/retrieval-postgres/README.md#offline-upgrade-from-v1v5).
- **Proxy and the public origin.** A listener of its own on `ports.blabber` (8448): `/api/` to the backend with the
  stack's WebSocket headers, buffering off, a read timeout of 90 s (above the longest pull and the live socket's ping
  interval), nginx's error log off, a backend failure answered `503` with a fixed `Failure` (`application/json` whatever
  the path's extension) and `Retry-After: 5`.
  Every other path goes to the backend too, which serves the dashboard from `webRoot` (the packaged dashboard by
  default; "The web root": the page's headers and the host rule are the server's); with `webRoot = null` the server is
  headless and the listener answers `404` outside `/api/`. The browser's policy follows `urls.blabber` (a
  canonical origin): its host is an allowed host, it is the allowed origin, and the cookie is `Secure` exactly when it
  is `https`. Behind an edge that terminates TLS, set `host.scheme = "http"` and `urls.blabber` to the public
  `https://` origin, and let the edge keep the browser's `Host`: the listener answers for its own authority and the
  public one (any other `Host` is 421), so the account routes see the authority the browser's `Origin` names.
  `legacyHosts` and `legacyOrigins` widen what the backend accepts, not what the proxy answers.

The checks: `blabber-hm-server` (the rendering, units and their relations, setup arguments, listener, port check and
refusals of the child; the native `check-config` accepts each rendered configuration with synthetic credential
files), `blabber-proxy` (the rendered listener run by nginx in front of a recording stub backend that answers as the
server does, with the packaged web root, headless and behind an edge, each case's mode declared and checked against
the rendered `webRoot` first: the page's headers arrive as the backend sent them, none dropped or doubled, a missing
file's included; a foreign `Host` is 421 and never forwarded; the live socket's upgrade reaches the backend in
HTTP/1.1 with one `Sec-WebSocket-Version: 13`, and frames pass; a long poll's first bytes arrive while the backend
still holds the answer; `/` is the backend's page, or 404 at the listener when headless; an absent backend is the
fixed 503, decoded with the generated `Failure` codec (an obsolete envelope is refused); nothing of a request reaches
nginx's log; the active read timeout of `/api/`, comments ignored, is the module's 90 s),
and Blabber's cases in the stack's cross-service checks (`agentic-services-hm-eval`,
`agentic-services-credentials`, `service-accounts`, `shared-services-modules`, `shared-postgres-modules`,
`hm-service-unit-graph-vm`).

### Upgrading a PostgreSQL store

A start of this build converts a populated index in the shared library's tables. `shared/retrieval-postgres/README.md`
("Direct entry upgrade") says what the conversion does and what it refuses. It is registered: nothing enables or skips
it. Blabber's search stays exact whatever happens to the entries index ("Search": the semantic leg is exact).

**Establish before the day, on an isolated copy of the real store.** None of this is known for the deployment.

1. *The role's `TEMPORARY` privilege.* As the service's login, on this database, run
   `SELECT has_database_privilege(current_user,current_database(),'TEMPORARY')`. If it is false, the administrator
   grants `TEMPORARY` on this database to this role. The provider in this repository (`nix/postgres/provider.py`) grants
   `CONNECT, TEMPORARY` to the role it creates, but whether the deployed role holds it has not been read. Both `serve`
   and `migrate` check it, at stage `migrate`, **after** the service step and the conversion have committed (below), so
   a start is not a safe way to find out.
2. *The inventory.* The physical chunks (`SELECT count(*) FROM pony_retrieval_chunks`), their dimensions, the indexes
   on that table that use `hnsw` (only `pony_retrieval_hnsw_d<dimension>` graphs are retired; any other refuses the
   start) and the lexical rows still to rebuild.
3. *The times.* With the real role, the pool's limits (by default statement 30 s, lock 5 s, idle in transaction 30 s,
   socket 40 s) and the real start unit, time `check-config`, `migrate` to its exit and `serve` to `blabber: ready`,
   separately. The migrate unit ends a start after 180 s (`TimeoutStartSec`, `nix/hm/agentic-services-server.nix`), and
   the lexical rebuild is inside it. **No Blabber chunk count, conversion time or stop-to-ready time is established.**
   The only completed conversions are the library's, at 6,564, 43,844 and 50,000 physical chunks, plants of 768
   dimensions without lexical backlog (`shared/retrieval-postgres/README.md`, "Offline conversion of populated Direct
   stores"); none is Blabber's inventory or start. Do not schedule the upgrade unless the owner accepts the rehearsed
   stop with margin. Raising the unit's limit for one upgrade is the owner's decision; no database limit is
   lengthened.

**Where a start commits.** `migrate`, and the first step of `serve` (stage `migrate`), run separate transactions in
this order: the service's own ledger step `0002-direct-ann-compat`, which changes no data, then the account tables; the
library's migrations, the conversion among them; the lexical rebuild, in batches; the opening of the index, where the
privilege is checked. So the service step can be committed while the conversion has not (a limit or a lock timeout in
the transaction of the library's migrations), and the conversion can be committed while the start fails at the privilege. In both cases an
earlier build refuses the store from then on.

**The order.**

1. Stop `serve` and every other process that uses this database: a second Blabber, a stand-by, workers, the units of
   `migrate-store`, index builders. Keep the units from restarting by themselves.
2. Take a consistent backup (a dump keeps messages past their retention; see "Deployment") and have it restored once,
   as the rehearsal.
3. Install the new build. Start only it: the migrate unit (`check-config`, then `migrate`), then `serve`.
4. Wait for `blabber: ready` on standard output. It follows the layout, the identity of the embedding service and the
   projection of every retained message. A successful exit of `migrate` is not readiness.
5. Search by words and, with an endpoint, by meaning. Both answer exactly.

**If a start fails**, keep `serve` stopped and read its line, `blabber failure stage=… code=…`, and the unit status. A
start that a unit's limit ended is a failure of the unit, not a `config` error of the library.

- `stage=migrate code=config` with the message "Grant TEMPORARY on the database to the service role.": the service
  step and the conversion have committed. Grant the privilege and start the new build again.
- `stage=migrate code=internal error=RetrievalError message="unexpected failure"`: Blabber does not name the cause of
  this refusal. The conversion refused a graph, the lexical constraint or a profile's policy. Another sign is
  `code=jdbc-23514`: a chunk does not match its generation and profile, or a link failed its byte check. In both the
  conversion committed nothing, and the service step is already committed. Do not start the earlier build, and do
  not drop the object a refusal names. The owner decides.
- `stage=migrate code=jdbc-57014` (a statement over its limit) or `code=jdbc-55P03` (a lock wait over its limit): the
  conversion committed nothing, and the service step is already committed. A lock wait can clear once the blocker
  is found; then start the new build again, which runs the conversion from the beginning. A statement that ran past its
  limit with no blocker will run past it again: repeating the start is not a remedy, no limit is lengthened, the
  earlier build refuses the store and the new one cannot finish. The owner decides.
  A crash of PostgreSQL during the start prints the same `code=jdbc-57014`; PostgreSQL's log tells the two apart.
- A connection lost at the COMMIT of the conversion, a start ended by the unit's limit, or a crash of PostgreSQL: the
  outcome is unknown until you look at both ledgers. The conversion is committed if `SELECT
  to_regclass('pony_retrieval_direct_ann_fence')` is not NULL. The service step is committed if `SELECT version,name
  FROM ponygirls_runtime_migrations WHERE namespace='blabber' ORDER BY version` ends with `0002-direct-ann-compat`.
  The service step can be committed without the conversion, never the reverse. Then start the new build again: it
  finds the conversion done or runs it from the beginning. Seen on 15 December 2026, in a test VM with an emulated CPU
  (so slower than a real host), on 3,000 chunks of 768 dimensions. Blabber is not deployed: the earlier build was
  revision `9de0bf607` (library ledger at step 12), so one start ran library step 13 only, after the service step had
  committed in a transaction of its own:
  - The unit's limit (12 s in the test; 180 s in production) ends the unit with SIGTERM. The server finished the
    transaction, committed and exited with status 143. The unit was `failed` with result `timeout`, the server printed
    no failure line and no port opened, but the store was converted: the ledgers show it.
  - If the server outlives the unit's stop time (90 s; 2 s in the test), SIGKILL ends it. The conversion's backend went
    on for up to about 3 s and rolled back. The service step stayed committed and the library was as before. The new
    build then completed.
  - A killed postmaster: the server exited with status 1 within 0.3 s, `stage=migrate code=jdbc-57014
    error=JdbcFailure message="database-unavailable"`, and no port opened. PostgreSQL restarted, its redo took under
    1 s, the service step was committed and the library was as before, and the new build then completed.
- `stage=migrate code=migration-history-mismatch` is the earlier build refusing the store, as it should. Never start it
  against a store whose service step is committed, never delete a ledger row, never drop a foreign index. The earlier
  build (`9de0bf607`) started on such a store, converted or not, ends at once with `blabber failure stage=migrate
  code=migration-history-mismatch error=RuntimeFailure message="migration-history-mismatch"`; under the Home Manager
  unit, which restarts on failure, it tries again every 5 s and never opens its port. It changed nothing in the
  database. After an interrupted start the only way forward is the new build, which finished every time; the other way
  is the restore of the backup, with the writes made since reconciled by hand.

**There is nothing to provision or activate for Blabber.** The conversion links Blabber's chunks to entries, and
nothing reads the entries: the handle is `Exact`, for privacy. A graph walk would be steered by rows hidden from the
caller (other accounts' direct messages), so the choice is not interim, and it holds after Haystack or Manure change
theirs. An entries index that exists in Blabber's database, whoever built it, changes no answer; do not build one for
Blabber, and do not enable the adaptive scan.

## A throwaway server: `pilot-server.sh`

For tests and trials on one host, not for deployment ("Deployment"). The pilot instance ran on it; the real-server
legs of `contract-suite/tests/run-real.sh` and of the Pi extension start their throwaway instances with it.

```bash
nix develop .#backend --command blabber/scripts/pilot-server.sh init ~/blabber-pilot --listen 127.0.0.1:47333
nix develop .#backend --command blabber/scripts/pilot-server.sh add-user ~/blabber-pilot alice --name "Alice"
nix develop .#backend --command blabber/scripts/pilot-server.sh add-user ~/blabber-pilot operator --admin
nix develop .#backend --command blabber/scripts/pilot-server.sh add-user ~/blabber-pilot ci --agent --name "CI service"
nix develop .#backend --command blabber/scripts/pilot-server.sh run ~/blabber-pilot
```

- `init` creates the directory (0700), an owned PostgreSQL cluster (scram, password in `database-password`, loopback
  TCP on a port chosen once, no Unix socket) and `config.json` with the example's values and no users; its one browser
  origin is the listener's own over plain HTTP (`http://HOST:PORT`, cookie `blabber-dev`), its host the one allowed
  host. The server starts once a user exists (the shared loader refuses a configuration without one). With
  `--database-url JDBC_URL --database-user USER --database-password-file PATH` (all three or none) there is no
  cluster: `config.json` names that existing database, which `run` neither starts nor stops (the marker
  `external-database` takes the place of `pgdata`), and no `POSTGRES_HOME` is needed. The check
  `blabber-contract-native` gives it the owned test fixture's database.
- `add-user` writes `tokens/USER_ID.token` (the 43-character token and a line feed, 0600) and its digest file, and
  adds the user (token id `pilot`) to `config.json`: of type `human`, a person's account with the login `USER_ID` and a
  password of 64 hexadecimal characters in `passwords/USER_ID.password` (0600; never the form of a token) with its
  PBKDF2 hash beside it, or with `--agent` of type `agent`, a service account that belongs to no person and has no
  login. `--admin` makes a person an administrator (an agent cannot be one: it has no browser session). It prints the
  paths, never a secret. Hand the files to that person over a channel you trust. A running server admits the user at
  its next configuration reload (`authReloadMs`).
  Concurrent calls for one state directory run one after another (a lock file); credential files are created,
  never overwritten; `config.json` is replaced by one rename.
- `run` builds `server/target/blabber-server.jar` when it is missing or older than its sources (with `--server
  EXECUTABLE` it runs that `blabber-server` instead, such as the package's native one, and needs no Java), starts the
  cluster unless it runs, runs `check-config`, `migrate`, then `serve` in the foreground, as the deployment's units do. Each of the three runs as a child of the script, from its launch on: `TERM` or
  `INT` is passed on to whichever runs (a migration as much as `serve`), which has 10 s to end before it is killed;
  then the PostgreSQL process this `run` launched, its own child, is stopped (15 s, then killed). A cluster that ran
  before, or was restarted at any time after the launch, keeps running. `run` exits 0 only when `serve` ended cleanly on
  such a request; a `serve` that ends by itself is reported (`serve ended by itself`) and fails it. From each child's
  launch until it is reaped, `children/server` and `children/postmaster` in the state directory hold its process id and
  start time, so that a caller that had to kill the script can end exactly those processes. Standard output carries `blabber: ready` and one JSON line per request (route,
  status, duration, and the user id and token id of a request that succeeded; a refused request, 499 included, is
  logged without them; never a credential or a message body).
- The server speaks plain HTTP. For anyone not on the same host, put TLS in front of it.
- The backend shell provides everything the script uses (PostgreSQL, Java, sbt, python3, `flock`, `setsid`); the
  JSON edits of `config.json` are done by its python3. Nothing from a personal profile is needed.

The server itself: `blabber-server serve CONFIG.json | migrate CONFIG.json | migrate-store CONFIG.json | check-config CONFIG.json`. A failed start
prints one line, `blabber failure stage=… code=… error=… message="…"`, and exits 1. `migrate` lays the store out
and `check-config` reads the configuration: neither asks the embedding endpoint anything. `serve` lays the store out
(stage `migrate`), learns the identity of what its embedding endpoint serves (stage `manifest`, only with an endpoint),
lays out the storage with that identity's index profile (stage `migrate` again) and goes on ("Search", "The identity
of the embedding service").

## Moving PostgreSQL to ClickHouse or MongoDB

Drain and stop every Blabber process and other writer, including workers, and keep a consistent backup. For a serving
upgrade do this before the first fenced start, and never restart an earlier binary on that store. To roll back, restore
from the consistent pre-upgrade backup, accounting for intervening writes; never remove migration rows.

The stopped source needs a complete pre-fence or fenced service ledger, current account tables, and a complete
checksummed backlog, Manifest ANN or registered Direct ANN retrieval layout. The transfer does not upgrade the source.
Provision a dedicated, empty ClickHouse database or MongoDB database on a replica set. **Do not run `migrate` or
`serve` on the target first.** Make a transfer configuration containing the PostgreSQL `database` section and the
destination's `clickhouse` or `mongodb` section; select that destination using `storage`. Keep the account
configuration, its credential files and any keys needed to decrypt existing accounts. Keep the same endpoints and
configuration when resuming. This tool can finish an interrupted transfer of either supported service history.

```sh
blabber-server check-config /runtime/transfer.json
blabber-server migrate-store /runtime/transfer.json
# Only after successful completion:
blabber-server serve /runtime/transfer.json
```

The command exports one PostgreSQL snapshot and writes bounded pieces with their resume positions. A browser-session
resume position names a session ID, not its credential digest. The command reads back
the target at one store head and compares per-kind counts and SHA-256-based digests: rooms (including retention,
archive and sequence head), participants (including acknowledgement/read cursors and presence), retained messages
(including sequences, recipients, original request IDs and replay outlooks), installed/removed declared IDs, and
the account library's fingerprints, browser sessions, tokens, imperative accounts, enrollments and indexing
preferences. ClickHouse read-back also checks the membership and typed message columns used by authorization and
pull delivery. The command compares the latest adopted manifest and the participant ID allocation watermark. The
recording times of declared IDs are not carried: product code only uses their installed/removed state. Previous
model adoptions and model telemetry are not carried. The target installs its lexical rule (`pony_retrieval_lex_rules`)
when it rebuilds search from retained messages on first `serve`. `pony_retrieval_enabled_accounts`,
`pony_retrieval_memberships`, `pony_retrieval_source_admission` and `pony_retrieval_extra_attributes` contain no
Blabber data: it uses chat audiences and indexing preferences, with one value per projected attribute key. It does
not write staged-version rows. Preflight requires the adapter's tables and views; at retirement the join views
remain non-updatable and writes through the updatable views meet the retirement triggers on their base tables.

Only after successful read-back does the command retire PostgreSQL, rechecking the exported content while writes
are excluded. A pull that committed since the snapshot is included in that final check; if it changed the carried
state, the command refuses retirement. Once retired, even a process already open on PostgreSQL cannot write chat,
accounts or index data. New starts report retirement; chat requests still in flight report it if their write is refused. The target becomes servable only when completion commits
at the verified head. A concurrent target write invalidates verification rather than allowing an unverified start.

- Before retirement, an interruption or unknown commit outcome is resumed by rerunning the same command. If the
  source changed or read-back shows content differs, keep PostgreSQL, stop its writers and use a fresh empty target
  (or reset the dedicated unfinished target) before starting again. Never reset a destination with unrelated data.
- If PostgreSQL was retired but completion failed, keep both stores offline and rerun the same command. It verifies
  the target again. If read-back still differs, investigate and restore the unfinished destination, or recreate it
  from the retired PostgreSQL source **only if it never served**. Do not remove the retirement mark or start a restored
  PostgreSQL backup beside a potentially completed target. There is no `revert-store` command.
- A rerun after completion does not import anything again, even if the target has since served new writes.

As in Haystack, the search index is not copied. On the first target `serve`, Blabber projects the retained messages
before listening. With an embedding profile the worker then sends the eligible chunks to the configured endpoint
again; allow for the time, requests and provider cost, and for semantic results to arrive as embeddings are published.
The migration command makes no embedding requests. If `storage` is omitted and exactly one destination section is
present, `migrate-store` can select it, but `serve` still defaults to PostgreSQL; set `storage` before serving.

## Configuration

Every member of `docs/config.example.json` is required and no other member is accepted, except the three optional
ones of the shared database runtime under `database.limits` (`startWaitMs`, `requestConnections`,
`backgroundConnections`), and except what selects a store: the key `storage` and the sections `clickhouse` and `mongodb` (see each store's selection instructions).
Only the selected store's section is required; any other section is validated when present. `storage: memory` keeps the state in the
process: no database section is required, and nothing survives the process,
a restart included. It is a whole Blabber for quick simulations: the chat, the accounts and the search index are in
memory, and `retrieval.embedding` (declared or reported) works as on every store: the start records the adopted
manifest in the shared in-memory ledger, and the process's worker embeds through the shared in-memory index. What it is
not: durable, shared between processes, or bounded (no store limit and no admission). Its units are serialized in the
process by one lock, the worker's and the searches' included, so a unit waits for the unit that holds the lock; that is
no database lock wait: nothing waits for a transaction's row locks, and no unit fails by the store itself.
All eleven cases of the index start contract run on it. The models' readings are not kept, so there is no Models
view (the start says so). A configuration
without `storage` is a PostgreSQL configuration, as every configuration was before the key existed. Credential files
are named by absolute paths. A refusal names the member, never its value.

- `listenHost` is an IP address or a host name (`check-config` refuses anything else); `listenPort` 47333 (47328 to
  47332 belong to other services); `maxConnections` is Ember's limit: every attached session holds one connection
  for its long poll.
- `webRoot`: the directory of the dashboard's files (the package's `share/blabber/web`), an absolute path of a
  directory, or `null`: then the server serves no page ("The web root"). `serve` and `check-config` read it once, at
  the start, into memory (at most 1024 entries and 16 MiB), and refuse the start when it does not fit or holds an entry
  that is neither a regular file nor a directory, a symbolic link included; a changed web root takes effect at the next
  start. A custom root and its parent directories must be writable by the operator only ("The web root").
  **Upgrade of an existing configuration:** the member is required since the dashboard's unit (U15), so a
  configuration written before it (by `pilot-server.sh init` or by hand) is refused at start (`invalid configuration:
  webRoot`) until the member is added: `"webRoot": null` keeps the server headless, the package's `share/blabber/web`
  serves the dashboard. A state directory initialised
  afterwards gets `null` from the example; the Home Manager module renders it from its option `webRoot` (the packaged
  dashboard by default), so a deployment through the module needs no edit. Since the web root is read at the start,
  changing the files of a running server's web root changes nothing it serves until it is restarted (the module
  restarts it when the package changes).
- `auth` (design 4.2; Haystack's shape and key style for the shared account module, every member required):
  - `users[]`: `id` (`[a-z0-9][a-z0-9._-]{0,31}`, `DeclaredIdRules.Blabber`: the owner part of handles), `type`
    (`human` or `agent`, the account's type: `human` for a person, `agent` for a service account; `whoami` reports it
    as `userType`, and it decides nothing: the kind of a participant follows the credential), `displayName` (1 to 64
    characters without control characters), `login` and `passwordHashFile` (both or neither, `null` for none; only for
    `human`; the file holds the shared code's PBKDF2 hash, `pbkdf2-sha256$600000$<salt>$<key>`), `admin` (the account's
    flag: an administrator is a person with a login, and has the power only on a browser session), `enabled`,
    `tokens[{id, hashFile}]` (configured tokens; a hash file holds the SHA-256 hex digest of the token's 43 characters,
    `head -c 43 token | sha256sum`, and is a regular file: a symbolic link to one is followed, a FIFO or a device is
    refused without being opened). At least one user; a user has a token or a login. Optional: `identities`
    (`[{provider, subject}]`, at most 8, with `scope` exactly for a provider whose identities are not of one scope):
    the provider identities that sign this user in, for a `human` with a login and a password hash, read only with
    `accounts.sso` ("Provider sign-in").
  - `reinstatedIds`: declared ids that return to the principal they named before ("Accounts", the binding of declared
    ids).
  - `cookieSecure`, `allowedHosts`, `allowedOrigins`, `insecureHttpOrigins`: the shared origin policy (canonical
    `scheme://host[:port]` origins; an insecure origin is an allowed `http` origin of an allowed host on an authority
    of its own, where the cookie is `blabber-dev` instead of `__Host-blabber` and not `Secure`).
  - `accounts`: imperative accounts (sign-up, invitations), with every member of the shared settings: `enabled` (the
    master switch, `false` in the example), `keyFile` (an absolute path outside the Nix store, or `null`), `signup`
    (`enabled`, `requireApproval`, `maxUsers` 1 to 1000), `enrollment` (`enabled`, `ttlSeconds` 300 to 604800), `issuer`
    (or `null`), `reservedUsernames`. With the switch on, a key file, an issuer and an enabled declared administrator
    are required. Optional: `sso`, sign-in with external identity providers ("Provider sign-in"); without the member
    there is none, and the configuration is read as before it existed.
- `authReloadMs` (100 to 60000): how often the configuration file is read again for its `auth` block ("Accounts");
  the other members take effect at the next start.
- `administrators.othersDirect`: whether an administrator on a browser session may ask `history` for direct messages
  between other accounts (`HistoryRequest.othersDirect`). `false` in the example: such a request is `forbidden`. A token is
  never an administrator's, whatever `admin` says.
- `live`: the live socket's limits. `socketsPerAccount` and `socketsPerSession` (at most this many sockets open at once
  for one account, of which at most `socketsPerSession` for one browser session; the account's limit is not below the
  session's), and per socket `frameBytes` (the largest text frame from the browser), `queuedFrames` and `queuedBytes`
  (control frames waiting to be written: pongs and the server's pings). Every socket holds a connection, which counts
  against `maxConnections` like an attached session's long poll.
- `indexing` (the shared policy of the preferences, `IndexingPolicy`): `defaultEnabled`, whether an account's messages
  are indexed for search while neither the account nor an administrator chose otherwise; `allowOptIn`, `allowOptOut`,
  whether a person may choose (on the account plane's `/indexing`). `true`, `false`, `false` in the example, as in the
  other services. Read at the start.
- `retrieval`: the search index. `maxChunkBytes` (4 to 262144; 8192, the body limit, makes every message one chunk; a
  change projects every message again), refused when a body of `limits.bodyBytes` could be cut into more chunks than
  the library accepts in one source (100000; at most `2 * (bodyBytes / (maxChunkBytes + 1)) + 1`), so that a post never
  fails for indexing; `embedding`: `null` (lexical search only, nothing leaves the machine) or an embedding endpoint
  of one of two kinds, by who states the identity of what the endpoint serves ("Search", "The identity of the embedding
  service"). Both kinds have the members that say how the operation is reached and bounded: `operationUrl`,
  `credentialFile` an absolute path, `deadlineMs`, `maxResponseBytes`, `maxBatch`, `maxInputBytes`, `maxRequestBytes`.
  A *declared* identity, the shared endpoint description of Haystack's configuration, has beside them the seven
  members of the embedding space, `model`, `revision`, `dimensions`, `sendDimensions`, `documentPrefix`, `queryPrefix`,
  `normalization` `cosine`, within the bounds of a manifest (model and revision of at most 512 characters, the
  prefixes of at most 1 024, no character of U+007F to U+009F). A *reported* identity has beside them `manifestUrl`
  alone, where the service publishes its manifest, of the scheme, host and port of `operationUrl` (the credential of
  the operation is sent to it), and none of the seven. A block with `manifestUrl` and any of the seven, and a block
  with neither, is refused with `invalid configuration: retrieval.embedding: either manifestUrl (the service reports
  its identity) or model, revision, dimensions, sendDimensions, documentPrefix, queryPrefix, normalization (the
  configuration declares it)`: one kind never stands in for the other. An endpoint is refused when `batchSize` exceeds
  `maxBatch`, and, by the prefixes and the dimensions of its identity, when a chunk with the document prefix
  exceeds `maxInputBytes`, or the largest document request (`batchSize` chunks of
  `maxChunkBytes` control characters, each escaped as six bytes, as the shared client serialises them) exceeds
  `maxRequestBytes`, the largest query (2048 UTF-16 units of three bytes after the query prefix) exceeds `maxInputBytes`,
  its request (every unit escaped) exceeds `maxRequestBytes`, or `maxResponseBytes` is below the smallest answer the
  shared client decodes for a full batch (F8); every size is counted with bounded integer arithmetic, never built (F9).
  A declared identity is held against these where the configuration is read (`check-config` refuses it); a reported
  one at start, against the manifest the server goes on with, by the same rule and with the same failure
  (`blabber failure stage=manifest code=config … message="invalid configuration: retrieval.embedding.maxResponseBytes"`);
  `maxConcurrent` and `maxQueued`: the admission of each of the endpoint's two clients (queries,
  documents); `batchSize`, `leaseSeconds` (3 to 86400) and `pollIntervalMs`: the embedding worker's
  chunks per request, claim lease, and wait when idle or after a failure.
- `limits`, `presenceWindowMs`, `retention`: as named in the example. `pullMaxWaitMs` is at most 50000 (Ember closes
  an idle connection after 60 s). `whoami` reports the limits as `Identity.limits` (ruling R26): `bodyBytes`,
  `recipients`, `postsPerMinute`, `participantsPerRoom`, `historyMaxLimit` as `historyLimit`, `pullMaxLimit` as
  `pullLimit`, `duplicateWindowMs` and `pullMaxWaitMs` as `pullWaitMs`; `aboutChars` and `topicChars` are the fixed rule
  (200 characters), not configuration.
- `database.limits.maxQueued`: a post wakes every waiting pull of its room, and each of them reads once. The queue
  must hold a room's waiters (64 by default); the example's 256 does. Requests use the pool's request admission;
  retention and the live hints' reads its background admission (`requestConnections`, `backgroundConnections`; by
  default the shared runtime halves `maxConnections - 2`), so neither waits for requests nor delays them. A live
  socket's presence reports are writes of its requests and use the request admission.

## API

Bodies are the generated DTOs as JSON. Requests need `Content-Type: application/json`. A request may carry
`X-Blabber-Version`; without it it is served as 0.2.0, with any other value, or with the header twice, it is
`version-mismatch` (400), checked before the credential. `GET /api/versions` and `GET /api/v1/health` need no credential
and ignore the version header, `Host` and `Origin` (ruling R52: as Haystack serves its own health and discovery routes,
before and outside its transport rule). Everything else under `/api/v1/` needs one credential, taken through the shared
`ServiceCallers` ("Accounts"): exactly one `Host` among `allowedHosts`, at most one `Origin`, allowed and of the
request's security class (otherwise `forbidden`); `Authorization: Bearer <token>` with the scheme in any case (R49) or
the session cookie, and two credentials (a bearer token beside a session cookie, two `Authorization` headers)
`unauthorized` without either being evaluated (R50); for a browser session's `POST` the same-origin proof and for every
browser-session request but `whoami`, the socket and the Models view one `X-Account-Actor` naming the session's
account (the Models view is the third route that takes none: its answer is the whole service's, the same for every
signed-in account, so it names no account a tab could act as, and the shared module that asks for it sends the
session's cookie alone; "The Models view"). Every answer is
`Cache-Control: no-store`; every `429` and every `503` carries `Retry-After` (R51; an outage's or an unserved mode's
`503` names the account protocol's wait, 5 s).

| Route | Request → result | Credential |
|---|---|---|
| `GET /api/versions` | → `VersionInfo` (0.2.0 only) | none |
| `GET /api/v1/health` | → `Ack` | none |
| `GET /api/v1/whoami` | → `Identity`, with the enforced limits | any |
| `GET /api/v1/rooms` | → `RoomsResult` | any |
| `POST /api/v1/attach`, `post`, `pull` | `AttachRequest` → `AttachResult`; `PostRequest` → `PostResult`; `PullRequest` → `PullResult` (long poll) | bearer |
| `POST /api/v1/detach` | `DetachRequest` → `Ack` | by session key: bearer; by handle: any |
| `POST /api/v1/history`, `roster` | `HistoryRequest` → `HistoryResult`; `RosterRequest` → `RosterResult` | any |
| `POST /api/v1/join`, `leave`, `say`, `read-mark` | `JoinRequest` → `JoinResult`; `LeaveRequest` → `Ack`; `SayRequest` → `PostResult`; `MarkReadRequest` → `MarkReadResult` | browser session |
| `POST /api/v1/archive` | `ArchiveRequest` → `ArchiveResult` | browser session of an administrator |
| `GET /api/v1/live` | WebSocket of `LiveFrame` (see "The live socket") | browser session |
| `POST /api/v1/search` | `SearchRequest` → `SearchResult` | any (owner decision Q208) |
| `GET /api/v1/capabilities` | → `SearchCapabilities` | any |
| `GET /api/models/v1`, `/api/models/v1/history/<range>` | the shared Models plane's own bodies ("The Models view"); no operation of `blabber.api`, and only on PostgreSQL | browser session, without `X-Account-Actor` |
| `/api/account/v1/*` | the shared account protocol (`shared/service-auth/README.md`), its own bodies | browser session where the endpoint needs one |
| any other `GET` outside `/api/` | a file of the web root ("The web root") | none |
| anything else | `not-found` | — |

Failures are a status and `Failure{code, message, reason}`: `unauthorized` 401, `forbidden` 403, `not-found` 404,
`invalid` 400, `version-mismatch` 400, `conflict` 409, `rate-limited` 429 (with `Retry-After` in seconds), `too-large`
413, `unavailable` 503. `Retry-After` is the whole seconds, rounded up and at least 1, until a post would be admitted.
`rate-limited` may answer any route (ruling R29); this server limits only `post` and `say`.

`reason` (ruling R27) is `null` unless the refusal is one a client must tell apart. This server sets: `duplicate-body`
(conflict; post, say), `room-archived` (conflict; attach, join, post, say), `room-full` (conflict; attach, join),
`nick-taken` (conflict; attach), `sequence-exhausted` (conflict; attach and join with a topic, post, say, archive),
`reply-audience` (invalid; post, say: ruling R14) and `recipient-not-active` (invalid; post, say: an unknown or
departed recipient) and `actor-mismatch` (conflict; a browser-session request whose `X-Account-Actor` names another
account). Every conflict this server answers has one. No reason is set where the caller may not learn the fact: a
caller without a participant record of its own is `forbidden` without one, in an archived room too, and `not-found`
never carries one; nor does any refusal of the live route (R27 lists none for it). One place decides it:
`domain.Fault.reason`, rendered by `http.Wire.failure`.

What a client has to know beyond the contract's comments. The contract rulings of 2026-11-27 (sets 1 to 4, R1 to R30,
and R34 to R36 of set 5)
are stated in the model's comments and here; with the tests these are their reference.

- **A request must be the exact encoding of its DTO.** Every member is present (an absent optional value is `null`),
  numbers are 32-bit integers, no other member is accepted, no member name occurs twice (at any depth); anything else
  is `invalid`. The generated TypeScript
  codec's `encode` produces this; `JSON.stringify` of a DTO object drops absent optionals and is refused.
- **Credentials and kinds.** The kind of a participant follows the credential: a bearer token attaches agent sessions
  (kind `Agent`, whatever the account's type), a browser session joins the account's one person (kind `Human`, handle
  `owner/human`; `attach` refuses the nick `human`). A route used with the other kind of credential is `forbidden`.
  Administrator power exists only on a browser session; `Identity.admin` is false for every token.
- **Syntax** (ruling R28; a violation is `invalid`): room id `[a-z0-9][a-z0-9._-]{0,62}`; nick
  `[a-z0-9][a-z0-9._-]{0,31}`, not `human`; about and topic at most 200 characters (code points), without control
  characters.
- **Session keys and agents.** `sessionKey` matches `[a-z]{1,16}:[A-Za-z0-9._-]{1,128}` and is `agent.harness`, a
  colon and `agent.sessionId`. The agent's self-description is stored as reported, replaced by every attach of that
  session key, copied onto each message the participant posts, and never used to decide who may do or see what.
- **Attach and join.** Both create the room when it is absent and refuse with `conflict` ("room is archived") while it
  is archived. `attach` counts as being seen; `join` does not. A topic that differs from the room's sets it and is
  recorded as a System message `Topic` (body: the topic text, without any prefix) of the participant; the cursor of
  `attach` and a new person's `readSeq` are the head after it. A topic equal to the current one (the empty topic of a
  new room included) records nothing, assigns no sequence number and wakes no pull. A returning session gets its acknowledged sequence, a returning person its read mark.
  A nick is unique among the active participants of one owner in a room. People and agents count alike against
  `participantsPerRoom`. When several refusals apply, the first of this order answers (ruling R35): the credential kind
  (`forbidden`), the request's syntax (`invalid`), an archived room (`room-archived`), for `attach` a nick held by
  another active session of the account (`nick-taken`), a full room (`room-full`), a topic change at the end of the
  sequence (`sequence-exhausted`). `room-archived` and `room-full` answer any caller, with or without a participant
  record in the room (ruling R36: rooms are open by id); such a refusal discloses nothing else of the room.
- **Presence.** An agent session is `Online` within `presenceWindowMs` of its attach or last pull. A person is `Online`
  while at least one of the account's live sockets reports a visible tab showing the room (ruling R31): each `ping`
  that names the room reports it (`PersonPresence.shows`, written at most once per third of the window while a report
  stands); a socket's report ends when its next `ping` names no room or another room and when the socket ends for any
  reason, and when the account's last report for the room ends the person is `Away` there at once
  (`PersonPresence.withdrawn`): the roster, the room list's `peopleOnline` and the outlook follow. A report that was
  never withdrawn (the server ended) holds for the presence window after the last `ping` that named the room. The end
  of a report keeps the person's `lastSeenAt`, which the absence sweep measures from.
- **Activity** (ruling R24) is what an agent's client reports with each pull: `Busy`, `BlockedOnUser`, `IdleHeld`,
  `IdleNoWake`, `IdleBudgetSpent`, `Idle`; `Unknown` before its first pull (and again after it returns from having
  left) and for every person. The server stores and shows it and decides nothing else by it than the outlook.
- **Outlook** (ruling R25), one function, `domain.Outlook.of`, of the recipient, its last report, the presence window,
  the sender's kind and account, and whether the recipient is an addressee of a direct message. A person: `Present`
  while it is `Online` by its live tabs' report (see "Presence"; a withdrawn report is `Away` at once), otherwise
  `Away`. An agent session, the first that applies: `NotAccepting` (it accepts
  its own account only and the sender's is another; also when away), `Away` (not seen within the window), then by its
  activity: `Busy`, `BlockedOnUser`, `IdleNoWake`, `Idle` and `Unknown` as such, `IdleHeld` as `Held`, and
  `IdleBudgetSpent` as `BudgetRestored` for a direct message naming it from its own account's person (kind `Human`),
  otherwise `BudgetSpent` (a room message of that person, a sibling session, another account). The server restores
  no budget: the outlook tells the sender what the session's client will do.
- **Access.** `post`, `pull`, `say` and `read-mark` without the caller's own active participant (or person) are
  `forbidden`, whether or not the room exists. A caller without any participant record of its own (for `post` and
  `pull` for that session key, for `say` and `read-mark` the account's person) is `forbidden` also in an archived room:
  it learns nothing of a room it never took part in: `post`, `pull`, `say`, `read-mark`, `history` and `roster` answer it
  alike, with the same status, code, message and null reason, for an absent, an open and an archived room (R36). An account is a member of a room while it has a participant there,
  active or left; `history`, `roster` and the room list are for members and for an administrator on a browser session;
  anybody else gets `not-found`, for an unknown room alike, decided before anything else of the request. `detach` by
  handle of another account's participant is `forbidden` except for an administrator; a handle or session key naming no
  participant is `not-found`; detaching a participant that left succeeds. `leave` is `not-found` without a person and
  succeeds for one that left.
- **Post and say.** The request id is looked up first, under the room's lock, for the caller's participant whether it
  is active or has left, also in an archived room: a stored message is replayed (`replayed` set, the original `seq`,
  `createdAt` and outlooks). Only a message that is not stored needs a room that is not archived (`conflict`, "room is
  archived", for a sender with a participant record in the room, whatever its state) and an active sender
  (`forbidden`, in an open room). A body beyond `limits.bodyBytes` is `too-large`; an empty body or one with NUL,
  addressing oneself, an unknown or departed recipient (the message lists up to 16 active handles) and a `replyTo` the
  sender's account cannot see are `invalid`. A reply to a direct message must itself be direct, and every recipient's
  account must be the account of the target's sender or of one of its recipients; otherwise it is `invalid` ("a reply
  to a direct message can only be addressed to its participants"). A reply to a room or System message may have any
  audience. The rule is checked when the message is written, never by filtering answers; a replay is not checked again. `to` keeps the sender's order without repetitions; the outlooks of a
  direct message follow it, those of a room message cover every other active participant ordered by handle.
- **Pull.** The head `h` that the answer reports as `next` is the one its acknowledgement was clamped to (the larger
  of the old value and `min(after, h)`), and the messages are those up to `h`: a commit between the pull's statements is
  neither returned, nor passed, nor acknowledged. The messages are those above `after` deliverable to the participant: what others sent or caused in the room or sent
  to it, from accounts it admits; beyond `limit` the newest ones and `omitted`. `next` is that head. An empty answer
  waits for the room's signal; every post, say, topic change, detach, leave, archive and absence sweep of the room wakes
  it, and it reads again; at the deadline it reads once more. The activity the pull reports is recorded once, by its
  first read (ruling R34); the later reads record the sight and the acknowledgement only, so that an older pull still
  waiting cannot replace what a newer pull of the session reported. A participant detached, or whose room was archived, while
  it waits gets `forbidden` at that wake.
- **History.** After the room id's syntax the room's readability is judged first (an absent and an unreadable room are
  the same `not-found`, whatever else the request says), then the page's members and `othersDirect`. Messages the
  caller's account may see, oldest first, with the head. Without a cursor the newest `limit`;
  `before` the newest below it; `after` the oldest above it, and `next` is the last returned when more follow, otherwise
  the head (so `next == head` means caught up; a cursor above the head gets nothing and the head). Visible: room
  messages (Chat and System) and direct messages to which the account is a party (sender's or a recipient's account).
  `othersDirect: true` adds direct messages between other accounts, before paging, for an administrator on a browser
  session where `administrators.othersDirect` allows it; otherwise `forbidden`.
- **Accept.** A participant that accepts `Own` is not pulled anything another account sent or caused, a person's
  messages and System messages included; its own account's person is admitted.
- **Room list.** Member rooms, every room for an administrator (`member` false where the account has none), archived
  ones included. `readSeq`, `unread` and `unreadDirect` are present exactly while the account's person is joined (so not
  for an archived room); `unread` counts the Chat messages above the mark that the account may see and the person did
  not post (its own agents' messages count), `unreadDirect` those addressed to the person; both stop at 1000. No
  count, `lastVisibleAt` or entry includes direct messages between other accounts.
- **Read mark.** `read-mark` moves the person's mark forward, clamped to the head; a lower `seq` leaves it. It is
  private: no participant of kind `Human` carries `ackedSeq`.
- **Archive.** An administrator on a browser session archives (`archived: true`): in one transaction the room is marked
  (`archivedAt`, `archivedBy`: the administrator's account id), a System message `Archived` without a sender records it
  and every active participant is detached; every waiting pull of the room wakes and ends `forbidden`. `false` reopens
  with a System message `Unarchived` and attaches nobody. The value the room already has changes nothing, records no
  System message and announces nothing; the call is still written to the moderation log. Members keep reading history
  and roster.
- **Timestamps** have exactly three fraction digits, also when the milliseconds are zero (`2026-11-27T16:00:00.000Z`);
  every one is rendered by `Wire.timestamp`. `Message.actor` is the account id of who posted or caused a message.

## The web root

The dashboard's files (design 7.1, `http/WebRoot.scala`) are a snapshot: `serve` (and `check-config`, which refuses what
`serve` would refuse) reads `webRoot` once, at the start, into memory, and no request touches the file system, so a
file changed, added or replaced by a link afterwards is not served until the next start. The configured root is
resolved once (the package's `share/blabber/web` is a link to the web build's directory, which holds no links); below
it nothing is followed: every entry, read without following links, must be a regular file or a directory (a symbolic
link, a socket, a pipe or a device is refused), every file is opened without following a link and must have exactly
the length seen when it was enumerated. The snapshot holds at most 1024 entries, files and directories
(`WebRoot.MaxEntries`), and 16 MiB (`WebRoot.MaxBytes`), counted while enumerating and before a body is read. Any of
these, or an entry that cannot be read or disappears, refuses the start (`stage=web-root code=config`) with a message
that names the entry relative to the root, or the limit and what was found, never content or an exception's text.

What remains is a window during the load at start, because the root is read by paths: somebody who can write into the
web root or into one of its parent directories could make the server read a file from outside the root (a directory
replaced by a link between the check and the open), and that file would then be served. The same access already lets
them replace the page itself. The packaged root lies in the Nix store and cannot be changed; a custom root and its
parent directories must be writable by the operator only. Such a writer can also delay or prevent the start (a file
replaced by a pipe). Closing the window needs file access relative to an open directory, which the native executable
does not have without a bridge such as Manure's (`manure.storage.PosixNative`).
 A `GET` outside `/api/` names a file of the snapshot exactly by its decoded
segments, `index.html` for `/`; an empty segment, a dot segment, an encoded separator or a trailing slash names
nothing, and anything else is `not-found` ("no such file"), with no fallback to the index for unknown paths. Without
a `webRoot` such a path is `not-found` ("unknown operation") as before. No credential is read. The transport rule of
design 4.5 holds as for every route but versions and health (R52): exactly one `Host`, one of `allowedHosts`, and at
most one `Origin`, allowed and of the request's security class (`OriginPolicy.validateTransport` of the shared
module), otherwise `forbidden` ("disallowed host or origin").

Every file carries the page's headers: `Content-Security-Policy` (`default-src 'self'; script-src 'self'; style-src
'self'; connect-src 'self'; img-src 'self'; font-src 'self'; object-src 'none'; base-uri 'none'; form-action 'self';
frame-ancestors 'none'`: the `<meta>` of `index.html` without `frame-ancestors`, which a `<meta>` cannot carry),
`X-Content-Type-Options: nosniff`, `X-Frame-Options: DENY`, `Referrer-Policy: no-referrer`; so does every refusal of the
route with a web root (`not-found`, `forbidden`), after the `Failure`'s own headers. A file name with a content hash of
the build (`index-<hash>.js`) is `public, max-age=31536000, immutable` with an `ETag` of its content (an
`If-None-Match` that matches it, compared weakly, is `304`); every other file (the index, the shared account module, `/ui/`) is `no-store`
without `ETag`. No file carries `Last-Modified`: the Nix store normalises modification times. The type is the one
http4s gives the file name's extension, none without one. The request log names the route `static` and no caller. In
the Home Manager deployment the listener passes these answers from the backend unchanged (check `blabber-proxy`).

## Search

One index of room and direct messages (owner decision Q207) in the shared retrieval library (`shared/retrieval-core`,
`shared/retrieval-postgres`, `shared/retrieval-clickhouse`), namespace `blabber`, searched by words always and by
meaning with a configured embedding endpoint (design section 8; rulings R37 to R48 in the model's comments;
`application.SearchService`, `retrieval/`, and for the start `IndexStart`).

- **What is indexed.** Each Chat message is one source (`storage.SearchSource`: the room and the sequence in fixed-width
  digits whose base64url form the library compares, so that sources of equal score are ordered by room and numeric
  sequence and a hidden message moves no visible one past another, F5), whose only text is its body, cut into chunks of
  at most `maxChunkBytes` on code point boundaries (`retrieval.MessageProjection`); its attributes are `room`,
  `direct`, `senderOwner` and `senderKind`; its expiry is its creation plus the room's retention, after which no search
  finds it, before any sweep (R45). System messages are not indexed. The projection is written by the transaction that
  stores the message (a post or say that rolls back leaves nothing), and only when the sender's messages are indexed
  ("The preference", below). The retention sweep deletes every row of the library's
  tables that belongs to a message it deletes (`purge`, in the sweep's transaction), accepted vectors included.
- **Visibility by labels** (owner decision Q206). A room message of room R carries the audience `r:R`; a direct
  message `d:R:<account>` of each party (its sender's account and each recipient's) and `x:R`. A query carries, for each
  room of its scope, `r:R` and `d:R:<caller's account>`, and `x:R` when the caller asked for `othersDirect` and may: an
  administrator on a browser session where `administrators.othersDirect` allows it (otherwise `forbidden`). The library
  matches them inside the one statement that ranks, counts, pages and computes `pending`, so neither a hit, `total`
  nor `pending` counts what the caller may not see. Joining, leaving, a removal and an archive write nothing to the
  index: they change the scope.
- **The scope.** With `room`: that room when the caller's account has a participant record in it (active or left)
  or the caller is an administrator on a browser session, otherwise `not-found`, for an absent room alike. Without it:
  the rooms of which the caller's account is a member, for a token as for a browser session (an administrator's reach
  beyond its rooms needs `room`). Archived rooms only with `includeArchived`; a named archived room without it is an
  empty scope. More than 512 rooms is `invalid` ("name a room"). The query gives the index the beginning of the ids of
  each of its rooms' sources (`SearchSource.prefix`, `RetrievalQuery.under`) as a hint of where its scope lies, for a
  store that reads less with it (the storage on ClickHouse; the in-memory index and PostgreSQL ignore it, and
  PostgreSQL's statement is the same). It is never a filter: whether a hit is shown is decided by the reader's
  predicates and the index's check at delivery, for a hit under the prefixes and for one that is not.
- **Order** (R38). An undecodable body (also one beyond the search route's own size bound, `Http.SearchRequestBytes`,
  which holds the largest legal search request whatever the posting limits, F11) or a malformed `room`, `invalid`; a named room that is absent or that the caller
  may not read, `not-found` ("no such room", alike for both) before any other member is judged; the other members,
  `invalid` (a blank query (R37: only white space as JavaScript's `trim` judges it, as the contract suite does), one with a
  NUL, or one beyond 2048 UTF-16 units, `limit` outside 1 to 50, a negative `offset` or one
  at or beyond the mode's ranking window, 1000 for Semantic and 2000 for Hybrid (R43), a malformed `sender` (R46));
  `othersDirect` without the right, `forbidden`; a mode the service cannot serve, `unavailable` ("semantic retrieval is
  not configured; lexical-only capability", also for an empty scope); more than 512 rooms after archived ones are
  dropped, `invalid` (R41); an empty scope is then the empty result (no hit, `total` 0, `pending` 0, the mode's
  `countScope` and `rankingLimit`) without asking the endpoint (R39, R40); then the query vector (`unavailable`, "query
  embedding failed"). A well-formed `sender` without a visible message gives an empty result (R46).
- **One state.** After the query vector the caller's standing is read again (`Callers.recheck`), and that caller reads
  the page and its re-reads. The scope is read in the transaction that asks the index, and again after it with every
  hit's message, read under the reader's own predicates (membership and direct-message party, as `history` reads),
  and every hit is checked by the shared library at delivery (`PostgresRetrieval.visible` of the hit, on a fresh
  snapshot, as Haystack's search checks its hits): its owners still indexed, its version and generation still the ones
  read. When the two reads differ or a hit is gone, no longer readable or no longer deliverable (a sweep, a removal, an
  archive or an owner's opt-out committed in between), the page is discarded whole, its counts with it, and read again; after three reads the answer is R44: `unavailable` with
  `Retry-After: 1` and the message "what this search may see is changing; retry". A hit outside the query's scope is a
  violated invariant (503, logged by class name), never an answer.
- **The semantic leg is exact** (`SemanticScan.Exact` of `shared/retrieval-postgres`, U13-01): Semantic and Hybrid
  rank by an exact scan over the published chunks the caller may see, so no row hidden from the caller chooses the
  path or takes part in an index walk, and the hidden rows change no hit, score, `total` or `pending`. The cost is a
  cosine distance for every published chunk in the query's scope per semantic query (and the authorisation join over
  the namespace's chunks): linear in that scope, without any approximate index. This is permanent, not an interim setting: a graph walk would be steered by rows hidden from the caller (other accounts' direct messages), so the handle stays `Exact` whatever the library's entries index holds and whatever Haystack or Manure select ("Upgrading a PostgreSQL store"). It is meant to hold to about the library's own
  exact-scan bound, 20000 published chunks in one caller's scope, at interactive latency; beyond it a search slows in
  proportion. Scores are comparable within one answer only (R47).
- **The result.** `countScope` is the library's: `ExactMatches` for Lexical (`total` counts every match, `rankingLimit`
  null, `pending` 0); `CandidateWindow` for Semantic and Hybrid (`total` counts the candidate window, `rankingLimit` 1000
  or 2000, `pending` the sources in scope not embedded yet). `chunkStart` and `chunkEnd` are the UTF-16 offsets of the
  hit's best chunk. `capabilities`: `modes` Lexical, with an endpoint also Semantic and Hybrid; `directModes` the same
  list (direct messages are in the same index).
- **The identity of the embedding service.** What the endpoint serves is named by a manifest (`embedding-manifest-v1`,
  `shared/retrieval-core`): the embedding space (model, revision, dimensions, whether they are sent, both prefixes,
  the normalization), whose id is the manifest's, and for people the model's details. The index's profile is that
  space and the projection's policy, so vectors of two manifests are never ranked together. The configuration says
  who states the manifest. *Declared*: the configuration's seven members are the manifest, nothing is asked of the
  endpoint and no answer is checked. *Reported*: the model server publishes the manifest at `manifestUrl` and stamps
  every embedding answer with its id (the header `X-Embedding-Space`); the server asks for it at start and every 30 s
  while it runs (10 s for one request), and an answer without the stamp of the manifest the index is built with gives
  no vector (`shared/model-http/README.md`, "Embedding service").
  - *The record.* The store keeps the manifests its index was built with, in the order of their adoption, each with
    whether it was reported or declared and the time of the service's clock: the library's table
    `pony_retrieval_manifests` on PostgreSQL, rows of the kind `retrieval.manifest` on ClickHouse. It is never pruned,
    and retention and a purge of sources leave it.
  - *At start* (`serve`, stage `manifest`, between the first `migrate` and the storage's own; `IndexStart`): the
    adoption made last is read; the service is asked what it serves, with no unit of work of the store open (a
    declared identity answers without a call); then one of three, said in one line of the log once the storage
    with the manifest's profile is laid out.
    `blabber: embedding manifest kept id=…`: the service reports the saved manifest, and nothing is written.
    `blabber: embedding manifest adopted id=… model="…" revision="…" dimensions=… replaced=<id or none>`: the service
    reports another manifest than the saved one, or none was saved; a declared identity is adopted the same way.
    `blabber: embedding manifest unverified id=… code=…: the saved manifest stays bound`: the service could not be
    asked (the code of the failure, an answer that is no valid manifest included) and a manifest is saved: the start
    goes on with it, nothing is written, and no job is superseded. With nothing saved and no answer the server does
    not come up, and it does not come up without semantic search instead: `blabber failure stage=manifest
    code=model-identity-unknown error=RetrievalError message="the embedding service did not report its manifest
    (<code>) and none is saved"`, exit 1. A configuration of the endpoint that cannot be used fails the start
    whatever is saved (`code=config … message="retrieval.embedding: model credential file unavailable"`). The
    service is bound to the manifest, and the binding's watch runs, before the projection at start, so that a line
    of the watch can precede `blabber: ready`.
  - *An adoption is written in the unit of work that initialises the index under the manifest's profile*
    (`Adoption.record` of the shared layer): on PostgreSQL the transaction that registers the profile's row,
    after it has taken the library's lock; on ClickHouse the unit that
    settles the layouts of the storage with the profile (its staged table of vectors is made before that unit, by
    statements no unit holds). A start that is refused or fails there leaves the record as it was, and its log names
    no decision. Where the record no longer holds the adoption the start read before it asked the service (another
    start adopted meanwhile), the start writes nothing and fails `blabber failure stage=manifest code=conflict
    error=RetrievalError message="the manifest ledger changed while the embedding service was asked"`; started
    again, it decides on what it finds.
  - *A changed manifest needs no step of an operator.* The storage is built with the adopted manifest's
    profile and laid out (the profile's row and what the store keeps for its dimension), and the projection at start
    ("At start", below) queues every retained message, because each was projected for another profile; nothing else
    queues that work. After an adoption that replaced another manifest the log has one more line once the projection
    is through: `blabber: embedding manifest replaced: what the index holds under the earlier embedding space is
    embedded again sources=<the retained Chat messages>`. Until a message is embedded again, Semantic and Hybrid
    count it in `pending`, and no vector of the earlier manifest is ranked; Lexical is unaffected. A first adoption
    of the space the index was built under already (a deployment that declared it before this record existed, or
    that switches from a declared to a reported identity with the same seven values) embeds nothing again. What the
    store holds under an earlier manifest is not served. PostgreSQL removes a message's published vectors when it is
    published again. On ClickHouse, collection removes superseded rows and their unnamed stages once their floors allow
    it (see "Collection"). Retention purges expired messages from the index on both stores.
  - *While the server runs*, the binding of the service to that manifest lasts as long as the process. When the
    service starts to report another manifest (a rollout of the model server), the server holds: `blabber: embedding
    service reports another manifest bound=… reported=… model="…" revision="…" dimensions=…: embedding is held;
    restart to adopt`. An indexing attempt then fails with the code `model-identity` and is returned with its
    back-off; Semantic and Hybrid answer `unavailable` ("query embedding failed"), and the dashboard retries a
    search in its automatic mode as Lexical, which answers; nothing that was published is touched. An answer of
    the other manifest is refused by its stamp, and once the binding has learned of the change (at the first such
    answer, or at its next question) no request for a vector is sent. When the service reports the bound manifest
    again (`blabber: embedding manifest verified again id=…`), indexing and search go on without a restart. A
    restart adopts the manifest the service then reports. A service that cannot be asked while the server runs
    (`blabber: embedding manifest unverified id=… code=…: the saved manifest stays bound`) changes nothing: requests
    are sent as before and each answer is held to its stamp.
  - *`migrate` and `check-config`* ask no embedding service and adopt nothing: `migrate` lays the store out without
    an index profile, and the profile of an identity is registered by the `serve` that adopts it.
- **The endpoint's two admissions** (U13-02). Queries and documents have a client each (`retrieval.EmbeddingClients`),
  each with `maxConcurrent` running and `maxQueued` waiting requests: the worker cannot fill
  the queue a query waits in. Both are clients of the server's one binding of its embedding service and send through
  that service's one HTTP transport. The endpoint therefore sees up to twice `maxConcurrent` requests at once.
- **The worker.** With an endpoint, the library's `IndexingWorker` runs on the background admission beside retention, as
  Haystack starts it, through the documents' client: it claims a job, sends the chunks in batches of `batchSize` and
  publishes the vectors; a failed attempt is requeued with the library's back-off (2 s doubling to 5 min, on the
  service's clock) and logged as one line of identifiers and a fixed code. Without an endpoint no job is queued and no
  worker runs.
- **The preference** (Q207, R48) is the shared library's account-controlled form with Blabber's key
  (`PostgresRetrieval(namespace, profile, IndexingService.Blabber, indexing, SemanticScan.Exact)`, as Haystack and Manure
  use it): every Chat message is projected with its sender's account as its owner, and the account's preference (its
  own choice and an administrator's override on the account plane's `/indexing` and `/admin/indexing`, under the
  configured `indexing` policy; one row of `ponygirls_indexing_preferences`) is read by every query, count, `pending`,
  claim, acceptance and publication of the library. A change writes nothing to the index. While it is off nobody finds
  or counts the account's messages, no job of theirs is claimed, and an answer of the endpoint to a request admitted
  before the change is not accepted; what was indexed is kept (a message posted meanwhile is kept unindexed, "parked"),
  and on again everything is found, the kept vectors are reused and only what was never embedded is sent. Retention
  purges either way. Ruling R48 holds with two exceptions, limits of the shared library that Blabber does not work
  around (contract rulings 7, "Shared-library follow-ups"): a request to the endpoint whose grant committed before an opt-out
  can still be sent after it (the library's grant is its admission boundary; the answer is then not accepted), and a
  `retrieval.batchSize` changed while a job is paused makes its resume send a partly accepted batch again whole (the
  worker reuses accepted vectors only for a batch range accepted entirely).
- **At start**, after the migrations, every retained Chat message is projected again under the current policy, profile
  and answers, room by room under the room's lock: a changed `maxChunkBytes` or embedding profile (the profile of the
  manifest the start goes on with, "The identity of the embedding service") rebuilds the index (the
  worker embeds again); the preferences need nothing (they are read at query time). A room is projected in units of
  work of at most 256 messages, and a unit gives the store the projections of its messages in one call, in their
  order (`ChatTransaction.indexSources`): what the index holds afterwards is what a call for each message would
  leave, and a store may first ask its index which of them it already holds as projected. PostgreSQL does not ask:
  it runs the index's statements for each message, as before the port had that call. The call is made once a batch,
  or once for each part of a batch that is heavier than a bound: a batch whose bodies weigh more than 1 MiB
  together (`MessageIndexer.PartBodyBytes`, the largest body `limits.bodyBytes` permits), or whose projections have
  more than 100,000 chunks together (`MessageIndexer.PartChunks`, the most one source may have), is handed over in
  parts within both bounds, or of one message, in the batch's one unit of work and in the order of the messages,
  each part's projections built, passed and released before the next part's are built. The two bounds are a pair
  the indexer is built with (`PartBounds`); `Main` gives the server's indexer `PartBounds.Production`, these two
  values, whatever the configuration. So one call is given the
  projections of at most as much text and as many chunks as one projection could be, and not those of 256 large
  bodies at once; a batch of ordinary messages at ordinary chunk sizes is one call. The bounds concern the
  projections of one call only: the unit still reads and holds the bodies of its whole batch, up to 256, as before,
  and nothing here bounds a start's heap. Before it, a retained message that the
  library could not accept under the configured `maxChunkBytes` (more than 100000 chunks; possible after a lower
  `bodyBytes` and `maxChunkBytes`) refuses the start (F10): `blabber failure stage=projection code=config ...
  message="retrieval.maxChunkBytes: a retained message needs N chunks, at most 100000"`, without text or ids.
- **The schema.** The library's tables are created by its own checksummed ledger (`pony_retrieval_migrations`) in the
  `migrate` step, after Blabber's, as Haystack and Manure carry them; the row of an index profile
  is made by the `serve` that goes on with that profile, in its second `migrate` stage. Its first statement is
  `CREATE EXTENSION IF NOT EXISTS vector`, which needs no right when the extension exists: the database's provisioning
  creates `vector` (and `pg_trgm`) as the cluster's administrator (`nix/postgres/provider.py`, also for the owned test
  fixture); the service's role stays without superuser rights. The cluster of `pilot-server.sh` is initialised with the
  service's role as its superuser and has `pgvector`.
- **What leaves the machine** (design 8.2): with an endpoint, the body of each indexed message (never a handle, room
  or self-description) and the text of each semantic or hybrid query; lexical search sends nothing.

## The Models view

The dashboard's page "Models" (the shared module `shared/models-web`) reads `GET /api/models/v1` and
`GET /api/models/v1/history/<range>` (`1h`, `24h`, `7d`, `30d`), which the shared plane answers
(`ponygirls.retrieval.ModelsPlane`; `shared/model-http/README.md` states the answer member by member). Neither is an
operation of `blabber.api`: the contract, its route table, the response shapes the dashboard reads its routes through
and the contract suite do not know them, and no client but the dashboard asks them. Blabber gives the plane its own
admission, its own refusals and what it measured (`http.Http`, `blabber.ServingModels`).

- **Who reads.** Every signed-in person, and nobody else: a browser session, admitted as every route admits its caller
  (the version header where one is sent, exactly one allowed `Host`, at most one allowed `Origin`, one credential;
  "API"). A request without a credential is `unauthorized`; a bearer token that authenticates, configured or issued,
  an agent session's among them, is `forbidden` ("this operation needs a browser session"), as on `join` and on the
  live socket, and one that does not (unknown, of a disabled account, revoked) is `unauthorized`; a token beside a
  session cookie is `unauthorized`. All of that is decided before anything of the readings is read. The request needs
  no `X-Account-Actor`, and the route does not read one. The answer waits for the store, so the caller is checked
  again when the plane has answered, whatever it answered: a session that ended meanwhile is `unauthorized`, whatever
  was read and also where the read failed. An answer renews the session's cookie as every answer does and names the
  account and the session in the request log (`route` `models`); a refusal does neither. Another path or method under
  `/api/models/` is `not-found`, a query string `invalid`, a store that failed or an answer that failed otherwise
  `unavailable` (503 with `Retry-After`), the second with one line `blabber: models plane: …` of fixed text. No read
  is paced (posts alone are): an open view asks the summary every 30 s and a history every minute (1 h), five minutes
  (24 h) or hour (7 d, 30 d).
- **Whose figures.** The whole service's, the same for every reader: the counts of the index include the messages of
  rooms the reader is no member of and direct messages between others, as numbers and nothing else, and every
  signed-in person reads the texts of the manifest (its model, revision, two prefixes and details) as the embedding
  service or the configuration states them. An answer holds no address, credential, account or text of a message or
  of a query (`shared/model-http/README.md`, "What an answer does not hold"); Blabber gives the recorder, the loop
  and the plane no account, room or handle, so none is in a series, a stored value or a line either.
- **What is measured.** With an embedding endpoint (`retrieval.embedding`) a start draws one recorder and one writer id
  before it makes the endpoint's two clients ("The endpoint's two admissions"), and both, the queries' and the
  documents', tell that one recorder the marks of every call, a call the hold refused among them (`model-identity`).
  One loop (`ModelReadingsWriter`), beside retention's sweeper, the worker and the accounts' reload, writes each
  minute what the recorder held and the state of the index, under the adoption of the manifest the start recorded or
  kept ("The identity of the embedding service"); it is started when the server is ready and cancelled with the
  other loops while the pool is open. Its writes and its probe of the index run on the pool's background admission,
  as the worker's units do, and the view's reads on the request admission. Nothing of them is exclusive: each is a
  transaction of its own on one connection of its admission, takes no lock of a chat transaction (the readings' own
  tables, the record of manifests, and the probe's one `SELECT` of the index), and the loop asks for one unit at a
  time. The probe's 5 s is the bound of its one statement once it has a connection; the loop waits 5 s for the probe
  on its own clock and then goes on without waiting for the probe's transaction to unwind, so a late probe can
  still hold a connection while the loop's write takes another. So a request waits for the loop only where they
  share an admission and it is full:
  a pool without background connections (`database.limits.backgroundConnections` 0, or both keys omitted with
  `maxConnections` below 8) has one admission, and with one background connection the worker, retention and the
  live hints' reads wait while the loop holds it. A minute that the store does not take
  waits in memory, at most ten of them (`MaxBacklogMinutes`), and is written in the passes that follow; one beyond
  that is dropped, counted and told (`blabber: model readings: minute dropped …`), and is a gap on the page ("not
  recorded"), never a zero. A server that is told to stop finishes the
  unit of work in hand, then attempts once to write what waits and the minute in progress and waits 5 s
  (`StopDeadline`) for it: that is the wait for the last write, not a bound of the stop. A write that has entered its
  transaction when the wait ends can still commit; what has not begun by then is lost, as is everything a killed
  server held in memory. A restart is another writer. `rebuilding` is never said: what is embedded again after a
  change of manifest is seen in the index's counts. Blabber calls no annotation model.
- **What "of N messages" counts.** The messages the index is to hold: every Chat message (system messages are not
  indexed) whose retention has not ended at the reading (by its expiry, before any sweep, R45) and whose sender's
  account has its messages indexed ("The preference"), in every room, archived ones too, whatever model it was last
  prepared for. A message of an account whose indexing is off is in none of the page's four numbers, so N can be
  below the number of messages the server holds. "Embedded" are those of them published under the profile of the
  bound manifest, as a search by meaning's `pending` reads it; "failed" those returned by a failed attempt and
  waiting for their retry; "waiting" the rest. The loop reads the four numbers each minute by one statement of the
  shared library (`PostgresRetrieval.probe`), which PostgreSQL ends after 5 s: a minute in which it failed or was late
  has no reading of the index, never a zero. The index line is the last reading under the adoption the answering
  server is bound under, where that reading is of the last 60 minutes, and no other: after a start under another
  manifest the page has no index line until that server's loop has written its first reading, at its first minute
  boundary, and keeps beside the earlier model what the index held under it.
- **Without an endpoint** a server records nothing and has no loop; the view says "Not configured: word search only",
  and its answers read nothing. Readings of an earlier time with an endpoint then stay as they are: only a server
  with the embedding block runs the expiry, which keeps minutes from the start of the UTC day two days back and
  hours from the start of the UTC day thirty days back.
- **Where it is kept.** In PostgreSQL, in the shared library's three tables `pony_retrieval_model_*` (its fifth
  migration, which `migrate` applies), under the namespace `blabber`: minutes from the start of the UTC day two days
  back, settled hours from the start of the UTC day thirty days back, and for each adoption the last reading of the
  index under it, which is kept. The loop of a server with the embedding block runs that expiry; nothing is configured
  and no option of the Home Manager module exists for it. **On ClickHouse a server has no Models view**: the readings'
  store for that engine is not built, so there is no recorder, no loop and no route (the path is `not-found`, whoever
  asks), the dashboard offers no entry "Models", and the server says at its start `blabber: models view: not on this
  store`.
- **The dashboard** asks `GET /api/models/v1` once for each signed-in workspace of the page: only `not-found` means
  that the server has no view, and then neither the entry nor the outlet is rendered and a fragment `#models` is
  replaced by `#/rooms`, as any fragment that is no route. Any other outcome offers the entry in the user menu, and
  the view shows its own state; a question that nothing answers is ended after the view's own 15 s for a request
  and is such an outcome (`web/README.md`).

## The live socket

`GET /api/v1/live` (design 7.2) carries hints only: no frame holds message text, a sender, recipients or a kind, and a
client that misses a frame catches up with `history` (by its cursor) and `rooms`. The hub is process-local (one
replica), like the pull signals.

- **Upgrade.** In this order: the version header (as every route); the caller, through the shared `ServiceCallers`
  as every route takes it: its transport (one allowed `Host`, at most one `Origin`, allowed and of the request's
  security class: otherwise `forbidden`), then a bearer token is `forbidden` (403, "this operation needs a browser
  session", the scheme in any case) and is not upgraded, a missing, invalid or two credentials (R50) are upgraded and
  closed at once with 4401 (so a browser can tell "signed out" from "server down"); an authenticated upgrade's 101 renews
  the session's cookie, a signed-out one sets none; exactly one `Origin`, one of `allowedOrigins` (otherwise
  `forbidden`); an HTTP/1.1 upgrade to `websocket` (otherwise `invalid`, 400, "websocket
  upgrade required": ruling R33, the contract has no 426) with one valid `Sec-WebSocket-Key` of version 13
  (otherwise `invalid`, "invalid websocket handshake").
  The request log shows an upgrade with status 101. `POST /api/v1/live` is `not-found`.
- **From the browser.** One unfragmented text frame of at most `live.frameBytes` per `LiveFrame` of kind `ping`: an
  object with exactly the six members, each once; `nonce` 1 to 64 characters without control characters, `clientTs`
  any JSON number whose value as a 64-bit float is finite (`1e-10` and `1764183600000` alike; `1e400` is refused),
  echoed as that float; `serverTs` and `head` null; `room` null or a room id. The room a ping names, or none, is the
  socket's report (see "Presence"); a report that starts or ends is a change of the roster and so a `room` hint to
  the room's members. The socket sees frames as they arrive (the listener joins no fragments): a non-final text
  frame or a continuation is refused with 1009 when it arrives. The listener answers control pings and closes itself.
- **From the server.** `pong` (`nonce` and `clientTs` echoed, `serverTs` the server's time in milliseconds); `room`
  (`room` and its `head`): something was committed in a room the account may read now, the same frame whatever it was
  (a message, room or direct, a roster or topic change, an archive); `rooms`: read `whoami` and `rooms` again.
- **Who is offered a hint.** At each commit the room is offered to the sockets of the room's member accounts, of an
  account that acted as an administrator, and of an account that could read the room at its socket's last read.
  Without an open socket a commit costs nothing; the hints' reads (members, readable rooms) go through the database
  pool's admission for background work, as retention does, not through the requests' admission. A socket keeps what
  it owes as data, never as rendered frames: the rooms pending for it, each with the highest head offered, whether its
  account changed (`LiveHub.accountChanged`), whether `rooms` is due, a due close, and the control frames.
- **One authorisation per hint.** The socket's writer takes one frame at a time, when it is ready for the next: a
  close if one is due (a close or an ended session discards everything else), else a control frame, else `rooms` if
  it is due, else one pending room. Before anything but a close the session is checked. For `rooms` or a room the
  socket reads, with the standing it got, every room the account may read now (a member, or every room for an
  administrator) in one statement of the store, and asks for the standing again: when it changed during the read,
  nothing of the read is used and the take starts over. A pending room outside that set is dropped and makes `rooms`
  due; so does a change of that set or of the administrator role since the socket's last read, also before its first
  read, and a change of the account. A room is sent with its head now. So a hint pending while the account lost the
  room (retention removed its last participant, the administrator was demoted) is not sent, and `rooms` is. Leaving a
  room, being removed from it and its archiving keep the account a member (ruling R32): its hints go on until
  retention removes its last participant in the room.
- **Session.** The standing is the upgrade's credential checked again through the shared `recheck` (the session still
  authenticates the same account, the administrator role read now: `Http.standing`), on every received frame, on every
  heartbeat and before every frame sent but a close; a session that no longer authenticates is closed with 4401.
  `LiveHub.endSession` closes a session's sockets at once, `LiveHub.accountChanged` makes them check now ("Accounts").
- **Heartbeat.** Every 30 s (`LiveTiming.Production`) the server checks the session and sends a control ping with a
  random 8-byte payload; when the previous ping got no pong with its payload, it closes with 1001. The browser's own
  `ping` every 10 s is the client's. The heartbeat stays below Ember's idle timeout (60 s), which ends a connection
  that read nothing for that long.
- **Close codes.** 4401 not signed in, or the session ended; 1000 the peer closed; 1001 heartbeat missed; 1003 a frame
  that is not text; 1007 a text frame that is not a valid ping; 1009 a fragment (a non-final text frame or a
  continuation); 1013 the
  account's or session's sockets at their limit, control frames beyond `live.queuedFrames` or `live.queuedBytes`, or an
  outage of the store or the account system while checking (logged as one line without detail), retry later.
- **Bounds.** Sockets per account and per session; per socket the pending rooms (room ids, at most the rooms there are)
  and the rendered frames not yet written (the control frames and the one frame being written, within
  `live.queuedFrames` and `live.queuedBytes` under any burst of commits). The commits not yet offered are coalesced
  per room. A frame from the browser whose header declares more than `live.frameBytes` is refused by the listener
  (Ember's `maxWebSocketMessageSize`, set from `frameBytes`) as soon as its header is read, before its payload: the
  listener ends the connection without a close frame, and the socket ends as any other.

## Behaviour of the server

- **Order.** Attach, join, detach, leave, post, say and archive lock their room's row; every message (Chat or System)
  takes `last_seq + 1` in the transaction that stores it, so sequence order is commit order. A pull, a read mark and
  the reads lock no room. A pull records itself on its participant's row first, in a statement that also reads the room
  head without locking the room; that row lock fences a concurrent attach and makes a concurrent archive wait for it.
  It then reads, in one statement, the messages up to that head that its row accepts, their recipients and the count. History, roster and the room list are each one statement that also decides
  membership. What commits meanwhile is either all in a read or not.
- **One storage composition.** Everything the server keeps is behind `storage.BlabberStorage`, which `Main` builds
  once: the chat store of requests and the one of background work, the shared account storage with the identities
  chat data retains, the installation of the declared directory with the rule on declared ids, the record of declared
  ids, the index's units of work for the embedding worker, and `migrate`. Its one sentence beyond its members': what
  must change together is one unit of work of the store (a message with its source in the index; a chat unit with its
  judgement of the caller; an account unit with its reading of chat data; an installation with the record of declared
  ids). `PostgresBlabberStorage` is one database for all of it (with `PostgresChatStore`, the only classes that name
  JDBC outside `Main` and `Config`); `MemoryBlabberStorage`, in main code, selected by `storage: memory`, runs
  every unit of its chat store and of its account storage under one lock, as a store with one writer does, so that a
  chat unit reads the account rows and an account unit the chat state without a unit of the other store. What the
  schema refuses of a room, a participant or a message by the row alone (a room out of shape, columns that do not
  match the kind, a time of leaving that does not match the state, an acknowledged sequence below zero, a request id
  on a System message, a recipient named twice), the in-memory store refuses through `storage.RowChecks`, one object
  for every store that has no schema of its own; what takes other rows to decide (uniqueness, the head) each store
  keeps itself. The object is not the whole schema: it does not refuse text that holds U+0000, which PostgreSQL's
  text cannot keep and the service refuses before the store, and a store that uses it adds what its own layout can
  break.
- **The store behind a port.** The service, the routes and the live hub know the chat store as `ChatStore` only
  (`server/src/main/scala/blabber/storage/ChatStore.scala`), whose sentences name guarantees and no mechanism: a unit of
  work that may write (`transaction`), one that only reads (`read`, over a view without a write: history, the roster,
  the room list, the live hints' reads, a search page and the reads of a retention pass and of the projection at start
  run in it); exclusion as its effect (of two units that take one room, or name one participant, one takes effect
  after the other); acknowledgements (a pull's, a read mark, a person's report), each a write of its own unit that
  every later unit reads; `expire`, which a store may answer in parts. A pull is an operation of the port of its own
  (`pull`), not a unit of work whose work the store cannot see: its rule (whose pull it is, the judgement of the
  caller before anything is decided, what is acknowledged, what is delivered) is written once (`PullRule`,
  `Acknowledgement`) and every store calls it. The port lets a store read the answer in one state and write the
  acknowledgement in a later one, together with those of other pulls; a pull answers only when its acknowledgement is
  recorded, so every later unit reads it. Such a store writes what the answer's state decided, the smaller of the
  cursor and the answer's head, and never the cursor: a message stored between the two states is neither returned
  nor passed, and is not acknowledged either. A pull and a unit that writes its participant otherwise than by an
  acknowledgement (an attach of its session, also one that changes nothing; a detach, an archive, the absence sweep,
  retention's deletion) take effect one after the other: where such a unit can have fallen between the two states,
  the store decides the pull again where it writes, its caller judged again (`PullRule.Decided.written`, which is
  told what the store knows of the participant since the answer, `PullRule.Since`). A unit that only names a
  participant and writes nothing of it is ordered with a pull by PostgreSQL's row lock, and the port does not ask it
  of a store that orders its units where it writes; no unit of the service relies on it.
  PostgreSQL and the in-memory store run a pull as one unit of work.
  PostgreSQL keeps each sentence by the transactions, row locks and statements of "Order" above, unchanged. A store's
  own failures have four classes
  (`ponygirls.storage.StorageFailureClass`), none of which PostgreSQL raises:

  | Class | What is left of the unit | A route | Retention | A person's report, the live hints' reads |
  |---|---|---|---|---|
  | `conflict-with-writer` | nothing | `503 unavailable`, `Retry-After: 1`, "the store was written by another process first; retry"; no failure line; a refused post is not counted by the limiter | the unit is made again at once, at most 3 times; then the room is left to the next pass (`sweep left rooms=N code=…`) | made again at once, at most 3 times; a report still refused is dropped and the socket stays open (the next ping reports again); a read still refused closes the socket with 1013 |
  | `unit-too-long`, `unit-too-large` | nothing | an outage's `503` (`Retry-After: 5`) and `blabber failure route=… error=<code>`; a refused post is not counted | the room is left to the next pass, the others are swept | the socket closes with 1013, `blabber live failure step=… error=<code>` |
  | `outcome-unknown`, and every failure without a class | the whole unit or nothing | an outage's `503` and the failure line; a post stays counted once, and the same request id sent again is stored or replayed | the pass ends (`sweep failed error=…`); the next pass goes on | as above |

  No request changes more than its own bounds (an archive ends at most `participantsPerRoom` participants, a post
  writes one message and its recipients), so only retention can exceed a store's bound on a unit, and `expire` then
  proceeds in parts. At start the projection makes a unit again that the store refused for another writer, at most 3
  times; a store that goes on refusing, and any other failure of the store, ends the process with one line naming the
  stage and the code. An acknowledgement that the unit makes without naming its participant first (the end of a
  person's report) can use a head of the room that is older than the participant it writes, never a higher one.
- **Signals and the commit listener.** After a commit that stored a message or ended a participant the room's waiting
  pulls are woken (process-local, one replica). After every commit that changed a room (a message, the roster, a
  presence report, the topic, an archive) the service tells its `CommitListener` the room and its head, through which
  the live hints learn of commits (`http.LiveCommits`). Nothing depends on either: a client catches up from PostgreSQL by its
  cursor. A write is not cancelable from its admission to the database until its commit has been announced.
- **Limits** per participant are in memory: `postsPerMinute` in any minute, no identical body within
  `duplicateWindowMs`, for `post` and `say` alike. They start empty after a restart. The limiter counts at most 16384
  participants with a post inside their windows; a further participant's post is `rate-limited` until one of those
  windows has passed. A count changes only on a known outcome: a post that certainly was not stored is refunded; a
  post whose commit failed stays counted and its retry is admitted on that count; a detach, leave or archive drops what
  was counted for the participants it ended once it is known to be committed.
- **Retention and absence.** Every `retention.sweepIntervalMs` the sweeper, room by room under the room's lock, marks as
  left the active participants whose absence is longer than the room's retention, measured from the later of the last
  sight and the participant's latest attach or join (`active_since`), also one made while it was already active (ruling
  R22): a person never seen counts from its last join, and a person who joins again while joined is kept for another
  retention from that join, deletes the messages older than the retention and the participants that left before it. A message that
  outlives its sender or a recipient keeps their owner, handle and agent description. Rooms are kept, archived or not.
- **Moderation** (an administrator detaching another account's participant, archive, unarchive, also an archive call
  that found the room as requested) is logged after the commit as one line with the administrator's account id, the
  room and the target handle, nothing else.
- **Disconnects.** A pull ends when its client closes the connection: the listener's sockets are wrapped so that a
  pull can read ahead on its connection, and the end of input cancels it (logged with status 499). What a client sends
  meanwhile is kept (at most 256 KiB) and handed to Ember unchanged. The wrapper (`http/Connections.scala`) is a
  `java.lang.reflect.Proxy` of `fs2.io.net.Network` and one of `fs2.io.net.ServerSocket`; both are registered for
  native image in `server/src/main/resources/META-INF/native-image/blabber/blabber-server/reachability-metadata.json`
  (without them `serve` fails at bind with `MissingReflectionRegistrationError`). A WebSocket upgrade passes through the
  same wrapper: the live socket's connection is one the listener watches, and a pull on another connection still
  notices its client's departure (`LiveSuite`). Under the JVM's tracing agent (`native-image-agent`) the live socket's
  suite reflects on nothing more than `EmberSuite` does but one array type, `org.http4s.websocket.WebSocketFrame[]`
  (a `ClassTag` array of the listener's frame decoder), registered in the same file; no further proxy. The check
  `blabber-native` shows, on the native executable, that a disconnect reaches the pull's handler (an early 499) and that
  no pull of that session reads or logs afterwards, and that a bearer caller's upgrade is refused before it; that a cancelled pull releases its waiter is shown by the JVM suites
  (`PullContract`, "a cancelled pull leaves no subscriber, no timer and no open transaction behind"; `EmberSuite`, "a
  client that disconnects from a long poll leaves no waiter behind, without the pull's time passing").
- **The request log**: one JSON line per request (route, status, duration, and the account id and credential id of a
  request that succeeded); never a credential, a message body or exception text.

## The storage on MongoDB

Set `storage` and add a `mongodb` section alongside the other configuration keys; the PostgreSQL `database`
section is not required. For example:

```json
"storage": "mongodb",
"mongodb": {
  "uri": "mongodb://mongo.example:27017/?replicaSet=blabber",
  "database": "blabber",
  "login": {"user": "blabber", "source": "admin", "passwordFile": "/var/lib/blabber/credentials/mongo-password"},
  "startWaitMs": 120000
}
```

Use a replica set (one member is enough) and a database dedicated to Blabber. The MongoDB runtime validates the URI:
name the database separately and supply the username and password file in `login`, not as URI user info. The runtime
controls connection timeouts and the maximum pool size.
`login` is optional for deployments without access control; its password must be in a regular file (not a symlink) at an absolute path.
`startWaitMs` is optional (1 000–3 600 000, default 120 000). `check-config` checks the same configuration as `serve`
without connecting. `migrate` and `serve` lay out the selected database and refuse an unknown layout.

The chat data, account standing, declared-id records and the search index share one transaction whenever an
operation uses them together. A pull reads its window and records its acknowledgement atomically. Messages retain
the sender and recipients as posted; retention removes each expired message together with its index source and
releases names no remaining chat or account data retains. An embedding profile enables the shared MongoDB retrieval
adapter's semantic and hybrid search; there is no Models view on this store.

The runtime queues writers per process and fences commits across processes. Only one serving process should use a
database. Requests, retention and indexing share admissions; retention purges at most one message and its source
per transaction to bound its work. Transactions can be refused for conflicts, size or time limits, and a lost commit
answer can leave the outcome unknown. See [MongoDB runtime](../shared/mongodb-runtime/README.md) for the bounds and
guarantees. Selection alone does not move data; use `migrate-store` as described above.

Run the MongoDB JVM lane on an owned replica set with `nix develop .#chronicle --command bash blabber/scripts/test-mongodb.sh`,
or `nix build .#checks.x86_64-linux.blabber-mongodb-jvm`. `blabber/scripts/test.sh` runs the three JVM lanes in sequence.

## The storage on ClickHouse

`blabber.storage.clickhouse` is Blabber's storage on the ClickHouse storage engine (`shared/clickhouse-runtime`), behind
the same ports as the PostgreSQL one (`blabber.storage.BlabberStorage`). The server's configuration selects it
("Selecting it"), and `Main` is the one place that names it. **It is not for production** ("What is not there yet").
It is verified through the ports' contract suites and a suite that starts `Main` on it (the check
`blabber-clickhouse-jvm`, "Tests" below). The storage's first slice made it correct; the second is search at a
chat's size ("Search at a chat's size" below); the third is the pull in two parts, its acknowledgements written
together in steps, with the storage's admissions ("The pull, in steps, and the admissions" below); the reads in few
statements are to come. The design is `docs/drafts/20261202-0055-blabber-clickhouse-design.md`.

A store that was laid out before the engine's `control` had the server's check of the head is refused at the
start (`store-layout`), and no upgrade is built: an operator of a test store has an administrator of the server
drop the store's tables and starts the server again, whose start lays the store out; nothing of the old store is
carried over (`shared/clickhouse-runtime/README.md`, "The tables it starts on").

### Selecting it

```json
"storage": "clickhouse",
"clickhouse": {"url": "http://127.0.0.1:8123", "database": "blabber", "user": "blabber",
               "passwordFile": "/var/lib/blabber/credentials/clickhouse-password", "startWaitMs": 120000}
```

beside the other keys of the configuration, where a PostgreSQL deployment has `"database": {…}` and no `storage`
(or `"storage": "postgresql"`).

- `url`: the HTTP interface of the server, `http` or `https`, a host and optionally a port, nothing else.
  `database`: a name of letters, digits and `_`, not beginning with a digit, at most 64. `user`: at most 128 characters, no control character and
  nothing beyond U+00FF, since it travels as an HTTP header. `passwordFile`: optional (a user without a password), an
  absolute path, read for every statement; a password that cannot be the value of an HTTP header is refused when it
  is read, as an unreadable file is, and no line or failure holds it. `startWaitMs`: optional, 1 000 to 3 600 000,
  120 000 without the key, as `database.limits.startWaitMs`. Nothing else: a member the section does not have is
  refused, so that a misspelt `passwordFile` is not a server asked without its password. These are the engine's own
  rules for an endpoint (`ponygirls.clickhouse.Endpoint`) and Haystack's members; what differs from Haystack is
  Blabber's own: a refusal names the member (`invalid configuration: clickhouse.url`, `clickhouse.(unknown member)`,
  `storage`), and a path is absolute, with no `$CREDENTIALS_DIRECTORY/` to expand.
- A section that is present is validated whichever store is selected, so one file can hold both. `serve` and
  `migrate` use the selected one only. An unknown `storage`, `"clickhouse"` without its section, PostgreSQL without
  `database` and a section with a member missing or malformed are configuration faults (`stage=config code=config`),
  at `check-config` too, which reaches no store.
- `database.limits.*` is the PostgreSQL pool's and means nothing on ClickHouse. The engine's bounds are not
  configured: they are its production values (`EngineConfig.production`: 20 s a statement, 60 s a unit, one unit
  that may write at a time, 30 s in either queue) but for its two admissions, which the storage derives from
  `maxConnections` (`StoreAdmissions.production`: 32 units that only read at once and as many waiting as there are
  connections; as many units that may write waiting, and 16 more), with its own two beside them (the pulls it
  holds; the background's reads): "The pull, in steps, and the admissions" below. A unit beyond an admission is
  answered `503` (`admission-full` carries no class).
- **`limits.bodyBytes` and the store's record of it.** The store records with its layout the largest
  `limits.bodyBytes` a `migrate` was given, and counts a page of messages from the larger of that record and the
  configured limit ("What the storage is"). Raising the limit takes effect at the next start: the start's own
  `migrate` stage, which `serve` runs before it serves as the command `migrate` does (`Main.run`), raises the record,
  and bodies of the larger size are stored from then on. **Lowering it later bounds what is stored and does not make
  the store's pages larger again**: the record is never lowered. What that costs is rows a page, by the weight of the
  heaviest row in an answer (`MessageWeight`): 233 126 bytes at a limit of 8 KiB, where a page is 256 rows, and
  7 515 817 at 1 MiB, where it is 8. A store that was once migrated with 1 MiB reads its messages 8 a statement for
  good, also for bodies of a few bytes: a history of 100 messages is 13 ranges where it was one (counted from the
  page, not measured). `ClickHouseMainSuite` holds both starts through `Main`: a start under 1 MiB on a store laid
  out under 8 192 raises the record and stores ten bodies of 1 MiB, more than one answer of the store holds; a start
  under 8 192 again leaves the record, and a history, a pull and the room list answer them. Of these the start
  itself (its projection), the history and the pull depend on the record. The room list of that case does not: it
  is asked by an account that has agent sessions and no person in the room, reads the newest message and makes no
  unread count; the unread count's page is held against the storage (`ClickHouseStorageSuite`). With the page
  counted from the configured limit alone, that third start ends `stage=projection code=store-unavailable` before
  its ready line (a kept run of the storage's own mutation).
  **`check-config` does not read the store and accepts a larger limit without a word; the first `migrate` or `serve`
  with it raises the record, which cannot be taken back** (a page of 256 rows becomes 8 at 1 MiB). And no command of
  `Main` shows the storage's refusal "migrate it first", because `serve` migrates before it serves.
- **What a deployment provides.** One self-hosted, non-replicated ClickHouse server reachable at its HTTP interface,
  a user that may create tables and read and write in the database, and **the database itself**: the engine makes
  tables, never a database, and a start against a server without it ends at once (`code=clickhouse-81`). **One
  `serve` for a database, on either store** (owner decision Q293): `check-config` at any time and `migrate` beside it
  are allowed; nothing in the store refuses a second `serve`, which would lose units to the first
  (`conflict-with-writer`) and wake none of its pulls or sockets.
- **By hand only.** The Home Manager module has no option for it and the native executable is not checked on it (the
  module and the native lanes are another slice, S2-B6); no tool carries a PostgreSQL store over (S2-BM), and there
  is no production store of Blabber to carry (owner decision Q311).

**A start** has the stages it has on PostgreSQL, each with the same meaning, and prints the same lines; the codes
are this store's. `Main`'s `StartFailure.Known` takes the engine's names from `ClickHouseStart.known`.

| Stage | On ClickHouse | Ends a start with |
|---|---|---|
| `config`, `web-root` | as for PostgreSQL | `code=config` |
| `database-wait` | `ClickHouseWait` (`shared/clickhouse-runtime`): `SELECT 1` in the database, as the user, until the server answers or `startWaitMs` has passed, an attempt each second. Reports `blabber database-wait code=<code>` once and `blabber database-wait ready seconds=<n>` after a wait | at the bound `blabber failure stage=database-wait code=clickhouse-unreachable error=ClickHouseWaitFailure message="database-wait-timeout"` (the code is what the last attempt met). At once, `message="database-unavailable"`, for what waiting does not change: `clickhouse-194` a password the server refuses, `clickhouse-81` no such database (both held by `ClickHouseMainSuite`), `clickhouse-516` a user the server does not know (the engine's README). At once too, `code=credential-file error=RuntimeFailure`: the password file cannot be read |
| `database` | the process's one engine is made (`ClickHouseEngine.resource` of `EngineConfig.production(endpoint)` with the storage's admissions, `StoreAdmissions.production(maxConnections)`); it sends nothing before its first statement | |
| `migrate` | the engine's tables and the staged tables of the index, then one unit: the layout of the chat kinds (its number, the size of a bucket, 1 024, and the store's record of the largest `limits.bodyBytes`, raised where this configuration's is larger), the layout of the account kinds, the index's. A second `migrate` writes nothing | `blabber failure stage=migrate code=config error=ConfigFault message="unknown database migration"` for chat rows of another layout, `… message="the account rows are of another layout"` and `… message="the index is of another layout"` for those two (all three held by `ClickHouseMainSuite`); `store-unavailable`, `conflict-with-writer` (another process migrated at the same moment: start again) |
| `manifest` (only with an embedding endpoint) | the adoption made last is read from the rows `retrieval.manifest` in a unit that only reads; the embedding service is asked with no unit open. Then `migrate` once more, for the storage with the manifest's profile: the staged table of the vectors of its dimension, and a unit that finds the store laid out and writes the adoption as its one row, or nothing where the manifest is kept or unverified | `blabber failure stage=manifest code=model-identity-unknown error=RetrievalError message="the embedding service did not report its manifest (<code>) and none is saved"` (held through `Main` by `PostgresMainSuite` and `ClickHouseMainSuite`), `code=conflict` where the record changed while the service was asked, and `code=config`, as on PostgreSQL; the engine's codes; in the second `migrate`, `conflict-with-writer` where another process committed first (start again) |
| `accounts` | the installation of the declared directory with the record of declared ids, one unit | the engine's codes; a refused declaration as on PostgreSQL |
| `projection` | `reproject`: every retained message through the index, before the server binds (the cost is below) | the engine's codes |
| `wiring`, `bind` | as for PostgreSQL | |
| `serve` | as for PostgreSQL, and the process ends by itself when the engine raises its fault (`ClickHouseEngine.faulted`: its log contradicts itself, or it cannot tell what became of a unit whose block it sent), after which every unit fails | `blabber failure stage=serve code=store-fault error=ClickHouseFailure message="store-fault"`, exit 1; the supervisor starts the service again |

So `blabber failure stage=database-wait code=clickhouse-unreachable error=ClickHouseWaitFailure
message="database-wait-timeout"` is this store's `… code=jdbc-08001 error=JdbcFailure message="database-wait-timeout"`.

An earlier index layout or a missing or incompatible lexical rule binding in a nonempty index is refused;
`migrate` does not convert it. Rebuild the index from authoritative projections.

No line carries the URL, a name, a password or a text of the server. Account rows and an index of another layout are
refused by the shared adapters with failures of their own (`AccountFailure`, `RetrievalError`), which this start
names on the ClickHouse branch alone, as Haystack's start names them `code=config`; before, they ended
`code=internal … message="unexpected failure"`. Every other failure of the account library or of the index at a
start still ends so, on either store: naming those changes a line of PostgreSQL's start, which is the owner's.

**While the ClickHouse server is away, and after it is back** (each sentence held by `ClickHouseMainSuite`, which
kills and starts the suites' server under a serving process, unless it says otherwise):

- A request that needs a credential is answered `503` `unavailable` (the case: a history and a post of a configured
  token), and the request log says `blabber failure route=<route> error=ClickHouseFailure`. The answer carries
  `Retry-After: 5`, the account protocol's wait (read in `Http.scala` and seen in the diagnosis, not asserted).
  Read from `Http.dispatch`, not shown: `GET /api/v1/health` and `GET /api/versions` reach neither the accounts nor
  the store and answer as always, so **`health` does not tell that the store is away**; and a refusal that precedes
  the credential (a version mismatch, an unknown operation) is not `503` either.
- The next reload of the accounts (every `authReloadMs`) meets the store away and is published as refused: the
  server says once `blabber: accounts: configuration reload refused: ClickHouseFailure`, however many reloads
  follow, and until a reload succeeds every account decision fails closed, so requests that need a credential stay
  `503`.
- **The process needs no restart.** Once the server answers again the next reload is applied (`blabber: accounts:
  configuration reload applied`, once) and the same process serves again: a history holds what was stored before.
- **The first write after the server's return is answered `503` once more and writes nothing** (the engine's writer
  was registered with the server that died, and registers again); the same request sent again is stored, under the
  next sequence and not as a replay. The case shows it for a post. A pull's acknowledgement is written by a step,
  a unit that may write, so a step can be that first write, and then every pull it took is answered `503` once
  (read from the code, not shown).
- **A connection does not survive an answer that came before the request's body was read.** While the reload is
  refused a request is answered before its body arrives, and the listener then closes the connection although the
  answer says `Connection: keep-alive`: a client that sends its next request on it at once meets a closed
  connection and has to connect again. Seen with a raw socket that sends its headers first
  (`followup-1/a4-diagnosis-split.log` in the slice's evidence); no case asserts it, and the suite's requests travel
  on connections of their own from the kill on. Where the body arrives with the headers the connection stays open.
  Nothing of this is the store's: by the listener's rule for an unread body it would hold for every refusal at
  admission, on PostgreSQL too (inferred, not run).
- What the engine's own fault does is the row `serve` above: that process ends, by itself.

### Collection

With `storage: clickhouse`, the serving writer runs one collection pass ten minutes after it starts serving and ten
minutes after each pass ends. Ten minutes is the normal slot horizon: eligible versions wait at most one more
interval if passes keep up, without running a mutation for every write. The pass removes superseded versions, old
tombstones and headers in `control`, and old stages that no remaining row names from `retrieval_chunks_v3`,
`retrieval_parked_v3` and every `retrieval_vectors_<dimensions>` table in the database, including old dimensions.
The staging horizon is one hour; its safety margin makes stages eligible after two hours at the production bounds.
Stages from engines that predate timestamped stage IDs are not collected. A pass does not erase live rows,
logical history the application still keeps, backups or detached parts. Mutations rewrite whole parts; allow
disk space for another copy of the largest affected part.

The floor's unit joins the normal background writer queue. Passes do not overlap in the process. A stopping service
waits for the pass in progress before closing the engine. The ten-minute cutoff is per mutation wait, not per pass;
a running pass can outlast an operator's stop timeout. A completed pass logs `Collected.line`: floors, conflict
and removal counts, timings, `unfinished` tables and `ended` mutations. On `floorConflicts` the engine can finish at
the recorded floor without moving it. An unfinished or ended mutation stops that table's work for this pass; the
other tables continue. A failing statement stops the pass and logs a sanitized failure class, as does the first
pass refused `store-unavailable` after a ClickHouse restart. All of these wait for the next scheduled pass; there
is no service-level retry loop. A fatal store fault still stops the service as before.

`blabber-server collect-store CONFIG.json` runs one pass on an already migrated ClickHouse store, without serving,
and prints the same report to stdout (including partial results for `unfinished` or `ended`); errors go to stderr
with a nonzero exit. Beside a writing process it may remove at the recorded floor without moving it. The serving
writer's schedule is what normally advances the floor. Use one writer and stop older binaries before upgrading to
layout 4; do not start an older binary on an upgraded store.

The pass needs `ALTER DELETE` on `control` and every staged table (or on the service database) and `SELECT ON
system.mutations`. The managed ClickHouse provider deliberately grants neither: mutation rights there would let
one tenant read other tenants' rows during a delete. On that provider, or any other user missing a grant, the
schedule and command name each missing privilege as `collection-not-permitted`; deleted data stays until the
missing privileges are granted. The service keeps serving and checks again at the normal interval. Do not grant
mutation rights to a tenant on a shared provider server; use an isolated server where the service can hold them.
See [the engine's collection rules](../shared/clickhouse-runtime/README.md#collection).

**What is not there yet: not for production.**

- **Collection cannot run on the managed provider**: the necessary privileges are deliberately withheld (see
  "Collection"). Without them, rewritten rows accumulate and expired data stays in ClickHouse.
- **The keys of one ClickHouse server are not isolated from each other** (`nix/clickhouse/README.md`): a database of
  Blabber on a server that other services share is readable by whoever holds another key of that server, and a cold
  copy of that server's state can retain messages past their retention independently of collection.
- **The reads are as the storage's first slice left them.** The room list and the members' read are a statement a
  room, a search page reads each of its hits, and a person's report is a unit in the queue of units that write at
  every ping of a tab, written or not (S2-B4). The pull in two parts and the admissions are built ("The pull, in
  steps, and the admissions" below), with what they leave: posts fill the one queue alone at about nine a second,
  a step that decides its pulls again reads each caller's standing by itself, and a burst of a thousand attaches
  is answered within the queue's 30 s for three in four. Search at a chat's size is built ("Search at a chat's size" below: a start that costs what changed, the
  scope hint, a retention part of 256 messages, semantic and hybrid search in a suite), with what it leaves: a
  start is two units a room and a staged `INSERT` for each message it projects, and a member of 512 rooms waits six
  seconds for a search.
- **A step of the pulls is not bounded in what it spends on the pulls it decides again.** A step takes 127 pulls at
  the most, and each of them that is decided again reads a range of messages that costs what a page weighs, up to
  one answer of the engine. Over heavy pages (bodies near `limits.bodyBytes`; the messages of a room of many
  sessions, which carry an outlook for each) such a step can outlast the 30 s that a unit which may write waits for
  its turn, and those units are answered `admission-timeout`; and the 60 s that a unit may last, and then the step
  fails `unit-too-long` with every pull it took (nothing of them exists, and made again they read outside the
  queue). The worst step was measured at the lightest rows only ("The pull, in steps, and the admissions" below,
  "The worst step"). A bound on what a step spends on the pulls it decides again, with the measurement of a step
  over heavy pages, belongs to the slice that sizes this store under load (S2-B4), and is binding before this
  store is called fit for production.
- **With an embedding endpoint, retention stops in configurations of many accepted batches a message.** A part of
  256 messages reads its publications in one answer, which names a stage for each batch of `retrieval.batchSize`
  chunks the worker accepted: from about 6 700 batches a message on (chunks a message over `batchSize`) that
  answer is beyond what the engine's client accepts, the room's part fails without a class at every pass, and the
  pass ends there for every later room. Counted, not run at that size: `limits.bodyBytes` of 1 MiB with
  `retrieval.maxChunkBytes` 128 and `batchSize` 1 (8 192 a message), or any source near the 100 000 chunks a
  configuration admits at a batch of one. The same end where `batchSize` is about 915 or more and messages fill
  such batches: a thousand rows of accepted vectors are one answer too large, whatever the part. Between about
  1 482 and 6 700 batches a message a part is refused with a class and the storage halves it. What ends it is the
  shared adapter's reads by weight ("Retention's part" below), binding before production.
- **No Models view.** The store for the models' readings is not built on this engine: a server here records nothing
  of its embedding calls, the dashboard offers no entry "Models", `/api/models/v1` is `not-found`, and the server
  says so at its start ("The Models view").
- **The module and native runtime validation** are other slices ("By hand only" above). The Scala lane shows `Main`
  and the PostgreSQL transfer on this store in a JVM; it does not exercise the native image on ClickHouse.

**Measured at a start, and what the accounts' reload costs** (the server as `Main` runs it in a JVM, from a
configuration that selects ClickHouse, on a server of the suites' build on this host, 128 cores, shared; the 1-minute
load is given with each figure; each start once or twice, the stages timed inside the process).

| Stage | A database that holds nothing (load 61 to 113) | A store with 2 000 messages in 4 rooms, nothing to project (load 95 to 104) |
|---|---|---|
| the JVM before the first stage | 0.7 to 0.9 s | 0.9 s |
| `config`, `web-root` | 0.3 to 0.4 s, 7 ms | 0.4 s, 8 ms |
| `database-wait` | 0.24 to 0.32 s | 0.30 s |
| `database` | 0.05 to 0.08 s | 0.07 s |
| `migrate` | 0.19 to 0.25 s where it lays the store out, 0.11 to 0.12 s where it finds it laid out | 0.18 to 0.20 s |
| `accounts` | 0.25 to 0.34 s (the first installation on a store; a later one was measured on the store with messages only) | 0.15 s |
| `wiring` before the projection | 0.4 to 0.5 s | 0.6 to 0.7 s |
| `projection` | 0.07 to 0.10 s | **24.5 and 25.8 s: 12 to 13 ms a message** |
| `bind` to `ready` | 0.4 to 0.5 s | 0.4 to 0.5 s |
| **`ready`, from the start of the process** | **3.0 to 3.9 s** | **28.1 and 29.3 s** |

- **A start costs what the store holds, at every start.** When this table was taken the projection asked the index
  for each retained message whether it was projected (the index's `put`, a point read where nothing changed): by its
  figure 100 000 messages were about 20 minutes before the server binds, on every start. Since the search slice a
  start asks the index a batch at a time and writes what changed alone: 149 s for 100 000 messages in 1 024 rooms
  where nothing changed, most of it the two units a room ("Search at a chat's size" below). The table's `projection`
  row is of the earlier code and was not taken again.
  The same 2 000 messages were stored through `POST /api/v1/post` one after another in 260 s: 130 ms a post, 7.7 a
  second (load 62 to 92).
- **The accounts' reload** (every `authReloadMs`; the design's Q-B6) is a unit in the queue of the units that write,
  also when the configuration is unchanged and it writes nothing. Timed around the whole reload, of which reading
  the configuration and its credential files is 1.5 to 3.7 ms: 43.5 to 46.3 ms at the median on an idle server (28
  and 38 reloads; the least 35 ms, the most 70 ms; the same on a store without messages and with 2 000; load 62 to
  95). At the example's `authReloadMs` of 1 000 that is **4.2 to 4.4 % of the writers' queue** (the design had
  estimated 3 %); at the least value the configuration admits, 100 ms, it would be 30 %. Beside posts that follow
  one another a reload takes 100 ms at the median (235 reloads), because it waits behind the post in the queue.
  Nothing was changed: the period and its default are as on PostgreSQL.
- **A search of a member of 512 rooms**, the most a search covers (`SearchService.MaxRooms`): the shared index
  measured about two seconds for it at 100 000 sources in 1 024 rooms, with and without the scope hint (2 008 and
  2 115 ms, lexical, without an embedding profile and without account control, load 22 to 64:
  `shared/retrieval-clickhouse/README.md`, "An index with a source for each message of a chat"), against 76 to
  161 ms for a member of 3 rooms. **Measured since through the service on Blabber's index, which is
  account-controlled: 6.05 s with the hint and 6.22 s without, of which the index's statement is 5.2 and 5.5 s**
  (100 000 messages in 1 024 rooms, load 32 to 40; "Search at a chat's size" below, where a member of 3 rooms is
  0.57 s). A search has no deadline of its own in the server: what bounds it is the store's bound of a statement and
  of a unit, 20 s and 60 s on this store (`database.limits.statementTimeoutMs` on PostgreSQL, 30 s in the example),
  and a page is read at most three times (`SearchService.Attempts`). The sentence that **the bound of 512 rooms and
  those deadlines stand as they are on this store at that size** was written at two seconds; at six the statement
  and the unit of one read of a page are still within both bounds, and neither was changed. Whether six seconds for
  such a search is to stand is not decided here. What is not known is the same search with an embedding profile, and
  at more sources than 100 000.

### What the storage is

**One engine, three adapters.** The chat rows (kinds `blabber.*`), the shared account adapter (`account.*`) and the
shared retrieval adapter (`retrieval.*`, with its staged tables; among them `retrieval.manifest`, the record of the
embedding manifests the index was built with, which is none of the index's own kinds and which a start reads and
writes in units of its own, "Search") share one database's `control` table. A unit of work
of the chat store is a unit of the engine: what it writes is one block of the log or nothing, and every read of a
unit is of one state. A chat unit judges its caller from the account rows through its own view and puts its
message's source through the index in the same unit; an account unit reads the identities chat data has named
through its own view; an installation of the declared directory reads and writes the record of declared ids in the
installing unit.

| Kind | Key | Holds |
|---|---|---|
| `blabber.layout` | `version` | the layout's number (4; 3 before collection), the size of a bucket of messages and the largest `limits.bodyBytes` the store was migrated with |
| `blabber.room`, `blabber.head` | the room | the room; its head alone, because every post rewrites it |
| `blabber.counter` | `participant` | the next participant id |
| `blabber.participant`, `blabber.seen` | room, owner, and the session key or `human` | a participant's description, with a count of its writes that are no acknowledgement; what acknowledgements write of it, alone and without a body, because every pull rewrites it |
| `blabber.participant-id`, `blabber.member` | the id; owner and room | the participant's key; how many participants of the owner the room has (who may read a room is one point read) |
| `blabber.message` | room, bucket, sequence | the message with its recipients, request id and outlooks; typed columns for the actor, the kind, the sender, the body's bytes, the creation time and the recipients |
| `blabber.request`, `blabber.due` | sender id and request id; room, creation time, sequence | where a post is; what retention deletes first |
| `blabber.identity` | the SHA-256 of an account id | chat data has named the account |
| `blabber.declared-id` | the id | the record of declared ids |
| `blabber.import` | `migration` | the source identity and content digest, progress and completion marker for `migrate-store` |

A transfer records the maximum supported message size (1 MiB) in the ClickHouse layout, regardless of the
current request limit, so imported messages admitted under an earlier, higher PostgreSQL limit remain readable.

The store's own values (`StoreShape`): a bucket of 1 024 sequences (written with the layout by `migrate` and read from
it by every process: a store keeps the bucket it was laid out with), pages of at most 256 participants and 256
messages a statement (fewer messages where the store may hold heavy rows: eight where it took bodies of 1 MiB; the
next paragraph), and a part of 256 messages a call for retention ("Search at a chat's size" below, with the
measurement the value was chosen by). A shape also holds the two values a page of messages is counted from: the
largest answer the engine accepts, and `limits.bodyBytes`.

**A page of messages is as many of the heaviest rows the store may hold as one answer of the engine holds.** The
engine's client takes answers of 64 MiB, and a range whose answer is larger is a read that failed, the same way at
every attempt: the pull of a session behind those messages, the room list of everyone with a mark below them, a
history, the projection at start. So a range of messages asks for a page at the most (`StoreShape.page`): the answer
bound over what the heaviest row weighs in an answer (`MessageWeight`), counted on that row as the codec writes it.
That is **seven bytes for each byte of the body** (a control character is six characters of the row's JSON document,
`\u0001`, and the answer, in which the document is one JSON string, doubles its backslash), 215 for each recipient,
116 for the outlook of each other active participant, and about 2 080 for the rest of a row whose every text is the
longest the service admits. The recipients and the outlooks are counted at the most a configuration admits (256, and
1 023 beside the sender), whatever the configuration says; the body is counted at the larger of `limits.bodyBytes`
and the store's record of it. That is 233 126 bytes a row at the example's limit of a body, where a page is 256 rows,
and 7 515 817 at bodies of 1 MiB, where it is 8. The page's first form divided by six bytes for a byte of a body and
counted nothing else; its ten rows of such bodies were 70 MiB.

- **The store records the largest `limits.bodyBytes` it was migrated with**, in its layout row beside the bucket, and
  a page is counted from the larger of that record and the configured limit. A store that was served with bodies of
  1 MiB holds heavy rows; when the limit is lowered, the next start goes on reading them in pages of 8, where the
  lowered limit alone would count a larger page (105 rows at 64 KiB) and every read of those rows would fail.
  `migrate` raises the record where the configuration's limit is larger, in its unit, and writes nothing where it is
  not; nothing lowers it, and no start is refused for a limit that was lowered. A `migrate` beside a serving process
  may raise the record under it; the serving process keeps the page it counted, which stays sufficient because it
  stores no body above its own limit and one process serves a database (owner decision Q293). A process whose limit is above the
  record and which has not migrated is refused where it first needs the layout (`the store's record of
  limits.bodyBytes is N, below this configuration's: migrate it first`), as a process on a store without a layout
  is. The two other limits are not recorded: they are not counted from the configuration.
- A limit of a body whose heaviest message one answer cannot hold by itself is refused where the shape is built, with
  that weight and the engine's bound (`ConfigFault`: `limits.bodyBytes: a message it admits weighs up to N bytes in an
  answer of the store, and the store's engine takes answers of M bytes`), and not by the first read of such a
  message. Where it is the store's record that one answer cannot hold (an engine whose answer bound was lowered below
  what the store has taken), `migrate` and a process's first unit that needs the layout are refused the same way, and
  the fault names the record (`the store's record of limits.bodyBytes, R: a message it has admitted weighs up to
  …`). Neither happens on production's engine: its answer holds the heaviest message a configuration admits eight
  times.
- Every range of messages is made in one place of the adapter (`ClickHouseChatReads.page`: a pull's messages, the
  room list's unread counts and newest message, a history, the projection's read of a room), which refuses a reader
  that asks for more than a page. A message that is read by its key is a point read, or one of several reads in a
  call that the engine bounds by what its rows measure and that is made key by key beyond that.
- A page of participants is far within an answer by the same count: a participant's row weighs 2 853 bytes at the
  most and the row of its acknowledged state 372, so 256 of each are 0.8 MiB.
- **Found and not changed: a connection after an answer that came before the request's body.** The service's
  listener (Ember, as `Main` builds it) answers a request that is refused at its admission before the body is read:
  `503` while a reload of the accounts is refused. The answer says `Connection: keep-alive`, and the listener then
  closes the connection, so that the client's next request on it gets no answer and has to be sent on a new
  connection (where the body arrived with the headers the connection stays open). Seen on ClickHouse with a raw
  socket ("Selecting it"); it is of the routes and the listener, the same code on both stores, and not the store's
  selection's to change.
- **Found and not changed: a page of a search.** The shared retrieval adapter answers a page of a search with the
  text of each hit's chunk, and a control character of it is six bytes of the answer. A page is 50 hits at the most;
  where their chunks are above 223 696 bytes each it is beyond the 64 MiB of an answer, and a configuration admits
  `retrieval.maxChunkBytes` up to 262 144 (75 MiB). Such a search would fail at every attempt, where PostgreSQL
  answers. Read in `shared/retrieval-clickhouse` and not run; it is the shared adapter's to bound.

**What a client or an operator can observe here and not on PostgreSQL.**

- **A name that chat data once held stays taken** (owner decision Q294). The row `blabber.identity` is written by
  the unit that first names an account as a room's creator, as who archived a room, as a participant's owner, or as a
  message's account, a recipient's or the owner of a handle among the outlooks of its post, and no unit deletes it.
  PostgreSQL retains such an id exactly while a row names it, so retention can release it there; here it cannot. Two
  refusals follow, with one remedy: a sign-up under such a name is answered `username-unavailable`, and a start or a
  reload that declares it as an id new to the record is refused, until `auth.reinstatedIds` lists it (the operator's
  statement that the same principal returns).
- **One `serve` for a database** (owner decision Q293). Units that may write run one at a time in a process. A second
  process that writes the same database waits for nothing: of two units that read the same state one commits and the
  other is refused `conflict-with-writer`, which a route answers `503` with `Retry-After: 1`. A `migrate` beside a
  running server is allowed and refuses at most one unit of it.
- **Two bounds of a unit**, which PostgreSQL does not have: a unit lasts at most 60 s from its first read
  (`unit-too-long`) and is at most one block of 1 048 448 row versions and 256 MiB (`unit-too-large`). No request
  comes near either ("Costs" below). Retention deletes a part a unit and goes on in the next.
- **A unit that only reads sees one state**, from its first call to its last, and waits for no writer.
- **Search by words** uses the shared lexical rule on this store and on PostgreSQL. The six-second measurement for
  a member of 512 rooms in a store of 100 000 messages ("Search at a chat's size") predates this rule.
- **A start costs two units of work a room**, whatever changed, and a staged `INSERT` for each message it projects
  ("Search at a chat's size"): 2.5 minutes for 100 000 messages in 1 024 rooms where nothing changed, 65 minutes
  where every message is projected.
- **A pull is two units, and its acknowledgement is written with others'** ("The pull, in steps, and the
  admissions" below), all of it within what the port says of a pull. A client can meet: an answer of a state older
  than the one in which its acknowledgement is written (what was stored in between is neither returned nor passed,
  and the next pull delivers it); a pull that a write of its participant overtook (an attach of its session, a
  detach, an archive, the absence sweep) decided again where it is written, its caller judged again; **such a pull
  refused for another writer in one process, `503` with `Retry-After: 1`, where more than a page of messages lies
  above its cursor** (256 messages; 8 where `limits.bodyBytes` is or once was 1 MiB), and answered when it is made
  again, so `conflict-with-writer` is not only a second process's doing; the pulls that one step took failing
  together when the step fails; and a pull beyond those the storage holds at once, or a unit that waited 30 s for
  its turn, answered as an outage (`admission-full`, `admission-timeout`).
- **The background's reads have an admission of their own** (8 at once in a serving process): the live hints' reads
  and retention's read of the room ids wait there, or are refused as the engine's admissions refuse, before they
  take a reader's place; the background's units that write are in the one queue with the requests'.
- Every pull leaves a version of its participant's `blabber.seen` row, and a read of a room's participants reads
  every remaining version. Collection removes the old superseded versions where it has privileges.

**Costs**, measured through the service over this storage with production's shape of the store and production's bounds
of the engine, on an owned server of the pinned ClickHouse on the shared host (128 cores; the 1-minute load was 43 to
70 while the figures were taken, below 64 when each group began; medians of 30, with the least; the program is
`blabber.storage.clickhouse.ClickHouseMeasurements` in the test sources). A caller whose credential is a row of the
accounts (an issued token, a browser session) adds three statements of the account adapter to each unit that judges
it; these figures are of callers that need none. The figures were measured without collection: every version that
pulls left was read by every read of a room's participants.

| Operation | 2 participants | 64 active | 64 active and 1 000 that left |
|---|---|---|---|
| Attach of a session that is attached | 52 ms (43), 4 statements | 44 ms (39), 4 | 163 ms (134), 8 |
| Post to the room | 146 ms (106), 9 | 106 ms (91), 9 | 261 ms (185), 13 |
| Pull that delivers one message, alone (its two units; measured with the pull in steps, loads 33 to 42) | 87 ms (56), 7 | 78 ms (65), 7 | 89 ms (63), 7 |
| Pull whose cursor is the head, alone (the same) | 57 ms (49), 6 | 58 ms (46), 6 | 60 ms (49), 6 |
| Roster (a unit that only reads) | 22 ms (19) | 21 ms (20) | 113 ms (95) |

- **An attach** is the unit's opening read, one statement for the room, its head, the counter of participant ids,
  the caller's identity row and the room's participants, the block and its read-back. **A post** is the opening
  read, the same statement for the room and its participants, a point read of the request row, the index's four
  statements for the message's source (one of them a staged `INSERT`), the block and its read-back: nine, where the
  design counted eight to ten. Since the engine checks the floor of collection at its reads and records a stage
  floor, a post is **eleven** (fifteen where the table says thirteen): the engine's statement that reads the
  recorded floor after the index's statement over the owners' preferences, and its own row where the unit records
  the stage of the source's chunks and the stage's age passes (`ClickHouseStorageSuite` holds the list;
  `shared/clickhouse-runtime/README.md`, "Collection"). The other operations send what the table says, and its
  times, which are of its counts, were not measured again. **A pull** is two units: the one that only reads its answer (the opening read, its
  participant's two rows and its room's two in one statement and, where messages lie above its cursor, one range of
  them), outside the queue of units that write, and its step (the opening read, the rows of every pull the step took
  in one statement, the block and its read-back), which it shares with the pulls that wait with it. Alone it lasts
  longer than the one unit it was (four and five statements, 38 to 95 ms), and holds the queue for less: its share
  of a step.
- **The participants of a room cost what there are of them, active and left**: they are read to the end, 256 a
  statement, by every unit that takes the room (an attach, a post, a detach, an archive, a retention part, a
  roster), so each further 256 participants add a statement to such a unit, and each statement reads every version
  of the participants beyond its page. A room of 64 active sessions and 1 000 that left and wait for their
  retention is five statements a unit and 0.1 to 0.2 s more than a small room. A pull does not read the room's
  participants and is not affected. Only the active ones are bounded by `limits.participantsPerRoom`.
- **No unit of a request is near a bound of the engine.** The largest in rows is the archive of a room of 1 024
  active participants (the most `limits.participantsPerRoom` admits): 1 030 row versions of 1 048 448 and 0.3 MB of
  256 MiB in 0.2 s of 60. The heaviest in bytes is a post of a body of 1 MiB: 6 row versions, 1.1 MB, 0.4 s. A
  history that returns that body is 49 ms. (Loads 62 at these three.)
- **The contract's heaviest cases on this leg**, against its declared bound of five minutes (60 s on the other three
  legs). The accounts' table of every route against every kind of caller (`AccountsContract`: 476 requests over a
  real listener, each with a reading of the whole chat and of the account rows before and after) is about 50
  statements a request here, where the same suite on PostgreSQL is under a minute in all; the design had not counted
  it. It came within the five minutes at a moderate load of the host and went beyond them at a heavy one (the table
  below), so the owner gave it a bound of its own (decision Q327, 2026-12-02): "This one case gets a declared bound
  of 15 minutes on the ClickHouse leg, stated beside it with this table; every other case of the leg keeps Q297's 5
  minutes." The value is `ClickHouseAccountsWorld.RouteTableBound`; the case keeps 60 s on the other legs. **It is to
  be measured again after the slice that reads in few statements (S2-B4), and the bound brought back to the leg's
  five minutes if the case then fits.** 1 001 posts one after another with two room lists and a read mark ("unread
  counts stop at 1000") take 116 to 141 s at loads of 53 to 140, where the design had counted 75 to 95 s. At a host
  load of 100 to 160 that case went beyond the five minutes in the first builds of two full verifications of
  2026-12-12 (302.8 s and 301.6 s, each cut at the bound; both passed when the check was rebuilt on a quieter host),
  so under the owner's decision Q604 it has a bound of its own on this leg, about three times its largest measured
  time: 15 minutes, `ClickHouseAdapter.UnreadCapBound`; the case keeps 60 s on the other legs. No other
  case is above 91 s. The lane as a whole is 13 to 17 minutes for those 13 suites;
  `ClickHouseMainSuite`, the fourteenth, adds a minute and a half (eight cases, 98 s at loads of 46 to 68; its
  case of the record's three starts, with ten bodies of 1 MiB in and out through HTTP, 31 s of them).

  | The accounts' route table, where run | The fixture's read of the account rows | Load of the host | Seconds |
  |---|---|---|---|
  | the lane on the host | a statement a kind (before this slice changed it) | 53 to 58 | 238 (the suite's 266 less its other cases' 28) |
  | the lane on the host | a statement a kind (before) | 58 at its start, 70 to 140 during | 289 |
  | the check `blabber-clickhouse-jvm` in the sandbox, its first build | a statement a kind (before) | 46 at its start, 100 to 230 during | 301: beyond the five minutes, the check failed |
  | the suite alone on the host | one statement (after) | 42 to 56 | 200 |
  | the check in the sandbox, its second build | one statement (after) | 62 at its start, up to 284 during | 204 |

**Search at a chat's size** (the design's section 5 with its amendments 13.6, 14 and 15). The index holds a source
for each Chat message, and three things were built for that size: the projection at a start that costs what changed,
the id prefixes of a query, and retention's part with the index's purge of its sources together. Measured by
`blabber.storage.clickhouse.ClickHouseSearchMeasurements` (test sources, run by hand as `ClickHouseMeasurements` is)
on an owned server of the pinned ClickHouse on the shared host of 128 cores, with production's shape of the store and
production's bounds of the engine, on 2026-12-03. The program waits while the 1-minute load is 64 or more, and each
figure names the load when its group began and ended. One host at one time, not a benchmark. The store measured:
100 000 messages of twenty words (a word of the 2 000 is in 1 % of them) in 1 024 rooms, four of 10 000 messages,
twenty of 1 000, a hundred of 200 and nine hundred of 22 or 23, spread over the key order; `limits.bodyBytes` 8 192,
so a page of messages is 256 rows; an index without a profile and account-controlled, as every index of Blabber is.

The counts and times of this section were measured before the engine checked the floor of collection in every read
and recorded a stage floor, and were not measured again. On this engine a start's statement over the messages'
columns, which its first unit sends, is followed by the engine's statement that reads the recorded floor: one
statement more a start (9 278 where the table below says 9 277, before the rule binding checks). A worker poll
that finds nothing due now sends four: the opening read, the rule binding, the queue query and the floor check.
A source that is put gains the floor check after the index's statement over the owners' preferences, and a unit
that records a stage reads the engine's stage floor, as a post does ("An attach" above). A source the figures
below count at five statements costs seven with the floor check and the rule binding, with one more for its unit
(`shared/clickhouse-runtime/README.md`, "Collection").

*The projection at a start.* `IndexStart.reproject` gives the store a batch's projections in one call
(`ChatTransaction.indexSources`); this store asks the index which of them it does not hold as projected
(`outstanding`: two ranges of the index's keys, whatever the batch holds) and writes those alone (`putAll`).

| A start | Time | Units of work | A batch's unit, against the engine's 60 s |
|---|---|---|---|
| that projects every message (the first after a migration; another `maxChunkBytes` or embedding space) | 3 872 s, 38.7 ms a message (load 52 before, 50 after) | 2 266, of which 1 240 commit a block; 100 000 staged `INSERT`s, one a message | 0.6 s at the median (most rooms are small), 6.8 s for nine in ten, 21.7 s at the most (256 messages) |
| that changes nothing | 149 s (load 50 before, 51 after) | 2 266; 9 277 statements, no block, no staged `INSERT` | 68 ms at the median, 96 for nine in ten, 198 at the most |

- **A batch that changes nothing is six statements and no block**: the unit's opening read, the room with its
  participants, one range of the batch's 256 messages, the rule binding and the index's two ranges. The
  older counts above predate the rule binding check. Where the limits make a page of
  messages smaller than a batch, the batch is read in several ranges (32 at the largest limits, where a page is 8).
- **A start costs two units a room, whatever the room holds**: the unit of a room's last batch is followed by one
  that finds no more (three statements). Of the 149 s about 135 are the 1 024 rooms' two units each; the same
  100 000 messages in one room would be 392 units, about 27 s. It is the service's loop and the same on PostgreSQL,
  where such a unit is a transaction of one statement; it is not changed here.
- **A batch of the largest bodies nears the engine's bound of a unit.** One batch of 256 messages of 1 MiB each (the
  most `limits.bodyBytes` admits; 128 chunks and two staged `INSERT`s a message) took 49.9 s at a load of 38 to 41,
  of the 60 s a unit may last: the batch read in 32 ranges of 8 messages, each message's projection handed to the
  index by itself and put by one call (five statements a source; 1 323 statements for the start). What fills the
  unit is the staged `INSERT`s, about 0.2 s a source, so 275 to 305 such sources fit one unit and a batch is 256.
  Two earlier samples of the same batch, taken while a page was ten such messages and a call of one source asked the
  index before it wrote (1 573 statements), were 50.2 s at a load of 34 to 40 and 55.6 s at a load of 56 to 84. A
  unit that crosses the bound fails `unit-too-long`: with the bound set to 10 s, a batch of 64 such messages failed
  after 10.2 s and 94 staged `INSERT`s. Nothing of such a unit exists (no source of it is found afterwards; the rows
  it staged stay in their table, named by nothing, until the engine collects), the start does not make it again and
  ends with that failure, and so would every later start. A store whose configuration admits bodies of 1 MiB and
  that holds 256 of them one after another in a room is at that bound on a loaded host. With the default
  `limits.bodyBytes` a batch that projects every message is 7 to 22 s.

*A query's id prefixes.* A search gives the index the beginning of the ids of its rooms' sources (63 bytes a room,
whole groups of three, so that exactly the keys of that room's sources begin so), and the index reads the sources'
rows under those beginnings and not the namespace's. A query by one word, ten hits a page, through the service; thirty
queries with the prefixes and the same thirty without them (a test store takes them from the query), in turn; medians:

| The asker is a member of | Messages in its scope, found a query | The search with the prefixes | Without them | Of it the index's statement, with and without | Load |
|---|---|---|---|---|---|
| 3 rooms (of 1 000, 200 and 23 messages) | 1 223, 12 | 568 ms | 762 ms | 153 and 336 ms | 51 to 43 |
| 128 rooms | 8 530, 86 | 1 025 ms | 1 226 ms | 469 and 651 ms | 43 to 32 |
| 512 rooms (every second room of the store) | 50 000, 497 | 6 053 ms | 6 224 ms | 5 247 and 5 486 ms | 32 to 40 |

- **The prefixes save about 0.2 s of a search at every scope here**, which is half of the index's statement for a
  member of a few rooms. They do not shorten what grows with the scope. **A member of 512 rooms that hold half of the
  store waits six seconds for a search.** The shared index measured two seconds for a scope of that size in an index
  without account control (`shared/retrieval-clickhouse/README.md`, "An index with a source for each message of a
  chat"); Blabber's index reads the owners' preferences for every source in scope. Whether the bound of 512 rooms
  stands on this store is to be decided with this figure, when the store can be selected.
- **A search costs 0.4 to 0.8 s beyond the index's statement**: the scope is read three times (the caller's member
  rows and the rows of its rooms), and each hit costs the read of its message under the reader's predicates and the
  index's check at delivery, a statement or two each, for the ten hits of a page. One read for a page's hits is the
  slice of the reads in few statements.

*Retention's part.* A call of `expire` deletes at most a part of the room's due messages, each with its request row
and its `blabber.due` row, purges their sources in one call of the index (`purgeAll`), and then deletes participants
that left where the part has room. **What a part costs follows what its sources hold.** It is ten statements
where they hold no more rows of a kind than one range of the index reads, a thousand: the unit's opening read, the
room with its participants, a range of `blabber.due`, the rule binding, the index's four ranges (the sources,
their jobs, their publications, the rows of accepted vectors), the block and its read-back. With a profile a source keeps a row of
accepted vectors for each batch of `retrieval.batchSize` chunks the worker accepted; the part's unit reads those
rows a thousand a range and deletes each: one statement more for each further thousand, and a row version each in
the unit's block. A part's size is `StoreShape.expiryPart`, 256 messages in production, chosen by this measurement of
a part's unit over messages of twenty words (one chunk and one row of accepted vectors each) in rooms of 64, 256 and
1 024 messages, before the rule binding check (load 43 to 47; medians of 8, 4 and 4 parts, with the least and the most):

| A part of | Where each message has a job, an accepted vector and a publication (an index with a profile; embedded by the worker through a scripted endpoint) | An index without a profile |
|---|---|---|
| 8 messages | 117 ms (105 to 134); its block 49 row versions | 89 ms (81 to 96); 25 |
| 64 | 113 ms (107 to 116); 385 | 97 ms (82 to 97); 193 |
| 256 | 147 ms (131 to 169); 1 537 row versions, 0.16 MB of text | 112 ms (92 to 115); 769 |
| 256 messages of 1 MiB, the largest body admitted: 128 chunks each, embedded in the example's batches of 4, so 32 rows of accepted vectors a message, 8 192 in the part (one part, load 32) | 469 ms; 17 statements; 9 473 row versions, 1.7 MB of text | not measured |

A backlog, a burst of one room that reaches its retention together, in the store of 100 000 messages (without a
profile; loads 29 to 40):

| Due at once in one room | Parts | A part's unit | In all |
|---|---|---|---|
| 10 000 messages, parts of 256 | 40 | 124 ms (111 to 170) | 5.2 s |
| 10 000 messages, parts of 1 024 | 10 | 198 ms (156 to 210) | 1.9 s |
| 10 000 messages, parts of 8 | 1 250 | 138 ms (103 to 326) | 178 s |
| 1 000 messages, parts of 64 | 16 | 132 ms (115 to 149) | 2.1 s |
| 1 000 messages, parts of 256 | 4 | 163 ms (147 to 172) | 0.6 s |

- **A part of 256 messages of a chunk each holds the writers' queue for about as long as a post**, with a profile
  or without, and a request waits behind one part at the most. 100 000 such messages that are due at once are 391
  parts, about a minute of the queue in pieces of 0.15 s. It grows with what the sources hold: half a second for 256
  messages of the largest body embedded in batches of four. A part of 1 024 was measured without a profile only.
- **A part is a number of messages and not a weight: what bounds a part of 256.** With a profile the index holds,
  for each `accept` of a source's job (a batch of `retrieval.batchSize` chunks; "an accepted batch" below), a row of
  accepted vectors and, once the job is published, the name of that batch's stage in the source's publication row.
  A part's unit reads and deletes all of it, so three things bound a part by what its sources hold, in the order in
  which a growing part meets them (counted from the code and from the bytes the kept runs below measured; not run at
  these sizes):
  1. *What a unit may change.* The engine measures a row a unit deletes at 512 bytes and its kind and key, 707 for
     a row of accepted vectors (its key was 177 bytes in the measurement), and a unit may change 268 402 943 bytes
     and 1 048 448 row versions: a part is refused `unit-too-large` from about 380 000 accepted batches on, which is
     **about 1 482 a message for a part of 256** (47 454 for the earlier part of 8). Before it is refused such a
     unit has read every row it would delete, hundreds of ranges in the writers' queue, and it may be refused
     `unit-too-long` first. Bodies of 1 MiB at `retrieval.maxChunkBytes` 512 and `batchSize` 1 are 2 048 a message.
  2. *The part's publications in one answer.* `purgeAll` reads the part's sources, then their jobs, then their
     publications, each kind in one range of as many rows as the part names, before any row of accepted vectors. A
     publication's row names a stage for each accepted batch, 39 bytes each in the answer beside about 550 for the
     rest of the row. So a part of 256 published sources is an answer beyond the 64 MiB the engine's client accepts
     from about 1.72 million accepted batches on, **about 6 700 a message**: bodies of 1 MiB at `maxChunkBytes` 128
     and `batchSize` 1 are 8 192 a message, about 82 MB; sources of 100 000 chunks at a batch of one, the most a
     configuration admits, about 1 GB.
  3. *A thousand rows of accepted vectors in one answer.* After the publications `purgeAll` reads the rows of
     accepted vectors a thousand a range, from the part's first source on, **whatever the part names**: the rows
     of the part's messages and, where those are fewer, of the messages after them. A row weighs about 400 bytes
     and about 73 more for each further chunk of its batch, so a thousand of them are beyond 64 MiB where batches
     hold about 915 chunks or more (`batchSize` admits 1 024). One due message followed by a thousand such rows of
     later messages is enough, and a part of one message reads the same answer.
- **What the storage does where a part's unit is refused with a class.** The refused unit fails with its class, as
  every unit does, and nothing of it exists; the sweep leaves that room to its next pass and goes on with the other
  rooms, as it does for any unit refused so. The storage remembers the refusal for the room, in the process: **a
  room's part is halved, down to one message, each time a unit that named some of the room for retention is refused
  as too large or too long, and is 256 again after a part of the room that ended well and left nothing of it.** So
  the next pass names 128 of the room's messages, the one after it 64, until a part fits; from then on the room is
  deleted in parts of that size until nothing of it is due, and its next backlog begins at 256 again. While
  something of the room is left its part does not grow: a size that was refused would be refused again for sources
  as heavy, and each refusal costs the room the rest of a pass. **By the counts this is what happens from about
  1 482 to about 6 700 accepted batches a message, and not above**: there a part of 256 is refused with a class,
  and the halving ends at a part of 32 or more. What it costs: a pass of the sweep (`retention.sweepIntervalMs`) for each
  halving, during which the room's due messages stay readable and their jobs stay in the worker's queue, and each
  refused unit's reads in the writers' queue. A start forgets it, as it forgets where the parts stopped. (One
  message's purge alone is within two of the three bounds at the most a configuration admits: what a unit may
  change, where 100 000 rows of accepted vectors are 70.7 MB of a unit's 256 MiB, and its publication's row in one
  answer, 3.9 MB of 64 MiB. The third, the range of accepted rows, weighs the same for a part of one message as
  for a part of 256: a part of one is no floor there. The halving does not bring a room of such sources there, as
  the next item says.)
- **Where an answer is beyond the client's bound, retention of the store stops: not bounded here.** In the second
  and the third case above the unit fails at a read, as an unavailable store (`store-unavailable`) and without a
  class, before a commit could refuse it. **The room's part is not halved**: the storage lowers a part after
  `unit-too-large` and `unit-too-long` alone, because a failure without a class is also what a store that is away
  looks like, and an outage is no reason to shrink every room's parts. The sweep of that room raises, **and the
  pass ends there for every later room, at every pass**: the next pass names the same part and fails at the same
  read. In the third case a smaller part would not help either. Both were run on a client of small answers (kept
  with their program in the evidence of this slice, `followup-1/`; no case pins them, they are defects): a part of
  16 messages of 750 accepted batches each, whose publications are 476 864 bytes where the part's other ranges are
  at most 407 861, on a client that takes 442 362, failed `store-unavailable` after 111 ms at the publications'
  range, asked for the same 16 at the next pass and failed again, and the room after it kept its due messages; a
  part of two messages of one chunk failed the same way at its range of accepted vectors, for the 322 rows of the
  two rooms after it. **The remedy is the shared adapter's**: reads by weight where it reads the rows of a part's
  sources and where it reads the rows of accepted vectors, in the shared slice that bounds a search page by weight.
  That slice is binding before this store can be called fit for production.
- **Where a part's range begins.** The storage remembers, for each room and for the life of the process, the last key
  of `blabber.due` up to which its parts deleted every row they read (`ExpiryMemory`; the design's 13.6), and a part's
  range begins beyond it, so that it does not read again the rows that earlier parts deleted and the engine has not
  collected. It never passes a row that is left: it is taken only from a unit that ended well; a row of the cutoff's
  own millisecond that is not due yet ends what a part remembers; and a message stored with a creation time at or
  before the remembered one (the service's clock need not rise) gives the room's memory up. A start remembers
  nothing and reads each room from the beginning. It holds for one serving process a database (owner decision Q293):
  a message that a second process stored with an earlier creation time than this one remembers would wait for this
  process's next start.
- **What the memory saves is rows read, and no time that this measurement could show.** The 1 250 parts of 8 took
  178.3 s by a storage that remembers and 177.5 s by one that does not (a new storage for every part, which reads
  from the beginning as the first slice did), reading 258 and 337 million rows: the rows of the first slice's
  estimate (N²/8 for a part of 8) are read, 79 million more at N = 10 000, and cost too little a row to be seen.
  **The first pass after downtime** is such a start: its first part of a room read past the room's 10 000 deleted
  rows in 40 ms (104 000 rows read). What made a backlog long was the part of 8, 17.8 ms a message where a part of
  256 is 0.5 ms. These measurements were made without collection: the expired versions and their tombstones were
  still in `control`.

*The worker's queue and a message that expires.* A message's source expires with its retention (its creation plus
the room's `retentionDays`): from then on no search finds it and no claim takes its job. Retention deletes the message
at the first sweep after that, so `retention.sweepIntervalMs` later at the most (an hour in the example, 24 hours at
the most the configuration admits), plus what the pass takes to reach its room (the rooms in the order of their ids,
0.15 s a part of 256), plus a whole interval for each pass in which the room's unit is refused or which a failure of
the store ends. **A message whose job is unfinished when it expires** (posted while the worker was behind or the
endpoint was down, or parked by its owner's preference) **keeps its row of the worker's queue (`retrieval.due`) for
that long**: the worker never claims it, and a start's projection changes no job. While the row is there, every poll
of the worker reads the queue's history from it on (the shared adapter's figures: 191 ms a poll with one such job
queued before 100 000 others were finished, 34 ms without one; a claim's unit 329 ms against 97). The poll is the
store's own claim and holds the writers' queue for none of that; a claim's unit does. **What frees it is the retention part**: `purgeAll`
deletes the job's row and its row of the queue with the source, the accepted vectors and the publication
(`ClickHouseSearchSuite`). An owner's preference parks and frees a job without a write of the index: the claim reads
the preference rows that the account adapter writes for Blabber beside the queue, at each claim.

### The pull, in steps, and the admissions

**How a pull runs here** (`blabber.storage.clickhouse.PullSteps`; the design's 2.3 and 2.6 (a); owner decision Q271).

1. *The answer* is read in a unit that only reads, at a snapshot: the participant, the judgement of the caller, the
   head and the messages are of one state, which holds what every unit and every pull that ended before the pull
   began wrote. It waits for no unit that writes. With the answer the storage keeps the participant's mark as that
   state has it: its id, and the count of the writes of its description row (`n2` of `blabber.participant`), which
   every write of a participant that is no acknowledgement raises (an attach of its session, also one that changes
   no value; a detach, an archive, the absence sweep) and no acknowledgement touches.
2. *The queue.* What the pull decided waits in the storage for a step, from the moment the pull joins the queue: when
   its answer is read, or later where an earlier pull of the same session has not joined yet ("One session's pulls"
   below). The storage holds as many pulls at once as the listener takes connections; one beyond them fails
   `admission-full` before it reads.
3. *A step* is one unit that may write, and steps run one at a time, one after another while pulls wait. When its
   work begins it takes what waits, in the order in which it came, as far as the rows it decides from are the keys of
   one call of several reads of the engine (256: the server refuses a request of more fields): four rows a pull, two
   of its participant and two of its room, shared where pulls have them in common, so 127 pulls of the sessions of
   one room, 64 of sessions of 64 rooms; and never more than 127 pulls, whatever rows they share (pulls of one
   session share all four; "The worst step" below). What waits beyond is the next step's. It reads those rows in one statement before it decides anything, then
   records each pull inside a scope of the unit. Where the mark is the answer's, the answer stands whatever the head
   of the room has become, and what is written is what the answer's state decided: the smaller of the cursor and
   that state's head, never the cursor. Otherwise the pull is decided again in the step, its caller judged again:
   it comes out empty and writes nothing where its participant is no longer active, and where more than a page of
   messages lies above its cursor the step reads none of them and fails that pull `conflict-with-writer`. What the
   work of one pull throws is that pull's alone.
4. *The end.* A pull is answered when its step's block is acknowledged and read back. A step that fails fails every
   pull it took with its failure; one whose unit never began (the queue of units that write refused it, or it waited
   there 30 s) fails what waits at that moment, as far as a step reaches. A pull is cancelable while it reads its
   answer and while it waits for an earlier pull of its session, and not from the moment it joins the queue to the
   end of its step.

**One session's pulls are written in the order in which they reached the storage** (owner decision Q405), whichever
of their answers was read first: of the pulls of a session that overlap, the one that is recorded last supplies
the sight, and the activity is replaced only by a recorded pull that carries a report of one (a pull without one
keeps what was there). So the report that arrived last stands, as the wire contract says of it ("so that the report
that arrived last stands") and as it was while a pull was one unit of work here. From the slice that made a pull
two parts until this one, a pull took its place when its answer *had been read*, and the earlier of two overlapping
pulls could be written last: the contract's case of an older pull beside a newer report (R34) failed in about a
quarter of its runs on this store. Now a pull stands in
the line of its participant, the session of its room, owner and session key, from the moment it is admitted and
before it reads; its admission, with the count of the pulls the storage holds, is one step of the storage's state,
and the order in which pulls reached the storage is the order of that step. When its answer is read it joins the queue once every pull that stood in that line before it has
joined or has ended without an answer (it answered empty, it failed, or it was cancelled while it read); until then
it waits outside the queue, and the session's later pulls behind it.

- *What a pull that waits so holds:* its place among the pulls the storage holds (the third row of the table below),
  and nothing of the engine: its unit that only reads has ended, and no step takes it.
- *For how long:* as long as the earlier pulls of its session read, and a read is bounded as every unit that only
  reads is: 30 s for a reader's place, then a unit that reads within 60 s of its opening read, each statement
  awaited 25 s: about two minutes at the most. An earlier pull that is cancelled while its unit waits for a reader's
  place leaves the line when the engine's admission lets it go (the last paragraph before "Measured").
- *Cancelled while it waits,* it leaves nothing and stands in the line no longer.
- *Nothing is promised of pulls of different sessions:* each joins the queue when its answer is read, whatever a
  pull of another session does, so a slow read holds back the later pulls of its own session and no other's.

Held by the last eight cases of `ClickHousePullSuite`; the form, and the one it was chosen against (one order for
all pulls, in which a slow read would hold back every session), are in the record of ports, 9.19.

**Why a step is the keys of one call and not 256 pulls.** The design had a step of 256 pulls read in one call, which
the engine's bound of 256 keys a call does not hold. Measured (below): the pulls of 127 sessions of one room are one
step of four statements and 66 ms; through the engine alone a unit that reads those rows in one call and puts 127 is
60 ms, and one that reads the rows of 256 in three calls and puts 256 is 118 ms. So a step of 256 would record 2 170
pulls a second against 2 120 in steps of 127: nothing gained, a post waiting behind it twice as long, and three
statements where a commit of several units together (the engine's group commit, to come) can declare one.

**The admissions** (the design's 3.3) are constructor values of the storage, which `Main` derives from
`maxConnections` (`StoreAdmissions.production`), because every attached session and every live socket holds a
connection and a commit of a room wakes every pull that waits there; there is no member of the configuration for
them. With `C` = `maxConnections` (each number at most 65 536, what an admission holds):

| Admission | In a serving process | One beyond it |
|---|---|---|
| units that only read (the engine's) | 32 at once, `C` waiting, each 30 s at the most | `admission-full`, `admission-timeout`: an outage's answer |
| units that may write (the engine's queue) | one at a time, `C` + 16 waiting (the 16 for what no connection waits for: a part of retention, the worker's unit, the reload, a step), each 30 s | the same; a request `503` |
| pulls, from a pull's beginning to the end of its step | `C` | `admission-full` before it reads |
| the background's units that only read | 8 of the 32 places, `C` waiting, each 30 s | the same two refusals, before they ask the engine |

Why 32 at once: the server answers 32 of a pull's reads at once as fast as one, and at 64 each is half as slow again
(the table below). The engine's own production bounds, 8 at once and 64 waiting, would hold 474 such reads a second
and refuse the 73rd pull of a room that a commit wakes.

A unit of the background that is cancelled while it waits for a place (a live socket that closes while its hint's
read waits; the server stopping) leaves the line at once: it is counted no longer, one more may wait where it stood,
and whoever cancelled it waits for nothing. That admission keeps its free places and its line in one state
(`blabber.storage.clickhouse.Places`), in which a unit whose wait ends, by its 30 s or by a cancellation, in the
instant in which a place is given to it passes that place on: a place is held by a unit that runs, or free.
The engine's own admission of the units that only read is the shared runtime's `Admission`, not this `Places`: it
still holds the place of a waiter that was cancelled until the waiter is given its permit or its queue timeout ends
(30 s in production), as the record of ports measured (9.18); it is under `shared/` and not changed in this slice.

**Measured** (the storage through its ports and, where a line says so, through the service or the routes; production's
shape of the store and bounds of the engine, the admissions of a listener of 1 000 connections; an owned server of
the pinned ClickHouse on the shared host of 128 cores; each group began below a 1-minute load of 64, and the load is
given with it; `blabber.storage.clickhouse.ClickHousePullMeasurements` in the test sources).

| Units that only read at once (a pull's read at the head: the opening read, four rows in one statement) | A second | One, median | Load |
|---|---|---|---|
| 1 | 60 | 16 ms | 30 |
| 8 | 474 | 17 ms | 28 |
| 16 | 908 | 17 ms | 28 |
| 32 | 1 663 | 18 ms (9 in 10 within 23) | 28 to 29 |
| 64 | 2 683 | 24 ms | 29 to 32 |

| The pulls of N sessions of one room, their cursors at the head, all waiting when the steps begin | Steps | To the last answer, median (least) | Recorded a second | Load |
|---|---|---|---|---|
| 1 | 1 | 33 ms (29) | 30 | 32 |
| 8 | 1 | 33 ms (31) | 241 | 32 |
| 32 | 1 | 42 ms (40) | 761 | 31 to 32 |
| 64 | 1 | 51 ms (47) | 1 256 | 31 |
| 127 | 1, of four statements | 66 ms (62) | 1 921 | 29 to 31 |
| 256 | 3 (127, 127, 2), twelve statements | 173 ms (156) | 1 484 | 27 to 29 |

A step is about 33 ms and a quarter of a millisecond a pull (the design had counted 50 ms and a third).

| A room of W sessions that wait in a long poll, 20 posts made one after another through the service | A post, median (least) | Posts a second | Pulls recorded a second, and a step | Every session has every message after the last post | Load |
|---|---|---|---|---|---|
| none waits | 115 ms (89) | 8.7 | | | 19 |
| 1 | 158 ms (112) | 6.4 | 6, of 1 | 135 ms | 19 to 28 |
| 64 | 167 ms (103) | 6.2 | 371, of 60 (the largest 64) | 206 ms | 28 |
| 256 | 249 ms (140) | 4.1 | 518, of 114 (the largest 127) | 624 ms | 28 to 62 |
| 1, and a person's report every 100 ms | 153 ms (114) | 6.7 | 6, of 1 | 133 ms | 62 |
| 64, and the reports | 180 ms (119) | 5.5 | 340, of 62 | 212 ms | 58 to 62 |
| 256, and the reports | 227 ms (152) | 4.2 | 554, of 121 | 500 ms | 54 to 67 |

- **What a post costs with waiting pulls.** The first slice's pull was a unit of 38 to 95 ms in the queue for each
  session a post woke, so the post after it waited behind 64 of them for 2.4 to 6 s and behind 256 for 10 to 24 s
  (by that slice's table; not measured again). Now a post beside 64 waiting sessions is 167 ms where it is 115 ms
  alone, and beside 256 it is 249 ms: what it waits for is a step or two.
- **Posts and reports, not acknowledgements, are what the one queue carries least of**: nine posts a second with
  nothing else in it, four to six beside a room that every post wakes. A report every 100 ms (a hundred tabs that
  show a room) took nothing measurable from the posts here, with one person reporting; each is a unit of the queue
  whether it writes or not, which the design's 4.3 counts at 0.55 % of the queue a tab. The report as an operation
  of the port that is decided at a snapshot (the design's 2.8, item 7) is S2-B4's, and these figures confirm its
  reason, not its size.
- **A burst of attaches** (the sessions of an installation attaching again after a restart; sessions that exist, in
  rooms of fifty, all at once): 256 are all attached, the last after 10.4 s (41 ms each; load 58 to 63). Of 1 000,
  751 are attached within 30.1 s and 249 are refused `admission-timeout`, having waited the queue's 30 s; none is
  refused `admission-full`, because the queue holds 1 016 (load 36 to 51). Those 249 are answered `503` and come
  again. Whether the 30 s becomes a member of the configuration is not decided here; group commit is what shortens
  the queue.
- **The standings that a step reads** (the design's 13.5 (i)). A pull that is decided again in a step has its
  caller judged again, and a caller whose credential is a row of the accounts (an issued token) costs the account
  adapter's three statements each time. After a unit that ended every participant of a room, the step that decides
  the room's waiting pulls again: 16 pulls 0.46 s and 50 statements, 64 pulls 1.6 s and 194, 127 pulls (a step at
  its size) 2.8 s and 383 (loads 27 to 30). The queue of units that write is held that long, once, after an
  archive or an absence sweep of a room whose sessions wait. Reading the standings of a step's pulls in one
  statement is the shared account adapter's to offer; it is not built.
- **The worst step** that was measured, from which the most pulls of a step is chosen (`PullSteps.StepPulls`, 127).
  A step is bounded by the rows it reads and by the pulls it takes: the rows do not bound pulls of one session,
  which share all four, and a pull that is decided again costs the unit its caller's standing and a range of
  messages by itself. 127 pulls of one session of an issued token, 200 messages above their cursor, every pull
  decided again after an attach of the session: one step, 381 statements of the account adapter and 127 ranges, and
  a post that arrived as the step began was answered 4.7 s later (load 28; on the recording engine, whose own 8
  readers at once refused some of the pulls' routes afterwards). **The figure is of the lightest rows**: the 200
  messages were of about 30 bytes each, without recipients and without outlooks. At those rows a unit that may
  write waited about five seconds behind the step, a sixth of the queue's 30 s, and the step lasted a thirteenth
  of the 60 s a unit may last; the pulls beyond 127 are the next step's, after the units that arrived meanwhile.
  Without the bound by pulls, three hundred such pulls were one step and a thousand would have been half a minute
  of the queue.
  **What the figure does not bound.** A pull that is decided again reads one range of messages, and the range
  costs what a page weighs: a page is bounded by weight, up to one answer of the engine (64 MiB), and not by 200
  small rows. A message that the service stores carries an outlook for every other active participant of its
  room, and a body is as large as `limits.bodyBytes` admits. A step of many pulls that are decided again over
  heavy pages can therefore last longer than a unit that may write waits for its turn (30 s: the units that
  arrived as the step began are then answered `admission-timeout`) and longer than a unit may last (60 s: the step
  then fails `unit-too-long`, and every pull it took with it; nothing of them exists, and made again they read
  outside the queue). No step over heavy pages was measured, and nothing bounds what a step spends on the pulls it
  decides again: "What is not there yet" above.
- **The embedding worker's poll beside posts**, with Blabber's shape of index (account-controlled, the senders as
  owners, messages that expire), at 3 000 queued jobs of one room. All of them parked (their owner's indexing is
  off): a poll that finds nothing to claim is a look that only reads, three statements, 70 ms alone and 72 ms beside
  posts made one after another (loads 61 to 64). All of them expired (their retention has passed and no sweep has
  deleted them): 65 ms and 66 ms (load 25). It takes a reader's place and nothing of the queue. All of them due:
  a poll claims a job in 192 ms alone (nine statements: the look, and the claim's unit, about 125 ms of the queue
  of units that write) and in 275 ms beside posts, where it waits its turn (loads 19 to 32).

## Known limits

- A pull that was waiting when its participant was detached, or its room archived, is refused at its next wake
  (design 7.3, step 6). If the same session has attached again before that wake is handled, the request goes on for
  that session. Nothing more becomes visible by it: it is the same session key and account, and the session's cursor
  is the same either way.
- A request id is replayed while its message and the record of the participant that sent it exist. Retention removes a
  participant that left only after every message it sent has expired, as long as the server's clock does not step
  backwards between the message and the detach.
- The in-memory post limiter can miscount by one in rare interleavings around a detach, a rolled-back post or a
  failed commit.
- A pull that is already waiting learns of a post whose commit answer was lost only at its deadline.
- Harness ids are letters only, because the first part of a session key is `[a-z]{1,16}`.
- A person's display name is the one of its last join; a later change shows after the next join.
- A ping is not rate-limited beyond the control frames waiting to be written; each one checks the session and may
  write a sight of the person (at most once per third of the presence window and room).
- `pilot-server.sh run` identifies the PostgreSQL it started by process id.
- Search: the semantic leg's exact scan costs time linear in the published chunks of a caller's scope ("Search"). The
  projection at start rewrites every retained message (about ten statements each on PostgreSQL, whose index is not
  asked what it holds; "Search", "At start"), so a start takes longer with more retained messages. A source written under the earlier `<room>/<seq>` form of the id (before F5) is not rewritten: no
  deployment holds one.

## Accounts

Unit U8: the shared account module (`shared/service-auth/README.md`, "What a new service passes") without code of
Blabber's own for its mechanisms; `auth/Accounts.scala` is the wiring and the rule of a caller's standing,
`auth/Auth.scala` the configuration, and `auth/DeclaredIds.scala` Blabber's own rule on declared ids. None of them
names a store: the account storage, the record of declared ids and the account reads of a chat unit come from the
storage composition (`storage.BlabberStorage`, "Behaviour of the server").

- **The service.** `DeclarativeAccountService[BlabberAuth]` over the storage's accounts (`BlabberStorage.accounts`: on
  PostgreSQL the shared tables in Blabber's database, `SharedAccountStorage`; retained names: the fingerprints and
  every account id that chat data names, true exactly while a room, a participant, a message or a recipient row names
  it, read in the account unit that asks),
  with `BearerSecretPasswords.Refused`, the installation `DeclaredIds.installation(storage.declared)` (the rule
  `DeclaredIds.check` in the storage's installing unit), the indexing key
  `IndexingService.Blabber`, `AccountLifecycle.Observed` and, as the sink of the account events that no reply carries,
  the writer of the plane's security events ("One account for a person whose identity configuration assigns" below).
  The shared tables are created by their own initialisers in
  `migrate`, after Blabber's ledger, by the database's role without superuser rights.
- **Callers** of every route under `/api/v1/` through `ServiceCallers` with `RequestAmbiguity.OneHostAnyCookie` and
  `CallerReads.WithAdministrator` (the port `http.Callers`; `auth.AccountCallers`). Per route (`http.Admission`):
  `attach`, `post`, `pull` serve a bearer token; `join`, `leave`, `say`, `read-mark`, `archive` a browser session;
  `whoami`, `rooms`, `capabilities`, `history`, `roster`, `detach`, `search` either; the live socket a browser session.
  Every `POST` needs the same-origin proof of a write for a session; every route but `whoami` and the socket the actor.
  A route used with the other kind is `forbidden` after authentication ("this operation needs a bearer token" or "... a
  browser session"); a missing or malformed actor `invalid`; another account's actor `conflict` with `actor-mismatch`.
  The other refusals of the module: a host not allowed, two `Host`s, a disallowed or ambiguous `Origin`, a cookie write
  without the proof, `forbidden`; an unknown, ended or revoked credential, a disabled account, a bearer token beside a
  session cookie of either name, two `Authorization` headers, `unauthorized` (R50), judged after the transport rule: the shared module refuses a token beside a cookie before it
  validates `Host` and `Origin`, so Blabber judges such a request again without either credential (nothing evaluated),
  and a transport refusal is its answer (`forbidden`, on the live route as elsewhere). The scheme of `Authorization` is
  spelled `Bearer` at Blabber's edge (`AccountCallers.schemed`, R49) before the module reads it. The caller is checked
  again with the shared `recheck` after the body, before a pull's answer and for each check of a live socket; and inside
  the chat store's transaction that performs every protected effect or read, after its waits (the room's lock, every
  wake and the deadline of a pull, the query vector and every retry of search's page): `Caller.current` asks that
  transaction for the credential's standing and the account's role (`ChatTransaction.standing`: judged in the state of
  the store the transaction reads and writes, whatever the store). The decision is written once, `auth.Standing`: that
  of the module's `identify` (a configured token from the configuration alone, then the directory's issued tokens or
  sessions, the administrator flag of a session only), over the module's account reads of one unit (`AccountReads`:
  `directory`, `browser`, `bearer`, `administrator`), because the module takes that decision only in a unit of work of
  its own. Each chat store gives it the account reads of its own unit: the PostgreSQL store those on the transaction's
  own connection (`SharedAccountStorage.reads`, the statements of `AccountSql.browser`/`bearer` and
  `ImperativeAccountSql.directory`/`administrator`); the in-memory store the account rows as they are, read under the
  one lock of the in-memory composition, whose units run one at a time.
  The judgement comes after the last lock the transaction can wait for and before its first write: the rows an
  operation writes are locked first (`lockParticipants`, after the room's lock where it takes one), then the standing is
  read. Per operation: attach and join lock the caller's own participant; leave the person; detach and archive the
  participants they end; a pull its session's participant; a read mark and a sight (`shows`) the person; post and say
  write no row another transaction can hold (the room is locked, the message rows are new), so the room's lock is their
  last wait. A caller revoked or demoted while it waited leaves nothing (no acknowledgement, activity, sight, read mark,
  leave, archive or moderation). A role is judged before the room's existence: an archive or a moderation whose
  administrator lost the role is `forbidden` whether or not the room exists. The answer of a browser session renews
  its cookie (`renewed`), the live upgrade's 101 too. On the live socket the read of the rooms judges the session in its
  own transaction: a session that ended since the socket's check closes it with 4401, and an ended session's close
  replaces any other close not yet written (and is replaced by none).
- **Administrators** are the accounts' administrators (a declared user with `admin`, or an imperative account an
  administrator promoted), effective on a browser session only (`Identified.administrator`); a token of their account is
  an ordinary token. `othersDirect` needs that and `administrators.othersDirect`.
- **The account plane** (`/api/account/`, `AccountPlane` with Blabber's cookies, the protocol's bodies and statuses, the
  security events as one JSON line each, `Retry-After` on a dispatcher's `503`): login, logout, the account read, token
  issue and revoke (scope `api`), the imperative paths (404 with the master switch off) and the indexing paths. A bearer
  secret, configured (also a disabled account's) or a live issued token, is verified as a wrong password at sign-in
  and is `weak-password` as a new password. Every password sign-in, with imperative accounts on or off, takes a slot
  of the plane's window of sign-in attempts per client: 10 a minute, one window across the master switch; only an
  attempt that ends signed in gives its slot back (a wrong password, a refused or malformed request, a second factor or
  an approval still needed, a cancelled request, a full credential gate and an error keep it). A full window is `429`
  with `Retry-After` (whole seconds, rounded up, at least 1), answered before the body is read and before any password
  or account is looked at. The password is then verified in the shared credential gate (two at a time, sixteen
  waiting); a full gate is `503` with `Retry-After` 5. A client is its address, an IPv6 address counted by its /64:
  the socket peer, or, when the peer is a loopback address (the local reverse proxy), the right-most
  `X-Forwarded-For` element. So the proxy must put its own client's address as the right-most element (the Home
  Manager module does); a loopback peer is trusted as the proxy, so the backend's port must not be reachable by
  untrusted local users, who could name any client; and without the header everybody behind the proxy is one client.
  A `503` the plane raises outside its dispatcher gets the dispatcher's `Retry-After` too (the account protocol
  requires it).
  Inherited, not changed in Blabber: with imperative accounts on, a locked account answers sign-in and recovery as an
  unknown name does (`401`, no `Retry-After`) while its row can be written (a failing write answers `503`), and the
  right password with an accepted authenticator code signs in during a password lock (a pending account gets
  `pending-approval`, its password counter cleared and the step used, and no session; the shared README, "The lock's
  answer"); sign-up still answers a taken name
  `username-unavailable` (409), which tells that the account exists ("Enumeration posture").
- **Provider sign-in** (`auth.accounts.sso`; the shared module's README, "Provider sign-in", has the flow, the kinds
  and their settings, the rules and what the loader refuses). The block, which needs `accounts.enabled`:

  ```json
  "sso": {
    "origin": "https://chat.example.org",
    "sessionDays": 7,
    "otherwise": "deny",
    "passwordForm": "shown",
    "providers": [
      { "name": "github", "kind": "github", "enabled": true, "label": "GitHub",
        "settings": { "clientId": "0123456789abcdef0123", "clientSecretFile": "/run/credentials/github-client-secret",
                      "organisations": [ { "login": "acme", "id": 1234567 } ] } }
    ],
    "rules": [
      { "name": "acme", "provider": "github", "asserted": { "organisation": ["acme"] }, "outcome": "review" },
      { "name": "one-contractor", "provider": "github", "identity": { "subject": "7654321" }, "outcome": "admit" }
    ]
  }
  ```

  `providers` and `rules` are required (either may be empty). Optional: `origin` (one of `allowedOrigins`; without it
  the one allowed origin, and with several allowed origins it is required), `sessionDays` (1 to 90, 7 without it),
  `otherwise` (`admit`, `review` or `deny`; `deny` without it), `passwordForm` (`shown` or `folded`; `shown` without
  it). A provider has exactly `name`, `kind` (`oidc` or `github`), `enabled`, `label` and `settings`, which are the
  kind's own; a provider that is switched off stays configured, and its files are read. A rule has `name`,
  `provider`, `outcome` and exactly one of `everyone` (`true`), `asserted` (an attribute to one value or a list of
  values) and `identity` (`subject`, and `scope` for a provider whose identities are not of one scope). No other
  member is accepted anywhere in the block. A client secret and a file of trust anchors are absolute paths outside
  the Nix store, read at every load of the configuration; a refusal names the member under `auth.accounts.sso` (or
  `auth.users.<id>.identities`) and never the refused value, at `check-config` as at `serve`; where a name is not
  among those known, the refusal lists the known ones.

  The routes are the account plane's: `POST /api/account/v1/sso/<name>/start` (from the page, at the origin of the
  block), `GET /api/account/v1/sso/<name>/callback` (the browser's return from the provider: a navigation that
  another site started, with a query, which no layer of Blabber refuses before the plane) and
  `GET /api/account/v1/admin/sign-in` (an administrator's view of the block, without secrets). **The redirect address
  to register with a provider is `<origin>/api/account/v1/sso/<name>/callback`**; `/admin/sign-in` shows it for each
  provider. An account that a provider sign-in makes is an imperative account (it counts against `signup.maxUsers`),
  a person as every other for the chat. Its sessions end `sessionDays` after the sign-in, by the store's clock: from
  then on every route answers `unauthorized`, the chat store's own judgement of the caller included.

  The server builds its identity providers once for a command and gives them to every load of the configuration, so
  the reload (every `authReloadMs`) reads the block and its files again: a rotated client secret or a changed setting
  takes effect at the next reload, and a provider whose settings and secret are unchanged stays the instance it was,
  with the keys it fetched. A reload that the loader refuses is published as refused, as any other. Nothing asks a
  provider at start or at a reload: a provider that cannot be reached shows at a sign-in (a `503` of the start, the outcome
  `unavailable` of the callback), so the server needs outbound access to its providers only while people sign in. The `dummy` kind exists in the suites
  only; a production command refuses it as an unknown kind.
- **Start and reload.** `serve` installs the configuration (`install`: the shared check against imperative accounts,
  Blabber's declared ids, the reconciliation, one transaction), then every `authReloadMs` reads the configuration file
  again (after its symbolic links it must be a regular file, opened without following a link and read to a bound: a
  FIFO or a device in its place is refused without being opened, so it cannot hold the reload): `reloaded(load, publish)` installs, publishes the result, then tells. A refused reload publishes its failure:
  every request that needs a credential is `unavailable` (503) until the file is repaired (`health` and `versions`
  reach no account and answer as always); the log has one line when the outcome changes. Every
  caller is judged against the published configuration.
- **One account for a person whose identity configuration assigns** (the shared module's README, "The accounts that
  nobody can sign in to", has the rules). An identity under `identities` of a declared user signs in that user and
  nothing else. What it signed in to before, an application or an account, and an account without credentials of its
  own that no identity reaches, are ended by the installation of a configuration with imperative accounts on, in
  units of work after the installing one: at a start before the listener is bound, and before a reload is published
  when its `accounts.enabled` or the identities it assigns are not those last reconciled. An application is deleted,
  and so is an account of an assigned identity that holds nothing; any other is disabled, loses the administrator
  role, its sessions and its tokens, and stays as a disabled row under its name. Whether an account holds nothing
  is also asked of the storage's retained names (`BlabberStorage.accounts`), whether or not anybody signed in to it,
  and of its indexing preference: one that has a preference of its own or an administrator's, or that a room, a
  participant, a message or a recipient names is never deleted, and a message names also the owner of each handle
  among the outlooks its post reported, which may outlast that owner's participant. The live sockets of an account
  so ended close with 4401 ("What the hub is told").

  Each such account is one line of the log, written as every security event of the plane is and by the same writer
  (`AccountPlanes.audit`, which the service cannot be built without): a JSON object with `event`
  (`account.sso.superseded`), `target`, `outcome` (`deleted`, `disabled` or `admin-revoked`), `clientAddress`
  (`installation`) and, for an account that an assigned identity signed in to, `provider` and `declared`, the id of
  the declared user. `serve` writes it to standard output after `blabber: `, as every line of the accounts:

  ```
  blabber: {"event":"account.sso.superseded","target":"alice-2","outcome":"disabled","clientAddress":"installation","provider":"corp","declared":"alice"}
  ```

  From the installation of such a reload until its publication a request of the imperative paths, and a provider
  sign-in, is `unavailable`. The users list, the sign-in of an assigned identity and an approval end such an account
  too; the line then has the client's address.
- **A declared id names one principal** (design 4.3): installing a configuration is refused, with a named error and
  nothing written, when it declares an id that `declared_ids` records as removed, or an id new to the table that owns
  chat data, unless `auth.reinstatedIds` lists it (logged when it takes effect). An id that leaves the configuration is
  recorded as removed. The rule (`DeclaredIds.check`) names no table: it asks the record of the installing unit
  (`auth.DeclaredIdRecords`: on PostgreSQL the table `declared_ids` on the installing connection, its rows locked; in
  memory a map of the composition that is replaced when the installing unit ends), so the rule's reads, its refusal
  and its writes are one unit of work with the shared check and the reconciliation.
- **What the hub is told** (`AccountLifecycle.Observed`, after the commit, by credential and account id): a session a
  sign-out deleted or a sign-in, sign-up, redemption or recovery replaced, and a revoked issued token
  (`credentialEnded`): `LiveHub.endSession` closes that session's sockets with 4401; an account whose rights changed
  (sessions or tokens revoked in bulk, disabled, enabled, activated, ended by an installation as an account that
  nobody can sign in to, its password or role changed, its declared entry,
  administrator flag or configured tokens changed or removed by a reload, the master switch) (`accountChanged`):
  `LiveHub.accountChanged` makes its sockets check their standing now, so a disabled account's close with 4401 and a
  demoted administrator's send `rooms` and no hint of a room it no longer reads. A configured token holds no socket (the
  socket is for browser sessions); a pull waiting on an ended or removed token is answered 401 at its next wake or its
  deadline, without a message. Nothing expires on the server: sessions and tokens end by these events only (shared
  README, "Session and token guarantees").
- **Not built or not given:**
  - The two limits of the shared retrieval library stated under "Search", "The preference" (R48's exceptions).
  - The live socket's standing and its readable rooms are read in one transaction (`ChatService.readableRooms` asks it
    for the caller's standing), not in one statement. One statement would not be safer: the socket uses a read
    only when the standing it checked before and after it is the same, the role the read is decided by is the one that
    read found, and the window from the read to the frame on the wire exists whatever the statement (a frame is a hint
    of a room the account could read when it was authorised, and carries nothing of the room).

## Tests

On the product branch the suites run inside the owned PostgreSQL fixture, as a role without superuser rights, and the
result that counts is the verify target:

```bash
scripts/verify blabber        # nix build .#verify-blabber: blabber (the package, with the dashboard's type check and Node cases),
                              # blabber-jvm, blabber-native, blabber-contract-native, blabber-browser, blabber-contract-suite, blabber-hm-eval,
                              # blabber-hm-server, blabber-proxy, ponygirls-blabber, shared-jvm, account-web-browser, and for the
                              # storage on ClickHouse blabber-clickhouse-jvm, clickhouse-runtime-jvm, service-auth-clickhouse-jvm,
                              # retrieval-clickhouse-jvm
nix build .#checks.x86_64-linux.blabber-jvm
nix build .#checks.x86_64-linux.blabber-clickhouse-jvm
```

**The storage on ClickHouse** has a lane of its own: `blabber/scripts/test-clickhouse.sh` runs the configuration
`ClickHouseSuites` of the server's build (`blabberServer/ClickHouseSuites/testFull`: the classes of the test sources
whose names hold `ClickHouse`, which run in no other configuration) under `nix/tests/with-owned-clickhouse.py`, which
starts a ClickHouse server of the pinned build on loopback ports with its data in a private directory and stops it
afterwards; the check `blabber-clickhouse-jvm` is that lane in the sandbox. Both target lanes also own a PostgreSQL
fixture for their `TransferContract` and `Main` cut-over cases. `ClickHouseMainSuite` is in it: `Main` in
a child JVM, as deployed, from a configuration that selects ClickHouse and has no `database` section, on a database of
the case's own (`serve` on a database that holds nothing and on the store it left, with an attach, a post and a
history through HTTP; `check-config` and `migrate` as commands; the engine's fault under a serving process; the
server killed under a serving process and started again; a server that does not answer within
`clickhouse.startWaitMs`, with a `database` section beside that is not asked; a refused password and a database the
server does not have; chat rows, account rows and an index of another layout). The selector's and the section's
cases, which need no server, are `ConfigSuite`'s (the PostgreSQL lane), with the reverse isolation: a start on
PostgreSQL asks nothing of a `clickhouse` section beside it, held where the database is away (`ConfigSuite`, without a
server) and where it answers (`PostgresMainSuite`: `Main` in a child JVM on the lane's own database, `migrate` and
`serve` to its ready line, with the section at an address where the case listens). `ClickHouseMainSuite` also holds
the store's record of the largest body over three starts ("Selecting it"). Inner loop on the host:

```bash
nix develop .#chronicle --command bash blabber/scripts/test-clickhouse.sh       # add --docker to use the pinned container
```

Its suites are the ClickHouse legs of the contracts, each case on a database and an engine of its own
(`support.ClickHouseAdapter`, `support.ClickHouseLeg`): `ClickHouseChatSuite` (the behavioural contract),
`ClickHouseChatStoreSuite` and `ClickHouseChatPullSuite` (the port's sentences), `ClickHouseStoreFailureSuite` and
`ClickHouseStoreFailureHttpSuite` (the callers' handling of the store's failures), `ClickHouseLiveSuite`,
`ClickHouseAccountsSuite`, `ClickHouseHttpSuite`, `ClickHouseStandingSuite`, `ClickHouseDeclaredIdsSuite`,
`ClickHouseChatIdentitiesSuite` and `ClickHouseBlabberStorageSuite`; the held cases of a pull and of the routes on
this storage, its steps held through the hook it is built with (`ClickHouseHeldPullSuite`, the 15 cases of the form
that goes by the store's own mark, and `ClickHouseHeldRoutesSuite`; `support.ClickHouseHeld`); what only this store
shows of a pull in two parts (`storage.clickhouse.ClickHousePullSuite`: two pulls of one participant in one step, an
attach of the session and messages between a pull's answer and its step, an archive and the absence sweep there, a
pull's work that throws after it wrote, a hook that throws or whose effect is cancelled where it is asked for a
step's unit and where it is told what a step took, a step's unit cancelled while it is open, before the step's work
began in it and after, the engine closed while pulls wait, a step that the queue of units that write refuses, a pull
beyond those the storage holds, the server killed around a step's block, a step open across a second engine's
commit, a step at its size and one at its most pulls; and the order of one participant's pulls: a pull that waits
for an earlier one whose read is open and is written after it, an earlier pull that answers empty, that fails and
that is cancelled while it reads, a waiting pull that is cancelled, pulls of other participants beside an open
read, three pulls whose reads end in the reverse of their order, and what a waiting pull holds); and
`storage.clickhouse.ClickHouseStorageSuite`,
what only that store has and what stands there for PostgreSQL's waits: two engines over one database (of two units on
one state one commits and the other is refused for another writer: two creators of a room, two posts; a pull whose
session the other process detached is decided again in its step and comes out empty), the background's admission of
its units that only read (one beyond it refused, a wait that runs out, a waiting read that is cancelled and leaves
the line at once) and a serving process's admissions, a unit held after its opening read (it reads its one state;
in one process it holds the next writing unit
and no reading one), a commit whose outcome was lost with the server down beyond the unit's deadline, the server
killed before a block is whole, the engine's two bounds of a unit, what PostgreSQL's unique keys refuse, the layout
(a second `migrate`, a store's own bucket, another layout refused), production's bucket of 1 024 across its boundary,
a room of more participants than a page, retention in the adapter's own parts, the statements of an attach, a
post, a pull and a history, and a page of messages by weight: ten messages of the heaviest body the service admits
read through the service on an engine of small answers (a history, a pull, the room list, the projection at start),
the heaviest row of a small and of the largest configuration weighed in the server's answers to the byte, a
page of such rows on an engine whose answer holds that page and not a row more, and the page over starts: a store
served with bodies of 64 KiB and started again with a limit of 8 KiB (the same reads), the store's record in its
layout row (raised by a `migrate` for a larger limit, nothing written for the same or a smaller one), a process of a
larger limit that has not migrated, a record that one answer of the engine no longer holds, and the first layout
refused. What that weight is counted from needs no server and runs with the other suites
(`storage.clickhouse.MessageWeightSuite`: every character a body and a topic may hold, every shape whose text a
message's row keeps, the page from the larger of the record and the limit, and the refusals). And
`storage.clickhouse.ClickHouseSearchSuite`, search at a chat's size: the statements of a start that projects
everything, of one that changes nothing and of one after a single message; the id prefixes as the index reads under
them; the statements of a part of retention and where its range begins (after a part, after a failed unit, after a
message stored with an earlier time, for a row of the cutoff's millisecond, after a start, in two rooms), with
production's part of 256, and a part that the engine refuses as too large (the sweep leaves the room and deletes the
other room's messages, the next pass deletes it in parts of half the size, and the part is the store's again after
the one that left nothing); a call of one source, and a start over what the index holds otherwise (stored under the
answer off without an endpoint, then under another chunk size); and semantic and hybrid search with a scripted
endpoint (the visibility table in both modes, the worker's units through the storage's index, an owner's preference
that parks and frees a message's job, a message that expires while its job is queued). The rules of what the storage
remembers of retention need no server and run with the other suites (`storage.clickhouse.RetentionPartSuite`), and
so does the background's admission by itself (`storage.clickhouse.PlacesSuite`: a waiting unit that is cancelled, a
wait that runs out, the order of arrival, a unit cancelled as its work begins, and the end of a wait made to meet
a place given back, 2 000 times by the wait's time and 2 000 times by a cancellation, with the places counted
after each). Two
things differ from the other legs, each stated by the leg:

- **The store's shape is small in the suites** (`ClickHouseAdapter.Shape`: a bucket of 16 sequences, pages of 5
  participants and 7 messages, a part of one row for retention), so that the cases cross what the adapter does in
  pages and buckets; production's values are `ClickHouseStorageSuite`'s.
- **The bound of a case is the leg's** (owner decision Q297; `ChatSuite.bound`): 60 s on the in-memory store, behind
  the store that writes later and on PostgreSQL, as before, and five minutes on ClickHouse, where every unit of work
  is a commit of the engine and the heaviest cases are the accounts' route table and 1 001 posts one after another
  ("Costs" above). One case has a bound of its own on one leg (owner decision Q327): the accounts' route table has
  15 minutes on ClickHouse, until it is measured again after S2-B4. A leg declares such a bound under the contract's
  name of the case (`AccountsWorld.bounds`), and `ChatSuite` applies to each case the bound of the case that is
  running (`boundOf`): every other case of that leg keeps five minutes, and that case keeps 60 s on the other legs. No case, no
  arrangement and no assertion differs between the legs but one: `ChatIdentitiesContract`'s case of what retention
  removed expects the names free on the stores that release them and `username-unavailable` on the one that keeps
  them (`StorageLeg.keepsIdentities`; owner decision Q294), with the refused declaration and its remedy there.

Not on that leg yet: the counterpart of `PostgresAccountRacesSuite`, and of the two PostgreSQL suites of search by
meaning these cases. Of
`PostgresSearchSuite`: that no semantic or hybrid answer tells a non-party of a direct message between others; a
message searchable from the commit that stores it and not before; a store without an endpoint queues and embeds
nothing; a scope that changes while a page is read; the configuration's answer off in every mode with its retention,
and the answer turned off between two starts; the order of equal scores by meaning (F5); a start that refuses a
message the chunk size cannot project (F10); hidden sources beyond the ranking window (U13-01, U13-07); the two
admissions of the endpoint (U13-02). Of
`PostgresIndexingPreferenceSuite`: a pause after the embedding keeps every row and a resume sends nothing again;
nobody finds a paused account's messages as a party or an administrator either; a request waiting at the change is
not sent and an answer arriving after it is neither accepted nor published; no answer differs for a hidden message.
What those two suites hold of PostgreSQL's own (the schema's role, the plan of a query, the row locks of a preference
change) has no counterpart on this store. On this leg from them: the visibility table in both modes, the worker's
units, a preference that parks and frees a job, a message that expires while its job is queued, and a start over
what the index holds otherwise.

**The start of the index with an embedding endpoint** ("Search", "The identity of the embedding service") is one
contract, `IndexStartContract`, with eleven cases on each store: `MemoryIndexStartSuite` and
`PostgresIndexStartSuite` in the JVM lane, `MongoIndexStartSuite` in the MongoDB lane, and
`ClickHouseIndexStartSuite` in the ClickHouse lane. The in-memory leg reads a snapshot of the jobs and publications;
it has no stored profile registration or incompatible layout, so the test opening provokes the profile refusal
inside the real ledger unit. Its cases run the code `Main` starts with (`IndexStart`: the
store's record of manifests, the shared embedding service over HTTP, the storage it builds, the worker and the query
client it makes) against a controlled embedding service on a loopback port (`support.ManifestServer`), which reports
the manifest a case gives it, embeds in that manifest's dimensions and stamps its answers; a case is a store and one
process after another on it. They hold: a first start with a reported identity adopts, embeds everything the store
holds and finds it by meaning, and a second start keeps the manifest, queues no job and asks for no vector; a start
after the manifest changed, in its revision and in its dimensions, adopts, embeds every source again, counts what is
not embedded again as pending and ranks no vector of the earlier manifest, and the record holds every adoption; the
switch from a declared identity to a reported one with the same seven values embeds nothing and supersedes no job (a
job that a failed attempt had returned is the same row after the start, by its id, profile, state and count of
attempts, and then completes), also while the service cannot be asked (the saved manifest stays bound unverified, no
job is superseded, and the binding is verified once the service answers); with nothing saved and no answer the start fails `model-identity-unknown`, and the layout
alone asks nothing; a reported identity is held against the settings at start with the configuration's failure, and
a credential that cannot be read fails the start whatever is saved; while a server runs and its service reports
another manifest, indexing attempts fail with their back-off, Semantic and Hybrid are unavailable, Lexical answers,
no request for a vector reaches the service and what was published stays, until the service reports the bound
manifest again or a restart adopts; the order of a start (a layout that fails ends it before the service is asked;
the service is asked while no unit of work of the store is open; the adoption is written in the unit that
initialises the index under the manifest's profile, so a start that fails in that unit after the record, and one
that the store refuses in it, leave no adoption); a start whose saved adoption another start replaced while the
service was asked fails `conflict`, and the next one decides on what it finds; and a store that a release before
the record indexed under a declared space adopts that manifest first and embeds nothing again. The watch of a binding has an interval of 50 ms in these cases, given
through the start's timing; `ConfigSuite` holds production's (30 s, and 10 s for a request for the manifest) and the
two kinds of `retrieval.embedding` with their refusals. `PostgresMainSuite` and `ClickHouseMainSuite` hold that
`Main` starts by that code: `migrate` and `check-config` with an endpoint that nothing serves, the failure line of a
`serve` without a saved manifest, a message embedded and found by meaning through HTTP under a reported identity,
with the lines of an adoption and of a kept manifest, and the hold on the wire: once the service reports another
manifest, a semantic and a hybrid search are answered 503 with the code `unavailable` and the message "query
embedding failed", written out in the cases, and a lexical search as before.

**The Models view** ("The Models view") has `PostgresModelsMountSuite`: the start by `IndexStart` against the
controlled embedding service, the recorder it gave both clients, `ServingModels` over the PostgreSQL storage's
measurements under a clock the case moves, and the real routes with the account layer. Its cases: a posted message
embedded and a search by meaning, written at the minute boundary and answered (one completed call of each purpose,
one message embedded of one); the index as the view counts it (a sender whose indexing is off in none of the four
numbers) across a restart under another manifest; who reads (nobody; every kind of credential that is no live
browser session, each with what it is answered: an unknown token, a person's, an administrator's and a service
account's configured token, a disabled account's, an issued token without a cookie, a revoked one, a session cookie
with a forged value, the cookie of a session that was signed out, a token beside the cookie; a session that names
another version, another host or another origin; none of them reading anything; a person's session without the
actor and with another account's actor, and an administrator's; the cookie renewed, the request log's rows);
Blabber's refusals of a path, a method, a query, a failing store and a failing answer; a session that ended while the
readings were read, also where the read failed; the hold counted as `model-identity`; a server without an endpoint,
which has no loop, and which reads nothing of what a server with one wrote before it. `PostgresMainSuite` holds it
through `Main` in a child JVM (a start that says nothing of it, the refusals of nobody and of a token, and the minute
in progress that a stopped server leaves, under one writer, with its worker's call and its searches'),
`ClickHouseMainSuite` that a server on that store says that it has none and answers the paths `not-found`, with an
endpoint too, `WebRootSuite` the three files of the shared module among the entry points, and `tests-native` the
route on the native executable without an endpoint. What the page does with the answers is the dashboard's Chromium
case file `models.browser.ts`, whose page origin answers with the plane's example answers; the page on a real
server's answers, after a minute boundary of the packaged executable's own loop, is the integration driver's
scenario `models-view` (`integration/README.md`, part C), run by hand and on the landing tree of a change of the
mounting.

The dashboard's own cases (`web/README.md`, "Tests"): its Node cases run in the build of its package
(`nix/pkg/blabber/web.nix`), its Chromium cases in the check `blabber-browser` (`nix/tests/blabber-browser.nix`), both
against the contract suite's in-memory service; `WebRootSuite` holds the server's part (the web root).

The check `blabber-jvm` first asserts the runner's refusals, then runs `blabber/scripts/test-postgres.sh` under
`nix/tests/with-owned-postgres.py`, which provisions the database `blabber` for its own role and names it in
`PONYGIRLS_TEST_DATABASE_BLABBER`. The runner binds itself to that fixture: it refuses (exit 2, before sbt starts) a
run outside a marked fixture root, a descriptor that does not name the fixture's own `blabber` database as its
`provider.json` records it, a password file outside the fixture root, a cluster that is not running on the recorded
port, and any database named through `BLABBER_TEST_JDBC`, `BLABBER_TEST_DB_USER` or `BLABBER_TEST_DB_PASSWORD_FILE`.
Inner loop on the host, from the repository root inside `nix develop .#backend`:

```bash
"$(nix build --no-link --print-out-paths .#service-test-fixture-tools)/bin/with-service-postgres" bash blabber/scripts/test-postgres.sh
```

On this unit's branch the runner is still the pilot's, which creates a throwaway cluster of its own:

```bash
nix develop .#backend --command blabber/scripts/test-postgres.sh
```

`domain.OutlookRuleSuite` is the table of ruling R25 over `Outlook.of`, every row and the precedence between rows.
Search: `application.SearchContract` runs on memory, PostgreSQL, MongoDB and ClickHouse. The batching pull suite
also registers it, using the plain memory fixture for the cases that open a profiled store. The contract covers the
query's room id-prefix hints and their role in delivery checks, a profiled index's refusal of a source with one chunk
beyond the library's bound (U13-06), and startup reprojection when indexing switches from off to on with an
embedding profile. The configuration and chunking sides of U13-06 stay in `ConfigSuite` and
`retrieval.ProjectionSuite`, which need no store. Whether the index prunes out-of-prefix rows is store-specific:
`storage.clickhouse.ClickHouseSearchSuite` checks ClickHouse's pruning for a narrowed hint. The contract also holds the visibility table (every kind of caller against every kind of message, direct messages in an archived room included, with the service's
`othersDirect` setting on and off, `total` and `pending` included), the comparison of every answer a non-party gets with
and without a direct message between others, the order of the refusals (R38), the scope limit, paging, expiry and
retention, a rolled-back post, the configured answer off, blankness and NUL (R37), the units of work of a start and the one call
of the index each makes for its messages (and the calls of a batch heavier than a bound, a part each: the worlds of
those two cases give their indexer small bounds, `PartBounds(1024, 10)`, which a few short messages cross; that a
server's indexer has `PartBounds.Production` is `ConfigSuite`'s, and what holds at those values, 1 MiB and 100,000
chunks, is `retrieval.MessageIndexerPartSuite`'s, without a store), and equal scores across a digit
boundary with and without a hidden message before them (F5); `storage.SearchPortContract` holds the same table (both settings) and
comparison for Semantic and Hybrid with a scripted endpoint (before and after the worker) as one contract with a leg on the
in-memory store, PostgreSQL and ClickHouse (`MemorySearchContractSuite`, `PostgresSearchContractSuite`,
`ClickHouseSearchContractSuite`); `storage.PostgresSearchSuite` holds, of PostgreSQL's own, hidden sources nearer to the
query than every visible one and more than a small ranking window, the statements of a semantic query (no count of the
namespace, no index walk), the transaction of a post, the purge by retention inspected in every table of the library,
the worker's back-off on the service's clock, a server without an endpoint, the two admissions of the endpoint with the
document slot held on a scripted transport, the configured answer off (nobody finds or counts, nothing sent, and off
after an earlier run that indexed), equal scores of Semantic and Hybrid across a digit boundary (F5), a start refused by a retained
message the configured chunk size cannot project (F10), the recheck of the caller after the query's wait, the fixed `unavailable` texts, commits during the query's embedding and between the scope's
reads, and the schema's installation by a role without superuser rights. A service clock that
drives the worker starts at the time of the run (the library judges a claim's expiry by the real clock). One
behavioural contract (`server/src/test/scala/blabber/application/*Contract.scala`) runs against all four stores,
with callers of both credential kinds; `PostgresSemanticsSuite` holds what only
PostgreSQL can show (row locks, commit order, races of posts, says, topics, archives and read marks, schema refusals, the
two admissions); the refusal of a row that breaks an invariant by itself is asked of every store through the port
(`ChatStoreContract`: every such departure that a primitive can ask for, each refused and nothing of its unit kept) and of the shared checks
clause by clause (`storage.RowChecksSuite`); the HTTP suites run the real routes with the account layer as `Main` wires it (`auth.AccountLayer`),
its people signed in with their invented passwords on the account plane, on the in-memory store and the shared
module's in-memory account store, once behind an Ember listener built as `Main` builds it. `AccountsContract` (both
stores, `MemoryAccountsSuite` and `PostgresAccountsSuite`, the PostgreSQL one with the shared tables and Blabber's
installation in the same database) holds the table of every route against every kind of caller (none, an unknown
token, a token, an administrator's token, a person's and an administrator's browser session, an ended session, a
revoked issued token, a disabled account, a token beside a session, another host, another origin, a write without an
origin, no actor, another account's actor: status, code and reason, and that a refusal wrote nothing), the
administrator's power on a browser session only, bearer secrets refused as passwords (sign-in, sign-up, password
change), the sign-in window's `Retry-After` on the controlled clock and its one window across the master switch, pulls whose credential ends while they wait (401 and
no message at the wake or the deadline), callers that stood at the route's last check and are refused by the store's
transaction, which writes nothing (an issued token revoked, a session signed out, a configured token removed and an
administrator demoted right before that transaction starts, a barrier of the store),
live sockets ended or changed by a sign-out, a replacing sign-in, a disabled
account, a demotion and a promotion, reloads that remove a user and that fail, the account plane, and the accounts
that an installation ends once configuration assigns their provider identity to a declared user (a start on a storage
that holds an application, an approved account nobody signed in to and an account in use, with the lines of its log;
a reload, which has ended the account before it publishes; the account's live sockets).
`PostgresAccountRacesSuite` the caller's standing in the transaction that uses it (an administrator demoted or signed
out while its archive waits for the room's lock, held by another transaction; during search's embedding wait and
between the query vector and the page's transaction), behind barriers of the store and the scripted endpoint;
three contracts of the storage composition run on the in-memory composition and on PostgreSQL, each through the
routes over the storage `Main` builds: `StandingContract` (a unit's judgement of each kind of credential, each way it
ends, the administrator's role, another authority under one secret, a reload between two judgements, a unit that judges
where no second unit can begin, and sign-ups beside chat requests, many times), `DeclaredIdsContract` (the binding of
declared ids: what the start and a reload record, a removed id and one that owns chat data refused unless reinstated,
a refused installation and a refused step of the record leaving nothing, two installations at once) and
`ChatIdentitiesContract` (each of the five places of chat data retains an id against a sign-up; what retention
removed is free again; a room's creator stays); `PostgresIndexingPreferenceSuite` the preference's cases
of ruling R48 (a pause keeps every row; from the change on nobody finds or counts; nothing of a paused account reaches
the endpoint, also a request queued at the change, and an answer arriving after it is not accepted; a resume sends
nothing again; no answer depends on a hidden message; a change waits for no room and no other account). The live hub's
visibility cases (`LiveContract`) run against both stores, with a stand-in for the account system's standing; the
socket's protocol (`LiveSuite`) behind the Ember listener with real sessions, with a WebSocket client that answers
nothing by itself. Time is injected (`ManualTime`): no case waits for a limit, a presence window or a retention period.
What the port says of a pull is `ChatPullContract`, through the port alone on three stores: the in-memory store,
PostgreSQL, and `BatchingPullStore` (test sources), which over the in-memory store does what the port allows and
neither of the two does: it reads a pull's answer in one state and writes the acknowledgements that wait in one unit
of work later, each pull answering when that unit has ended. The suites named `Batching…` are that third leg: the
behavioural contract, the store's contracts, the contracts of a failing store, and the route, account and live suites
run on it unchanged. What those legs show is that every case holds when each pull's acknowledgement is written in a
unit of work after the one that read its answer; they place nothing between the two. `BatchingPullSuite` does: it
holds the steps back and puts a post, a detach, an archive, a returning session, the end of a credential or a
cancellation between a pull's answer and its acknowledgement, through the port and through the service, and
`BatchingRoutesSuite` fails one step under two requests. The test store has two modes, for the two things a store can
tell the rule when it writes. In the first (the legs named `Batching…`, `BatchingPullSuite`) it knows nothing of what
was written since a pull's answer: the rule compares the participant and the head, and decides the pull again for
every message stored in between. In the second (`BatchingPullByMarkSuite`, and `BatchingByMarkChatPullSuite` for the
port's contract) it keeps a count of the writes of each participant that are no acknowledgement, as an adapter keeps
one with the participant's row: a pull whose participant has the count it had before the answer was read stands
beside a message stored meanwhile, and any other is decided again. The held cases run in both modes; where the modes
differ each has its own case (a message in the gap: decided again, or standing with the acknowledgement of the
answer's state; a cursor beyond the head, where the roster and a returning session's cursor are the answer's `next`;
an attach of the session as it is with no message stored, which only the count tells). `EmberSuite` has no such leg: a client that disconnects cancels a pull where it waits outside the
store, between two reads, on every store alike; a cancellation that meets a pull inside the store is the held case.
The script gates the JUnit XML with `scripts/junit-gate.py` and prints the counts of the whole run, of the suites on
PostgreSQL (class names containing `Postgres`) and of the others. Without the script's database environment the
PostgreSQL suites fail; they never skip.

`nix build .#checks.x86_64-linux.blabber-native` asserts that the packaged executable is a static ELF, then runs
`scripts/test-native.sh` under the same fixture with the same binding (and refusals): `server/tests-native` drives the
executable over loopback HTTP on the fixture's database as its role without superuser rights (migrations, a token of
an administrator's account as an ordinary token, the limits `whoami` reports, a long poll whose client disconnects, an
activity of ruling R24 and its outlook, a refusal with a reason and one without, a bearer caller's refused upgrade to
the live socket, a person's password sign-in on the account plane and an administrator's browser session, the
person's token as a password refused as a wrong password is, a bearer token on the account plane unauthorized, and a
second server with a web root serving its index page, a hashed asset and a missing file with the page's headers). The
same file runs against the JVM jar when `BLABBER_SERVER_COMMAND` names a script that runs it.

`nix build .#checks.x86_64-linux.blabber-contract-native` runs the contract suite's real-server world
(`contract-suite/tests/real-server.acceptance.ts`, every case it registers: 140) against the package's native executable
on the same fixture's database: `contract-suite/tests/run-real.sh --server EXECUTABLE --owned-database` makes the
instance with `pilot-server.sh` on that database and starts it with `check-config`, `migrate` and `serve`. Its header
comment says what it establishes and what not; the cases the real-server world does not register are listed in
`contract-suite/README.md` ("Not run against the real server"). The same cases run against the JVM jar on demand
(`contract-suite/README.md`, "Running").

```bash
nix develop .#backend --command blabber/scripts/test-pilot-server.sh
```

checks `pilot-server.sh`: usage errors, a zero-padded port, a database given at `init` (the options together, its
refusals, no cluster, the configuration naming it), `run --server` refusing what is not an executable, the account type
of `add-user` (`human`, `agent` with `--agent`), eight concurrent `add-user` calls for one id and for
different ids, and that a `run` stops the PostgreSQL process it launched and neither one that ran before nor one
that replaced it, while the run served or while it still waited for its own; with stub servers, that a server ignoring
`TERM` is killed after its grace and the run fails, that `TERM` during `migrate` ends the migration and starts no
`serve`, and that a `serve` ending by itself fails the run, each leaving no child and the cluster stopped.
