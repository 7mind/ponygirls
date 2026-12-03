# Chronicle server

Internal session archive: Scala3/http4s, explicit distage constructor graph, Lifecycle-managed startup, PostgreSQL FTS+pgvector, Baboon Scala/TypeScript codecs. Collector and dashboard are independent consumers of `CONTRACT.md`.

## Build and verification

Pinned toolchain: sbt2.1.1, server Scala3.9.0, generated-only Scala2.13.18, Izumi1.2.25, Baboon0.0.200, PostgreSQL18.6+pgvector0.8.7. Generated Scala runtime contains Scala2 `do/while`, so it compiles separately under `generated/.build`; server remains Scala3. Circe/cats/http4s use their2.13 artifacts consistently at this boundary. Izumi macros require `-Yretain-trees`. Scala3.10.0 was tested and rejected: PluginDef's ForcedRecompilationToken macro expands to an incompatible singleton type (retained sanitized failure in `server/scala-3.10-izumi-repro.log`). Scala3.9.0 is the newest compatible stable3.9 release verified.

```bash
export SBT_LAUNCH_JAR=/path/to/sbt-launch.jar
./scripts/sbt.sh compile assembly
# Complete backend suite on fresh owned clusters; PostgreSQL cases execute, never skip:
POSTGRES_HOME=/path/to/postgresql-with-pgvector ./scripts/test-postgres.sh
BABOON=/path/to/baboon ./scripts/generate.sh
# No JVM fallback; actual native executable:
GRAALVM_HOME=/path/to/graalvm ./scripts/native.sh
```

The active sbt build lives at the repository root. `scripts/sbt.sh` selects
`chronicleServer`; it does not create a second dependency universe. Other project
IDs are `contracts` (Scala2 generated code), `losslessJson`, `manureStorage`, and
`root` (aggregate). From the repository root, use
`nix develop .#backend --command bash scripts/backend-sbt.sh testFull` for aggregate
JVM tests or pass `losslessJson/testFull` and `manureStorage/testFull` for the foundation
modules. In sbt2, `test` is incremental; `testFull` executes every suite.
`nix build .#checks.x86_64-linux.shared-jvm` runs the complete shared-module
suites (including `losslessJson`) offline on an owned PostgreSQL cluster;
`manureStorage` runs in `manure-backend`.
Chronicle tests fork with `chronicle/` as their working directory so existing
fixture/config paths retain their meaning.

Assembly: `target/chronicle-server.jar` (relative to `chronicle/`); native executable: `target/native/chronicle-server`. sbt/coursier standard caches are used (`~/.sbt`, `~/.ivy2`, `~/.cache/coursier`); Nix integration supplies project-local cache homes and repository override/offline settings. No downloads are performed by the service. Generated sources are checked in and regenerated with pinned executable checksum and model lockfile. `models/chronicle.baboon` is the only self-contained API schema (1.9.0); edit it in place for this owned deployment. No retained-version codecs, conversion chains or post-generation rewriting are used.

Run commands inside the pinned shell (`nix develop .#chronicle --command bash -c '<commands>'` from the
repository root). It supplies Python, PostgreSQL/pgvector, Node, the pinned Chromium and font configuration.
On a fresh checkout, provision the locked JavaScript dependencies with `npm ci` in `chronicle/web`,
`chronicle/collector` and `chronicle/cli` using an approved registry or cache; this replaces local
`node_modules` without changing the lockfiles. Missing prerequisites are failures to report, not reasons to
skip suites.

### Verification

Three levels, each with one command from the repository root:

- **Package gate** — `nix build .#chronicle`. The package builds only after the fast backend subset and the
  protocol check pass, and its dashboard and collector builds run their typecheck and Node tests. The fast
  subset is the explicitly named parser/codec/pure/dummy suites in `scripts/fast-suites.txt`, run by
  `scripts/test-fast.sh`, which clears the PostgreSQL URL so that accidental PostgreSQL use fails rather than
  skips. A built package is not evidence that the full backend or browser suites passed, nor of native
  behaviour.
- **Full verification** — `scripts/verify chronicle`. It builds `verify-chronicle`, a set of exact-input Nix
  checks: the package, the complete backend suite on owned PostgreSQL clusters (`chronicle-backend-full`), the
  dashboard Chromium suite (`chronicle-browser`), the dashboard, collector, CLI and protocol checks, the
  relevance-evaluation unit tests (`chronicle-eval`), the NixOS/Home Manager module checks, the shared JVM
  modules, and the suites of the ClickHouse storage with those of the engine under it, each on an owned ClickHouse
  server (`chronicle-clickhouse-jvm`, `clickhouse-runtime-jvm`; "Storage on ClickHouse" below). A check whose inputs did not change is reused from the store; that is the same proof, obtained
  earlier. The script lists the built and reused checks and the case counts of the built ones. This is the
  evidence for a finished task (repository-root [`AGENTS.md`](../AGENTS.md)).
- **Inner loop** — `nix develop .#chronicle --command chronicle/scripts/test.sh [part...]`, parts `backend`,
  `clickhouse`, `fast`, `web`, `browser`, `collector`, `cli`, `codecs`, `eval` (default: all but `fast`, which
  `backend` contains; `clickhouse` is the runner of `chronicle-clickhouse-jvm`, `scripts/test-clickhouse.sh`). It runs the same runners outside the sandbox, the parts concurrently, and prints one line per part
  with its log under `chronicle/target/test-runs/`. For one runner: `bash chronicle/scripts/test-postgres.sh`
  (complete backend suite in parallel groups, one owned cluster each; `CHRONICLE_TEST_GROUPS=1` runs it
  serially), `scripts/sbt.sh 'testOnly chronicle.SuiteName'` from `chronicle/` for one suite (without
  `CHRONICLE_TEST_JDBC` its PostgreSQL cases are skipped), or from `chronicle/`
  `TSC="$PWD/web/node_modules/.bin/tsc" ./scripts/test-codecs.sh` for the protocol fixtures. The inner loop
  does not replace full verification.

Individual checks are built with `nix build .#checks.x86_64-linux.<name>` (for example `chronicle-backend`,
the fast subset, or `chronicle-protocol`); `nix build .#chronicle-native-dev` is compile-only and implies no
test pass. Nix reuses a check only for identical inputs: dashboard-only changes reuse the backend and native
checks, collector changes do not rebuild the server, test-only changes reuse native compilation. Nix
trusted-builder and cache assumptions apply; explicit service-package overrides remain the operator's
responsibility.

On demand, not part of full verification; run them when you change what they guard:

- indexing worker recovery against a native executable: [`tests/README.md`](tests/README.md);
- the CLI against a real server: [`cli/README.md`](cli/README.md), section "Build and verification";
- the collector of main `0aedcfa8`, unmodified, uploading through `/api/ingest` to a server built from the tree (new
  session, append, rewrite, a body above the server's bound) and the tree's CLI reading every revision back:
  [`scripts/test-main-collector.sh`](scripts/test-main-collector.sh), whose header has the invocation; run it when
  the ingest path or its storage changes;
- the heap of indexing jobs: synthetic sessions up to the owner's 556 MB shape, each indexed alone by the native server
  in `serve`, with the job's measured live heap against the claim estimate of the indexing budget:
  [`scripts/measure-index-heap.sh`](scripts/measure-index-heap.sh), whose header has the invocation; run it when the
  estimate or what an indexing job retains changes;
- the S2 acceptance runs of part uploads (1 GB with the S2 → S1 rollback, ≥ 4 GiB, a session growing while it is
  indexed, the old collector against the S2 server; bounded heaps, the `/api/versions` probe, wall time, WAL and disk):
  [`scripts/test-upload-bounds.sh`](scripts/test-upload-bounds.sh), whose header has the invocation; run it when
  uploads, their storage, the oversize guards or the collector's part uploads change;
- semantic legs crowded by ≥ 200,000 invisible index entries (in-flight, then rolled back) on a 300,000-row archive,
  through MCP and the browser protocol: complete windows or `unavailable`, never short:
  [`scripts/test-ann-budget.sh`](scripts/test-ann-budget.sh), whose header has the invocation; run it when the semantic
  legs, their budgets or their second pass change;
- the CUDA embedding runtime: [`docs/cuda-validation.md`](docs/cuda-validation.md) (`scripts/test-cuda.sh`);
- the relevance workflow's controlled real-server and live-provider legs: [`eval/relevance/README.md`](eval/relevance/README.md).

### Controlled search relevance experiments

[`eval/relevance/README.md`](eval/relevance/README.md) describes the isolated
HTTP/MCP ingestion, publication preflight, lexical retrieval traces and exact
source-citation scorer. Its synthetic corpus includes distractors, pagination,
held-out tasks and inaccessible sources. Scripted providers and evaluator gold
controls verify workflow plumbing, not agent reasoning or semantic relevance.
Real-agent trials need an enforced tools-only boundary. Tokenfactory trials have
no token/cost caps; runtime deadlines and runaway-loop safeguards are separate
execution controls. Do not tune ranking without reproducing and classifying a
retrieval failure on fixed inputs.

### Nix dependency lock

From the Ponygirls repository root:

```bash
nix build .#chronicle
nix build --no-link .#packages.x86_64-linux.chronicle.offlineAssemblyCheck
nix run .#chronicle-update-sbt-lock -- "$PWD/deps.lock.json"
```

Pinned Squish reconstructs the Coursier cache from the repository-root `deps.lock.json`, verifying each public artifact separately. The compiler build uses a fresh home, offline Coursier and a file-only Maven repository, including launcher bootstrap; Nix fetches the locked artifacts before that build. The pinned sbt launcher, Graal toolchain, native flags and PostgreSQL-required checks are unchanged. Squish's default sbt/JDK are not used.

The update command runs the common repository-root `lockfile-config.json` only in a disposable filtered source copy, with separate tool/bootstrap and project caches. Never run the upstream generator in a working project: it deletes build targets. Failures before publication leave the selected lock untouched, and failed work is retained. After interruption or a cleanup failure, inspect the destination before retrying: atomic publication may already have completed. Review the lock diff and rerun the offline/native checks after dependency changes.

Consumers with a dedicated package set should use `ponygirls.lib.mkChroniclePackage { pkgs = chroniclePkgs; }`, which supplies the pinned Squish library without changing that package set. Update an existing direct caller and its Ponygirls pin together; an older pin does not expose this factory.

Native metadata is in `server/src/main/resources/META-INF/native-image/chronicle/` and preserved by assembly (JDBC reflection/service loader, SQL resources, TLS/security providers). `scripts/native.sh` consumes explicit `CHRONICLE_NATIVE_IMAGE_FLAGS` as whitespace-separated extra arguments. Nix Linux uses the supported Graal musl toolchain with `--static --libc=musl`: the glibc Graal distribution's static-libm/dynamic-libc combination failed final C linkage against glibc2.44 (`_dl_x86_cpu_features`), also reproduced independently using C `log2()`. This is a toolchain boundary, not a JVM fallback or an application workaround. Standard non-Nix Graal installations may leave extra flags unset. Root integration owns native binary workflow verification; compilation alone does not establish runtime compatibility.

Tests classify cheap blackbox contracts and controlled local communication separately. A contract suite is written once and executes against the hand-written in-memory doubles and against PostgreSQL, through one test adapter per backend (`MemoryAdapter` and `PostgresAdapter` in `server/src/test/scala/chronicle`), which gives each case an empty store and, on request, a store that fails a chosen operation with a storage failure of a chosen class (`ContractStore.failing`: the in-memory double raises the class; PostgreSQL ends the operation's statement with the SQLSTATE of the class, or loses the reply to its COMMIT, and the production classifier makes the failure). Leases and holds are judged by the store's clock, never by a caller's: the in-memory archive takes its clock at construction, and a case moves store time forward through its store (`ContractStore.advance`: in memory the clock moves, on PostgreSQL the stored ends of leases and holds move back; `ContractStore.now` reads the clock, `ContractStore.job` a job as the store keeps it); the full-verification script requires real PostgreSQL, never silently substitutes the dummy. Additional actual HTTP/WS tests use the production graph; OpenAI simulator tests require no live models. Only synthetic transcripts are used.

## Dashboard navigation

Authenticated sessions open on Search, including after sign-in or account changes.
The Archive and Activity view bars hold a table options menu for fitting
width/content and selecting columns; resizing remains available on each header.
Search results load cursor by cursor as the page scrolls and end with an explicit
marker; there are no numbered pages. A result expands in place to show its source
matches with context.

## Configure and run

Copy `config.example.json` outside the store, provision PostgreSQL database/role and pgvector extension permission, then:

```bash
java -jar target/chronicle-server.jar password-hash < /protected/password-input > /protected/password-hash
java -jar target/chronicle-server.jar serve /protected/config.json
# or the identical native CLI:
target/native/chronicle-server serve /protected/config.json
```

Password helper reads one stdin line (interactive console input is not echoed), outputs `pbkdf2-sha256$600000$BASE64_SALT16$BASE64_DERIVED32`; never pass passwords on argv or put credentials in Nix strings. Restrict credential files to the service account. Endpoint credentials and DB password are required files; explicitly empty model credential files omit Authorization. Model endpoints are full operation URLs. HTTPS with Secure cookies is the default deployment policy; terminate TLS at a trusted reverse proxy and configure EXACT external Origin. Do not expose an unencrypted listener beyond the trusted host/network. Serve UI from explicit `CHRONICLE_WEB_ROOT` (packaged wrapper sets it), same origin as APIs; static file paths are contained including symlinks. API paths are not SPA fallback routes.

For deliberately trusted private-network HTTP, set the exact external Origin and opt in explicitly (all other JSON fields remain required):

```json
{"listenHost":"127.0.0.1","listenPort":47330,"allowedOrigin":"http://192.168.50.10:47330","secureCookies":false,"allowInsecureHttp":true}
```

`allowInsecureHttp` defaults to `false` when omitted. Without it, non-Secure cookies remain restricted to HTTP with both a loopback listener and loopback Origin. The opt-in does not restrict hosts to RFC1918 addresses: the operator must ensure the network is private/trusted. Plaintext exposes passwords, session cookies, tokens and archived data to network observers; prefer TLS. The session cookie is then `chronicle_session`, without the HTTPS-only `__Host-` prefix of the `__Host-chronicle` that HTTPS deployments set (the server reads only its mode's name), and retains HttpOnly and SameSite=Strict, but must omit Secure for HTTP. Exact-Origin/CSRF and cookie/bearer separation remain enforced. For NixOS use `smind.services.chronicle.allowInsecureHttp = true` with an `http://` `publicUrl`; the module selects non-Secure cookies only for HTTP, retains a loopback backend and opens no firewall ports. Existing `loopbackDevelopment` remains loopback-only. Rebuild the packaged native server from patched sources before deploying this new field; changing JSON alone cannot update an old binary.

Users are stable IDs/logins in config (an ID of 1 to 128 characters, a login of 1 to 128 characters without control characters; another configuration is refused); runtime registration exists only as the opt-in imperative accounts below. Password hashes use the shared `ponygirls.auth.Password` format; Chronicle's CLI remains compatible. Restart applies config changes, persistently removes browser sessions for disabled/removed users or changed password hashes, and live enabled checks prevent disabled users' data being shared. Browser sessions and hashed agent tokens survive ordinary server restarts. **New browser sessions have no server-side idle/absolute expiration**; `sessionTtlSeconds` remains a legacy JSON/constructor compatibility input and does not control authorization lifetime. The host-only HttpOnly cookie uses the shared400-day browser persistence interval and refreshes on authenticated settings/use; a browser can still cap/evict it. `/api/session/refresh` only revalidates and refreshes that cookie, not a server TTL. Migration020 deletes expired legacy sessions before promoting still-live ones to nonexpiring sessions; expired/logged-out sessions require fresh sign-in and are never revived by restart or refresh. Since migration 034 the browser sessions are rows of the shared account library's table `ponygirls_account_sessions` (the tokens stay in `ch_tokens` until their own move), each bound to the password hash it was made with, and `ch_users` is the projection of the directory that every check of a session or token also reads; the move, its offline step and its way back are in [operations](docs/operations.md#browser-sessions-on-the-shared-account-tables-migration-034).

The common login/settings boundary is `/api/account/v1` ([contract](CONTRACT.md#account-http-v1-independent-of-baboon-domain-version)). Settings lists immutable configured tokens and lets the owner issue/revoke runtime tokens using Chronicle's `Ingest`, `Read`, `Raw` scopes; Raw requires Read. Browser sessions never authenticate as bearer tokens, and bearer tokens cannot access settings. Both HTTP and existing WS token mutations share the owner mutation lock and enforce current session/user authority. Account mutations also bind the displayed user’s `actor` to the cookie owner through `X-Account-Actor`, preventing a different-tab account switch from redirecting an action. Issued secrets are returned once, never recovered from list/receipt responses. Do not automatically retry HTTP mint after a lost acknowledgement: refresh the list, revoke the uncertain token, and deliberately issue a replacement. WS request-ID receipt/replay semantics remain unchanged. Password sign-in, on both login routes and with imperative accounts on or off, is limited per client (10 attempts a minute that do not end signed in; an IPv6 /64 is one client) and its verification bounded (two at a time, sixteen waiting, then 503 with `Retry-After`) ([sign-in limits](CONTRACT.md#account-http-v1-independent-of-baboon-domain-version)); a connection from a loopback address is taken to be the local reverse proxy, so its `X-Forwarded-For` is believed (the right-most element is the client): an edge that forwards to the loopback listener must overwrite any forwarding header a client sent (the Nix modules' proxies do), and the backend port must not be reachable by untrusted local users, who could otherwise choose their bucket. The proxy must preserve the external Host header matching `allowedOrigin` for account routes.

**Imperative accounts (off by default).** `accounts.enabled` in the server configuration ([keys](CONTRACT.md#server-json-config), [routes and semantics](CONTRACT.md#imperative-accounts-self-signup-admin-enrollment)) is the explicit master switch for accounts created at runtime: self-signup (`accounts.signup.enabled`; with `requireApproval`, the default, an application has no access until an administrator approves it), administrator invitations (`accounts.enrollment.enabled`), TOTP-based password recovery, optional TOTP at login, and administration by users with `users[].admin` or an imperative admin flag. Configured users are unchanged: their credentials stay in configuration and they cannot be edited through the API. An imperative user is a regular Chronicle user — own archive, tokens, group invitations by its username — so enabling signup without approval admits everyone who can reach the origin; an administrator should confirm an applicant's identity out of band, because username and e-mail are self-asserted and never verified. Usernames are permanent and never reused, including ids and logins of users removed from configuration; a configured id/login that collides with an existing imperative account fails startup. **Master off suspends**: imperative users cannot sign in, their sessions are deleted at the next start and their tokens are refused but kept; switching it on again restores them. Setting only `signup.enabled`/`enrollment.enabled` to false stops new accounts and invitations and leaves existing accounts working. To destroy an account's access rather than suspend it, disable it in user management. The CLI `login` cannot supply a TOTP code, so an account that requires TOTP at login uses API tokens for the CLI. Operational notes: the key file (`accounts.keyFile`; the Home Manager module provisions `credentials/accounts.key`, the NixOS module loads `accounts.keyFile` as a systemd credential) is a runtime secret like the password-hash files; the reverse proxy must set `X-Forwarded-For` for per-address limits (the Nix modules do); rolling back to a server older than this feature disables imperative users until the newer server starts again.

## Storage on ClickHouse

`chronicle.storage.clickhouse` (main sources of the server) is the beginning of Chronicle's storage on one ClickHouse
server, on the shared engine (`shared/clickhouse-runtime`; owner decisions Q252, Q261). Its design is
`docs/drafts/20261201-1717-chronicle-clickhouse-design.md`; this is that design's slices A0, the skeleton, and A1,
ingest and the reads of a session. **No configuration selects it and `Main` does not name it**: PostgreSQL is the
only store a deployment can run on until the design's slice A7. Its code names no PostgreSQL class, `java.sql` type
or SQL of PostgreSQL.

```scala
val engineConfig = EngineConfig.production(Endpoint(uri, database, user, passwordFile))
ClickHouseEngine.resource(engineConfig)                                                    // one for a process and a database
new ClickHouseStorage(engine, config, catalog, runtime, StorageLimits.of(engineConfig))   // ArchiveLifecycle & AccessEpochs & SessionArchive & SessionReads, as far as built
```

**What exists.**

- `ChronicleKinds`: every kind of row that Chronicle is to keep in the database's `control` table (49, the design's
  section 2.2), each with its key's components, what its body and its typed columns hold, what it replaces in
  PostgreSQL and which slice fills it. All begin with `ch.`; the shared account adapter's `account.` and the
  retrieval adapter's `retrieval.` are not Chronicle's. A key's components are joined by `/` and written so that no
  component holds one: a text with `%` as `%25` and `/` as `%2F` (the empty text as `%`), a UUID in its canonical
  form, a number zero-padded (10 digits for an `Int`, 19 for a `Long`) so that keys order as the numbers do. So a key
  has one reading, and `kind.prefix(components…)` selects exactly the rows of those leading components, whatever a
  user's id or a tag holds. A caller's text in a key (a user's id, a login, a profile's name) is at most
  `Keys.MaxText`, 14 000 characters as written, which leaves the rest of its key within the 14 563 characters that
  the engine takes whatever they are: a start refuses a user or a profile beyond it (`config`), and a port asked
  for a longer id answers as for an id that names nothing. The other values of a request are in no key: a source's
  id, a request id and a job's id are UUIDs; a message's id (256 characters at the most) and a raw file's path (not
  bounded) are staged values and a field of a body. `ChronicleKinds.LayoutVersion` is 3: since 3 a revision's row
  holds its extent in typed columns. No ClickHouse store of Chronicle exists outside the suites (nothing selects
  the store), so no upgrade is built: a start refuses a store of layout 2, `migration-required`, as it refuses any
  other layout, and writes nothing.
- `ChronicleTables`: the staged tables of the design's 2.3 (`ch_messages`, `ch_raw`, `ch_records`, `ch_fragments`,
  `ch_passages`, `ch_spans`, `ch_context`, `ch_pieces`, `ch_values`, and `ch_vectors_<d>` for each dimension of a
  declared embedding space). A start creates them; an ingest stages rows of the first four; each table's Scaladoc
  says which column of which kind names its stages.
- The rows these slices write, with their codecs (`ChronicleRows`):

  | Kind | Key | Body | Typed columns |
  |---|---|---|---|
  | `ch.layout` | `chronicle` | the layout's number, in digits | `n1` the number |
  | `ch.epoch` | `security`, `indexing` | none | `n1` the counter |
  | `ch.user` | `<user id>` | login, enabled, admin, credential hash | `s1` login |
  | `ch.login` | `<login>` | the key of the user's row | |
  | `ch.target` | `<owner>` | profile, epoch | `s1` profile, `n1` epoch |
  | `ch.profile` | `<name>` | embedding space, policy, descriptor | |
  | `ch.space` | `<name>` | the descriptor as it was registered | |
  | `ch.source` | `<owner>/<digest of the source key>` | the key of the source's row | |
  | `ch.src` | `<source>` | owner, source key's digest, head revision, the head's epoch, published generation, tombstone | `s1` owner, `n1` head |
  | `ch.rev` | `<source>/<revision>` | binding, epoch and how many of its segments the revision holds, counts, raw files (path, digest, bytes), message chain, raw digest state, latest message time, the envelope (the request without messages and files) | its extent, which a page reads in place of the row: `s1` epoch, `s2` how many of the epoch's segments it holds (digits), `n1` messages; `n2` what its description costs a read |
  | `ch.seg` | `<source>/<epoch>/<n>` | the byte range of each raw file, first record, records, fragments | `n1` first position, `n2` messages, `a1` the stages of its messages, raw rows, records and fragments |
  | `ch.srcby` | `<owner>/<source>` | head revision, its messages, its latest time | `s1` the stage of the fragments of the head's metadata values, `n1` head |
  | `ch.receipt` | `<source>/<request id>` | the digest of the request's payload, the receipt | |
  | `ch.job`, `ch.jobby`, `ch.jobsrc` | `<job>`; `<owner>/<job>`; `<source>/<job>` | the job: source, owner, revision, profile, state, fence, run, attempts, end of lease or hold, error, stage, window counts, indexing and target epoch, since when it waits and its class | `ch.job`: `s1` owner, `s2` source, `t1` end of lease or hold; the other two `n1` state; `ch.jobby` `n2` what its row costs a status page |
  | `ch.jobkey` | `<source>/<revision>/<profile>` | the key of the job's row | |
  | `ch.jobq` | `<job>`, while the job is Queued or Running | none | `s1` owner, `s2` profile, `n1` state, `n2` revision, `t1` due, `a1` class and since when it waits (A2 settles them with the claim's statement) |

  A stored row that cannot be read is a `StorageFailure` of the class `Fault` (state `stored-row`), never a default.
- `ClickHouseStorage`, the one object over one engine that is to implement every storage port, as the in-memory
  archive does. So far:
  - **`AccessEpochs`.** `security()` and `indexing()` are each a unit that only reads, at one head; it waits for no
    unit that writes, of this process or another. A counter advances in the block of the change it counts: there is
    no trigger, the unit that changes a user puts the counter's next value beside the user's row. On tables that no
    start laid out a reading is a `StorageFailure` of the class `Fault` (state `unprepared`), on a database without
    the tables one of the class `Unavailable` (the engine's `store-unavailable`), and `security-state` on a laid-out
    store without the counter.
  - **`ArchiveLifecycle.start`, its first phase.** The tables by repeatable statements, then one unit. A store
    without the layout's row is laid out (the row, both counters at 0); a store of another layout number is refused,
    `migration-required`, before any other row is read. Then, in the port's order: the declaration's profiles and
    spaces are registered or compared (`config` when one is described otherwise); every user the store knows is
    disabled and each declared user written, in the declaration's order (a login another user holds at that point is
    the store's own refusal, a `StorageFailure` of the class `Fault`); the switch of the imperative accounts and the
    configured tokens are read, so that a declaration that cannot give them refuses the start; every user without a
    target gets the preferred profile at epoch 0. The unit puts only the rows that differ from what it read, and
    the security epoch advances by one for each user whose login, credential or `enabled` differs in the end; a new
    user advances nothing. A start whose declaration the store already holds puts nothing, sends no block and
    advances nothing. A refused start sends no block. There is no later phase: no earlier release wrote this store.
  - **`SessionArchive.ingest`** (`Ingest`, `Content`). Three steps. A unit that only reads decides the request
    against the head that is there: a request that is refused or repeated stages nothing. The new revision's rows
    are staged for that head, outside the writers' queue: its messages (each with the fold of its text, what its
    row costs a read and the bytes of its stored value), its raw files in rows of whole lines of at most 1 MiB, the
    keys of its raw records, and the lexical projection (the fragments of the messages' folds, and those of the
    metadata values under a stage of their own, which a head whose metadata values are its predecessor's keeps).
    Then one unit decides again at its own head and writes one block: the revision, the segment that names the
    stages, the source with its new head (and the row of its source key with a first revision), the head's
    description, the receipt, the new revision's job with its index rows, and every unfinished job of an older
    revision ended superseded, but a Running one whose lease has not ended (`Jobs.switched`, `Jobs.successorOrder`).
    Nothing is half there: a revision without its head, a staged row under a name, a job of a revision that is
    not. A revision that extends its head (the PostgreSQL writer's rule: one raw file that ends with a line break,
    under the head's path, the head's messages first, the head's raw as whole lines at the start) stages what it
    adds, as a further *segment* of the head's *epoch*, and holds the head's segments with it; any other revision
    begins an epoch and is staged whole, also one of several files or without a last line break, which PostgreSQL
    stores as one snapshot row. Refused as the port states, in PostgreSQL's order, and then nothing is put:
    `unauthorized` an owner that is no enabled user; under a request id the source holds a receipt for, that
    receipt (the answer of every repeat, whatever the head has become), or `conflict` when it was given for another
    payload; `unavailable` a target profile this deployment does not execute, while the owner's indexing is on;
    `gone` a purged source; `conflict` a head that is not the expected revision; `too-large` a source at revision
    2 147 483 647. A request the port admits is then held to the store's own bounds ("Bounds" below), with the class
    `UnitTooLarge`. Neither epoch of `AccessEpochs` moves.
  - **`SessionReads`**: `session`, `readSession`, `messages`, `pageChunks`, `locateMessage` and `statuses`
    (`Reads`, `Content`), for the views this store has: a revision of a source without a generation. Each is one
    unit that only reads: whether the reader may read the source, the view and every value are of one head, whatever
    commits meanwhile. A reader reads a source while the reader is its owner and an enabled user and the source is
    not purged; any other id is `not-found`, "session not found", and nothing is charged for it. The default view
    is the head revision; a view that names a generation is `not-found`, "content view not found", since this
    store has published none, and so has no chunks: `pageChunks` answers the empty page. Every read begins with
    one statement that says whether the reader may read the source (the source's row, the reader's and the
    indexing epoch: nothing of a revision), then charges the session's view. A revision's row holds the envelope,
    megabytes at the most ("Bounds"), which no page charges: `messages`, `pageChunks` and `locateMessage` read of
    the view's revision its extent alone (its epoch, how many of the epoch's segments it holds, its count of
    messages), by one statement over the typed columns of its row that answers nothing of the body. (What is saved
    is the answer and its parsing: the engine writes a declared table as the newest version of every column of a
    key together, the body among them, so the server still reads the row for such a statement, 3 150 081 bytes
    for an answer of 77 on a revision whose envelope is 3 MiB, as it does for a description's cost. A declared
    table without the body would be the engine's to offer.) The row is
    fetched for a description alone (`session`, `readSession`), by its key, once the reader may read the source
    and, in an admitted read, once the description is charged. An admitted read charges
    before it fetches, by the costs stored at the ingest: a message page takes the costs and sizes of its
    positions by one statement that fetches no value, is cut and charged by them, and fetches the values
    afterwards (in statements of at most 24 MiB of values, a larger value alone and in windows); a description is
    charged by the cost in the revision's typed column before its row is fetched; a status page takes its jobs'
    costs first. Each statement of the storage's own in an admitted read (a revision's extent, the costs, the
    values, a description's cost, a status page) is ended by the server after 5 seconds, and the read then fails as `DeadlineExceeded`
    (`ReadBudget`; `StorageLimits.admittedStatement`); the engine's own statements of the same read (a unit's
    opening read, a key, several keys in one statement) have the engine's bound of a statement, 20 s, after which the
    read fails `Unavailable`, and so has every statement of a read without a budget. A read that can return indexed
    content ends with the port's last step: the indexing epoch is read
    again in a second unit (its opening read alone where the head did not move), and the read is `unavailable`,
    "indexing policy changed during read; retry the request", when it changed.
  - **`ClaimedMessages`** (`StagedMessages`): what a claim reads of its revision's messages, each read a unit of its
    own, with `StoredMessages`' batches and bounds; `stale-claim` once the revision's segments are gone. No claim
    hands it out yet.

  The members of the two ports that later slices build raise `NotBuilt` (`UnbuiltPorts`).

**What an operation costs** (statements on the engine's wire, held by `ClickHouseStartTest`, `ClickHouseIngestTest`
and `ClickHouseSessionReadsTest`; a unit that only reads is its opening read and its reads, a unit that writes adds
its block and the block's read-back when it put a row). The times are of one run each on the suites' owned server,
on a shared host whose 1-minute load was 33 to 37: they show the order and no more.

| Operation | Units | Statements | Time |
|---|---|---|---|
| `security()`, `indexing()` | 1, reading | 2: the opening read, the counter's key (3 where the counter is not there: the layout's key) | |
| `start`, empty store | 1, writing | 12 `CREATE TABLE IF NOT EXISTS` (the engine's two, nine staged tables, one of vectors for each dimension), then 4: the opening read, one statement for the layout, both counters, the profiles and spaces and the first page of users, logins and targets, the block, its read-back | |
| `start`, laid out, the declaration as the store holds it | 1, writing nothing | the 12, then 2: the opening read, the reads; no block | |
| `start`, laid out, a user changed | 1, writing | the 12, then 4 | |
| a user enabled or disabled (the building block of the account plane's projection; a test hook today) | 1, writing | 4: the opening read, the user and the counter in one statement, the block, its read-back; 2 when the user is as asked | |
| `ingest`, a source's first revision (one message) | 1 reading, 1 writing | 11: 2 (the opening read; the owner, its target and the source key in one statement); 5 staged `INSERT`s (messages, raw, records, fragments, metadata fragments); 4 (the opening read, one statement for the owner, the source, the receipt, the head's description and the source's jobs, the block of 11 rows, its read-back) | 117 ms |
| `ingest`, a revision that extends its head | 1 reading, 1 writing | 11: 3 (a second statement for the source's rows), 4 staged `INSERT`s (the metadata fragments are the head's), 4; the block is 14 rows where it ends the head's Queued job | 122 ms |
| `ingest`, a revision that replaces its head, with other metadata | 1 reading, 1 writing | 12: 3, 5, 4 | 181 ms |
| `ingest`, 10 000 messages and 4 MiB of raw in a request of 8 MiB (the example configuration's bounds) | 1 reading, 1 writing | 12: 2, 6 staged `INSERT`s (the messages in two), 4 | 791 ms |
| `ingest`, a repeat of a request | 1, reading | 3 | 31 ms |
| `session`; `readSession` of the default view | 2, reading | 4: the opening read, the source, the reader and the indexing epoch in one statement, the revision's key; the last step's opening read (2 where the head moved meanwhile) | 40 ms; 31 ms |
| `readSession` of a pinned view; of the default view, admitted | 2, reading | 4, as of the default view (the revision's key after the source); 5 (the cost of the description before the revision) | 62 ms; 54 ms (load 57) |
| `messages`, a page of 100 (112 KiB) of the default view; of a pinned view | 2; 1, reading | 6: the opening read, the source, the extent of the view's revision, the costs, the values, the last step; 5 for a view without a generation, which has no last step | 97 ms; 193 ms (load 57) |
| `locateMessage` | 1, reading | 4: the opening read, the source, the extent of the view's revision, one statement over the revision's message ids | 39 ms (load 57) |
| `statuses`; admitted | 2, reading | 4: the opening read, the reader and the indexing epoch, the count and the page in one statement, the last step; 5 (the costs first, then the jobs) | 32 ms; 43 ms |

The first unit of an engine that may write also registers its writer (one statement) and, on a log that holds
units, checks the chain of headers (a statement for each 10 000). Beyond 1 000 users a start reads a page more of
users, of logins and of targets for each 1 000. The unit of an ingest reads its source's jobs with the source's
rows while they are fewer than 64; for a source of more it asks for the unfinished ones by their state, one
statement more, so that a head switch does not read the source's history. A staged `INSERT` holds at most 4 million
characters of values or 20 000 rows; a larger row is a statement of its own. A read asks nothing of a revision in
the statement that decides whether the reader may read the source, so a pinned view costs what the default one
does: one statement more than when its revision's row came with the source's rows, which answered megabytes to a
reader who may not read the source and before any charge (measured on a revision whose envelope is 3 MiB: a page,
a locator and a chunk page were answered in 3.1 MB each, for a reader refused `not-found` and under a budget of 0;
now in 640 to 1 252 bytes, whoever asks; `ClickHouseSessionReadsTest`).

**Bounds.** A revision's messages, raw files and fragments are staged rows; the block of an ingest holds the
revision's row, with the envelope (the request without messages and files) and the files' paths, and a dozen small
rows. The storage keeps no row that a read of its engine could not return (`StorageLimits`).

**The limits are the engine's, and a wiring states them.** `ClickHouseStorage` takes its limits without a default,
and there is no constant of production's: a wiring makes them by `StorageLimits.of(engineConfig)`, from the one
`EngineConfig` it opens the engine with (the design's slice A7; the suites' fixture does so). That takes the
engine's answer bound (`maxAnswerBytes`) and the most the engine lets a statement's own time bound be (how long its
server lets a statement run, or its client's wait less a second, whichever is less: 20 s in production), and adds
the ports' two bounds, the 5 seconds of an admitted read's statement and the server's bound of a staged row. Limits
whose admitted statement is bounded beyond the engine's are refused where they are stated, an
`IllegalArgumentException`: the engine refuses such a statement where a unit runs it, so every admitted read failed.
What cannot be checked is that the configuration given is the engine's own, since the engine does not tell an
adapter its configuration (an accessor would remove the second copy). With the answer bound of an engine that
accepts more, the storage keeps a revision whose row no read of its engine returns: the description of that
revision and every later ingest of its source fail `Unavailable`, each time (`ClickHouseIngestTest`, on an engine
of 1 MiB answers: under its own limits the request is refused `UnitTooLarge`; under production's it is kept).

- **A revision's row** measures at most a sixth of the engine's answer bound, by the engine's measure of a row (512
  bytes and its text in UTF-8): 11 184 725 bytes in production, where an answer is 64 MiB. That is what the engine
  answers in one read whatever the row's characters. A request whose row would measure more, taken at its longest
  before anything is staged, is refused with a `StorageFailure` of the class `UnitTooLarge` (state `revision-row`;
  a route answers 413 `too-large`), and nothing of it exists. PostgreSQL has no such bound: there an envelope is
  bounded by `maxBodyBytes` alone. The stored envelope is JSON as circe writes it, in which a control character,
  U+007F to U+009F among them, is six bytes; so under the example configuration (8 MiB of request) an envelope of
  ordinary text is far below the bound, and one of some 1.8 MiB of such characters is beyond it. Measured at the
  bound (`ClickHouseIngestTest`, production's bound, load 94): the ingest 1.0 s; the pinned description of that
  revision 193 ms, the row read by its key as for any description; the next revision, whose first unit asks for the
  head's row with the source's rows and, since it is too large to come with them in one statement (the engine's
  `AnswerTooLarge`), reads each key by a statement of its own; a stale expectation's `conflict` and a repeat's
  first receipt as with any revision; a byte more refused.
- **A staged row** travels as one JSON object, of which the server takes 512 MiB at the most. A message (its value
  and its fold travel in one row, up to thirteen bytes for a character of its text, sixteen for a NUL the display
  projection wrote out) or a raw row that would travel in more is refused before any row is staged, with the class
  `UnitTooLarge` (state `staged-row`). A message is measured by its stored value, which holds its every field: the
  rules of a request bound a message's id and not its timestamp, so a short text can stand in a long row. (Measured
  by its text alone, such a row was sent; beyond the server's bound the `INSERT` fails `store-unavailable`, which a
  caller takes for a store that may take the request later, and a collector would repeat a request that can never
  succeed.) Held with the bound lowered; a row of that size was not sent.
- **The block** is then far below the engine's bounds of a unit (1 048 448 rows, 256 MiB): an ingest cannot reach
  them in production. With the bound of a block lowered, the engine's own `unit-too-large` leaves nothing either.
- **Time.** The unit of an ingest is four statements, or five for a source of more than 64 jobs; the 60 s of a unit
  do not bound the staging, which is outside it, each `INSERT` under the engine's bound of a statement (20 s). A
  request of the example configuration's bounds (10 000 messages, 4 MiB of raw, 8 MiB) took 0.8 to 1.7 s.

**Two processes.** An engine is a writer; a second process is a second engine. Nothing waits between them: of two
units that read the same head, the one that commits second fails with the engine's `conflict-with-writer`
(`ponygirls.storage.StorageFailure`, Chronicle's class `ConflictWithWriter`), nothing of it exists, and made again
it reads what the other wrote (`ArchiveLifecycle`: "a store that cannot make the later of two wait fails it with the
store's `conflict-with-writer`"). So a start, and so an ingest: one that loses leaves no source, no revision, no job, no
moved epoch, and its staged rows under stages that no row names; made again it stages anew. A unit that has nothing
to put cannot fail so, and a read never does: it answers of its snapshot, a page read across an ingest of its source
is of one revision.

**Failures of the store** reach a caller as `chronicle.StorageFailure` with the engine's code as its state:
`store-unavailable` and the admission's two as `Unavailable`, `outcome-unknown` as `OutcomeUnknown`,
`unit-too-long` as `DeadlineExceeded`, `runtime-closed` as `Closed`. `conflict-with-writer` and `unit-too-large` are
passed on as the engine raised them, the stores' common type, which every caller takes for Chronicle's classes
`ConflictWithWriter` and `UnitTooLarge` (`StorageFailure.classOf`): a route makes a refused ingest again inside the
request, a bounded number of times (`StoreUnits`), and answers a unit too large 413 `too-large`. `store-fault` is
passed on too, and a service stops after it. An ingest whose commit was in doubt at its unit's deadline is `OutcomeUnknown`: the
revision is whole or absent, and the request made again answers the first receipt or stores it. One whose server
died after its rows were staged and before its block is `Unavailable`, and nothing of it exists.

**What is not built.** Find within a session and the context of a message (`searchSessionMessages`,
`readMessageContext`: A4a, though they are members of `SessionReads`). Jobs beyond what an ingest writes of them: claims, renewals, progress, checkpoints, the
ledger, failure records and holds, the start's supersession of older jobs, its fill of claim-order values and
`reseedClaimOrder` (A2), so no job is ever Running here and a status page shows a job as it is kept; publications,
generations, the chunks and passages of a session and the maintenance (A3); hints, Activity and collectors (A4a),
the archive index and search (A4b: the head's description, `ch.srcby`,
holds no sort key yet); the credential store (sessions, tokens, groups, imperative accounts and the two counts of
them, an owner's indexing choice), sharing and the owner's mutations (A5), so a source is read by its owner alone,
every owner's indexing is the configuration's default and nothing purges a source; uploads and raw files (A6), so no
ingest is refused `upload-busy` and a revision's raw is read by the suites' fixture alone; the configuration that
selects the store, the wiring and the native image (A7); collection of what is replaced or unnamed (the engine's:
the stages of a failed ingest stay in their tables). A start therefore fills no job, keeps no token, deletes no
session and enables no imperative account, and the indexing epoch never advances: nothing switches an owner's
indexing here yet.

**Tests.** `nix develop .#chronicle --command chronicle/scripts/test-clickhouse.sh` (the part `clickhouse` of
`scripts/test.sh`; the check `chronicle-clickhouse-jvm`, a member of `verify-chronicle`) owns a ClickHouse server
(`nix/tests/with-owned-clickhouse.py`) and runs the suites whose names hold `ClickHouse` (sbt configuration
`ClickHouseSuites`); they are in no other lane, and a case fails without the runner's server. The contract suites
take a third backend, `ClickHouseAdapter`, beside `MemoryAdapter` and `PostgresAdapter`. A contract case names the
parts of the archive it needs beside a store's start, users and epochs (`StorePart`: content, jobs, publications,
accounts, Find, the context of a message) and is a case of the backends that have them; this store has the content, so its legs run, with the
assertions of the other two legs: 1 of the 8 cases of `AccessEpochsContract` and 1 of the 9 of
`ArchiveLifecycleContract`, 5 of the 10 of `ArchiveContract` (those of an ingest alone), 3 of the 34 of
`SessionReadsContract`, both of `SessionReadsBoundaryContract` and 2 of the 19 of `StoreFailureContract` (a start
that its store fails; the bound of the repeats); the others arrange a claim, a publication, a share or a search.
`StoreFailureHttpContract` has no leg here: its routes are built on PostgreSQL's `Auth` (until the credential
store, A5), and six of its seven routes are the uploads' and the collectors' (A6, A4a); what the route's repeat does
with an ingest that lost to another writer is held at the port (`ClickHouseIngestTest`, by `StoreUnits`). What only this store has: `ClickHouseKindsTest` (the declaration and the codecs, without a
server), `ClickHouseStartTest` (the layout written and refused, the layout before this one among them, refused
starts, the readings on a store no start prepared, two engines), `ClickHouseIngestTest` (the block and the staged rows, epochs, the refusals and the repeat,
the jobs of a head switch and of a long history, a second writer of another source and of the same one, an answer
lost at the commit and the server killed before the block, the bounds of a revision's row, of a staged row and of a
block; and the unit's second decision, on one engine: an ingest whose request another ingest stored, whose source
another request advanced or first stored, whose owner was disabled or whose source was purged between its staging
and its unit), `ClickHouseSessionReadsTest` (the port's sentences for views without a generation, the charges and that a
read charges before it fetches, the bytes the server answers for a page of a revision whose envelope is megabytes,
the 5 seconds of an admitted read's statement, pages across segments, the last
step, a read beside a writer, the messages a claim reads) and `ReadBudgetClickHouseTest` (the stored costs against the port's measure). Three of
them hold the statements of the table above.

## Durability and authorization

Ingest validates bounded exact JSONL files/digests and normalized source provenance, CASes archive head and writes immutable revision + durable job + payload-bound receipt in one transaction before ACK. A collector namespace/discovery-root/format/producer/subagent identity distinguishes copied sources. Historian episodes use the same source/revision/job/index/read path with `SourceFormat.Historian`, normalized `historian` summary messages and structured raw JSONL containing evidence references/metadata, not underlying evidence bodies; no separate domain parser or evidence fetch is performed. Retrying an unchanged lost acknowledgement returns the same receipt; changed payload or stale head conflicts. Pi parent edges may point to preserved metadata records, not only normalized messages. recordIndex is in the concatenated nonempty JSONL records in files order.

Sessions too large for one request upload in parts (`/api/ingest/uploads`, [contract](CONTRACT.md#part-uploads-additive-in-190)): an open declares the whole revision (digest, sizes, message chain), parts of at most 8MiB (one record of up to `4 × maxRecordBytes + 1MiB` alone, admitted like a large ingest) are validated and stored one at a time where no reader reaches them, and the commit checks them against the declaration and switches the head in one short transaction. An append sends only what follows the head. A declaration's title, project, git fields, producer, model and tags may hold U+0000, as a snapshot's may: the open stores the declaration after the same display projection as `/api/ingest` (the six characters `\u0000`), compares a repeated open in that form, and the committed session reads as the ingested one would (a server before this answered such an open 500 `unavailable`; a collector retries that `maxAttempts` times, 8 by default, and then stops the upload, which blocks its source: after the server is upgraded an upload that is still pending proceeds by itself, and a stopped one needs `chronicle-collector --retry REQUEST_ID` with the daemon stopped). A revision holds at most 2,147,483,647 records, its base included (record counts are 32-bit; a part that would pass that is 413 `too-large` before it is stored). Upload attempts expire one hour after their last part; the epoch maintenance loop deletes the staging of attempts that ended. Deploy the server before collectors that use parts; to roll back, put collectors on `uploadProtocol = "whole"`, stop the server and run [`scripts/down-025-uploads.sql`](scripts/down-025-uploads.sql) (its header has the invocation).

Groups grant only direct same-group read visibility, never transitive access. Authorization precedes SQL rankings, counts, limits/facets/status and raw/message/ref reads; missing and unauthorized IDs are indistinguishable. There is no authorization-result cache. Open sockets authenticate each operation and heartbeat. A bounded32-entry per-socket queue serializes application work and reauthenticates at execution; a full queue returns an observable unavailable error. Captured ordinary replies recheck the same owner/credential at outgoing pull; only explicitly tagged committed Logout receipts can acknowledge their own revoked session. An unavailable delivery-time auth store closes retryably without falsely reporting logout. MCP runs retain their additional security-epoch/resource checks. Hello/Ping/Pong remain inline so a valid slow model request cannot prevent heartbeat consumption. Server Hello/heartbeat deadline expiry closes with retriable1013 (Try Again Later), allowing bounded automatic replacement after suspension; genuine protocol4400, authentication4401 and version4406 failures remain terminal. Invitations target existing stable user IDs, require affirmative sharing acceptance, expire after24h and are consumed once. Owner cannot leave: delete group. Revocation/removal is immediate for subsequent reads. Mutation request IDs bind full typed operations durably. Minted secrets return once; an uncertain mint's receipt is Result.Token with metadata only. The dashboard recovers that token ID for revoke/remint, never secret replay.

Purge is owner-only, deletes raw/messages/index/jobs and leaves an irreversible source tombstone; a stale collector cannot recreate it. Existing receipts remain to resolve lost acknowledgements. To deliberately restore, change collector namespace and use a new request ID.

## Indexing and recovery

Indexing is streamed: a job holds one window of its revision at a time, keeps each window's accepted annotation and embedding parts as durable checkpoints, and publishes from them in bounded batches into a staged generation that becomes visible at one short switch; `maxIndexingBudgetBytes` bounds one window and one message, and `maxSmallJobBudgetBytes` is retired (accepted without effect, logged once at start). Details: [Oversize guards](CONTRACT.md#oversize-guards); upgrade, settings and rollback: [operations](docs/operations.md#upgrading-to-streamed-indexing-migration-026). An append publishes only its tail as the next version of the published generation (`indexing.incrementalPublication`, default true); every piece keeps its passage's final summary and tags unless `indexing.metadataHorizonWindows` (default 2147483647) sets a finite metadata horizon, which bounds what an append writes again inside a long open passage and changes what search matches in its older pieces (opt-in; its effect on real-model relevance is not measured (scripted mechanism result only: reports/ingest-c/REL/RESULTS.md); on the clone it would save ≈ 2 % of append work). Limit: append publication work = the addition plus the passage still open at the cut (clone: p99 20 windows / 1,210 pieces, max 64 windows / 3,858 pieces): [operations](docs/operations.md#incremental-publication-migration-028). A transient storage failure holds a job with back-off instead of charging its attempts, and publication statements run under `indexing.publicationStatementTimeoutMs` (default 300000): [operations](docs/operations.md#publication-after-a-database-restart-migration-029). The worker and the HTTP layer decide on the class of a storage failure (`StorageFailureClass` in `server/src/main/scala/chronicle/StorageFailure.scala`: what a caller may assume of the failed operation, whatever the backend), never on what the backend reported. A job's transient classes are `Unavailable` (the store cannot be reached or admit the work now), `Overloaded`, `DeadlineExceeded` (the store ended a statement at its time limit) and `LeftoverStaging` (an earlier attempt of the job still writes its staged rows); a try of a failure record is made again after these, after `LockTimeout` and after `OutcomeUnknown` (a try cut at its deadline); REST answers `Unavailable` and `Closed` 503 `unavailable` with `Retry-After`; every other storage failure is a `Fault` (charged, not tried again). What a hold is, is stated by the archive's port (`SessionArchive` in `server/src/main/scala/chronicle/Core.scala`): the job is Queued and no claim of any claimer takes it before the hold's end, a time on the store's clock; a record is written only for a claim that is still current, and a repeated record is answered, not written again. What the record of a failed attempt decides (terminal, superseded, held or queued again; the count of consecutive failures, the back-off's delay, the refund) is one pure function for every store (`FailureRecord`), which the PostgreSQL archive applies with its fenced statements and the in-memory archive of the contract suites with its own state. The PostgreSQL adapters classify at one boundary, the transaction methods of `Database` (`PostgresFailures`): a restart or a lost connection (SQLSTATE 08xxx, 57P01-57P03), no connection by the acquisition deadline and a full or timed-out admission are `Unavailable`, a statement timeout (57014) is `DeadlineExceeded`, a lock timeout (55P03) is `LockTimeout`; a storage failure keeps the SQLSTATE and the JDBC failure for the log lines (`sqlState=`, `exceptionClass=`), which are unchanged.

Bounded PostgreSQL worker lanes claim `FOR UPDATE SKIP LOCKED`, increment a fencing token, renew300s leases every30s and perform bounded requests. Under the default claim order (`indexing.claimOrder` `source-id`: owners by id, then sources by id) a claim that finds a job and cannot take it, because another lane claimed it first or another transaction holds its row, passes it and asks the same owner for its next job; it tries at most eight jobs of one owner (`ClaimOrder.maxProbes`) before it goes on to the next owner. Short of that bound a lane neither idles nor serves a later owner while an earlier owner has work that this lane's claim may take and that stays free for the whole claim. Five automatic job claims maximum for infrastructure recovery; expired last-attempt leases become visible Failed. Annotation validation has its own durable, per-window limit of five rejected responses, rather than spending one job claim for each rejection at a different window. Raw/status reads do not depend on the index. New archive heads fence unfinished older jobs with `superseded-revision`, except a job Running with a valid lease, which finishes and publishes its own revision; the head job of that source and profile waits for it, and the next claim supersedes an older job whose lease ended. A job of an older revision is never queued again (a retryable failure or large-job deferral ends it superseded), and a publication never replaces a newer revision's published generation. A server start supersedes every unfinished older job, as their leases belong to the previous process. Failed retry preserves its run UUID, accepted work and historical error/stage, advances the annotation retry epoch, and retains prior reservation rows for audit; deliberate Complete recompute and confirmed force-all owner rebuild rotate runs. Every checkpoint read/write and final publication rechecks live owner, target/profile/epoch, immutable source binding, job/run/fence and lease. Accepted annotation decisions and exact-source vector batches survive reclaim/restart; response-before-commit crashes can still repeat an uncommitted provider call. Publication, search replacement and one-shot retirement are atomic and roll back together on lease loss. Ordinary future publications preserve current-policy history; explicit accepted rebuilds may retire obsolete derived pins, never raw revisions/receipts/job IDs.

The sole executable policy is `ContextAwareProblemsV1`: windows of at most64 original-source fragments, each at most2048 UTF8 bytes, explicitly cover every normalized scalar once as Problem or Context. Only Problem slices receive summaries/tags and exact-source vectors; no message joining, role/prefix blanket exclusion or fabricated Context metadata occurs. Context-only/empty sources publish complete zero-problem generations without embedding calls. Context does not close an open problem. Existing-problem carry is bounded to4096 source bytes/16 fragments; **zero Context text is carried across windows**, so older Context-only antecedents are a known bounded-quality limitation. All original normalized bytes/positions remain readable and searchable through selected-history Find.

Annotation requests require explicit `annotation.requestPolicy`; the maximum-reasoning policy retains65536 completion tokens, maximum reasoning and the configured900-second operation deadline. Both header/idle timeouts and whole-request body consumption respect the configured finite deadlines. A provider point written at a fragment's scalar count is read as the next fragment's offset 0 and stored canonically. With `indexing.annotationContinuations` on (default off, read at start), an answer that stops at a fragment boundary keeps its parts: the rest of the window is asked from that fragment on, with the carry after them, and the window is stored as one complete decision; a kept answer counts among the five non-final answers, and kept parts survive a reclaim or restart; off, such an answer is rejected `annotation-partition-incomplete` and the whole window asked again ([operations](docs/operations.md#resumable-annotation-continuations-migration-031)). Annotation `model-output` and exact `model-output/truncated` responses share a five-rejection limit per immutable window/input and explicit retry epoch, with identical input/policy on each local attempt. Transport/deadline failures are not locally retried and retain the five-claim infrastructure limit. Each provider-call authorization is reserved durably before invoking the annotator; cancellation/crash/admission wait may consume an authorization without an observed provider call, but not a validation rejection. A separate ten-authorization backstop bounds unknown outcomes; under the serial-window/five-claim invariant, at most nine authorizations are needed before terminal failure. Accepted checkpoints bypass authorization entirely. Rejection recording is idempotent per reservation and fenced to its original claim. Five rejections yield `annotation-attempts-exhausted`; the authorization backstop yields `annotation-reservations-exhausted`. Logs retain typed safe rejection reasons and bounded structural details, and the reservation ledger retains reason tokens, never rejected text. Annotation telemetry captures usage before decoding and counts decoder rejection as a failed call, not a successful annotation. Every validated decision and accepted embedding batch is durably checkpointed before later stages, not merely buffered in memory. Source/profile/run/input/carry identities are immutable, and corruption fails closed rather than causing a hidden recomputation. Logical revision UUID bindings survive logical restore; physical xmin is not a durable identity. Summary/tag limits use Unicode scalars, and generated NUL/unpaired surrogates are rejected. Annotation metadata is untrusted; collector metadata and source provenance remain distinct. See [CONTRACT.md](CONTRACT.md) for coverage, recovery, retirement and current-wire details.

Current semantic/hybrid queries require a verified compatible embedding space and use HNSW ANN candidate retrieval, followed by exact cosine reranking on stored full-precision PostgreSQL `vector` values. The HNSW expression indexes normalized `halfvec(dimensions)`, supporting1..4000 dimensions (including2048); unsupported dimensions fail configuration validation rather than silently using exact scans. Current lexical queries use the GIN `@@` predicate and report exact matching-session totals. Hybrid unions up to1000 candidates per lexical/vector leg and uses RRF(k=60); semantic retains up to1000 chunk candidates. Candidate modes report `countScope=CandidateWindow`, `rankingLimit=1000` or2000, and candidate-session total—not a global total. Counts can be smaller after session deduplication, filters or graph scan budget exhaustion. Candidate offsets must be below rankingLimit. Strict iterative HNSW scanning applies live ACLs and filters before each limit (ef_search200, max_scan_tuples200000, scan_mem_multiplier4); it does not authorize global topK then postfilter. No exact fallback or old-version API dispatch occurs. The exact search oracle remains available to diagnostics, not negotiated sockets. Lexical is explicitly selectable and never silently substituted for hybrid. All API pages have a hard100 result maximum; GetSession returns the first100 indexed chunks; GetChunks/get_chunks pages every annotation in stable source order. `ContentView{revision,generationId}` binds every annotation, metadata and normalized message to the immutable source that produced it. Null view discovers current published content (or archive head if never indexed); callers then retain the returned view and reuse it for every subsequent page even if a newer generation publishes. SessionInfo separately reports current head/indexed revisions truthfully. Explicit archive-only views use a positive revision and null generationId. Raw null revision explicitly selects latest archive, while a positive revision pins bytes; files and actual revision are read atomically. Historical content is reauthorized on every operation. Accepted explicit rebuilds can retire derived generation payloads: exact full pins then return nonterminal `indexed-view-retired`, never redirect; revision-only reads/Find/raw remain available until purge. Structured tag filtering ANDs tags across the union of source metadata and all published chunk work tags; facets count distinct authorized sessions. Pending head metadata does not relabel older published search content.

Agents can call MCP `search_tags` to discover tag names beyond `list_facets`' popular top100. Supply `query:""` to browse, or a literal case-insensitive Unicode-lower substring; optional project/branch/time/exact-tag filters use the same authorized published corpus as search. Results reuse the generated Facets envelope with tag values and distinct-session counts only. Pages are alphabetical (`COLLATE "C"`), at most100 entries (`limit`, default20); continue using the last exact value as `afterTag`, including an empty string, until `tags` is empty. Pages are live rather than a frozen snapshot. No model/provider call or Raw/browser privilege is required. See [CONTRACT.md](CONTRACT.md) for Unicode, historical-value, authorization and request-budget semantics.

`embedding.dimensions` validates the expected response and index shape. Separately, `embedding.sendDimensions=false` omits the optional OpenAI dimensions request parameter for fixed-dimension models. Set true only for endpoints explicitly supporting requested dimensional truncation (MRL). Omitted flags in old public JSON configs mean false; new configs should always include the field. There is no400 retry/fallback, and the flag participates in profile identity.

Drain all old workers before deploying the reservation-aware worker: mixed versions still fence publications but old workers do not enforce the new annotation budget. Legacy terminal failures remain Failed until an explicit retry; no startup retry or retarget occurs. This diagnostics/retry change leaves the annotation profile identity unchanged and reuses accepted work.

Changes to model/revision/dimensions/sendDimensions/prefixes/prompt/window/schema identity require explicit owner intent. Deploy the current configuration without retargeting existing owners, then use browser `PreviewOwnerReindex` and freshly confirmed `ApplyOwnerReindex`; no global maintenance CLI or historical annotation executor remains. New ingestion/retry under an unexecutable retained target fails without mutation until confirmed Apply; collectors hold/retry durably, while authorized committed ingest receipts remain observable. Do not change model contents behind an unchanged revision identifier.

A rebuild replaces ALL selected live owner HEADs, including already-current/Running work (`alreadyCurrent=0`). `GetReindexStatus(requestId)` observes the fixed captured cohort, never a moving HEAD scan; complete/superseded/failed/pending sum to its immutable total. Prior publication/search remains until accepted atomic replacement. Retirement consent is one-shot per selected source/target epoch/profile: a superseding revision can fulfill retirement without completing the old exact member, and future ordinary history is not repeatedly retired. There is no ownership transfer, automatic raw redaction or attachment fetching.

Back up the entire PostgreSQL database (raw revisions, receipts, users/auth, groups, index, profiles/jobs together), plus protected config/credential files separately. With imperative accounts the dump also holds their PBKDF2 password hashes, e-mail addresses (pending applicants included) and *encrypted* TOTP secrets; the accounts key file is not in it and must be backed up separately and no less carefully — a dump together with the key allows recovery of every imperative account, and without the key TOTP (recovery, TOTP login) is unavailable for the affected accounts until an administrator reset re-keys them. Restore both before starting collectors. The service applies idempotent SQL migrations at startup under an advisory lock; Baboon codec evolution is separate from database migration. Migration002 backfills a dedicated published-search projection exactly once from current non-tombstoned generations. Publication replaces that source's complete projection in the same transaction as its generation-pointer swap; ordinary historical chunks/generations remain available to pinned reads but are not ANN indexed; explicitly retired derived pins fail with `indexed-view-retired`. Purge cascades into the projection. Startup creates the configured dimension's partial expression HNSW index under that lock; large existing deployments need a maintenance/startup budget for backfill/index construction (not concurrent DDL). Different dimension profiles may temporarily coexist during explicit owner rebuilds, but dimension/profile predicates fence semantic candidates. Existing profile-specific dimension indexes can be retained for reuse; no historical generation is backfilled into ANN. Native resource metadata includes all SQL migration resources. Monitor sanitized job state/attempt/error codes and indexing lag (`indexedRevision` versus archive revision); logs exclude transcripts, passwords and token plaintext.

### Shutdown policy

SIGTERM runs the application/resource finalizers. http4s Ember0.23.38's unchanged default shutdown timeout is30seconds: it stops accepting work and waits for active connections to drain, then cancels remaining connections at that deadline. An open WebSocket counts as an active connection; clients need not close voluntarily for the process to exit. Therefore a5second forced-kill oracle is not valid while a test still owns an open socket. Close owned clients before fast restart tests, and separately allow40seconds when testing the active-connection drain deadline. Configure systemd `TimeoutStopSec=60s` (or a larger explicit operational budget); do not rely on an unknown manager default. No backend timeout reduction or JVM fallback is used.

Observed JVM process probe against a fresh local PostgreSQL cluster: with an authenticated/Hello-negotiated WebSocket left open, SIGTERM closed transport at30.017seconds and process exited unforced at30.881seconds (standard SIGTERM exit143); closing the WebSocket first produced unforced exit in0.495seconds. A10second thread dump showed IOApp waiting for cancellation completion with idle compute workers. These observations match the library's bounded drain implementation, not an indefinite finalizer deadlock. A WebSocket remaining until the drain deadline can report abnormal transport close1006; clients must treat server restart as stale/reconnect, never auto-replay mutations.

## Managed tokens and progress

`staticTokens` is a list of `{id,userId,name,scopes,tokenFile}`. Omission in older JSON means an empty list; new configs should specify it explicitly. IDs are stable UUIDs and owners must exist in `users`. Scopes must be nonempty/distinct, from `Ingest`, `Read`, `Raw`, `OperateJobs`; Raw and OperateJobs require Read. Use separate Ingest-only collector and Read-only agent mappings unless additional access is explicitly needed. The runtime file must be private, outside `/nix/store` (including resolved symlinks), and contain a strong randomly generated bearer value (at least 43 token characters). Never embed plaintext tokens in Nix/JSON/logs. NixOS `smind.services.chronicle.staticTokens` accepts the same metadata plus runtime `tokenFile`; systemd LoadCredential transfers the file without copying its contents into the store.

Startup reconciles mappings after user synchronization, preserving ID and creation time for metadata/secret rotations. Removing a mapping deletes its token; rotating its file invalidates the previous bearer. Issued-ID collisions, owner changes, duplicate values, invalid scopes or unreadable/insecure files fail startup transactionally. The API denies static-token revocation. Token lists expose `ListedToken.info` and `source=StaticConfig`/`Issued`, never static secrets; persisted TokenInfo and minted-token receipts keep their existing shapes. Disabled owners cannot authenticate. Each owner may have at most 100 active issued plus configured tokens. Startup rejects mappings that exceed this unified limit; API lists prioritize active/configured entries and use remaining capacity for revoked history, so revoked entries cannot hide usable credentials.

**Job operations for tokens.** A token with `OperateJobs` (with Read) can list its owner's indexing jobs, retry one and run Retry failed through `POST /api/jobs/v1` ([CONTRACT.md](CONTRACT.md#job-operations-for-tokens-additive-in-190)); every other mutation stays browser-session only. No token has it unless given: name it in a configured token's `scopes` (the next start sets it; removing it clears it, keeping the token's id and creation time) or choose "Indexing operations" for a token issued in Settings (`chronicle tokens mint --scopes Read,OperateJobs`). Retry failed re-queues every current Failed job of the owner (no count cap; the preview's `eligibleCurrentFailed` is that count, the windows still to annotate are reported as unknown) and can start many model calls, bounded per job by the existing attempt and annotation limits and in rate by `indexing.annotationSessions`. Tokens are limited per owner and 30-minute window to 120 lists, 20 single retries, 6 previews and 2 applies, and to 2 concurrent requests per process; exact replays are free. Watch `jobs operation` log lines and `ch_mutations.token`. Rollback past this release: remove `OperateJobs` from configured tokens first (an earlier release refuses that configuration), then deploy; no data step (migration 030's columns are ignored by earlier releases; issued tokens act with their typed scopes and regain OperateJobs if the release returns — revoke them first if unwanted).

The collector (`chronicle/collector`, [README](collector/README.md)) uploads through the part-upload API of `chronicle.api` 1.9.0 by default (`uploadProtocol = "parts"`): a file is read only once its stat has stayed unchanged for `quietMs`; a bounded preflight pass that, after the first acknowledged upload, hashes the file's prefix natively against the checkpoint of the committed head and parses only the appended records (an edited prefix takes the full pass and becomes a replacement; Codex files are always read whole), then an append of the new records or a replacement in parts, resumable from its spool. `uploadProtocol = "whole"` keeps one `/api/ingest` request per revision (rollback, or a server without the part-upload API). Deploy the server before such collectors: a new collector in front of an older server pauses uploads with an actionable status line and loses nothing. Both protocols replace unpaired UTF-16 surrogates in derived message text and metadata with U+FFFD (raw unchanged) and refuse identifiers holding one.

`POST /api/collector/progress` requires Ingest bearer transport (no cookies/query secrets), with an independent 64KiB body cap. Generated progress/ack codecs preserve 64-bit quantities as decimal strings. Reports contain sanitized identifiers/error codes, never paths/transcript/error text. Progress is owner-scoped durable latest state, not an ingest receipt. A strictly increasing per-collector sequence advances server-received freshness; duplicates/older reports return the latest sequence and `accepted=false` without refreshing it. At most 100 collector identities per owner are accepted atomically. `CollectionStatus` requires Read/browser access, returns only the caller's collectors, and computes stale after more than 120 seconds without an accepted report. Uploaded bytes mean acknowledged payload bytes, not bytes sent; queued uploads from previous runs need not be a subset of newly enqueued work.

Job `completedWindows`/`totalWindows` count actual source windows, advancing only after annotation and embedding finish. Claim fencing, current revision and target profile gate progress updates; retries/new claims reset to zero/unknown. Historical jobs without measurements remain unknown rather than fabricated 100% completion. Publication still uses the existing generation transaction/fence.

The default ingest body bound remains 8MiB; the named hard maximum is 512MiB. Size the explicit body limit for JSON encoding overhead, not raw source bytes alone. The observed import needs a 256MiB body limit, 256MiB per-file bound and 100,000-message bound; configure these explicitly rather than raising every deployment's defaults. Only ingestion uses the larger limit. Login remains capped at 16KiB; MCP, WebSocket frames and collector progress remain capped at 64KiB. Each small transport also respects a smaller configured body limit. Request streams remain bounded. Native resources include migrations001–005.
