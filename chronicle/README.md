# Chronicle server

Internal session archive: Scala3/http4s, explicit distage constructor graph, Lifecycle-managed startup, PostgreSQL FTS+pgvector, Baboon Scala/TypeScript codecs. Collector and dashboard are independent consumers of `CONTRACT.md`.

## Build and verification

Pinned toolchain: sbt-launch 2.1.4, project sbt 2.1.1, server Scala3.9.0, generated-only Scala2.13.18, Izumi1.2.25, Baboon 0.0.202, PostgreSQL18.6+pgvector0.8.7. Generated Scala runtime contains Scala2 `do/while`, so it compiles separately under `generated/.build`; server remains Scala3. Circe/cats/http4s use their2.13 artifacts consistently at this boundary. Izumi macros require `-Yretain-trees`. Scala3.10.0 was tested and rejected: PluginDef's ForcedRecompilationToken macro expands to an incompatible singleton type (retained sanitized failure in `server/scala-3.10-izumi-repro.log`). Scala3.9.0 is the newest compatible stable3.9 release verified.

```bash
export SBT_LAUNCH_JAR=/path/to/sbt-launch.jar
./scripts/sbt.sh compile assembly
# Complete backend suite on fresh owned clusters; PostgreSQL cases execute, never skip:
POSTGRES_HOME=/path/to/postgresql-with-pgvector ./scripts/test-postgres.sh
BABOON=/path/to/baboon ./scripts/generate.sh
# No JVM fallback; actual native executable. Linux only: the image links the POSIX bridge's static archive, and the
# script stops unless CHRONICLE_POSIX_STATIC names its directory (`nix develop .#chronicle` on Linux sets it, with
# GRAALVM_HOME and the packaged image's options):
GRAALVM_HOME=/path/to/graalvm CHRONICLE_POSIX_STATIC=/path/to/directory-of-libmanure_posix.a ./scripts/native.sh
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
  dashboard Chromium suite (`chronicle-browser`), the dashboard's Models view against the packaged native server
  (`chronicle-models-e2e`: the answers and refusals of `/api/models/v1`, the shared view's scenario and one check
  that waits for a minute boundary of the real clock, on an owned PostgreSQL with an embedding stub), the
  dashboard, collector, CLI and protocol checks, the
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
  `CHRONICLE_TEST_JDBC` its PostgreSQL cases are skipped; with it, the next paragraph), or from `chronicle/`
  `TSC="$PWD/web/node_modules/.bin/tsc" ./scripts/test-codecs.sh` for the protocol fixtures. The inner loop
  does not replace full verification.

  With `CHRONICLE_TEST_JDBC` set, the fixtures open the database only when the file `.owned-test-only` of the
  directory that `PONYGIRLS_OWNED_CHRONICLE_POSTGRES_ROOT` names holds the line
  `ponygirls-owned-chronicle-postgres-test-v1 <that URL>` (the plain URL, `jdbc:postgresql://host:port/database`,
  which the variable is given: a parameter of another name than the four that the fixtures append, `currentSchema`,
  `options`, `ApplicationName` and `assumeMinServerVersion`, refuses the variable's URL whatever the file holds), which
  `scripts/test-postgres.sh` writes for the clusters it makes. Without that line each case that builds the fixtures'
  configuration fails with `java.lang.IllegalStateException: refused: no database of this run's own: …`, and nothing
  is opened or written. For one suite on a cluster of one's own in `$base` whose database has the JDBC URL `$url`,
  from `chronicle/` inside `nix develop .#chronicle`:

  ```bash
  printf 'ponygirls-owned-chronicle-postgres-test-v1 %s\n' "$url" > "$base/.owned-test-only"
  CHRONICLE_TEST_JDBC="$url" PONYGIRLS_OWNED_CHRONICLE_POSTGRES_ROOT="$base" scripts/sbt.sh 'testOnly chronicle.SuiteName'
  ```

  The clusters that `scripts/test-postgres.sh` starts for its groups of suites run with `autovacuum=off`; a cluster
  with PostgreSQL's default settings analyzes and vacuums by itself, at moments no case controls.

Individual checks are built with `nix build .#checks.x86_64-linux.<name>` (for example `chronicle-backend`,
the fast subset, or `chronicle-protocol`); `nix build .#chronicle-native-dev` is compile-only and implies no
test pass. Nix reuses a check only for identical inputs: dashboard-only changes reuse the backend and native
checks, collector changes do not rebuild the server, test-only changes reuse native compilation. Nix
trusted-builder and cache assumptions apply; explicit service-package overrides remain the operator's
responsibility.

On demand, not part of full verification; run them when you change what they guard:

- indexing worker recovery against a native executable: [`tests/README.md`](tests/README.md);
- the CLI against a real server: [`cli/README.md`](cli/README.md), section "Build and verification";
- rejection of the unmodified collector of main `0aedcfa8` without a write, then the current collector delivering its
  stopped request from the original spool through `/api/ingest`, appending, rewriting and exceeding the server's body
  bound, and the tree's CLI reading every revision back:
  [`scripts/test-main-collector.sh`](scripts/test-main-collector.sh), whose header has the invocation; run it when
  the ingest path or its storage changes;
- the rollback rehearsal against the previous JSON release ("the previous release, this release, and
  back"): use Node 24, pair each server with its matching CLI and check that cross-format calls fail. On one
  owned database run that release's server, then the tree's and, where the operator texts leave the way
  back open, that release's again (refused first with the line that `docs/operations.md` gives, where a migration
  between the two says so, and started after the ways back that it gives for them), then the tree's once more. Two
  synthetic sessions are read back exactly; two tokens are accepted after the way back, and the one that the previous
  release then revokes is listed revoked under the tree's server. The caller names the commit of the deployed release
  (`PREVIOUS_REV`), says which upgrade is rehearsed (`REHEARSED_UPGRADE`, no default: `same-model`, this release keeps
  the embedding model, or `model-change`, its first start changes it) and, where that release has migration 044, in
  which stored form the database's first embedding space is (`EARLIER_SPACE`: `piece` or `as-registered`). It ends
  with status 0 where the way back was open and every step went as the operator texts say, and with 3 (`closed`) where
  the texts close the way back, which is their answer and no failure:
  [`scripts/test-rollback-rehearsal.sh`](scripts/test-rollback-rehearsal.sh), whose header has the invocation, the
  values of the two inputs and where the deployed release's commit is found; run it before a rollout;
- the heap of indexing jobs: synthetic sessions up to the owner's 556 MB shape, each indexed alone by the native server
  in `serve`, with the job's measured live heap against the claim estimate of the indexing budget:
  [`scripts/measure-index-heap.sh`](scripts/measure-index-heap.sh), whose header has the invocation; run it when the
  estimate or what an indexing job retains changes;
- the S2 acceptance runs of part uploads (1 GB, after which the scripts of the S2 → S1 way back of 2026-11 are applied
  and no earlier release is started; ≥ 4 GiB; a session growing while it is indexed; the collector upgrade on the same
  spool; bounded heaps, the `/api/versions` probe, wall time, WAL and disk):
  [`scripts/test-upload-bounds.sh`](scripts/test-upload-bounds.sh), whose header has the invocation; run it when
  uploads, their storage, the oversize guards or the collector's part uploads change. Its leg H runs in the stored
  form of the embedding space's vectors that `UPLOAD_BOUNDS_FORM` names (`piece` or `text`, no default); its legs A,
  B and E are of the form `piece` and plant it before their first start, and its legs D and G state none. On this
  release leg H was run in both forms at development scales and at its own size in neither: the leg at its own
  size, once in each form, is owed before a rollout that performs a change into a `text` space
  (`docs/operations.md`, "Vectors of a `text` space (migration 044)", under "Not built");
- semantic legs crowded by ≥ 200,000 invisible index entries (in-flight, then rolled back) on a 300,000-row archive,
  once for each stored form of an embedding space's vectors (`piece`, `text`) under each of two regimes of the service
  role's `work_mem` (64 MB, the team deployment's, and 4 MB, the default of the repository's PostgreSQL module), four
  runs, through MCP and the browser protocol: complete windows or `unavailable`, never short:
  [`scripts/test-ann-budget.sh`](scripts/test-ann-budget.sh), whose header has the invocation; run it when the semantic
  legs, their budgets or their second pass change;
- the recall probe ([`scripts/ann-recall-probe.md`](scripts/ann-recall-probe.md)) on an embedding space of the stored
  form `text`: on an owned cluster, made as the check before this one makes one of that form, each leg that the probe
  sends is held to the statement that the native server sends for a search by meaning under `search.index: legacy`,
  the default, which the check's server has (both read from the cluster's log, under each value of the deployment's
  `indexing.defaultEnabled`), and what the probe counts and finds exactly is held to the check's own ranking of what
  it planted to be found: [`scripts/test-ann-recall-probe.sh`](scripts/test-ann-recall-probe.sh), whose header has the
  invocation. The probe's leg of such a space is a copy of that statement, and between runs of this check nothing
  notices that the two have come apart: run it when the semantic leg's statement, the stored forms or the probe
  change, and, with the native server of the release that is deployed, before the probe is used on a deployment. A
  deployment configured `search.index: "shared"` searches through the shared index, whose statements the probe does
  not send: the probe does not measure it. The probe requires
  `--indexing-default` for such a space, with no default: an operator reads the deployed value in the service's
  configuration, `defaultEnabled` of its `indexing` object (the server's `indexingPolicy.defaultEnabled`; the NixOS
  module's option `indexing.defaultEnabled`), which is on where the configuration states none;
- the CUDA embedding runtime: [`docs/cuda-validation.md`](docs/cuda-validation.md) (`scripts/test-cuda.sh`);
- two embedding runtimes on 303 public texts (each started twice through the launcher; the vectors between the starts
  and between the runtimes, and the ten nearest for the queries of the changed runtime against the documents of the
  one before), with a verdict on whether the changed runtime meets the check's two bounds (a smallest cosine of at
  least 0.9999, the same ten for at least 270 of the 303 queries). The one upgrade measured on the benchmark of the
  services' own search, vLLM 0.32.0 to 0.34.0, gave 0.999913 and 280; a runtime that does not meet the bounds owes
  that benchmark's comparison. The check refuses a reference that is the changed runtime's own program file (by its
  real path, a link to it included). It cannot tell two different files that start one build apart, and then shows
  what two starts of one runtime show, a smallest cosine of 1.000000 and the same ten for all 303. Giving the pin
  before the change as the reference is the caller's to do; the check does not establish it:
  [`scripts/compare-embedding-runtimes.py`](scripts/compare-embedding-runtimes.py), whose header has the
  invocation; run it on a GPU when the pin of the embedding runtime (`nix/pkg/chronicle/embedding-runtime.nix`,
  `embedding-wheels.json`) changes;
- the retrieval diagnostics' two steps end to end on an owned database, with what their checks refuse: [`eval/relevance/diagnostics-demo.sh`](eval/relevance/diagnostics-demo.sh), whose header has the invocation; run it when the tool, its report step, their document's block or the search statements they read change;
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

For the default PostgreSQL deployment, copy `config.example.json` outside the store, provision a PostgreSQL
database and role with pgvector extension permission, then:

```bash
java --sun-misc-unsafe-memory-access=allow -jar target/chronicle-server.jar password-hash < /protected/password-input > /protected/password-hash
java --sun-misc-unsafe-memory-access=allow -jar target/chronicle-server.jar serve /protected/config.json
# or the identical native CLI:
target/native/chronicle-server serve /protected/config.json
```

At startup the [selected store](#selecting-a-store) provides the readiness probe and the last saved embedding
adoption, support for one-shot commands, and the storage bindings for the serving graph. On PostgreSQL the probe
and adoption read share one connection, closed before any reported embedding identity is requested.

Password helper reads one stdin line (interactive console input is not echoed), outputs `pbkdf2-sha256$600000$BASE64_SALT16$BASE64_DERIVED32`; never pass passwords on argv or put credentials in Nix strings. Restrict credential files to the service account. Model endpoint credentials are required files; explicitly empty model credential files omit Authorization. PostgreSQL also requires a database password file. Model endpoints are full operation URLs. HTTPS with Secure cookies is the default deployment policy; terminate TLS at a trusted reverse proxy and configure EXACT external Origin. Do not expose an unencrypted listener beyond the trusted host/network. Serve UI from explicit `CHRONICLE_WEB_ROOT` (packaged wrapper sets it), same origin as APIs; static file paths are contained including symlinks. API paths are not SPA fallback routes.

For deliberately trusted private-network HTTP, set the exact external Origin and opt in explicitly (all other JSON fields remain required):

```json
{"listenHost":"127.0.0.1","listenPort":47330,"allowedOrigin":"http://192.168.50.10:47330","secureCookies":false,"allowInsecureHttp":true}
```

`allowInsecureHttp` defaults to `false` when omitted. Without it, non-Secure cookies remain restricted to HTTP with both a loopback listener and loopback Origin. The opt-in does not restrict hosts to RFC1918 addresses: the operator must ensure the network is private/trusted. Plaintext exposes passwords, session cookies, tokens and archived data to network observers; prefer TLS. The session cookie is then `chronicle_session`, without the HTTPS-only `__Host-` prefix of the `__Host-chronicle` that HTTPS deployments set (the server reads only its mode's name), and retains HttpOnly and SameSite=Strict, but must omit Secure for HTTP. Exact-Origin/CSRF and cookie/bearer separation remain enforced. For NixOS use `smind.services.chronicle.allowInsecureHttp = true` with an `http://` `publicUrl`; the module selects non-Secure cookies only for HTTP, retains a loopback backend and opens no firewall ports. Existing `loopbackDevelopment` remains loopback-only. Rebuild the packaged native server from patched sources before deploying this new field; changing JSON alone cannot update an old binary.

Users are stable IDs/logins in config (an ID of 1 to 128 characters, a login of 1 to 128 characters without control characters; another configuration is refused); runtime registration exists only as the opt-in imperative accounts below. Password hashes use the shared `ponygirls.auth.Password` format; Chronicle's CLI remains compatible. Live enabled checks prevent disabled users' data being shared. On PostgreSQL, restart applies configuration changes and persistently removes browser sessions for disabled/removed users or changed password hashes; other browser sessions and hashed agent tokens survive ordinary restarts. Memory sessions and tokens do not survive a restart. **New browser sessions have no server-side idle/absolute expiration**; `sessionTtlSeconds` remains a legacy JSON/constructor compatibility input and does not control authorization lifetime. The host-only HttpOnly cookie uses the shared400-day browser persistence interval and refreshes on authenticated settings/use; a browser can still cap/evict it. `/api/session/refresh` only revalidates and refreshes that cookie, not a server TTL. Migration020 deletes expired legacy sessions before promoting still-live ones to nonexpiring sessions; expired/logged-out sessions require fresh sign-in and are never revived by restart or refresh. Since migration 034 the browser sessions are rows of the shared account library's table `ponygirls_account_sessions`, each bound to the password hash it was made with, and since migration 035 the tokens, issued and configured, are rows of its table `ponygirls_account_tokens`; `ch_users` is the projection of the directory that every check of a session or token also reads. Each move, its offline step and its way back are in operations: [the sessions](docs/operations.md#browser-sessions-on-the-shared-account-tables-migration-034), [the tokens](docs/operations.md#tokens-on-the-shared-account-tables-migration-035).

The common login/settings boundary is `/api/account/v1` ([contract](CONTRACT.md#account-http-v1-independent-of-baboon-domain-version)). Settings lists immutable configured tokens and lets the owner issue/revoke runtime tokens using Chronicle's `Ingest`, `Read`, `Raw` scopes; Raw requires Read. Browser sessions never authenticate as bearer tokens, and bearer tokens cannot access settings. Both HTTP and existing WS token mutations share the owner mutation lock and enforce current session/user authority. Account mutations also bind the displayed user’s `actor` to the cookie owner through `X-Account-Actor`, preventing a different-tab account switch from redirecting an action. Issued secrets are returned once, never recovered from list/receipt responses. Do not automatically retry HTTP mint after a lost acknowledgement: refresh the list, revoke the uncertain token, and deliberately issue a replacement. WS request-ID receipt/replay semantics remain unchanged. Password sign-in, on both login routes and with imperative accounts on or off, is limited per client (10 attempts a minute that do not end signed in; an IPv6 /64 is one client) and its verification bounded (two at a time, sixteen waiting, then 503 with `Retry-After`) ([sign-in limits](CONTRACT.md#account-http-v1-independent-of-baboon-domain-version)); a connection from a loopback address is taken to be the local reverse proxy, so its `X-Forwarded-For` is believed (the right-most element is the client): an edge that forwards to the loopback listener must overwrite any forwarding header a client sent (the Nix modules' proxies do), and the backend port must not be reachable by untrusted local users, who could otherwise choose their bucket. The proxy must preserve the external Host header matching `allowedOrigin` for account routes.

The dashboard's Models view (Activity, Models) reads `/api/models/v1` ([contract](CONTRACT.md#the-models-view-no-wire-change-190)): the embedding and the annotation model in use, what the index holds of the embedding model and how the calls of both went, for every signed-in user and for no bearer token. What each number counts, where the readings are kept and for how long, and the lines of the log are in `docs/operations.md`, "The Models view".

**Imperative accounts (off by default).** `accounts.enabled` in the server configuration ([keys](CONTRACT.md#server-json-config), [routes and semantics](CONTRACT.md#imperative-accounts-self-signup-admin-enrollment)) is the explicit master switch for accounts created at runtime: self-signup (`accounts.signup.enabled`; with `requireApproval`, the default, an application has no access until an administrator approves it), administrator invitations (`accounts.enrollment.enabled`), TOTP-based password recovery, optional TOTP at login, and administration by users with `users[].admin` or an imperative admin flag. Configured users are unchanged: their credentials stay in configuration and they cannot be edited through the API. An imperative user is a regular Chronicle user — own archive, tokens, group invitations by its username — so enabling signup without approval admits everyone who can reach the origin; an administrator should confirm an applicant's identity out of band, because username and e-mail are self-asserted and never verified. Usernames are permanent and never reused, including ids and logins of users removed from configuration; a configured id/login that collides with an existing imperative account fails startup. **Master off suspends**: imperative users cannot sign in, their sessions are deleted at the next start and their tokens are refused but kept; switching it on again restores them. Setting only `signup.enabled`/`enrollment.enabled` to false stops new accounts and invitations and leaves existing accounts working. To destroy an account's access rather than suspend it, disable it in user management. The CLI `login` cannot supply a TOTP code, so an account that requires TOTP at login uses API tokens for the CLI. Operational notes: the key file (`accounts.keyFile`; the Home Manager module provisions `credentials/accounts.key`, the NixOS module loads `accounts.keyFile` as a systemd credential) is a runtime secret like the password-hash files; the reverse proxy must set `X-Forwarded-For` for per-address limits (the Nix modules do); rolling back to a server older than this feature disables imperative users until the newer server starts again (a rollback that is closed once an embedding space of the form `text` is registered: [the one-way step](docs/operations.md#vectors-of-a-text-space-migration-044)).

## Selecting a store

Set `storage` in the server's JSON file to `postgresql` (the default if omitted) or `memory`, or to one of the two
native stores, `mongodb` and `clickhouse`, which each have an operator page that states what this revision does with
that selection: the [MongoDB page](docs/mongodb-operator.md) and the [ClickHouse page](docs/clickhouse-operator.md).
Any other value, including `null`, is invalid. The NixOS and Home Manager modules do not render `storage` for
PostgreSQL; for a native store, the store's page says whether they admit it. Changing `storage` moves no data.

For PostgreSQL and memory:

| `storage` | Can serve | Can import (`migrate-store` target) | Can run a stopped command | Can reclaim |
|---|---|---|---|---|
| `postgresql` (default) | yes: `serve`, `serve-standby` | no (it is the source) | yes: `migrate`, `reseed-claim-order`, `search-fill`, `search-verify`, `count-embedding-change` | yes: the background upkeep of `serve` |
| `memory` | yes, keeping nothing between processes | no | no: each refuses `config` | nothing outlives the process |

The same four columns for `mongodb` and `clickhouse` are on each store's page.

On PostgreSQL and in memory the uploads are kept in the store, and a server file with `files: "filesystem"` is refused there
in this revision, in the stage `config` before anything is contacted; the file-system placement is selectable on MongoDB and
ClickHouse (their pages above). There a directory path with a component that contains the Unicode replacement character
(U+FFFD) is refused `store-binding`.

PostgreSQL requires `jdbcUrl`, `databaseUser`, `databasePasswordFile` and `databaseLimits`, with the existing rules
for the optional pool sizing and start wait inside `databaseLimits`. For `memory` omit all four, or supply the whole
block: supplied settings are validated just as on PostgreSQL, but no database is contacted and no database password
file is read. The usual user, HTTP and model configuration still applies.

`memory` is for product simulations. `serve` runs the worker and `serve-standby` serves the writable API without
indexing workers. Sessions, uploads, account state, indexing and other writes are kept only within that process;
a restart begins empty. There is no Models view (no routes or readings loop). `migrate`, `reseed-claim-order` and
`count-embedding-change` refuse with `config` in their own stages: the memory store keeps nothing between processes.
A declared embedding identity is adopted at each start. A reported block asks its service at each start and, with
no saved adoption to fall back to, fails `model-identity-unknown` if the service does not answer. With the default
`search.index: legacy`, memory uses folded unstemmed words without query syntax in the published-piece index and
folded substring matching in Archive Lexical. With `shared` both readers use the shared index and exact scans.

A native store that a revision refuses names the work that remains in its `config` refusal; the store's page lists it.

ClickHouse's native `UploadStore` is described below; whether a placement of it is served is on the
[ClickHouse page](docs/clickhouse-operator.md).

The dashboard's Search that is answered by clauses
([contract](CONTRACT.md#search-by-clauses-current-19-no-change-of-the-model); `ArchiveIndex.searchRanking`, and the
answer by clauses of `ArchiveIndex.sourceSearch`) is built in memory and on PostgreSQL. The contract describes it as
the PostgreSQL storage answers it. In memory its ranking and its cursor are the store's own
(`chronicle-memory/clauses/v1`), in Hybrid a clause's best 1,000 pieces by its words are added whatever the number
of pieces that hold them (no bound of 10,000 pieces), and a request reads one snapshot of the archive under the
archive's lock, not a transaction of a database. The two native stores do not have it until their archive index
is built, and its contract suite, `ArchiveClauseSearchContract`, has no leg on either.

Neither native store is required to keep Models readings. The store-specific sections below describe the parts
that are already built and the limits that remain.

**One vector a piece on MongoDB and ClickHouse** (the owner's decision of 11 December 2026). On PostgreSQL and in the
in-memory store an embedding space has a stored form: `piece`, a vector for each piece, or `text`, one vector for each
distinct text of an owner with a reference from each piece. The storages on MongoDB and ClickHouse keep a vector for
each piece and have no form `text`; it is not remaining work there. What a search, a reuse of an embedding or a purge
answers is the same under either; the form decides how much is stored (in production 6,973,572 pieces refer to
5,370,611 distinct texts of their owners, about 23% fewer vectors under `text`). The contract cases of the form `text`
(`StorePart.StoredForm`) are cases of PostgreSQL and the in-memory store.

Transfer verification compares the stored vector bits and actual posting words, counts and ownership. Sampled
lexical and known-vector searches are only smoke checks: different query-vector conversions can order exact ties
when comparing stores, even when the stored vectors agree.

PostgreSQL transfer does not support a source with a current completed held restore. Source preparation
reports `UnrepresentableStaging` on the index installation before any target is reserved. Leave the archive
on PostgreSQL; there is no supported source-side remedy today. Held proofs and sealed but uninstalled
preparations do not block preparation. The receipt probe compares only the current installation's keyed
checkpoint, with the exporter's 2 MiB native JSONB bound; a checkpoint over that bound reports `Limit`.
For a compressed checkpoint this check uses the codec's worst-case expansion, before expanding the value.

### `migrate-store`: moving the archive to MongoDB or ClickHouse (offline)

Whether this revision carries out a request for a target and placement is stated on that store's page
([MongoDB](docs/mongodb-operator.md), [ClickHouse](docs/clickhouse-operator.md)); nothing below changes it.

```text
chronicle-server migrate-store transfer.json run    8bed0306-0991-4d86-b0a2-347ffdb43122
chronicle-server migrate-store transfer.json resume 8bed0306-0991-4d86-b0a2-347ffdb43122
chronicle-server migrate-store transfer.json cancel 8bed0306-0991-4d86-b0a2-347ffdb43122
```

The command moves one PostgreSQL archive to one empty MongoDB or ClickHouse database: it freezes the source,
reserves the target, copies bounded units, reads **all** content back from the target, retires the source and then
completes the target. The UUID is the transfer's identity: choose a new canonical lower-case UUID for `run`, never
reuse one, and give the same UUID to `resume` and `cancel`. Nothing else selects a transfer: there is no force switch,
no environment bypass and no reverse or in-memory route. Files placement, a source that already keeps bytes outside
the database, mixed placements and a `storage` other than the two native stores are not this command.

**Release standing.** A target and placement whose store has no released opener for it (its page says which) is
refused: a request that is valid in every other way ends `NotReady` before anything is frozen or opened at the
target, for an empty archive too, and nothing in the configuration changes that. Do not plan a cutover from this
section; it fixes the operator contract that a release will carry, which the owner has not yet approved as final.
Whether a completed successor is served is its store's page's statement too.

**Configuration** is the serving file's flat PostgreSQL settings (`jdbcUrl`, `databaseUser`, `databasePasswordFile`,
`databaseLimits`, users, embedding, indexing, accounts ...), one section `mongodb` or `clickhouse` (url, database, user,
`passwordFile` and `startWaitMs`; a MongoDB login is `user`, `passwordFile` and `authSource` together or none of them;
credentials stay in files), and

```json
"transfer": {"sourceArchive": "7c9e6679-7425-40de-944b-e07fc1f90ae7", "scratchDirectory": "/var/lib/chronicle-transfer"}
```

A single native section is selected by being there; with both, `"storage": "mongodb"` or `"storage": "clickhouse"` selects
one, and the other is checked but never opened. `sourceArchive` pins the archive the command may act on. The scratch
directory is persistent, absolute, already exists, is owned by the service account with mode `0700`, lies on a local disk
under protected ancestors and is not a symbolic link; the command creates nothing outside it. A path with a component that
contains the Unicode replacement character (U+FFFD) is refused as an invalid `transfer.scratchDirectory`. A misspelt member
is refused, not defaulted.

**Before `run`.** Back up the PostgreSQL database, the configuration and keys, and the target's configuration together.
Stop **both** serving modes (`serve` and `serve-standby`), every automatic restart of them, `migrate`, `reseed-claim-order`,
`search-fill`, collectors and any other writer. The freeze waits a bounded time for transactions to leave the tables and
refuses as `SourceBusy` if one stays; a process left running is not stopped by the transfer, its writes then fail. The
target database must be empty and not used by any other service. Finish or abort uploads and wait for jobs: live work is
refused as `LiveWork`.

**Output.** Final results go to standard output, everything else to standard error; every line starts with
`chronicle migrate-store`, names the mode and the public UUID and carries counts and codes only, never configuration,
credentials, native error text, cursors or transcripts.

| exit | when | line |
|---|---|---|
| 0 | `run` or `resume` reached the target's `Complete` | `completed source=retired target=complete [records=N bytes=M] root=<sealed root>` |
| 0 | `cancel` returned the source to `Active` and disabled the target | `cancelled source=active target=disabled` |
| 1 | a refusal | `refused code=<Code> [phase=<step>]` |
| 1 | an interruption or a signal; the outcome of the unit in progress is **unknown** | `interrupted status=unknown [phase=<step>]` |
| 1 | the decision is durable but its scratch cleanup is not | `cleanup-pending decision=<completed or cancelled> ... code=<Code> retry=<resume or cancel>` |
| 2 | the invocation or configuration is invalid (nothing was opened that could change) | `invalid member=<name>` and the usage line |

Progress is told as `phase=<step>` and `sealed records=N bytes=M`. The sealed root is shown when the decision is known.
`SIGTERM` and `SIGINT` take effect between bounded units. A lost reply is never a rollback: after `interrupted` or any
exit 1 with a frozen source, repeat the **same** command with `resume` (a run that was cut before the freeze committed
refuses `resume` as `SourceChanged`, with the source still `Active`: repeat `run` with the same UUID), or give up before
retirement with `cancel`. `resume` recovers a completed decision exactly as it was made, also after the target served
writes; it never compares the frozen source with live rows.

**Cancel and forward.** Before retirement `cancel` disables the reservation at the target (also on an empty one), thaws
the source and removes the scratch. After retirement there is no way back: the only way is `resume` to its end; `cancel`
is refused as `WrongRetirement`. A cleanup that is still pending is finished by repeating the command named by `retry`.

**Refusals and remedies.** `NotReady`: this release does not carry the target. `Placement`: the source keeps bytes
outside the database; leave it. `Deployment` and `AccountKey`: the configuration differs in policy, embedding, users,
tokens or account key from the saved one; restore the original configuration. `SourceLayout`: start this release once
(`migrate`) before the first freeze; or the scratch holds something that is not this transfer's; or the source holds
an identity of provider sign-in (a row of `ponygirls_account_identities`), which no transfer of this release carries: it
is refused before anything is exported, and so is the readback of a target that holds one. `SourceChanged`: the UUID
is consumed or the source is in another state; read the mode against the state. `SourceBusy`, `Interrupted`: retry.
`LiveWork`: drain jobs and uploads. `TargetOccupied`, `TargetChanged`, `WrongReservation`: the target is not the empty
database this transfer reserved (a replacement keeps the name, not the identity). `resume` and `cancel` open the target
the same way, so both are refused with the same code while it differs: put the reserved database back, or remove what
does not belong to the transfer, and repeat the command. If the reserved database is lost, no command of this release
returns the source to service (see Limits). `Disabled`: the transfer was cancelled; start with a new UUID. `WrongRetirement`: it retired
already; `resume`. `UnrepresentableStaging` and `Limit`: the archive holds a shape or size that the target cannot
represent, or the source has a current completed held restore; leave it on PostgreSQL, there is no remedy today.
Other codes name the first mismatch (a kind and a range, never content): do not retry, `cancel` and report them.

**Limits.** The fence does not defend against a superuser, a restore or uncoordinated DDL. Finish a transfer or cancel
it before this release is upgraded: an upgrade needs an `Active` source, and a frozen or cancelling source can only be
recovered by a **physical** restore that keeps the guarded tables' identities; a logical restore breaks it. The scratch
check is made when the command starts and does not promise that the directory stays usable: the exporter's own lock
decides, and a failure there calls for `cancel`. Searches in the verification are smoke checks only; equality is
established on stored bits and posting words.

### PostgreSQL transfer source fence (internal)

This is the source decision only; the command that drives it is [`migrate-store`](#migrate-store-moving-the-archive-to-mongodb-or-clickhouse-offline), which carries out a request only for a target and placement that its store's page names as released. Before a
transfer, stop both serving modes, all automatic restarts, and other writers. The freeze waits a bounded
time for existing transactions to leave the owned base tables in Chronicle's schema, then commits the write
guards and the freeze marker together. A process left running is not stopped by the fence; its later writes fail.
Cancellation leaves the source fenced until a matching durable target disable and, for files, a matching root
reclaim. Retirement leaves the fence in place; recovery is forward-only. The fence does not defend against a
superuser, a restore, or uncoordinated DDL (including modifying or disabling the guards by hand).

Finish an in-flight Store transfer on the old release, or cancel and thaw before upgrading: the upgrade requires
an Active source. Cancel before taking a logical dump. Frozen or Cancelling recovery requires a physical
PostgreSQL restore preserving the guarded tables’ identities; there is no supported in-flight recovery after a
logical restore changes them.

The internal PostgreSQL reader supports legacy snapshot-only files up to **146,057,486 UTF-8 bytes per file**,
based on the assembled page and window measurements below. This is not a limit on the containing snapshot,
an epoch-store file, or filesystem extents. A checked file cut
reads the exact byte length as a scalar before any byte-window conversion. If it exceeds the limit, the reader
reports `Limit` for the file range; preparation or the seal fails before the target can be reserved. Operators
must not proceed with that archive as-is. The exporter neither truncates nor converts it.

On an owned PostgreSQL 18.7 fixture, a file at the boundary, with 38,403 generated messages (92,000,000 text
bytes), occupied a 104,754,363-byte LZ4 snapshot that expanded to 241,642,566 bytes. This models, but is not a
read of, the reported production shape (102,400,538 stored bytes with the same file length). After seal
preparation and reopening, `PostgresTransferPreparation.page` took 2.176/2.114 s for the first/last `FileBlock`
transactions, including the publication and physical-order checks. Its first/last `fileWindow` calls took
2.147/2.175 s end to end, including the checked reads before and after the raw read. The three transactions took
0.044 / 2.085 / 0.015 s for the first window and 0.043 / 2.115 / 0.014 s for the last. These calls ran at
one-minute loads of 71.63–76.08. All measured transactions fit the unchanged 10 s bound.

For comparison, the earlier reader-only measurements at loads of 77–86 timed
`PostgresFrozenTransferArchive.parents` at 2.85/2.10 s and `storeFileWindow` at 2.25/2.14 s, excluding the
assembly checks. The metadata payload probe took 0.83 s; it detoasts and extracts the file to compute the
scalar, but does not convert it to a byte window. On that run the timed page/window backend RSS peaked at
1.01 GB (decimal), with no temporary spill in those reads. The JVM high-water mark was 1.91 GB for the
entire diagnostic, including setup and planting; peak JVM RSS specific to the reads was not isolated.

Each grid pass takes `ceil(file bytes / 1 MiB)` data windows (140 for that file). An ordinary window still
performs two revision counts, two metadata-size expressions, three metadata payload expressions and one raw
extraction. The 140 data windows account for 1,120 logical snapshot accesses, not 1,120 physical disk reads.
A `FileBlock` page walk also rechecks the cut at EOF without reading raw bytes. The short tail still incurs
whole selected-file extraction. These fixture times do not guarantee that slower storage, differently shaped
snapshots or an entire transfer meet a wall-time target.

Before a real transfer, the owner repeats the previous-release rehearsal with the **deployed** revision and
native executable, on an owned test cluster only. With the owned JDBC fixture environment of
`scripts/test-postgres.sh`, set `PREVIOUS_REV` and `PREVIOUS_SERVER` and run from the repository root:

```shell
nix develop .#chronicle --command bash scripts/backend-sbt.sh \
  'chronicleServer/Test/runMain chronicle.storage.transfer.PostgresTransferPreviousRelease'
```

#### Frozen PostgreSQL authority and registry reads (internal)

The reader covers only the directory and owner authority, Chronicle's account records, the embedding-adoption
history, registered spaces and profiles, owner targets and recorded retargets. It is not a complete exporter.
Every page begins a read-only READ COMMITTED transaction, takes the transfer lock shared, then
checks the whole Frozen witness, registered layout, relation inventory and write guards. Cancellation, thaw,
retirement or a different freeze invalidates the old reader. Materialization ends before the lock is released;
there is no snapshot or lock between pages.

These ordered reads require UTF-8 and a native B-tree whose effective key collations compare in byte order (the
C family, POSIX or a built-in code-point collation). The reader refuses an incompatible source layout rather than
sorting the archive. Account pages keep the account library's opaque records and scoped Chronicle preferences;
account fingerprints are not native byte charges or transport sort keys. Adoption pages use the ledger's
validation and preserve the stored document, source and time of every adoption in ordinal order.

A unit selects at most 256 records, with a separate 8 MiB native charge cap before payload is fetched, as well
as the manifest's frame bound. Native charges allow for TOAST expansion and rendering; they are not physical
I/O measurements. A bounded preference lookup may read its admitted prefix a second time to obtain a shortened
continuation. A value too large for the native charge, or a singleton frame that does not fit the requested page,
is refused without advancing. This reader also refuses an authority or registry record whose semantic value would
need blocks, before emitting the record. Inline semantic values use the manifest's canonical JSON; adoption documents
keep their exact stored bytes. Reading and assembling value blocks is later work.

#### Private directory of oversized PostgreSQL values

The refusal above describes the inline-only reader. A separate, internal registry reader maps mutation results
and space/profile descriptors by their checked native keys. It leaves values at or below 1 MiB inline, and an
admitted larger value becomes a reference to its canonical length and whole SHA-256. A product startup can
still register such a profile descriptor; the current embedding manifest bounds declarations and hence spaces,
and current mutation receipts are bounded by their response shapes. The writer at `36c6dea9c` could register a
larger space descriptor; the current read still checks its space identity and width. Adoption documents remain opaque.

The caller provides a private, owned local directory and retains its exclusive OS lock through preparation and
cleanup. The append-only field and page indexes contain only typed keys, source/window coordinates, lengths,
and digests. Both indexes are forced before an atomic, directory-synced replacement of their committed lengths
and the exact consumed parent frontier. The directory is bound to the entire Frozen witness. A separate parent
walk compares references both ways before publication; on reopen, integrity checks advance in bounded steps.
A live handle checks the committed coverage before using it, even at EOF. File stamps bind logs to their
owned incarnation and leaf before recovery or cleanup may modify them. Missing, incomplete, stale or foreign
state is never EOF. A matching observed terminal pair removes the data; an empty lock anchor remains so
cleanup cannot split ownership. Interrupted terminal cleanup is retryable, but its residue cannot be prepared.
The prepared-order namespace uses the same handle and terminal cleanup; block recovery leaves its contents alone.

A block page seeks the typed parent/field index in logarithmic field lookups, moves on the exact byte grid, and
never scans intervening inline parents. Each probe reads and decodes the whole field descriptor, including
any stored element positions. Only single-datum windows were timed. The fresh Frozen check covers lookup
and materialization, even at EOF.
Insufficient framed budget refuses rather than shrinking a block. The single-datum renderer charges TOAST
and numeric text expansion, parse shape, UTF-8 ordering, escapes, decimals and copies before allocating each
phase. It checks whole length and digest and slices afresh per block: approximately `V × ceil(V / 1 MiB)` byte
work, plus parsing and sorting. A typed `Limit` refuses a datum whose charge cannot be admitted; this is not a
containing-snapshot limit or an owner-approved source ceiling. This build refuses a proved binary expansion
above 2 MiB, a native text bound above 16 MiB, or a JVM charge above the lesser of 256 MiB and a quarter of
maximum heap. The registry still applies its separate native page admission before these singleton checks.

In a JVM with 32,178,700,288 bytes maximum heap, a fixture with 60 nested wrappers, 2,048 scalar siblings,
escapes and expanded numbers took 310/83/27 ms at 1 MiB and 111/102/94 ms at 8 MiB (proof/first/last window).
The maximum sums of JMX pool peaks were 23.1 and 100.4 MB, including the fixture and runtime. For this shape
the last admitted window was at 10,072,875 input code units (10,073,066 canonical bytes); it took 102/125/110 ms
and peaked at 160.2 MB. A blocked parent proof also reserves one full window; one more input unit refused the
proof itself in 102 ms. The 64 MiB proof refused in 5 ms with the already constructed fixture
occupying 159.1 MB; excessive depth, fanout and decimal expansion also refused.

On an owned PostgreSQL cluster a registered profile yielded 1,136,142 canonical bytes after reopen, with
88 ms for its first block and 42 ms for its short tail. Direct checked reads of product-registered profiles at
1,048,776 and 2,096,328 stored bytes took 149/65/39 and 180/113/84 ms respectively (proof/first/last), with
16.2 and 28.8 MB maximum sums of heap pool peaks. The 8 MiB registration was refused by the renderer before
payload fetch (22 ms); the owned 64 MiB fixture hit its existing startup statement timeout before the renderer.
These are shape-specific measurements, not coverage guarantees for every retained PostgreSQL value.

## Chronicle immutable byte placement

The internal `chronicle.storage.files` seam places immutable raw and upload bytes; it does not yet change the
server's storage selection. The archive owns admission, receipts and the logical extent map. It keeps a shared
staging guard through the naming decision and takes an exclusive shard guard before committing an erase claim.
The guard and candidate pages are not delete authority. A failed prepare or ambiguous archive commit does not
unlink bytes. A committed erase claim can be retried, including forcing the parent after an already-completed unlink.

The disk adapter opens an explicitly adopted, private root. Its marker binds the archive UUID and reserved nonce
to the root's device and inode. Only an empty or matching prefix of the reserved binding can resume interrupted
adoption. Serving and writable standby can share a root across processes; handoff requires exclusive admission,
and only one process can hold maintenance leadership. Reads recheck the binding and open only the requested
window's object, without holding shard locks. A handle that detects a binding failure must reopen. Installation
forces an exclusive temporary inode, hard-links its final name without replacement, unlinks the temporary name,
and forces the shard and its ancestors. The two byte-contract legs and disk fault tests run in `scripts/test-fast.sh`.
Reopening after an injected failure checks operation ordering, not survival of power loss.

Use a local Linux filesystem that honors file and directory forcing, atomic hard links and interprocess file locks.
The mount-type check refuses common network and user-space filesystems; accepting a type is not proof of those
guarantees. Names and directories go through the primitive JNI bridge Chronicle shares with Manure (`shared/posix-jni`);
bytes and locks stay on the JDK's file channels, opened on the inode the bridge pinned. The adapter uses
descriptor-relative no-follow opens and unlinks, private 0700 directories and 0600 regular files. Directory creation
and hard links (which never replace a name) are calls relative to the directory descriptor the adapter holds, and a
directory is forced through a file channel opened on that descriptor (through `/proc/self/fd`); before each, the root
and the directory are rechecked by path against the held identity. Names are fixed or generated.
In production the root must be service-owned (checked against Linux procfs), and any ancestor up to the
filesystem root owned by neither the service nor the superuser causes refusal, including ancestors with
unmapped owners in rootless containers or the Nix build sandbox. Deployments cannot set a different starting
point for this check. Group- or other-writable ancestors must be sticky, as `/tmp` normally is, so another UID
cannot replace a checked path component. This does not defend against another process of the same UID rewriting
directories or entries, including a swap between the file-type check and opening, or hostile hard links. NFS and
multi-host use are unsupported.

PostgreSQL's external placement is explicitly selected in fixtures only. A staging writer waits for a shared
PostgreSQL shard gate before entering its physical staging scope. A reclaimer only tries the exclusive gate,
then tries the physical scope, and releases the physical scope first. Separate gate sessions make a lost claim
reply independent of that exclusion. The fixture gate pool needs separate request and reserved slots within its bound; deployment sizing is not specified.
Claim and acknowledgement pass over a held inventory row. Purge only
hides and tombstones; upkeep retires the inventory after the committed tombstone and absence of revisions,
once any open attempt that raced the purge has ended or expired. Upload upkeep retires only an ended attempt's private tail, even
if the companion rows were already detached. Published prefixes and old readable revisions are not retired by
upload upkeep. Acknowledgement keeps the root binding and object ID fence, including after a purge.

Drain old file writers before upgrading. PostgreSQL reserves each ID before creating bytes. Unnamed reclaim is
unarmed in every current assembly. When armed, it reads one bounded page of actionable IDs from PostgreSQL, never
from a directory listing. First observation fences late naming; at least 168 hours on the database clock later, a
confirmed ticket allows deletion of just that ID's two private names. After interruption the same ticket is replayed,
including forcing the directories on absence, before acknowledgement. Frozen, cancelling and retired sources do not
observe or resume unnamed work. Known (named) retirement is unchanged.

**After restoring the database from backup, do not arm reclaim until the database and directory are known to be a
pair.** Restore offline from a verified quiescent pair; a matching root marker is not pairing evidence. Quarantine an
unpaired root rather than running either cleanup path. No unreserved files are adopted. A private regular file replaced
by the service user at a reserved name can be indistinguishable from the original; modifying the private root behind
Chronicle is unsupported.

Transfer neither drains nor erases. Run the Active service’s ordinary upkeep on a verified pair until pending
obligations finish, then freeze. Unnamed reclaim stays operator-armed and waits seven days from first database
observation. Files transfer is not enabled.

After Complete, restore only a verified current successor database/directory pair taken after hand-off. Verify it
offline and reconcile subsequent writes and purges before exposure. Neither side admits a pre-hand-off directory
beneath Complete. Restore that pair; without it recovery is unavailable. The stamp is a hard link checked by
device and inode. Copying, or rsync without preserving links, does not carry it; even preserving links does not
rebind the root. Storage without stable inodes or directory forcing is unsupported.

## Chronicle in-memory storage

`chronicle.storage.memory.MemoryStorage` assembles the existing in-memory implementations without a database. It
receives the configuration's storage limits, profile catalog, clock, upload policy, raw window size and job budget.
The server runs `lifecycle.start` before serving. Requests and the worker share the same archive. No data survives
a restart. `Database` itself is a PostgreSQL resource, not a port. The serving graph reaches the memory store
through the surfaces below.

The in-memory archive defaults to keeping raw files and accepted part bytes as strings. A constructor-selected,
not yet deployment-selectable placement instead keeps ordered manifests, extents and upload validation facts in
memory and places the raw bytes in a supplied immutable byte store. It removes known private tails and purged
objects only after claiming them; failed writes can leave unnamed bytes for later orphan recovery, not an inline
unlink. The byte root belongs to that archive instance and must not be reused to recover its lost metadata.

Snapshot ingest and upload commit on memory and PostgreSQL install the new revision's metadata in `chronicle-heads`
in the same unit as the legacy revision, job and receipt. The head stores metadata values and folded head tags,
not status, generated tags or messages. An indexing opt-out hides word matches, not fields of an admitted head.
PostgreSQL prepares the retrieval schema at startup. Its one head part and one pair page each have the shared
adapter's 8 MiB encoded limit, including framing and (for the part) lexical analysis; the largest field varies
with the rest of the head. Capacity refusal leaves both stores of the revision unchanged and returns store
unavailability, without truncating fields. Memory has no encoded-byte ceiling. By default neither search door reads the
new index (`search.index: shared` moves the MCP and Archive doors to it; see the paragraphs on `search.index` under
[Shared-index collection](#shared-index-collection)); publication preparation, startup admission and purge are described in [Indexing and recovery](#indexing-and-recovery).

On PostgreSQL, run `chronicle-server search-fill CONFIG.json [PACE_MS]` to backfill existing session heads and
published pieces, in that order. It needs a schema left by this release's start (or `migrate`) and a configuration
that keeps the saved embedding adoption.
A reported identity is asked for once and can fall back to the saved adoption; there are no embedding requests.
Before walking any sessions the command checks that no start changed the saved adoption during that check.
The command takes no start lock, runs no migrations, and keeps no cursor or lease. It can run beside the server
or another fill. After an interruption, simply run it again. To pace writes beside a server, pass a non-negative
whole number of milliseconds after the configuration path (within the timer's range). The command sleeps that
long after installing a session's pieces, not after recognising a current session. Omit the argument for no pause.

**Earlier-space proof (internal, memory and PostgreSQL).** Separate from this command, the held-pieces
producer authenticates one current legacy publication in another embedding space. Its seal is neither a
retrieval seal nor an installation receipt. Nothing is installed, served, queued or opted in. It reads the
publication's own revision, metadata, generated tags, registered profile/space and component form. Its
namespaced source key contains the session UUID and immutable birth-revision binding; a new collector
lifetime has a different key. The pin names the generation and binds its published revision identity,
lineage and Chronicle profile. The projection uses Chronicle's retrieval policy and lexical rule. Owners
and admission owner come from the live source. PostgreSQL checks posting identity separately from its
nullable tie; memory's historical order is the complete, present posting sequence in slot order. Both
encode even an equal-to-slot legacy tie explicitly. Neither consults a model or the ordinary omission journal.

One replaceable checkpoint per session commits each seek with its rolling digest. It contains no piece,
vector or tag text. The pair commitment chains SHA-256 over JSON arrays of the previous digest, key and
value, in canonical distinct pair order. A lost acknowledgement is resolved only by matching the exact
prior or proposed record **and** the live observation; a mixed result stays unknown. Stable invalid source
evidence ends that attempt with a named omission; a busy or unavailable store does not. A different
publication or fence can be proved from the beginning. An unused row can remain after a tombstone; a
fresh borrow will not validate it, and reopening an absent or same-space source reclaims it. A sealed borrow is local to the callback and thread and serves at most one page. It checks the
seal against the live generation, owner, target, preference epoch, index life and complete expected head
(including metadata) on use. A target created after the seal invalidates it, even at the same epoch with
no head. The future restore writer must create under its own authority **before** its proof or prove again.
It must reconstruct and verify description pages under that fence; a description token isn't evidence of
what was appended. The producer authorizes fresh attempts only (`replaces=None`). If a consent cycle
invalidates a seal after stage creation, the new proof names the same generation/digest version. The restore
unit must authenticate the prior stage token from its own joined journal before requesting replacement.
Substituting it into this unit's request is refused. No change here to the ordinary fill, verifier, either door or the serving caveat.

PostgreSQL takes the publication reader's table prelude before the registry and a transaction-local try-lock
per proof source. No source or owner row lock spans the scan. Unique chunk IDs and one-to-one posted rows,
disjoint covering origin intervals and per-slot checks establish forward membership. Each checkpoint and
borrow rechecks the published generation's exact parent. A root with no assigned version is flat even if
an older writer left the root's own lineage ID in place. It uses generation tags and cross-checks its own
ordinal index against the stored passage piece counts: a missing last chunk is not an empty tail.

The reverse check covers every posting legacy search admits: the published generation's own postings
unconditionally, and an earlier origin's posting when its ranking ordinal lies in an interval of that origin.
Every admitted ID must address a chunk in the selected storage membership. On a child the same inventory
page can now use two indexed interval probes per posting: one at the posting's tie to decide inherited
admission and a separate one at the chunk's storage slot to check membership. Those ordinals need not be
equal. Own postings skip the admission probe. The root path measured below is unchanged; no additional
page or SQL execution is needed on a child. A short session fits one indexed header probe. If it doesn't fit, the proof walks the search
heap backwards from a captured end in bounded block ranges; the session index has no second seek column.
A long lineage may likewise need physical segment-block probes to exclude a closed interval with a future
end. These paths can visit unrelated sessions or lineages; physical rewrites invalidate their locators.
Each payload page addresses at most 128 slots; a 1 MiB
working budget on JSON size plus component/framing allowance cuts a shorter prefix, with one large item on its
own. This is not a new publication count limit. Memory tries the archive lock without waiting and holds it for
one unit. It checks in constant time that the immutable list installed for search is the one the publisher
used for the slot vector. Proving every slot has its posting then establishes that search filters none out.
The memory journal keeps an immutable set of seen IDs until seal or omission. Its predecessor-version lookups may
scan version headers, but do not copy the archive or materialize other publications. Memory has no independently
nullable tie column or flat pre-lineage writer. The stores' internal proof is not portable transfer authority.

**Held proof measurement.** One owned PostgreSQL run, 80,096 synthetic pieces in a flat *version-0
lineage root*, one generated tag, 256 dimensions in `piece` (Float32) form. The fixture used the legacy
publisher with index preparation disabled; it did not ingest 80,096 source messages. `work_mem=4MB`,
fsync, synchronous commit and full-page writes on; one-minute load 69.65 at planting, 67.98 at proof
start and 70.46 at completion. The plant was purged and the private cluster stopped. This is not a production estimate.

| Proof unit | Units | JDBC executions per unit | Median socket bytes sent / received | Raw component bytes per unit |
| --- | ---: | ---: | ---: | ---: |
| Open | 1 | 11 | 11,443 / 5,816 | 0 |
| Check version, intervals and reverse posting inventory | 109 | 12–13 | 8,385 / 5,046 | 0 |
| Content | 626 | 12 | 9,871 / 326,405 | 131,072 (98,304 on the last page) |
| Reopen at slot 40,064 | 1 | 7 | 5,903 / 3,730 | 0 |
| Description pairs | 1 | 12 | 8,015 / 5,047 | 0 |
| Chronicle seal | 1 | 11 | 7,849 / 5,007 | 0 |

**Total:** 739 units, including the read-only reopen; 8,864 JDBC executions, 7,129,772 bytes sent and
204,787,208 received (211,916,980 combined), versus 82,018,304 actual logical component bytes. Maximum
13 executions and 336,276 combined socket bytes in a unit. The 738 checkpoint writes had a sum of
281,330 bytes of tuple images (`pg_column_size`, maximum and final tuple 453 bytes); that is not WAL or
heap growth. Reopen took 7.13 ms, without re-reading a component. Seal took 9.83 ms, 9.25 ms from the
checkpoint lock reply through the commit reply; the longest such lock interval was 88.54 ms. Content
pages took 21.73 ms at the median. Elapsed proof time, including the separate tuple sampler, was 18.44 s.
Statement counts are JDBC executes; socket counts include protocol framing and transaction control on the
measured pool, not plant, sampler or purge traffic. Neither is a count of rows PostgreSQL visited. More
origins, historical intervals, other component forms or wider annotations can change these costs.

The held-proof migration creates only its checkpoint relation, once under the file-derived lifecycle marker.
A transfer freeze now expects the layout left by this start. A database started only by an earlier build
is refused by a freeze until this build has started it once. Nothing in a transfer is accepted as a live seal.

**Earlier-space preparation (internal; no producer is connected).** The memory and PostgreSQL workers
can now create a headless target, then prove a single earlier publication and reproduce it up to a sealed,
**uninstalled** restore stage. A claimed ordinary omission must be reconciled before touching its recorded
index point. A failed proof does not detach the empty life: a different writer may have a draft there.
Purge detaches it normally. Neither the empty life nor the sealed restore makes a piece searchable.

Each step releases its Chronicle and retrieval guards. The separate restore journal names the source proof,
actual replacement mapping, description seek and pair commitment, appended digest, verification offset and
exact stage. A lost acknowledgement is checked on a fresh joint unit; a repeated page must compare equal
through the port. A new proof after a consent cycle can replace only the last assigned restore token in that
life and version. Collection of abandoned bytes doesn't consume that anchor. Memory reopen means a new
worker on the same archive, not restart durability.

The held proof commits the whole publication, not each nonfinal leaf. If stored evidence changes after
proof, a nonfinal append can therefore checkpoint different bytes. The checkpoint folds what the port
actually accepted; reopening continues that fold, never rehashes the already staged prefix. At seal,
`held-content-changed` ends a mismatching attempt, abandons its exact token and invalidates its proof
in the same unit. Nothing is installed. Even if the source has since been repaired, that attempt's work
is lost: opening the session again proves it afresh before replacing the abandoned stage.

On an owned durable PostgreSQL cluster (`work_mem=4MB`, fsync, synchronous commit and full-page writes
on), a two-piece source cost one 105-byte life tuple before proof. Removing the last piece's posting
then left the same life plus a 381-byte proof-omission tuple, **no** restore checkpoint and no description.
Across the life and two journal relations (including TOAST and indexes), allocation relative to before
creation was unchanged after creation and up 16,384 bytes after omission. Allocated pages and individual
tuple images are different measures; the zero allocation delta does not make the life free.

For an 80,096-piece version-zero legacy root, one generated tag, 256 Float32 dimensions, the load was
90.92 at planting, 98.93 at the first preparation read and 75.31 at completion. The measured pool's
socket traffic includes protocol framing; it excludes planting, the separate tuple sampler and purge.

| Phase | Calls | JDBC executions | Socket bytes, both directions | Checkpoint writes | Sum of call times |
| --- | ---: | ---: | ---: | ---: | ---: |
| Observe absent / create life | 2 | 52 | 57,557 | 0 | 0.047 s |
| Prove the legacy publication under the live target fence | 738 | 19,927 | 218,098,040 | 738 | 20.904 s |
| Bind, reproduce description, begin restore | 5 | 297 | 279,232 | 5 | 0.232 s |
| Append actual legacy leaves | 626 | 53,210 | 793,359,143 | 626 | 69.295 s |
| Reopen midway without fetching a component | 1 | 58 | 58,102 | 0 | 0.040 s |
| Verify through the final uninstalled seal | 626 | 45,074 | 306,723,594 | 626 | 36.131 s |

Across all 1,998 calls: 118,618 JDBC executions and 1,318,575,668 socket bytes versus 82,018,304 raw
component bytes. Proof maxima were 28 executions and 344,727 bytes per call; append maxima were 85 and
1,268,005; verification maxima were 74 and 490,288. Proof checkpoint tuple images totaled 281,330 bytes
(maximum 453), restore checkpoints 2,459,772 (maximum 1,990). These aren't WAL bytes. The longest
observed interval from the owner row-lock reply to commit was 77.94 ms in proof, 677.30 ms in append,
333.88 ms in verification. No lock spans calls. The table measures writer time, not sampler, plant or
cleanup time. Both plants were purged and the private cluster stopped; this is not a production latency
bound, a result for a long inherited lineage, or evidence of installed serving behavior.

The restore journal migration runs once under its file-derived marker and is re-entrant on existing objects.
It is now the required source layout: an older active database needs this start before transfer freeze. A frozen
header and any draft are not portable restore authority. Before connecting any producer, the next unit needs
an installation receipt atomic with the switch, reconciliation of ordinary omissions, and discovery and
bounded cleanup of interrupted work even if nobody revisits that session. Neither selector changes here.

**Held switch (internal; not wired).** PostgreSQL and memory can install one sealed earlier-space publication
without embedding or granting consent. Its restore checkpoint binds the attempt and token, source birth,
owner, published revision and generation, lineage, original descriptor and form, count/digest, and installed
Manifest life and head. A changed publication refuses; a substituted mapping conflicts. After a lost reply,
a fresh view confirms the exact installation, reports a clean writer conflict for the unchanged preparation,
or leaves the outcome uncertain. On a durable three-piece × 256 Float32 PostgreSQL plant (load 76.30),
receipt lookup, joined write and recovery observation used 3/56/13 JDBC executions, 3,827/92,904/21,789
socket bytes and 1.89/54.48/7.58 ms from the publication-table lock reply through commit, respectively.
These are one run's costs, not bounds. The receipt is maintenance evidence, not reader authorization.

Both passes page by `ch_sources.id`. For heads, a read-only snapshot compares the current revision with the installed head's
version (or, for a tombstone, checks both incarnation fences). Only a discrepancy enters a write unit. A unit
first takes the startup-sensitive relation locks without waiting, then takes the owner row (`FOR SHARE`), per-source
ingest advisory lock, open upload row if any, owner target (`FOR SHARE`), shared indexing preference, and source
row (`FOR NO KEY UPDATE`) in ingest order. Chronicle requests row and advisory locks without waiting; the first
statement sets a transaction-local `RepairLockTimeout` of at most 100 ms per other lock wait, including planning
or opening a relation or index and locks inside the shared writer. Expiry anywhere in the unit is treated as busy
and rolls back before the retry pause. It reads the state again at Read Committed before using the index's
incarnation and CAS, taking retrieval guards last, pieces before heads if detaching. Upload completion takes the
same locks; purge takes upload and source before either guard and never takes the ingest lock. Publication,
rebuild and mass retry take target/preference before source and job locks; the fill needs no job row. The relation
prelude takes its locks before the fill holds a row lock; the fill never takes the start lock, and start's
admission reconciliation does not take source guards. There is no reverse lock edge. A concurrent ingest behind
the UUID cursor installs its own head.

Before starting the pieces pass, one read-only statement counts live published sessions with a piece interval in
that lineage that ends after the published version (retired) or starts after it (open). If any are found, the
command reports the count and refuses the pieces pass. Heads have already been repaired at that point.

For pieces, the page snapshot uses one index read per live published session to compare the installed pin's
version prefix (`generation.`) with the published generation ID. This is not a content or receipt check: it
cannot detect a wrong digest, missing or different pieces, wrong metadata, or a missing or inconsistent receipt
under a matching version prefix. Every other live published session goes to the existing per-session fill
outside the snapshot, with the ordinary writer's piece count limit. That fill judges the live publication on
entry and can resume previously committed checkpoints. Pieces fill also tightens the transaction-local lock timeout
before taking fill locks, including on an entry creation that waits for another writer. A publication reported stale is counted as stale until
its single revisit after the walk settles it. A retryable lock or writer refusal in either pass is deferred after
four retries with a 100 ms pause; the walk continues. A pieces refusal that also carries a cleanup or observation
failure stops the command instead of being retried. A fully current corpus needs no writes.

Stdout progress (every 1,000 sessions in each pass) and the final `search-fill` line carry the head counts
(examined, installed, replaced, current, detached, unrepresentable, deferred) and `pieces-` counts (examined,
current, installed, already installed, held and not indexed by reason, absent, stale, deferred). A tombstone
already detached is current for heads; a tombstone or session without a publication is absent for pieces. The
separate per-session diagnostics name unrepresentable heads, `StoredForm` holds and not-indexed publications only.
An unrepresentable head, a deferred session, a session still stale on revisit, or a failed command gives an error
exit status. Held and not-indexed pieces do not: the ordinary writer would not index those publications either.

**Corpus measurement.** `Test/runMain chronicle.SearchFillMeasurement` used an owned PostgreSQL runner with
`pg_stat_statements` preloaded (runner durability disabled), the role's `work_mem` of 4 MB, and 768-dimensional
synthetic vectors in the legacy text-vector form. The 500 sessions had 81,920 pieces: 250 sessions of 64, 220
of 160 and 30 of 1,024. The first command installed all 500 heads and pieces publications. The rerun found all 500 current in
both namespaces. Statements exclude transaction control; units are committed transactions, including reads.

| Run | Wall time | Statements | WAL bytes | Units | One-minute load, start → end |
| --- | ---: | ---: | ---: | ---: | ---: |
| Fill | 143.129 s | 186,244 | 695,396,472 | 5,463 | 40.76 → 36.88 |
| Rerun | 0.182 s | 1,074 | 0 | 13 | 36.88 → 36.88 |

The lineage count returned zero; its `EXPLAIN (ANALYZE, BUFFERS)` scanned 2,000 interval rows (500 piece
intervals), taking 0.535 ms of execution and 0.436 ms of planning. At 22,624 sessions and 6.88 million pieces,
a simple projection multiplying the measured costs by the piece ratio (83.98×) gives 3 h 20 min, 15.64 million
statements, 58.4 GB of WAL and about 459,000 units for the fill. The same arithmetic gives 15.2 s, 90,200
statements, zero WAL and 1,092 units for a rerun. These are projections, not production timings: reruns scan
sessions and interval headers, not piece payloads, and contention, durability and corpus shape change the costs.

Run `chronicle-server search-verify CONFIG.json [pieces]` on PostgreSQL to compare the archive with both
shared search namespaces. It uses the same schema/adoption preflight as `search-fill`, without starting the
archive or taking its start lock. Joined read-only snapshots do not take writer row or advisory locks. The walk
checks all session rows by ID and reads the installed records back for orphans. It also compares enabled accounts
and membership edges with the directory, in both directions in each namespace.

Heads are compared by revision. A tombstone must have no live incarnation in either namespace and no installed
pieces version, even if its incarnation is already dead. For pieces, the verifier uses the published generation,
the fill entrance's space, form and policy checks, the publication's count and the journal's recorded omissions.
A terminal not-indexable record counts before the fill writes the omission's switch receipt. The verifier compares
the installed generation and the journal receipt's version, pin and count. When the receipt, pin and incarnation
agree for the published generation, turning off indexing does not make the installation unexpected; it counts as
`retained-installations`. The verifier does not repeat the fill's full proof: if only that proof would show that an
unexamined publication is not indexable, the verifier reports `pieces-missing` until the fill records its reason.
After a completed fill every published session is installed, held for a cheap reason, or recorded as not indexable;
anything else is a discrepancy. Without `pieces` no piece payload is read. With `pieces`, matching installations
whose stored form can be read are compared in pages of at most 256 slots, checking the slot, chunk ID, vector
presence and projected digest of text, summary, tags and vector. A mismatch or missing slot names the first
differing slot, never the content.

A finding must still have the same class for the original key on a second look in a fresh snapshot; displacement
by a new record or admission fact does not clear it. A changed finding or a pin that changes between piece pages
counts as `moving`. The command prints at most 20 findings per class, progress every 1,000 sessions and final counts
(including retained installations and held and not-indexable reasons, even on failure). A completed run exits zero
only when no discrepancy remains; `moving` alone does not fail the run, and a rerun settles it.

The page limits apply to records delivered to the verifier, not all the work done by a read. On PostgreSQL,
`manifestRecords` reads each selected head's whole description. The admission comparison reads Chronicle's
whole directory for each page on both stores; startup reconciliation also reads it in full. The in-memory index's
admission read sorts the remaining facts. On memory a writer waits for a directory-sized read per page; on
PostgreSQL a writer does not wait for these reads.

The walk does not examine sessions created behind its cursor or inventory drafts or stages of running or ended
indexing attempts. It cannot see slots beyond a version's declared count. There is no fence: a clean report is a
statement about each session when it was read, not one instant of the whole store. The command does not run on
MongoDB or ClickHouse, and repairs nothing. Its memory contract leg uses the same page logic under the archive's
ordinary lock with read-only views; memory has no persistent one-shot command.

| Graph port (or contract surface) | Before promotion → in `storage.memory` | Status and remaining work |
| --- | --- | --- |
| `SessionArchive` | `DummyArchive` in `ArchiveContract.scala`, `MemoryClaims.scala`, `MemoryPublications.scala` → `MemoryArchive` and those helpers | **Stand-in** for the stored literal projection. A refused ingest leaves no head, payload, receipt or job. Store the canonical literal projection with the head switch, including upload commits; today `MemorySearch` computes it at read time. `ArchiveContract`, `ArchiveIndexContract`, publication and worker contracts exercise the real archive. |
| `WorkerArchive` | `DummyArchive` in `ArchiveContract.scala` → `MemoryArchive` | **Whole**: shares the request archive and bounds lock acquisition for both worker holds by the caller’s deadline. Worker, hold, publication and checkpoint contracts. |
| `SessionReads` | `DummyArchive`, `MemorySessionReads.scala`, and `DummyMessageContext` in `MessageContextTest.scala` → `MemoryArchive`, `MemorySessionReads`, `MemoryMessageContext` | **Whole**: read admission, view selection, charges and returned content use the same snapshot, including when admission reenters the store. Covers `PassageReader`, `MessageSearchReader` and `ContextReader` in the session reads, passage persistence, session message search and message context contracts. |
| `RawStore` | `DummyArchive.raws` in `ArchiveContract.scala` → `MemoryArchive.raws` | **Whole**: file lengths and sparse UTF-8 offsets are computed on write; `raw` checks its size bound first and each window encodes only the requested span (rounding out to whole scalars before slicing bytes). Pinning retains no payload; every window rechecks authority. `RawStoreContract` and the memory allocation cases. |
| `UploadStore` | `DummyArchive.uploads` in `ArchiveContract.scala`, `MemoryUploads.scala` → `MemoryArchive.uploads`, `MemoryUploads` | **Whole**: parts, leases, replay and the shared head switch are implemented. Refusals leave no changes except the expired and failed dispositions named by the port. A committed append releases its base and staging data but keeps the receipt and replay metadata. `UploadStoreContract`, including contention. |
| `SearchIndex` | `MemorySearch.scala`, mixed into `DummyArchive` → `MemorySearch` over the same archive | **Stand-in** against the campaign's common lexical rule. `search` uses folded unstemmed words, no syntax, and its own score; lexical and hybrid must use the shared terms, query syntax, stemming, and stop words. `SearchIndexContract` and `EmbeddingSpaceSearchContract`; `MemorySearchRulesTest` (the “words: a piece matches…” and “scores: semantic…” cases) pins today's behavior. |
| `SearchUnits` | New joint seam → `MemorySearchUnits` | **Head writes wired**: Chronicle rows, accounts and both Manifest namespaces share the archive lock and undo scope. A read rechecks the indexing epoch after leaving its snapshot. Serving account enablement and group membership changes commit admission facts in both search namespaces with the legacy rows; startup and restart do not yet mirror the directory, and legacy search does not read those facts. `SearchUnitsContract`, `HeadDualWriteContract`, `AccountAdmissionContract`. |
| `EmbeddingStanding` | New read port → `MemoryEmbeddingStanding` over the same archive | **Whole**: reader and archive-wide standing and effective head-job status use live authority, publications and jobs under one lock. `EmbeddingStandingContract`; neither search door nor Models uses the new port yet. |
| `ArchiveIndex` | `MemorySearch` (legacy), `ManifestArchiveDoor` (shared) | The boot selector chooses both Table and Cards. Legacy keeps folded Lexical substrings and its memory-specific ranking. Shared uses published stemmed words and head metadata; its list and clause cursors name separate ranking rules. Both read the same process's archive, without a second memory state. |
| `ActivityIndex` | `MemoryActivity.scala` and seed-backed `DummyActivity` → `MemoryActivity` over the archive | **Whole**: owner authority, the stored target and profile, live heads, jobs and revisions, publications and collector reports share one snapshot. The claim-order views use the same snapshot with the deployment's claim rules; receipt order and cursors use PostgreSQL's microsecond precision. `ActivityContract` and `ActivityClaimOrderContract` exercise this index. |
| `ExpressionHintIndex` | Seed-backed `DummyHints` → `CorpusExpressionHintIndex` over `MemoryExpressionHints` | **Whole**: authorized live head metadata and generated tags, owner reports and collector assignment, and scoped job descriptions are read from the archive. Candidates are bounded and ordered by fold, then by their stored value. `ExpressionHintsContract` exercises the product index, including a live ingest. |
| `CollectorProgressStore` | `DummyCollectorProgressStore` in `CollectorProgressTest.scala` → the archive's `collectors` port | **Whole**: enabled-owner admission, per-owner capacity and monotone sequences are checked in one write unit. `status` reads the reports Activity and hints use, under the archive's lock. `CollectorProgressContract` covers authority and report rules. |
| `AccessEpochs` | `DummyArchive` in `ArchiveContract.scala` → `MemoryArchive` | **Whole**: both reads take the account-unit nesting guard and fail on an unstarted archive; a committed effective indexing change advances both epochs in its account unit. `AccessEpochsContract`. |
| `RunAuthorization` | `MemoryRunAuthorization.scala` → `MemoryRunAuthorization` | **Whole**: `capture`/`verify` use the shared monitor, live browser authority and security epoch. `RunAuthorizationContract`. |
| `Auth` | `MemoryStore.auth` in `StoreAdapter.scala` → `Auth.over` in `MemoryStorage` | **Whole**: credentials, indexing transactions and owner mutations use the live archive. `CredentialsContract`, `AccessEpochsContract` (through `Auth.indexing`), and `OwnerMutationsContract`. |
| `AccountUnits` | `MemoryAccountUnits.scala` → `MemoryAccountUnits` | **Whole**: `UnitStore.indexing` reads and writes the archive’s live user choice and admin override with the configured default; it rolls back both choices and epochs with the account unit. `CredentialsContract`, `IndexingReadPolicyContract` and `AccessEpochsContract`. |
| `OwnerMutations` | `MemoryAccountUnits.scala`, `MemoryOwnerMutations.scala`, `DummyArchive` → `MemoryAccountUnits`, `MemoryOwnerRows`, `MemoryArchive` | **Whole**: the profile switch verifies a same-space destination, binds the preview to the target and its epoch, and changes the target, supersedes unfinished jobs of other profiles and records the receipt in one unit without backfill. The unit rolls back these writes on failure; a repeated request gets its receipt. A rolled-back purge restores the entire source, including its run continuations. `OwnerMutationsContract`; profile-switch HTTP behavior is currently PostgreSQL-only (`OwnerProfileSwitchHttpTest`). |
| `OwnerReindex` | `DummyArchive` in `ArchiveContract.scala` → `MemoryArchive` | **Whole**: a refused ingest contributes no head to a rebuild preview; apply changes the target, jobs and rebuild record together or not at all. `OwnerMutationsContract`, `OwnerProfileContract`, `RebuildRetirementContract`. The finite other-store operation bound is not a memory-store contract. |
| `JobClaims` | `DummyArchive`, `MemoryClaims.scala` → `MemoryArchive`, `MemoryClaims` | **Whole** for the existing queue and claim order. Claim rule/order contracts. Worker holds are tracked in the `WorkerArchive` row. |
| `IndexCheckpoints` | `DummyArchive`, `MemoryPublications.scala` → `MemoryArchive`, `MemoryPublications` | **Whole**: a refused annotation acceptance keeps the prior checkpoint, partials and chain marker. Checkpoint, annotation attempts/continuation, published-decision, reuse and worker recovery contracts. |
| `StorageMaintenance` | `DummyArchive`, `MemoryPublications.scala`, `MemoryUploads.scala` → `MemoryArchive` and those helpers | **Stand-in** for `pruneCandidates`, a no-op until literal aids are stored. Purge releases the tombstoned head’s files and messages, and the attempt’s base and staging data, without losing the tombstone or replay metadata. `StorageMaintenanceContract` and `SearchMaintenanceContract` cover cleanup, erasure and retirement; `tune` is correctly a no-op without engine tuning. |
| `ArchiveLifecycle` | `DummyArchive` in `ArchiveContract.scala` → `MemoryArchive` | **Stand-in**: `start` reconciles users/tokens, fills claim order and retargets jobs, but does not bind an adopted embedding manifest for Models. `reseedClaimOrder` refuses `migration-required` before the first successful start. The wrong-key diagnostic counts all stored imperative accounts, regardless of status. `ArchiveLifecycleContract` covers the account diagnostics and start; `EmbeddingSpaceStartContract` also covers start. |
| `ModelMeasurements` (feeds `ServingModels` / `ModelsMount`) | None → no product implementation or accessor | **None**. Supply readings/recording units, adopted manifest/history, and probe/rebuilding from actual published piece counts and current eligible jobs by embedding space. Reuse shared `MemoryModelReadings` and `MemoryManifestLedger`. No Chronicle store contract; `ModelReadingsContractTest` and `ModelsPlaneContract` are shared; `ModelMeasurementsTest`, `ModelGraphTest` and `ModelsMountTest` cover the current PostgreSQL wiring. |

**Change outside Chronicle.** `shared/service-auth/src/main/scala/ponygirls/auth/MemoryAccountLifecycle.scala`
provides the read-only wrong-key count over the caller's memory account unit. `MemoryAccountLifecycleSuite` covers
active, pending and disabled rows. Shared memory model/manifest implementations exist but Chronicle's memory store
does not wire them or mount `ServingModels`.

**Units of work.** One reentrant archive lock guards archive, accounts, authorization, queues, uploads and epoch
state. A write unit takes an undo snapshot under that lock: immutable values are shared, mutable records and
collections are saved by value. Archive-wide writes save the sources, revisions, jobs, their continuations and
checkpoints, publications, uploads, owner rows, collector reports and epochs together. Queue units, annotation, upload parts,
publication batches and report updates use the same mechanism for the rows they can change; the account library saves its
rows inside the archive unit, including at a savepoint. A throw restores the entry state. Uploads return their explicitly
recorded refusals from the unit, and only then raise them to the caller. A failed claim take leaves the earlier supersession unit committed. A failed
publication batch keeps none of that batch, including text vectors and references, but leaves earlier completed
parts staged and does not publish them. Read admission can reenter the archive, so the session
reads retain immutable values before the callback. Separate archive calls refuse to enter an open account write, and
epoch reads refuse any nested account unit. A deployment start installs its indexing default beside its profiles, so
account writes, reads and claims use the same default. Worker holds bound lock acquisition by
the caller’s deadline and undo a record if its unit runs out of time before commit. Activity, hints and collector status
read the archive's state under that same lock and refuse same-thread entry from an open write of that state. Activity
samples the archive clock before copying rows; generated-tag hints also recheck the indexing epoch before returning.
Synthetic sharing, the planting of Activity/hint fixtures and lineage, observers, injected failures and the controllable
test clock remain in test sources, using internal extension points. None of the production ports require test code.

## Storage on ClickHouse

`chronicle.storage.clickhouse` (main sources of the server) is the beginning of Chronicle's storage on one ClickHouse
server, on the shared engine (`shared/clickhouse-runtime`; owner decisions Q252, Q261). Its design is
`docs/drafts/20261201-1717-chronicle-clickhouse-design.md`; this is that design's slices A0, the skeleton, A1,
ingest and the reads of a session, A2, jobs (claims in both orders, the operations of a claim, the failure
records and holds, the annotation ledger and the accepted work of a run), and A3, publications: a generation staged
in parts and made the source's published one by one unit, incremental versions of a lineage, the passages and chunks
a view reads, retirement, and the upkeep of what publications leave; and the first part of A4b, search: the rows a
published generation contributes to it, the lexical rule and the port `SearchIndex` under a scope of sessions (the
archive index is the second part, A4b-2). Whether `storage: clickhouse` is admitted: the [ClickHouse page](docs/clickhouse-operator.md).
Its code names no PostgreSQL class, `java.sql` type
or SQL of PostgreSQL. A server on it would have no Models view (`docs/operations.md`, "The Models view"): the store
of the models' readings and the ledger of adopted manifests are not built for it, so its wiring has to bind the view
absent (`ModelsMount.Absent`): no route, no loop that writes readings, and the dashboard's Activity section is the
live table alone.

**Embedding-space start.** A preferred space change for the same registered annotation identity moves all
matching targets, even for disabled owners or owners with indexing off. Installation and the owner switch fit
one engine unit or refuse together. In the [bounded install fixture](CONTRACT.md#a-change-of-the-embedding-space-no-wire-change-190),
40 versions including the header (34,581 measured bytes; 26,977 encoded bytes) committed in 1.062 s at load
86.79; a 34-version unit refused that shape. This does not establish a production-sized transfer or deployment.
A replacement run can continue an earlier run's verified annotation, never its embedding or unfinished answers.
Continuation rows are keyed by source, job and run and are hidden as soon as the source is purged. Change history
is ordered by its native sequence, not by timestamp. Before any production transfer, the importers still owe a
hardening review.

A store that was laid out before the engine's `control` had the server's check of the head is refused where it
is opened (`store-layout`), and no upgrade is built: an operator of a test store has an administrator of the
server drop the store's tables and opens the store again, which lays it out; nothing of the old store is carried
over (`shared/clickhouse-runtime/README.md`, "The tables it starts on").

```scala
val engineConfig = EngineConfig.production(Endpoint(uri, database, user, passwordFile))
ClickHouseEngine.resource(engineConfig)                                                    // one for a process and a database
new ClickHouseStorage(engine, config, catalog, runtime, StorageLimits.of(engineConfig))   // ArchiveLifecycle & AccessEpochs & SessionArchive & SessionReads, as far as built
```

**Offline successor (`migrate-store`).** The PostgreSQL-to-ClickHouse importer checks the frozen source's layout
witness without using JDBC. It binds the declared users (including administrator roles), configured tokens and
profiles, account-key identity, adoption, policy, and placement. An indeterminate role, an unrepresentable record or
an authority key collision refuses the import. The supported records are users, groups, memberships, invitations
(with microsecond expiry), typed mutation receipts and epochs, and the six shared account kinds. Blocked mutation
results are assembled under a charge and re-emitted in 1 MiB windows from the native receipt; kind 57 is not a
product table. Nonempty kinds 13–56 and filesystem placement (even without extents) are refused before reserve,
not dropped. Registry, archive/files, work, publications and search have no registered import family.

**Registry extension.** The default `ClickHouseTransfer.resource` also admits 13–16 (adoptions, spaces,
profiles and owner targets). This supersedes the authority-only kind list above for that entrance; explicit
family vectors are replacements. Kind 17 (retarget history) is still refused before reservation. Adoptions keep
place, compact bytes, provenance and microseconds, including a return to a formerly adopted manifest. Retained
profiles, including profiles of non-executable policies, and disabled users' targets are copied without running
bootstrap or a profile switch. Blocked descriptors are rebuilt from checked windows; readback derives those
windows from the installed registrations, not from scratch. Registry installs no physical product stages.

An import family may be built from independently registered parts. Each part declares disjoint logical
kinds, the original staged tables and group limits, and bounded admission, validation and native-readback
sweeps, including for empty streams. At most one part supplies file windows. The control sweeps parts in
lowest-kind order and prices their tagged continuations. Splitting a single part changes the family's run
identity: an import already in flight under the single part cannot reopen under the split configuration.
Nothing becomes selectable; a hardening review is required before any production transfer.

The frozen-pass census allows at most 512 rows each of Adoption, Space, Profile, OwnerTarget and User,
8 MiB of charged native rows per kind and at most 1 MiB of native locator keys (less under the configured
answer budget). It refuses the whole transfer before reserving at an excess or on a missing user, target,
profile or space. A blocked registry descriptor is at most 2 MiB of canonical JSON and must also fit the native
row, line, read and joint control bounds. Space/Profile/OwnerTarget and reverse User inventory use whole-kind
locator reads; the ledger seek uses its namespace, point lookups the complete key. A separate bounded
keys-only whole-ledger audit refuses foreign namespaces even with no expected adoptions. A small SQL `LIMIT`
bounds output, not the remaining prefix or surrounding granules: these snapshot queries throw past their
physical scan guards (65,536 rows / 32 MiB / 96 MiB of query memory). These are execution guards, not a
production-size rehearsal.

Checked retained dimensions and the declaration give the exact vector table definitions. The retained widths
are bound to the reservation before their DDL is created and rechecked on reopen; a foreign table is not
admitted by name. Do not mix importer builds on one reservation. For a typed limit refusal keep PostgreSQL;
for contradictory product state after reservation disable and discard the successor before retrying from the
frozen source. PostgreSQL remains the production store; a hardening review and production-sized rehearsal
are owed before any production transfer.

On the owned ClickHouse fixture, 513 small, individually admissible profiles reached the census refusal in
0.452 s. A mixed authority/Registry slice with seven Registry products and two descriptor windows took
31.101 s to copy, 22.837 s to validate/install, and 10.247 s to read back (0.23 / 0.31 / 0.68 Registry
products/s including the other work in each phase). The Registry/window copy receipts charged 45 versions
and 33,650 bytes across final control blocks, excluding the earlier intent blocks and physical stage inserts.
Validation/install across all kinds charged 249 versions and 1,215,618 bytes. Both control totals include
block headers. These small closed slices measure the protocol, not production throughput. The source's
separate PostgreSQL TOAST charge still applies: a repetitive string just above 1 MiB refused `Limit:Profile`
before export. The paired blocked fixture crosses the canonical block grid through JSON escaping instead.
Registry charges both complete scratch frames for each descriptor window, including the parent cursor on each
read: installation reconstructs the descriptor, then reads the same windows again to consume them. At a
2,820,000-byte run bound, a blocked profile with a 4,096-byte ID refuses before reservation, not during install.

**Retarget history (kind 17).** The earlier refusal of this kind no longer applies at the default entrance.
Registry now installs the original positive IDs (including gaps), absolute microseconds and all seven counts
using the existing retarget row. It checks the historical registration, not the current owner target, and
neither runs retargeting nor inserts a product stage. Readback inventories the whole native kind and validates
canonical keys and bodies even when the expected kind is empty. The next ordinary retarget uses the highest
installed ID; an input ending at `Long.MaxValue` is refused before reservation.

The native census admits at most 64 changes, with 32 KiB per encoded frame or control row and a 128 KiB
weighted native total, lowered to the configured native answer allowance if smaller. A small page still reads
the whole kind prefix. The snapshot queries throw past 65,536 physical rows, 32 MiB read or 96 MiB of query
memory. The 65th individually small row refused `Limit` at kind 17 and its manifest range in 0.333 s with
one-record pages; the target remained pristine. The other Registry bounds are unchanged.

The owned PostgreSQL → ClickHouse pair at 64 events measured 54,336 weighted native row bytes in total,
849 per largest row and a largest encoded control-line bound of 1,141 bytes. Copy (including admission and
reservation), validation/install and readback took 29.682, 84.030 and 16.086 s respectively (2.16 / 0.76 /
3.98 history rows/s including the other slice work). Scratch and product coexist until collection after Complete;
sampled active parts peaked at 135,799 bytes across the fixture. A hardening review of the importers must
precede any production transfer.

**Store-placement Archive extension.** In addition to the authority-only control described above, the
import resource installs the Archive family (18–25 and 27). It has a bounded frozen census
and a separate product readback. A live source uses its first revision's producer and its assigned head epoch;
a tombstone keeps only the mapping and tombstone, and its head is proved by the greatest permanent receipt
revision for that exact identity. Historical cuts independently prove message density, sparse raw-record keys
and every file prefix. Wire file blocks can split a UTF-8 scalar; native raw rows cannot. Each revision installs
only its delta; later scratch foci release the shared wire data after the last revision uses it. No siblings or their
windows are erased by a revision step. The final block names products with their actual collector references,
not with a journal-only stage name. The readback audits native keys outside the UUID seek prefixes and hashes
named product content, never unnamed scratch. Legacy cuts have private collision-checked coordinates and no
append state. Files placement, uploads (28–29) and a published pointer whose kind 41 is not installed refuse
before reserve; a receipt is never reclassified as an upload without a proved committed attempt.

The Archive receives at most five raw records per origin within the current checked envelope. Other ceilings
include a message whose value and companions exceed an eighth of the engine's answer budget (refused `Limit` at that
message before reservation, not at readback), the source reader's locator and receipt limits, the archive view's per-kind/per-origin limits, and a
joint frozen proof no larger than the configured transfer byte allowance. These are admission ceilings, not
production throughput or size claims. PostgreSQL stays in production, and a
hardening review and production-sized rehearsal are owed before any production transfer.

An owned PostgreSQL → ClickHouse slice through the default resource, without the Registry kinds, carried 28
Archive records, including a five-record raw origin, a split scalar, an empty file and out-of-order permanent
receipts. With authority and empty-kind work included, copy took 41.66 s (0.67 Archive records/s), validation plus
promotion 69.46 s (0.40/s) and readback 30.20 s (0.93/s). One-minute load was 49.00 at suite start and 53.65 at the
Ready sample. The Ready active parts held 160,311 bytes of control, scratch and products together. A one-origin
lost-INSERT/replay fixture reached 91,311 active bytes, including abandoned scratch. Neither observation bounds merge
space or rehearses the complete manifest. The pair test in its registry-joined form (real owner target, then the
ordinary append that consumes a raw-only record key) has not been run: it needs the Registry family beside this one.

**Terminal upload extension (28–29).** This lifts the Archive upload veto above for Store placement only.
The frozen and restored receipt proofs bound the complete attempt census to eight terminal headers; smaller
pages do not reduce that work. The native row and semantic render ceiling is 4 KiB, with up to 256 accepted
ordinals per header and 1,024 surviving markers per two-hex-digit UUID prefix. History keeps only surviving
markers with their absolute ends. The pair test admits exactly eight headers and two surviving markers and
refuses a ninth header with `Limit` before the target is reserved. In that run (the whole pair, with its
other kinds, at a host one-minute load of 65 to 90) preflight and stage took 58 s, validate and promote 114 s and
independent readback 53 s; the sampled peak of active bytes with scratch and products coexisting was 166,686.
Only the exact committed attempt can bind a kind-27 receipt as upload
replay. A cleaned terminal never installs a writer, files or stage names. Native readback checks both kinds
and rejects unexplained intents and markers even when there are no headers. Forgetting a history removes
only its surviving markers and own intent. A hardening review of the importers must precede any production transfer.

**Accepted-work extension (kinds 34–39).** The default entrance also registers run continuations,
checkpoints, references, attempts, kept partials and active-chain markers. It does not supply their Job or
Archive parents. Continuations derive the source from the receiving job and keep both exact run pairs,
even if the ended job is absent. Checkpoints keep the original UTF-8 bytes and the nullable content hash;
the stage participates in the posting key. A reference cannot coexist with an owned checkpoint at the same
coordinates. Kept parts and a present-but-cleared chain marker remain distinct. A partial without its marker
refuses before reserving. Installing a partial consumes that marker in the same control block; a marker-only
window installs on its own turn. Other focuses consume only their own control-priced windows. Product readback
reads only named `ch_values` stages, checks attempt prefixes and audits reverse postings, not retry debris.

Admission bounds each physical kind census at 512 rows / 2 MiB of charged metadata, a row at 16 KiB, and each
job/run attempt and source/profile/hash posting prefix at 64 rows. Job bindings retained for preflight use the
same 2 MiB budget. One checkpoint or kept value is capped at 1.5 MiB and must also fit the exact INSERT,
installing reread, scratch reads and joint control block. An owned admission refused 65 small attempts in one
job/run even with one-record pages, and refused a 1,572,865-byte value whose individual windows fit. A
whole-prefix census is charged even at EOF. Physical query guards (65,536 scanned rows / 32 MiB / 96 MiB of
memory) cover retained versions and adjacent granules; they are not a physical-work certificate derived from
the manifest. PostgreSQL's own extraction bounds still apply. Keep PostgreSQL on a typed capacity refusal;
for contradictory installed state, disable and discard the successor. PostgreSQL remains the production
store, and an importer hardening review is owed before any production transfer.

In the owned fixture, 513 markers reached the census refusal in 0.298 s, 65 attempts the prefix refusal
in 0.308 s, and the too-large value refused in 0.495 s. A closed slice with 13 accepted-work records and
two opaque windows, including reopen after a lost value INSERT reply, measured 0.41 / 0.28 / 0.77 work
records/s for admission and copy, validation and install, and independent readback respectively (each
includes the other kinds' work). Scratch and product bytes coexist until collection after Complete. Active
parts sampled after copy, after the fault and at Verified peaked at 18,726 bytes of family scratch, 4,175
of authority scratch, 6,243 in the product values table (including the unnamed attempt), and 80,206 in
control (journal, scratch locators and products together). This is a compressed fixture footprint, not a
production capacity or outage estimate.

**Publication-tag extension.** The default entrance also registers the tag part of the Publication family.
It has no generation, interval or payload writer of its own. Kind 48 compares the stored generation's tag
membership in both directions against its own named closed passages and, for roots, its own pieces. This
includes empty tag streams and older pins; metadata and carried pieces are not generation membership. There
is no additional membership row or journal value. A live flat pointer still needs joined product pin and search
support and refuses before reserve. Kind 49 installs the actual positive `ch.ltag` counts. Independent readback
checks each native digest against its original text, orders by the manifest's UTF-8 keys, and checks active counts
against the pieces held by the version. A superseded lineage may retain only some of its counts while retirement
runs; each retained count still has to agree. On the final count the importer writes the active source's full tag
projection, with metadata from its published revision. The source/publication parents must supply the live owner
head, serving scope and metadata-only base projection, including when there are no counts.

Kind 50 does not install an excluded stage. A signed outstanding delta or a retained zero from such a binding
refuses as `UnrepresentableStaging` before reserve, at its kind and range. Nothing simulates a switch, folds it or
records applied-delta history. Resolve the excluded stage on PostgreSQL before freezing, or keep the source there.
No tag product requires a staged INSERT or consumes another focus. Scratch and named products coexist until
collection after Complete.

Restored tag coverage seeks only the source and revision keys bound to retained generations;
unrelated archive history is not materialized in that unit.

The offline census is bounded to 512 relevant records and 1 MiB of charged frames and order keys, with up to
128 records and 128 KiB per tag group or origin payload lane. The configured answer budget can lower the byte
bounds. Native verification audits the whole count-kind keys before reading lineage/generation prefixes, and
reads passage and piece payloads only at their named `(owner, source, stage)` addresses. Native statement guards
include 100,000 physical rows, 32 MiB read bytes and 64 MiB query memory: the remaining prefix and whole index
granules cost work even for a one-row logical page. Refusal beyond the bounded census leaves the target pristine;
keep PostgreSQL rather than truncating a tag group. PostgreSQL remains the production store. A hardening review
is owed before any production transfer.

With one record requested at a time, the counter census charged 120,320 bytes for 11 tags; 131,259 bytes
for 12 tags crossed the group bound and refused before reserve (1.614 s on the owned fixture).
The owned PostgreSQL-to-ClickHouse slice transferred 10 tag facts among 51 records. Including the test
parents, admission and copy ran at 1.62 records/s; validation and promotion ran at 0.83 records/s. The
largest of the active-part samples at the interrupted promotion and at Ready was 117,414 bytes of scratch
and products. These are small offline fixture measurements, not production throughput or peak estimates.

**Publication payload extension.** The default entrance also dispatches kinds 43–45. These are one part
of Publication: nonempty transfers still need the source/revision, generation and interval parents installed.
Kind 40 (flat staging or an open resume) is not admitted. Closed passage rows keep their original opening bytes
separately from the final description. Old rows still serve their final description, but the independent inverse
will not fabricate an opening for them. Span and Context use their existing product layouts. Each origin's added
rows are copied once, ordered by the wire keys (a passage UUID and within-passage position for spans). The proof
then resolves each version independently, checking both passage aliases, spans against closed extents and counts,
and the carried ranges of the separate Context lane. Context is not inferred from messages.

The original bytes are authoritative for imported rows: if PostgreSQL accepts opening A and a later close supplies
B, transfer still re-emits A and serves the final closed payload. In a native ClickHouse publication the closed row
uses the closing notification's opening field. Where opening and close are in the same part and agree, this is
exact. If a part accepts A and, after resume, a later part's closing notification supplies B instead, the native
inverse gives B. The current product resume row (`StoredStaging` / `SGenRow`) retains the open id and ordinal but
not those original bytes. Retaining them durably at this fence is owed to the hardening review.

This part admits at most **128 authored payload rows across all origins and three lanes**, also bounding the
whole generation and interval directories to 128 entries each. The combined retained census is capped at 4 MiB
or the configured smaller allowance. A whole opening or description is bounded at 2 MiB and must also fit the
actual encoded native row, acknowledgement read and joint control limits. Smaller result pages do not raise these
limits; an over-cap source refuses `Limit` with kind and range before reservation. Product reads bound the whole
Batch catalogue, its `(lineage, lane, origin)` prefixes, and the rows and bytes of the actual `(owner, source, stage)`
tuples, including rows below a batch's added range. Physical guards are 65,536 rows, 32 MiB read and 64 MiB query
memory per statement (including surrounding granules), not guarantees that `LIMIT` makes a scan cheaper.
Catalogue response framing is charged on the rows found, not on the unused slots in the census ceiling.
A Context-only publication promoted and verified on an owned target with a 120 KiB engine answer limit.

Each promotion prices one product row/INSERT and one `ch.batch` collector name, including actual frame bytes,
control-row encoding and the installing reread. It consumes only its focus and that focus's own control-priced
windows. Scratch and products coexist on disk until collection after Complete. At the 128-row cap, an owned
PostgreSQL/ClickHouse pair carried a 1,048,583-byte opening in two windows, recovered a lost physical INSERT reply,
verified a fresh Ready handle and served both pins after Complete. It took 299.24 s at start load 65.08: copy,
validation and promotion averaged 4.11, 1.43 and 0.98 payload rows/s including their parent/control work;
readback took 24.13 s and cutover 0.36 s. The sampled active-parts peak was 317,995 bytes. Readback's largest
reported control inventory scan was 2,804 rows / 750,705 bytes, and the named physical query reported maxima
of 3,020 rows / 1,800,515 bytes. The separately bounded 14-row functional pair took 129.36 s at start load 52.87;
one row beyond the cap refused with the target still pristine. These are fixture measurements, not an outage
estimate. PostgreSQL remains the production store; a hardening review is owed before any production transfer.

**Publication pieces and links (46–47).** The offline part installs each authored piece and its unique link
once; a carried version points to the same named batch through its intervals. The link's transfer position is
the piece ordinal, not the native message position. Admission checks both passage and piece identities and
resolves the passage's spans at the piece author's lineage version, including spans carried from an earlier
origin. It then binds the chunk's byte span to the message in its authoring revision. The current scope's
existing metadata stays; only its runs come from the installed intervals and named batches. Verification hashes actual stored
word multiplicities and reads the native Float32 bits as integers. Search is a smoke check, not an equality test.

The part bounds the census at **six authored pieces total**, charging payload, vectors, locators and exact
joint writes against a 4 MiB directory budget further restricted by the transfer and native answer bounds.
Parent kinds are bounded at 128 records each; linked message and scope metadata values must be inline.
Each physical query reads a bounded prefix or performs a separate bounded complement audit (65,536 read
rows, 32 MiB read bytes, 64 MiB query memory). Smaller result pages do not raise these limits. Other parts'
limits still apply. The piece's own windows are control-priced; this part prices the link's locator and name
removals. The piece and link commit in the same acknowledging block after their product INSERTs. A lost reply
leaves an unnamed stage, not a second result.

Vectors are per piece, including expansions of PostgreSQL text vectors, without embedding again. The native
serving path admits the coupled archive/legacy vector option with an ordinal rank. A different rank, divergent
bits, an archive-only vector, or a vector of an explicitly retired pin refuses before reservation. A wrong width
or missing passage binding also refuses; a valid retained width not declared for INSERT refuses `Deployment`.
The frozen PostgreSQL reader excludes explicitly retired generations' children; ordinary retirement removes
legacy search and the old archive vector together, not the pinned chunk. On ClickHouse the old pin likewise
keeps its chunks but the vector stage name disappears at ordinary root retirement; no product reader can
recover its bits then (owned reproduction `.local/pieces-inverse.2jDKiM/run.log`).

The Store Archive part still refuses real published sources before reservation. The owned pair enters through
explicit families with bounded test-only Source, Revision, Origin, Message, Generation and Interval parents;
the default entrance is not yet a full publication transfer. No shared search evidence or serving activation is
added. Scratch and products coexist until collection after Complete. A hardening review of the importers must
precede any production transfer.

The owned six-piece, six-link slice (75 records with its parents) completed in 280.79 s at start load
69.03. Copy averaged 1.68 records/s and validation plus promotion 0.51 records/s. The sampled coexisting
scratch and product peak was 184,581 bytes. It recovered a lost vector INSERT reply, rejected a substituted
stored word of equal multiplicity and a flipped vector bit, verified a fresh readback, and served both pins
after Complete. A seven-piece probe (1,911 wire bytes in one-record pages) refused `Limit` at the Piece range
in 0.212 s, before reservation. These are fixture measurements, not an outage estimate. The proposed 32-piece
run did not finish its payload promotion within the unchanged case bound under higher host load.

**Work cohorts.** The same entrance admits rebuild and mass-retry request and member kinds (32–33).
The owner-qualified request keeps the original replay binding and result independently of current progress.
The request profile supplies the member projection; replay uses the receipt profile if different. Latest uses
creation instant then UUID, including two requests in one millisecond. Rows written by older ClickHouse builds
without a sub-millisecond field retain their original instant. An unbound rebuild-shaped answer does not prove
its operation: a positive, zero-invalidation cohort without a matching operation receipt refuses before reservation.
Unsupported result shapes, including blocked results and extra JSON fields, also refuse; no selection is rerun.

A live source's cohort has both exact-run and source/target postings, even when the member's run is historical.
If the exact job and run still stand, they must name that member's source; a different current run does not
supply evidence about a historical run.
A purged or absent source leaves identity under the request only, with original prior pin and independent completion
and retirement witnesses. A retirement-only member is not complete. Cleanup cannot fold an identity-only member
again; an ordinary native purge that already folded a count cannot reconstruct the erased identities. Each
promotion installs only its focus, prices its actual product rows (including latest or reverse updates), and
consumes no additional scratch records. The control charges its own staged names, proofs, deletions and journal.

The owned census exercised 32 requests and 128 members, with 32 in one owner/request group and in one owner/source
history. Admission caps each primary/native kind at 128 rows, each owner at 32 requests and each request at
32 members; the owner/source ceiling follows from one member per request. A kind's charged native answer and a
scratch group each have at most 256 KiB (the native answer also respects the handle's smaller answer budget).
The independent reverse census reads whole native kinds, even at logical EOF, and compares each exact posting
in both directions. Individual group or point reads use the owner/request, owner/source or full key, but every
complete census charges the whole suffix, including surrounding granules and earlier physical versions. An output
`LIMIT` does not bound that work: physical reads throw above the statement guards of 65,536 rows, 32 MiB read
and 96 MiB of query memory. These guards are not production-size claims.

At a start load of 33.9 (falling to about 32), the owned default-entrance run copied the 160 cohort records in 17.854 s,
validated and installed them in 229.455 s, and independently read them back in 10.905 s (8.96 / 0.70 / 14.67 cohort
records/s, with the other kinds' protocol work included). The active parts measured 134,570 bytes after copy and
320,162 bytes with scratch and products coexisting, including the control log. Retain space for both until post-Complete collection. This is not a production rehearsal.
On limit refusal keep PostgreSQL; do not trim the manifest or split a prepared copy. If products contradict the
seal after reservation, disable and discard the successor. A hardening review is owed before any production transfer.

Use a dedicated **Atomic** database. Its native UUID, name and backend identify the target even before the source
freezes. Absent runtime tables and exact empty ordinary start tables (including the declared dimensions) can precede
reservation. The physical control log must be empty; the nonpersistent `incarnation` table may contain only writer
registrations. Foreign objects, unnamed stages and pending mutations occupy the target. Admission requires sufficient
visibility to prove absence, not merely an empty result from a privilege-filtered catalog. MergeTree presence is
checked in unfiltered active-part metadata, not inferred from a table's visible rows or an empty read plan. The
importer refuses non-Atomic databases and configurations that cannot expose the full catalog, mutation list, active
parts, incarnation registrations or occupied stages (including an applicable filtering row policy). The catalog
check refuses above 1,024 tables rather than inspecting a prefix. Before reserving it also proves visibility of the
row-policy catalog (`SHOW ROW POLICIES` and unfiltered `SELECT` on `system.row_policies`) and refuses a policy
on `control`, even if the table has no rows yet. Import and ordinary start use the same database principal.

The reservation competes with the first ordinary write in the runtime's control log. A racing start may leave only
its allowed DDL and writer registration; it cannot publish a serving layout after reservation. Acknowledged layout
proof is local to a storage handle. Replacing or restoring a database (or its control log) under a running process is
outside this claim. Old builds and direct writes that bypass Chronicle's admission are not fenced by the guard.
This is detection, not a DDL or privilege lock: inspect before reservation, record a second passing
inventory after reservation before copying, and inventory again before verification. Another principal's DDL or
foreign staging between inventories is detected by the next inventory that can observe it, not prevented. Foreign
objects found before reservation leave the target occupied; remove them before asking the runner to cancel. A refusal
after reservation leaves it reserved so that the runner can disable it. Ordinary start, writes, staging and physical
collection are refused while reserved, importing, verified or disabled with partial data.

Each stage INSERT has its own preceding intent block identifying its exact table, namespace, source and stage ID.
If the reply is lost, a new attempt gets a new ID; neither progress nor its journal receipt is written without an
acknowledged, collector-named stage. Only this reservation's intents can explain orphan stages at the later inventories.
Run bounds are required and bound to the reservation. Preflight checks the actual frozen records, block windows and
primary-prefix groups. It prices possible later page cuts and unordered accounts, full intent addresses, frame
proofs, last-use deletions, partial positions, both cutover blocks and combined product work. A prepared copy is
never split into smaller logical units. The last keyed page can still advance to its last key before an empty terminal
probe; both cursor-bearing receipts must fit. Each focus also prices co-consumed records and their block windows.
Admission stores the common per-kind erase allowance and digest-keyed exceptions in its bounded capacity row.
The control checks actual last-use work against that focus's allowance before sending the first product INSERT.
An exact native receipt is evidence of the final control versions and bytes
(header included), separately from the rows and value characters of acknowledged stage INSERTs.

Every registered family runs reverse coverage, even when it staged no records. Ordered frame hashes and unordered
account fingerprints accumulate against the certified source seal. Exact and alternate links require matching
restored frames. The checkpoint for a non-final block contains SHA chaining state on the grid, bound to its
reservation, parent, field, form, length and digest. Validation progress and evidence commit with the receipt;
continuation and transition check the preceding native sequence **and** commit ID. There is no terminal payload
scan. Only after the seal and coverage pass can a step install products. Its single final control block names all
acknowledged inserts, releases scratch names at last use and advances the journal. A lost final reply replays the
stored evidence; an intent without an acknowledged stage authorizes no installation.

A physical change outside the protocol to already validated coordinates does not move the control head. Each
consumed frame is rechecked at installation: late damage can leave earlier products installed but fenced, not Ready
or Verified. Disable and discard that target database and transfer again; the frozen source is untouched. Before
first release, a target reserved by an earlier importer build is not continued by a later one.

Native limits are 1,048,448 versions and 268,402,943 charged bytes including the header, the configured row JSON
bound (536,870,848 bytes in production), 60 s/unit, 20 s server / 25 s client per statement and 64 MiB per
answer in production. The importer
also limits each staged statement to 20,000 rows and 4 Mi value characters, checking bytes separately. The wire
allows at most 256 records / 8 MiB per page. Ending the three-user fixture directly charged 15 versions and
10,158 bytes (three stage rows, 1,759 value characters), plus two versions / 1,344 bytes for its intent. That
byte total is **not** sufficient to admit a run: the alternative last-key continuation costs more. A product
INSERT must also fit its final single-statement verification read, including JSONEachRow framing and the native
conservative answer allowance. Enrollment uniqueness is bounded to 256 records and one native
multi-key answer budget. Whole mutation results must fit a third of the run's byte budget and the native answer
budget. The product-only block directory charges `512 + 8 × encoded parent key bytes` per blocked field.
There is no alternate stage order: a declared primary-prefix group must fit its row and byte ceilings before it
is loaded and reordered. Narrow frame-prefix reads and point probes of copy receipts avoid late full-kind seeks.
For escaped and opaque authority keys readback inventories actual prefixes once at the witnessed head, then reads
those prefixes. The census rejects noncanonical native primary keys; multi-key reads are packed using the actual
largest native row and the configured answer budget, not the key count alone. For example, 256 small native
group rows charged 151,444 bytes: they need several reads with the 87,296-byte multi-key allowance of a
512 KiB answer ceiling. Admission caps that initial census at 8 MiB of projected native rows per authority product kind
(or the configured answer ceiling if smaller) and charges the prefix directory against the run budget.

Scratch and installed products physically coexist. An abandoned INSERT retains its separate intent, and a released
scratch name does not remove its data: uncollected attempts, consumed stages and old control versions may remain
indefinitely if safe post-Complete collection never runs. Journal/intent keys are historical control records, not
a constant-size log. At 256 records/page the three largest PostgreSQL streams alone imply about 289,000 pages and
of the order of a million control commits. This is scale arithmetic, not promised downtime or space.

**Default composition (search).** The ClickHouse importer's default is complete: it registers the composed Search
family once with the command's trusted indexing default, and refuses a sealed staged generation as
`UnrepresentableStaging` with its first range before any target is reserved. Nothing starts the imported store.
Stated limit: the ordinary ClickHouse readers serve pieces in the `piece` form (Float32) only. A source embedding
space left in PostgreSQL's default `text` form installs Float16 pieces; the importer restores them faithfully and the
transfer completes, but every allowed search read on the imported store then refuses `projection` (other reads
work). The completion rehearsal passes with the source space in the `piece` form. A hardening review of the
importers must precede any production transfer.

**Original owned-server measurements, not a production rehearsal.** A warmed serving handle committed 64 control blocks
in 4.50 s (14.23/s, load 62.30). For native groups, each row below measures a whole importer page; versions and
charged bytes total **all** control blocks of that step, including the preceding successful copy intent. SQL counts
include native inventory/head observations. The intentionally abandoned copy is outside the timed step.

| Groups | Step | Records/s | Control versions | Charged bytes | Statements | 1-minute load |
|---:|:---|---:|---:|---:|---:|---:|
| 32 | stage | 33.11 | 72 | 51,265 | 45 | 69.95 |
| 32 | validate | 44.99 | 36 | 26,626 | 42 | 69.02 |
| 32 | promote | 20.83 | 133 | 78,677 | 101 | 69.02 |
| 256 | stage | 280.35 | 520 | 370,917 | 46 | 62.92 |
| 256 | validate | 289.48 | 260 | 192,835 | 44 | 66.99 |
| 256 | promote | 31.31 | 1,029 | 606,802 | 549 | 66.99 |

Observed active-part peaks at 32 / 256 groups were 70,777 / 178,342 bytes. At Ready, with **both scratch and
products** still on disk and one abandoned stage, the totals were 58,701 / 152,078 bytes (66 / 514 physical
scratch rows; loads 69.02 / 62.07). These samples do not bound background merge space, retries, or a full archive.
At the reported production count of 86 mutation receipts, a one-record early / late product seek read
1,545 / 923 server rows and 199,569 / 116,683 bytes in 281 / 127 ms (load 64.63); the early call also discovers
prefixes. At the 8 MiB admission edge of this fixture (10,255 native receipts, 8,388,590 charged bytes), the
same early / late calls read 104,969 / 23,092 rows and 20,193,751 / 1,328,772 bytes in 332 / 133 ms (load
81.48). Small returned pages alone do not prove cheap native reads.

One closed-link primary group of **16,466** fixture ingest receipts validated in 7.26 s (460 statements, load
88.82): the unit including its two seek probes read 4,724,009 server rows / 1,045,356,909 bytes. Its frames
were 8,205,428 bytes, with a 182,528-byte locator batch and room for the focus; the next
receipt was refused before reserve. The early / late stage probes in that unit took 15 / 14 statements,
275 / 215 ms and read 20,766,922 / 16,542,001 server bytes (load 84.83). The largest measured production
interval group has 1,595 rows; another family's frame sizes and checks must be measured, not inferred from
these receipts. Future families supply their product's collector declarations, not a namespace wildcard.

Treat a reserved, importing or disabled target as a store of account secrets until completed or dropped; do not dump
its stages or transfer rows. A completed successor remains an ordinary account store.

Verified compares the head that supplied the independent authority readback, then records the Verified event's
own native commit. Complete compares that later head and the retirement and handoff witnesses; a matching replay
never compares or rewrites later serving data. Native witnesses use the committed event row's physical sequence
and commit ID and survive collection of an old header.

**What exists.**

`ClickHouseSearchUnits` is what the selected store's search and Archive doors use. It joins archive, accounts and the pieces and heads
Manifest namespaces on one native snapshot or in one committing block. A reader-authorized answer also checks the
indexing epoch in a fresh read. In the owned-server contract fixture, a joined switch fit a configured cap of 12 row
versions (including the header): 8,681 encoded bytes, 378 ms. The same shape with one more preference row measured
13 versions and 9,095 encoded bytes on a separate fixture with room. At the 12-row cap both Manifest switch
reservations passed, but the engine refused that block as `unit-too-large` in 387 ms without sending it. Fresh
readback found no archive, account or Manifest prefix. This measures the test shape, not a production-size limit;
rollback leaves any unregistered immutable staging unreachable, not physically erased.

The metadata producer joins the words-only Manifest head to the revision in the naming block for both
whole-ingest and upload promotion, in either byte placement. Legacy-only handles still write only the archive.
One filesystem append promoted in 836 ms (load 74.95): **42 versions including the header**, **40,168 measured
bytes** and **32,186 encoded bytes**, against the engine's 1,048,448-version and 268,402,943-measured-byte
limits. That block included the old job's queue and mirror changes, extent names, the receipt, the terminal
attempt and Manifest writes. At a scaled 24-version limit, a joined native ingest refused `UnitTooLarge` in
1,081 ms (load 72.15), after preparing one unnamed raw stage and without publishing any prefix. These are
fixture shapes, not production sizing. The pieces preparation journal uses the same guarded writer for index
progress and its exact checkpoint; only open attempts take places (16 per candidate, with the next refused
whole), not settled receipts or abandoned anchors. No pieces switch, startup integration or serving activation
is wired here. Production remains on PostgreSQL; importers need a hardening review before any production transfer.
ClickHouse refuses a field whose escaped Manifest pair row exceeds 131,072 bytes as `UnitTooLarge`, naming
neither revision nor head: one `producer` of 6,850 U+0001 characters fit at 131,067 charged bytes, while 6,851
refused at 131,086 bytes (8,192 ordinary bytes or double quotes fit); PostgreSQL and memory accept the same upload,
and production's largest escaped field was not measured.

Ordinary checkpoint reuse on ClickHouse folds 256-posting pages at a fixed head and repeats the selection before
naming a reference. It prefers proved historical work of the selected lineage through that version (or of the
selected flat) and the exact coordinates named by its root. Each selection admits at most 4,096 ranking rows in
all: postings, root references for the stage, and intermediate version locators. A keyed page may read the
remaining prefix and full granules; this is a logical work limit, not a physical read or latency guarantee. In
an owned-server fixture, 259 postings, with the winning reference beyond page one, took 285 ms (load 78.66).
A prefix of 4,099 postings refused `read-budget` in 434 ms (load 71.47), without naming any reference. The
engine's unit, statement and answer limits still apply. A hardening review
of the importers is required before any production transfer.

The native publication reader binds a reusable plan to the source pointer and, before switch, the
claim and whole staged row. It reads named batches for exact logical slots, preserving raw per-piece Float32
words (including signed zero) and distinguishing missing vectors. Tag pages continue in Unicode scalar order
through removed keys. Flat batch membership can be proved, but the batch alone establishes neither historical
ranking ordinals nor generated tags; unsupported tag evidence refuses `projection`. No Piece/PieceLink importer
parity, completion switch or serving activation is implied. A hardening review of the importers is required
before any production transfer; production stays on PostgreSQL.

Each projection statement guards 65,536 physically read rows, 32 MiB scanned and 64 MiB query memory, including
versions under the prefixes and the granules touched. A reply is priced before decoding, capped at 16 MiB and
8,192 rows including lookahead; `facts` shares a 64-statement and 32 MiB projected-byte budget across its pages.
A real owned-server fixture read 256 pieces (67,474 encoded bytes) in 225 ms; adding 70,000 tag counters to
its prefix made a one-tag page refuse whole with `read-budget` in 88 ms (suite start load 64.08). Reducing the
answer size does not shrink the scanned prefix. These are fixture measurements, not production sizing.

The dark completion entry (`ClickHousePiecesSwitch`, nothing selects it; ordinary `publishProblems` is unchanged) takes a
materialized terminal pieces preparation and runs the same `PublishSwitch` unit; inside accepted Complete, before any
legacy write, it borrows the unit's own journal and pieces index and calls `PiecesSwitch.install`. The legacy pointer,
the job Complete, the staged generation's removal, the index's install or withdrawal and the journal receipt are one
block. Pointer, piece count and the staged basis (the prior generation with the hash of the staged generation's row,
after the job and run are bound by key) come from the tuple the switch just read, never from the attempt; a rewritten
staged row or a moved incarnation makes an older preparation `ConflictWithWriter`. An unknown outcome is resolved by one
fresh readback (journal, job bound to the claim's fence and run, source pointer, index life and head) and never by a
second write: the committed tuple is success, the unchanged Running tuple `ConflictWithWriter`, anything else stays
unknown. That conflict is sound only where the `control` table's `not_stale` bound equals the engine's unit duration,
as in production: an engine of shorter units beside a longer table bound can still land a block after its caller was
told, which the suite avoids by giving the case's first engine the short duration. First measurement of a root of one
piece: one block of **24 versions including the header** (a legacy switch of 18 row versions plus the index's two stage
rows and the journal's three), 15,828 request-body bytes, 524 to 702 ms (loads 75.50 and 155.97, one run each); a
lost acknowledgement resolved by readback 1,653 to 2,358 ms after the block landed, with a 2 s unit deadline (loads
119.83 and 73.69); at a scaled unit bound of 23 versions the same switch refused `UnitTooLarge` whole, with no journal,
index, pointer or job change, where the legacy switch alone fit. By the counts of that block (18 legacy
versions, two of them for each distinct tag, and 5 of the index and the journal), the production bound of 1,048,448
versions would admit about 524,000 distinct tags in one combined switch; that is arithmetic, not a measurement, and
other bounds may refuse earlier. No capacity-raising index, layout or protocol is added. Importers need a
hardening review before any production transfer.

- `ChronicleKinds`: every kind of row that Chronicle is to keep in the database's `control` table (56: the design's
  section 2.2 and `ch.lver`, the versions of a lineage), each with its key's components, what its body and its typed columns hold, what it replaces in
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
  bounded) are staged values and a field of a body. `ChronicleKinds.LayoutVersion` is the release's (the dark builds' 7, plus one): since 3 a revision's row
  holds its extent in typed columns; since 4 the rows of a job and of its work are as slice A2 writes them (a job's
  retry epoch and optional claim-order values, what `ch.jobq` and `ch.jobby` hold, the run in the keys of `ch.att`
  and `ch.partial`, the checkpoint in the key of `ch.ckhash`); since 5 the rows of a publication are as slice A3
  writes them (a source's row names its published generation with that generation's revision, lineage and version;
  `ch.batch`, `ch.lseg` and `ch.retire` are keyed as below; the staged tables of passages, spans and pieces have the
  columns a read selects by; a staged generation's row holds the count of its pieces' invalidations, which the
  review of slice A3 added without another number, no store of layout 5 having been written outside the slice's own
  suites). A store of layout 4 holds users, sources, revisions, jobs and accepted work, which this
  code would read as they are, no generation, and those three staged tables without the columns, which a start does
  not add (its statements leave an existing table as it is). No ClickHouse store of Chronicle exists outside the
  suites before the release, so no upgrade is built: a start refuses a store of any earlier layout,
  `migration-required`, as it refuses any other layout, and writes nothing. Since 6 (slice A4b-1) a switch writes
  the scope row and the tags' row of a search (`ch.pub`, `ch.pubtag`), the two kinds that count the pieces of a tag
  are keyed by a digest of the tag (`ch.ltag`, `ch.gcount`; `ch.gtag` is gone), an ingest writes a source under its
  producer's session id (`ch.producer`), and the pieces' column `words` holds the words of the lexical rule: a
  store of layout 5 has none of these rows and other words. Since 7, purge removes the two live head rows and
  uses a separate tombstone and cleanup queue. `ch.jobby` and `ch.sgen` expose the source id for snapshot queries.
  A reader of layout 6 would not exclude all the rows awaiting erasure.
- `ChronicleTables`: the staged tables of the design's 2.3 (`ch_messages`, `ch_raw`, `ch_records`, `ch_fragments`,
  `ch_passages`, `ch_spans`, `ch_context`, `ch_pieces`, `ch_values`, and `ch_vectors_<d>` for each dimension of a
  declared embedding space). A start creates them; an ingest stages rows of the first four; `ch_values` takes the
  values of accepted work and of a window's kept parts, as text cut into rows of a mebibyte of characters; a
  publication's parts stage the closed passages (with a passage's id), their final spans (with the passage's id and
  ordinal and the span's), the Context spans, the pieces (the chunk, the words of its text, summary and tags under
  the text index, by the lexical rule `words`, joined by single spaces; what its row costs a read, its passage and its source's position) and, under a stage of their
  own, the pieces' vectors; each table's Scaladoc says which column of which kind names its stages.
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
  | `ch.src` | `<source>` | owner, source key's digest, head revision, the head's epoch, its published generation with that generation's revision, lineage and version, tombstone | `s1` owner, `n1` head |
  | `ch.rev` | `<source>/<revision>` | binding, epoch and how many of its segments the revision holds, counts, raw files (path, digest, bytes), message chain, raw digest state, latest message time, the envelope (the request without messages and files) | its extent, which a page reads in place of the row: `s1` epoch, `s2` how many of the epoch's segments it holds (digits), `n1` messages; `n2` what its description costs a read |
  | `ch.seg` | `<source>/<epoch>/<n>` | the byte range of each raw file, first record, records, fragments | `n1` first position, `n2` messages, `a1` the stages of its messages, raw rows, records and fragments |
  | `ch.srcby` | `<owner>/<source>` | head revision, its messages, its latest time | `s1` the stage of the fragments of the head's metadata values, `n1` head |
  | `ch.tombstone` | `<source>` | owner; permanently reserves the purged identity | |
  | `ch.purgeq` | `<source>` | owner; only until all dependent control keys are erased | |
  | `ch.receipt` | `<source>/<request id>` | the digest of the request's payload, the receipt | |
  | `ch.job`, `ch.jobby`, `ch.jobsrc` | `<job>`; `<owner>/<job>`; `<source>/<job>` | the job: source, owner, revision, profile, state, fence, run, attempts, end of lease or hold, error (64 characters at the most), stage, window counts, indexing and target epoch, since when it waits and its class (either can be absent), its failures in a row, its retry epoch, whether it has rows of kept parts | `ch.job`: `s1` owner, `s2` source, `t1` end of lease or hold; the other two `n1` state; `ch.jobby` also `s2` source, `n2` what its row costs a status page, `a1` what it costs shown parked and its attempt's indexing epoch |
  | `ch.jobkey` | `<source>/<revision>/<profile>` | the key of the job's row | |
  | `ch.jobq` | `<job>`, while the job is Queued or Running | none | what a claim's statement filters and orders by: `s1` owner, `s2` profile, `n1` state, `n2` revision, `t1` end of lease or hold (0: none), `a1` source, class, since when it waits, window count, attempts, indexing epoch, the name of its owner and profile |
  | `ch.ckpt` | `<job>/<run>/<stage>/<window>/<part>` | input hash, output hash, the rows of its staged value | `s1` the stage of its value in `ch_values`, `s2` content hash |
  | `ch.ckhash` | `<source>/<profile>/<content hash>/<stage>/<job>/<run>/<window>/<part>` | the job's revision, the output hash | |
  | `ch.ckref` | `<job>/<run>/<stage>/<window>/<part>` | input hash, the checkpoint of another run that it names, the output hash that checkpoint held | |
  | `ch.att` | `<job>/<run>/<retry epoch>/<window>/<attempt>` | input hash, the fence that reserved it, the reason of its answer, the hash of the kept parts and the chain of a kept answer, the kept answers before its acceptance | |
  | `ch.partial` | `<job>/<run>/<retry epoch>/<window>` | the window's partial answer (profile, hashes, attempt, fragments, continuations, stops, chain, format, the rows of its staged kept parts) and its chain marker | `s1` the stage of the kept parts |
  | `ch.sgen` | `<job>/<run>` | a run's staged generation, which no reader selects: the generation, its source and lineage, the parent and the metadata horizon it was staged under, the phase and the step it resumes at, the publication's counts, for each kind of row the last point a recorded part added, the passages open at that step, the windows before the parent's cut that it wrote again, whether its pieces are to be written again, whether it is abandoned, and `invalidations`, the revision of its pieces' staging: how often discarded embedding parts invalidated them | `s1` source |
  | `ch.batch` | `<lineage>/<kind of row>/<origin>/<n>` | a recorded part's rows of one kind (`piece`, `passage`, `span`, `context`): the part's last step, the rows the server acknowledged | `s1` the stage that holds them, `s2` of a part of pieces the stage of their vectors (empty once a retirement took its name), `a1` the range of points the part adds (lo major, lo, hi major, hi; the end exclusive), `a2` the origin |
  | `ch.gen` | `<source>/<generation>` | revision, profile, format, lineage, version (from its switch on), run, job, parent, counts of passages and pieces, the cut its lineage's next version continues from, retired | `s1` `staged` (from the last part of its passages) or `published` (by its switch, for good), `s2` run |
  | `ch.lseg` | `<lineage>/<kind of row>/<since>/<lo major>/<lo>` | none | a range of an origin's rows that the versions from `n1` to below `n2` hold (`n2` the largest number: the latest version holds it), `s1` the origin, `a1` the range |
  | `ch.lver` | `<lineage>/<version>` | the job of the run that published it | `s1` run, `s2` generation, `n1` version |
  | `ch.retire` | `<source>/<what>/<generation or lineage>` | what is left to remove in bounded units: `staged`, the recorded parts of a staged generation that was deleted; `lineage`, the names of the vectors' stages of a lineage that a root's switch replaced | |
  | `ch.pub` | `<owner>/<source>` | none: the scope row of a search, one for each published source, written by the switch (also for a generation without pieces) | `s1` the published generation, `s2` its profile, `n1` the microsecond of the published revision's start (the least number: none that a filter places), `n2` its revision, `a1` whether the generation is in a current format, whether it is retired, what the revision's description costs a read, lineage, version, and the revision's project and branch, each with whether it has one; `a2` the runs of pieces the generation holds: the pieces' stage, the vectors' stage and the range of ordinals of each |
  | `ch.pubtag` | `<owner>/<source>` | none: the tags of what the source has published, written with `ch.pub` | `a1` the tags, the published generation's first (its lineage's tag set) and then the published revision's metadata tags that are not among them, each once and as stored; `a2` the fold of each; `n1` how many of the leading ones are the generation's |
  | `ch.ltag` | `<lineage>/<SHA-256 of the tag>` | none: how many pieces of the lineage's latest version carry the tag; folded by the switch, deleted at 0 and with a replaced lineage's retirement | `s1` the tag, `n1` the count |
  | `ch.gcount` | `<generation>/<SHA-256 of the tag>` | none: a staged generation's change of its lineage's count, put by the record of a part of pieces for the pieces the part adds; deleted by the switch that folds it, by discarded embedding parts and with a deleted staged generation | `s1` the tag, `n1` the change |
  | `ch.producer` | `<owner>/<SHA-256 of the producer's session id>/<source>` | none: the sources that carry a producer's session id, put with a source's first revision | `s1` the id, `s2` the subagent id, `n1` whether it has one |

  What a unit reads to keep each of the jobs' kinds correct (the design's M7), beside the claim's authority below:

  | Kind | Its unit reads, at its own head |
  |---|---|
  | `ch.job`, `ch.jobby`, `ch.jobsrc`, `ch.jobq` | the job's own row, `ch.job` by its id: the unit writes the job whole from it through one place (`JobRows.put`), so the three bodies agree and the queue's row is there exactly while the job is Queued or Running |
  | `ch.jobkey` | nothing more: put once, with the job, by the head switch, which read the source's jobs (`ch.jobsrc`) |
  | `ch.att` | the window's rows of the run's retry epoch, one range: an authorization is the row after the last, so the numbers are dense; an answer's record is compared with the row it changes |
  | `ch.partial` | the window's row of the run's retry epoch, by its key; an acceptance and a job's end read the job's rows, one range, and remove them |
  | `ch.ckpt` | the row at the key's coordinates and the reference there: accepted work is put if absent, compared if present, and never beside a reference |
  | `ch.ckhash` | nothing: put and deleted with the checkpoint it names, by the unit that read that checkpoint's coordinates |
  | `ch.ckref` | the row at its coordinates, the checkpoint there, and the rows of `ch.ckhash` under the key's content hash, one range |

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
    `migration-required`, before any other row is read. Then, in the port's order: the unfinished jobs of revisions
    older than their source's head end superseded, whatever their lease, with the partial answers kept for them, and
    every unfinished job that lacks a time since which it waits, or a class, is given the missing one (`QueueStart`;
    the queue's index is probed with the other rows, and paged through the live-source relation when nonempty); the declaration's profiles and
    spaces are registered or compared (`config` when one is described otherwise); every user the store knows is
    disabled and each declared user written, in the declaration's order (a login another user holds at that point is
    the store's own refusal, a `StorageFailure` of the class `Fault`); the switch of the imperative accounts and the
    configured tokens are reconciled in the same unit as the shared fingerprints and session sweep. Every user
    without a target gets the preferred profile at epoch 0. The security epoch advances for each session removed
    and each retained user whose login, credential or `enabled` changes. An unchanged declaration on a reconciled
    store with no sessions to sweep sends no block. A refused start sends no block. There is no later phase.
    `reseedClaimOrder` is one unit over the unfinished jobs: each waits from the unit's one time and is filed as
    fresh work unless it was retried (a rebuild's members are bulk work once rebuilds exist, A5); on a store that no
    start laid out it is refused, `migration-required`.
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
    (`Reads`, `Content`), for a revision of a source without a generation and, since slice A3, for the view of a
    published generation (below). Each is one
    unit that only reads: whether the reader may read the source, the view and every value are of one head, whatever
    commits meanwhile. A reader reads a source while the reader is its owner and an enabled user and the source is
    not purged; any other id is `not-found`, "session not found", and nothing is charged for it. The default view
    is the source's published generation with that generation's revision, while its owner's indexing is on; a
    source that shows none (nothing published yet, or its owner's indexing off) is read by its head revision
    without a generation, which has no chunks: `pageChunks` answers the empty page (`Reads.selected`). A view that
    names a generation is answered of it while it is a published generation of this session and of the view's
    revision, and is `not-found`, "content view not found", otherwise (a staged one is none; the other refusals
    of such a view are under "The passages and chunks of a view" below). Every read begins with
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
    costs first. A status page shows a job as it is kept, but a Running job that its owner's indexing no longer
    admits (indexing off, or another indexing epoch than the attempt's), which it shows parked, as the record of its
    attempt will leave it: Queued, the attempt given back, the window counts cleared (`Statuses`). The job's row by
    owner holds what the job costs a page as it is kept and as it is shown parked, and the statement takes the one
    or the other by the owner's indexing, so the page charges what it shows. Each statement of the storage's own in an admitted read (a revision's extent, the costs, the
    values, a description's cost, a status page) is ended by the server after 5 seconds, and the read then fails as `DeadlineExceeded`
    (`ReadBudget`; `StorageLimits.admittedStatement`); the engine's own statements of the same read (a unit's
    opening read, a key, several keys in one statement) have the engine's bound of a statement, 20 s, after which the
    read fails `Unavailable`, and so has every statement of a read without a budget. A read that can return indexed
    content ends with the port's last step: the indexing epoch is read
    again in a second unit (its opening read alone where the head did not move), and the read is `unavailable`,
    "indexing policy changed during read; retry the request", when it changed.
  - **`MessageSearchReader`, `ContextReader`**: Find within a session and the context of a message (`Find`), units
    that only read, like the reads of a session: the reader's right first, the session's view charged, then the
    revision's messages in the unit's one state, whatever commits meanwhile. Find is one statement over the stored
    folds of the revision's messages past the cursor's position: the port's rule, the fold of the literal in the
    fold of the text, matched by the server. A message is one stored value, so no match straddles two. The statement
    answers the positions of a page and of its lookahead with the cost of each locator row; the locators are bounded
    (64 KiB a read, whatever the budget) and charged by those costs, and only then the ids of the page are fetched.
    The context of a message is computed in statements that answer numbers: the anchor's message (its place, the
    bytes of its text, whether the anchor cuts a scalar, where each side ends in it); where a side reaches the
    message's edge, the messages beside it, at most four a side, each with the point the side reaches in it; the
    costs of the excerpts. The excerpts are fetched last, after their charge. A row's cost is the read budget's
    measure of the row, computed in SQL (`Find.measure`); the contracts' cases hold it to `ReadBudget.bytes`. The
    storage's own statements of both reads, the extent's among them, end after the admitted read's 5 seconds whatever
    the budget, as PostgreSQL's adapters bound theirs, and a statement that the server ended is answered `deadline`;
    the engine's statements of the unit (the opening read, the source's rows, and its `floor` after each statement of
    the storage's own) have the engine's bound. **Find has
    no index**: it is one scan of the revision's folds, so a session whose folds take longer than 5 seconds to scan
    answers `deadline` to every Find (the size, and whose the index is: "What is not built"). A cursor of Find is of the storage's
    instance, as PostgreSQL's reader has its own.
  - **`CollectorProgressStore`** (`ClickHouseCollectorProgress`): `ch.collector`, a row for each of an owner's
    collectors: the report as it came and when it was received, the sequence in `n1`. A report is one unit that may
    write: the owner's user row and the collector's row in one statement; `unauthorized` unless the owner is an
    enabled user; a report whose sequence is not above the kept one is acknowledged with the kept sequence and
    writes nothing, so its unit sends no block; a collector the owner does not have is counted in by one statement
    more, which answers a number, and refused beyond a hundred. The count and the row are of one head: between two
    engines the second of two reports that would each make an owner's hundredth collector is refused for the other
    writer and, made again, finds a hundred. No other unit writes the row; Activity reads it in the unit of its read.
    An owner's collectors are answered in the order of their ids' bytes, as PostgreSQL's `ORDER BY collector_id`
    answers them under the C collation: the rows are put in that order in the process, because the order of their
    keys is another one for an id that holds a `/` or a `%` or is empty (a key writes those escaped; the port's
    caller admits none of them in an id).
  The following Activity and hint implementation notes are historical; see **Measured Activity and hint reads
  (H10a.1)** below for the current plan and limits.

  - **`ActivityIndex`** (`ClickHouseActivity`). Activity keeps no rows of its own on this store: a read is one unit
    that only reads, of one state, over rows that the units of what it shows write already. An owner's collectors
    (`ch.collector`: the unit of a newer report); its sources with their heads (`ch.srcby`: the ingest that makes a
    revision the head); the jobs of those sources (`ch.jobby`: every unit that changes a job, `JobRows.put` in an
    ingest, a claim, a renewal, a progress report, a failure's record, a start, in the block of that change); the
    revisions that the jobs are of (`ch.rev`: once, by their ingest). The claim-order reads also read every owner
    and every job that is Queued or Running (`ch.jobq`, with its row and its source's). So Activity adds nothing to
    an ingest's or a claim's unit. **Evaluated in the process**: the expression's predicates, the sorts with their
    keyset cursors, the collectors' union and counts and the claim-order view's reasons and ranks are
    `ActivityEvaluation`'s and `MemoryActivityQueue`'s (main sources since this slice: one evaluation for the
    in-memory reference and for this store), over all of an owner's rows, which are read for every page. Every
    statement of a read is bounded: an owner's heads and jobs come in pages by key whose rows fit a sixth of what
    the engine answers (`Paged`), the revisions' rows by key, 256 a statement and one by one where they measure too
    much together. So no statement of a read fails by what an owner has. The read as a whole has a bound: it is one
    unit, and the engine ends a unit's snapshot at the unit's duration from its opening read (60 s in production), so
    a read that is still reading then fails `DeadlineExceeded` (below, with the size at which that is). The viewer
    is an enabled user with a target whose profile the store has registered: the profile's row under `ch.profile`,
    which a start of any deployment put, read in the read's unit. Whether this deployment executes that profile is
    asked of its catalog by the job list and the summary, which are `unavailable` otherwise, and not by the
    claim-order reads, which show such an owner's jobs as `ProfileNotRun` without a rank, as PostgreSQL's do.
    The ranks of today's order (`ahead`, `largeAhead`) are counted owner by owner in the order in which this
    store's claim asks the owners, the UTF-8 bytes of their ids (`Claims.textOrder`): the evaluation takes the
    order of owners from the store that read the queue out (`QueueSnapshot.ownerOrder`; the in-memory archive's is
    Scala's order of strings, its own).
    **Left** (slice A4c): statements that filter, sort and page on the server, which the design's 2.4 and 5.2 name,
    for Activity's reads and for the hints that read the same rows. A read is
    judged at the instant of the clock it is given, as PostgreSQL's. A source that its owner's prefix does not list
    is not shown, nor are its jobs: a purge removes its live head there (see “Purging a source” below).
  - **`ExpressionHintStore`** (`ClickHouseExpressionHints`): the values of a field that a reader may be offered. The
    store keeps no rows for them: a read is one unit that only reads, over the rows that Activity reads, evaluated in
    the process as Activity's reads are, so it grows with an owner's rows as they do and ends as they do, at every
    keystroke of a field: for the fields of the job list and of the collectors that is A4c's to replace by a
    statement on the server. In the archive: of the heads
    of the reader's own and directly shared sources, each head revision's owner, project, branch, producer, model, recorded yolo
    profile, tags and latest time, and for the tag fields the tags of the published generation of each of those
    sources while the owner's indexing is on, selected, bounded and ordered by one statement of the server over
    the tags' rows (`ch.pubtag`; slice A4b-1), with PostgreSQL's refusal `unavailable` while a publication of the
    reader's corpus is not in a current format. The indexing epoch is checked after the hint is materialized. Of Activity's collectors: the ids of the reader's reported collectors and of the
    collectors its heads are under, and the times its reports were received, in microseconds. Of Activity's jobs, in
    a scope and under a collector: each job's collector, profile and last failure's code, and of its own revision's
    description what the archive offers of a head's. A value whose fold begins with the prefix's is a candidate;
    those of 1 to 512 bytes are returned, by their folds and then by themselves, and a read tells that it left one
    out for its size. Only an enabled user is answered. **A hint's own statements end after 5 seconds**, whatever
    else bounds the read, as PostgreSQL's hint store ends each of its statements (`statement_timeout`): they are
    the pages of the reader's heads and of its jobs, which travel with the bound of an admitted read's statement
    (`StorageLimits.admittedStatement`), and a read whose statement the server ended fails `DeadlineExceeded`, the
    class of PostgreSQL's cancelled statement. The engine's reads of the same unit (the reader's row, the
    collectors' range, the revisions' rows by key, and its `floor` after each page) have no bound of their own and
    keep the engine's bound of every statement, 20 seconds, after which the read fails `Unavailable`, as the source's two statements of Find and of
    the context do ("What is not built"). Of `ExpressionHintsContract`'s eleven cases eight run on
    this store, the union of a head's tags with its published generation's among them since slice A4b-1; three
    wait for sharing or a purge (A5).
  - **`ClaimedMessages`** (`StagedMessages`): what a claim reads of its revision's messages, each read a unit of its
    own, with `StoredMessages`' batches and bounds; `stale-claim` once the revision's segments are gone. A claim hands
    it out, with the binding id of the revision's row.
  - **`JobClaims`**, both orders (`Claims`). The rule of a claim is `ClaimRule`'s, as for every store; this storage
    asks it over what the queue's index shows. A claim reads, at one head: the owners it asks (the users and their
    targets, one statement); then one statement of its own over `ch.jobq`, which holds a row for each job that is
    Queued or Running and no other, and which the server filters and orders: of the Running jobs of the asked
    owners' target profiles those that the rule can end, replace or hold a Running head back for (one whose lease
    has ended, one of another indexing epoch than its owner's, one beside which another job of its source and
    profile is Running, which the store's own units never leave) and, of the Queued ones, the first
    `ClaimRule.maxProbes` (8) that are due, have attempts left and wait for no Running job of an older revision, in
    the claim's order (today's: owner and source; the waiting order: for each of the lane's two steps, the time
    since which a job waits and its source); then the rows of those jobs and of their sources, one statement. A job
    that is being worked on under a valid lease, in its owner's indexing epoch, is no candidate and is ended by no
    claim, and the head that waits for it is left out by the statement itself: a claim does not read it, so what a
    claim reads does not grow with the jobs in work, whether or not their sources have a newer revision waiting.
    The rule is asked over exactly these, with the unit's stamp as the store's clock, and
    takes a job only when the job's own row and its source's row at that head make it a candidate: the statement
    decides which jobs the rule looks at, never what a claim may take. **A claim is a read and then units.** The read
    is a unit that only reads: a claim that finds nothing to end and nothing to take ends there and has sent no
    block, so an idle lane's poll costs no slot. Otherwise a unit of its own ends superseded what the rule ends
    before it selects, where the read found any, and one unit ends the `lease-exhausted` jobs and takes the job:
    Running under a new fence in its owner's epochs, leased from the unit's stamp, the attempts the rule charges
    added. Each unit reads the queue again and decides at its own head; what the read found decides only whether a
    unit is made. So of two claims that read one head at most one takes a job: in a process the second unit runs
    after the first and finds the job taken; between processes the second is refused `conflict-with-writer`, has
    taken and ended nothing, and is made again by its caller. No unit holds a job against another, so no candidate
    is passed and no claim ends `Contended`. The claimed revision's row (the envelope) is read before the take's
    unit, outside the writers' queue: it never changes. A job whose lease ends between a claim's units is found by
    the claim's last unit only, which ends it superseded in its own block, with the take, as the port allows; a
    claim that then fails has ended nothing of it, and a later claim does.
    **Current ClickHouse selection (supersedes the candidate counts above):** At each snapshot, the server
    joins unfinished jobs to the asked owner/profile pairs and live head revisions. After excluding held jobs,
    spent attempts and heads with a remaining Running predecessor, it returns at most one ordered minimum per
    group plus repair presence. This includes reclaimable Running heads; there is no 4,096-Running answer limit.
    `ClaimRule` merges the minima and computes the charge and the pre-take facts from the canonical job. A
    writer reads only actual repair keys in bounded key-order pages at its own head and stamp, and validates
    the job and source before applying them. Supersession found initially has its own block; exhaustion and
    the take share a block. A Running head with an ambiguous zero lease in the queue index is ordered using its
    canonical job's lease presence, without changing the layout. Supersession pages kept window keys without
    fetching the bodies. In today's order exhaustion stops at the winning owner, whereas the waiting order
    exhausts all asked owners. An oversized block is refused whole, not partially applied as pages.
    This bounds the returned rows, **not** the rows the server examines: job queue keys are by job UUID,
    not by owner or claim order, and the general live-source guard still reads the global live-head relation.
  - **The claim's authority** (`Authority`, `Standing`): every operation of a claim reads, in one statement with
    whatever else it compares, the four rows the claim's standing is judged by, the job, its source, the owner's user
    row and the owner's target, and judges them by the unit's stamp: the claim is *current* while the owner is
    enabled and has the claim's target, the source lives with a head not older than the claim's revision, and the job
    is Running under the claim's fence and run with a lease that has not ended; the owner's indexing admits it while
    it is on, in the claim's indexing epoch, from the owner's preference in that unit.
    A revision's own row is not read: it never changes and goes only with its source's tombstone, so the source's
    row stands for it, and megabytes of envelope do not travel with a renewal. A unit that writes for a current claim
    also *relies on the lease*: the server refuses its block once the lease has ended (the engine's `lease-ended`),
    nothing of the unit exists, and the operation answers what it answers a claim that is no longer current. So a
    lease is judged by the store's clock twice, at the unit's read and at its commit.
  - **`renew`, `progress`, `defer`, `authorizeModelDispatch`** (`Fenced`): each one unit; the authorization a unit that
    only reads. A renewal that lost its claim says so: false, at its read or by the server's refusal of its block.
  - **`fail`, `holdTransient`, `holdProvider`** (`Records`): each one unit; `FailureRecord` decides on the facts of the
    unit's rows. A record keeps the job's fence, so one whose caller did not learn of it is found again under the
    claim's fence and run and answered, not written twice. A hold's end is the unit's stamp and the delay: a hold is
    the store's state, and no process's clock is in it or judges it. A claim that its owner's indexing no longer
    admits is parked, whatever its lease. A try's `deadline`: one that could not begin before it is refused
    (`Unavailable`); one that it cut is withdrawn if its unit still waited, and told `OutcomeUnknown` either way,
    since a unit that ran runs on to its end; the same call made again finds the record or writes it.
  - **`IndexCheckpoints`** (`Ledger`, `Checkpoints`): the annotation ledger (`reserveAnnotation` in both forms,
    `rejectAnnotation`, `loadPartial`, `discardPartial`, `continueAnnotation`, `acceptAnnotation`) and the accepted
    work of a run (`checkpoint` to read and to write, `windowWork`, `discardCheckpoints`), by the rules and in the
    order of `AnnotationAttempts`, `AnnotationPartials` and `IndexCheckpoints` on PostgreSQL. A value (a decision, an
    embedding part, a window's kept parts) is staged in `ch_values` before the unit that keeps it, outside the
    writers' queue, and named by the row that the unit puts: a value staged for a unit that did not commit is named
    by no row. An operation that only reads is a unit that only reads. `windowWork` answers the run's own work, or a
    miss, from one head; where it finds another run's work for the key's content hash (the published lineage's
    first: the work of a run that published a version of the source's published lineage, up to the published one,
    by one statement over the lineage's versions where the candidates are of more than one run; then the newest
    revision's) one unit decides again and records the run's reference. `windowDecision`, by which a
    worker reads a window's decision, is `windowWork` and nothing else where no profile of the claim's annotation
    identity (its profile's policy and descriptor) is registered on another embedding space than the claim's
    (slice A3-3): the same rows read and the same reference recorded, in a unit of its own name, whatever the caller
    says of the window. Whether a second space is registered it asks of the registry's rows (`ch.profile`), the
    whole registry, which this layout keys by the profile's name: its first page is a range more of the statement
    that reads the claim's authority, so the question costs no statement while the registry fits one page (fewer
    than 1,000 profiles) and one statement more for each further page, a full last page costing the probe of the
    empty next one, in the read and again in the unit that records a reference. The registry gains a row only when
    a start declares a profile that was never declared before. Where one is registered it raises `NotBuilt`
    (slice A3-4), in the read and again in the unit at its own head, and writes nothing: `windowWork`'s answer
    would be a wrong answer there. `publishedContent`, which a job reads once before its first window, is a unit
    that only reads: the source's row names the published generation, whose row gives its profile, which must be a
    registered profile of the claim's annotation identity (the claim's profile is read by its key with the
    authority, the generation's by its key where it is another, and no page of the registry); a generation of another revision than the claim's is
    answered, with its own revision's count of messages, when the two revisions are of one epoch and the published
    one holds no more messages (the typed columns of the two revisions' rows). It answers the same whatever spaces
    are registered. `discardCheckpoints` of embedding parts
    reads the run's staged generation in its unit and, where its pieces are being staged, has them written again
    from the first step. The ledger and the kept parts of a window are keyed by the job's run and retry epoch, as on both
    other stores: a rebuild's new run starts an empty ledger. A job that ends superseded loses the rows of its
    windows' partial answers in the unit that ends it.

  - **`publishProblems`** (`Publication`), each step a unit that decides at its own head; nothing a unit read before
    it opened is trusted:

    | Unit | Reads at its head | Writes |
    |---|---|---|
    | start | the claim's authority, the job's staged generations, the security epoch | the run's staged generation (`ch.sgen`), continued when it was staged over the same parent and under the same horizon (`PublicationRules.continues`); every other staged generation of the job deleted, each a step of the security epoch |
    | a part's record | the claim's authority, the run's staged generation | a `ch.batch` row for each kind of row the part adds, the staged generation (its step, the last points added, the open passages); with the last part of the passages the generation's row, `staged`, with its counts and cut |
    | discarded pieces | the same, and a bounded number of the recorded parts of the pieces | those parts deleted; with the last of them the step of the pieces back at 0 |
    | switch | the claim's authority, with the source and what it has published; the run's staged generation; the generation's row; for a version its lineage's latest version and the open segments its own ranges meet | the generation `published` with its version, its segments, the source's published generation, the job Complete, the staged generation deleted; for a root that replaces a published lineage that lineage's retirement |

    The start and the switch need a claim that is current and that its owner's indexing admits; a part's record
    needs what the port asks of a part (the owner's indexing admits the claim, the job is Running under the claim's
    fence and run with its lease not ended by the unit's stamp, the run owns the staged generation), and so does
    each read of a part's rows. Every unit that writes relies on the claim's lease: the server refuses its block
    once the lease has ended, so a lease that ends inside a unit leaves nothing of it, and the publication answers
    false. A part's rows are staged before its unit, outside the writers' queue, each kind under a stage of its own
    (the engine stages one table a stage); they are a generation's rows only through the `ch.batch` row that the
    record puts, and a reader reaches that row only through a segment of a published version. So a part whose
    record fails, is refused or is never made leaves rows that nothing names: the next attempt stages the part again
    under new stages. A part records the range of points it adds, those above the last point that a recorded part
    of the run added, which the unit reads at its head: the rows a repeat stages again lie below the range of the
    repeat's part and belong to nothing, so no staged row is ever compared with another. A passage's row is staged
    when it closes; while it is open the staged generation's row keeps its id and ordinal, by which the spans that
    later steps release of it are placed. This store has no last phase: a piece is found by a search when a
    published generation holds it (the scope row that the switch writes names its runs of pieces: "`SearchIndex`"
    below), and a job's resume hint names nothing.

    **A unit writes only on the staged generation as its call holds it.** The engine orders units; a part is formed
    and staged between two of them, where it orders nothing. So every unit of a publication that writes for a part
    (the record of a part of the passages and of the pieces, each unit that removes discarded pieces, and the
    switch) compares the staged generation's row at its head with the row its call holds, whole: the row as the
    call's start read it, or as the call's last unit left it. On a difference (another call of the claim wrote, or
    embedding parts were discarded, in between) a part's unit stops before it records a stage or puts a row, as for
    a staged generation its run no longer owns, and the call answers false; the switch publishes and abandons
    nothing. The row carries `invalidations`, the revision of its pieces' staging, which every invalidation by
    discarded embedding parts advances: the removal of discarded pieces that finds no recorded part to remove would
    otherwise leave the very row that a call held before the discard, and that call would record pieces it had
    formed from the discarded parts. No caller makes two calls of one claim at once today (a worker makes one, and a
    repeat follows the call that failed); the unit is where a publication decides, so it is kept there.
    `ClickHousePublicationTest` holds a call in five places while a second call of its claim goes on: before its
    record of the passages, before its first and its last record of pieces, before a removal of discarded pieces
    and before its switch. (Before this, the third of them published a generation whose first pieces no recorded
    part named, and a read of them failed `projection`.)

    **A switch in doubt** is passed on as the store's failure, class `OutcomeUnknown` (the port: "A failure of the
    store inside a part is a `StorageFailure`"): the unit is whole or absent, never half, and the call does not
    look for which. Whole, it is visible at once: a reader of another engine reads the generation as soon as its
    block is in the log, also while the writer has been told nothing yet. The claim made again finds which: where
    the switch is in the log it answers false and sends no block, since the job is Complete and no claim of it is
    current (the port's own sentence: "False as well when an earlier call of the claim already switched ...: the
    answer does not tell these apart"); where it is not, it switches to the staged generation.
  - **An incremental version** is the next version of its parent's lineage, as on PostgreSQL
    (`PublicationRules.ownRanges`): its switch closes each open segment of the lineage that its own ranges meet,
    puts the parts of that segment outside them again with their origin, and puts its own ranges, all held from
    its version on. A version shares every row outside its own ranges and stages none of them. The switch reads at
    most `StorageLimits.lineageSegments` open segments, 16 384, and is refused `unit-too-large` (state
    `lineage-segments`) beyond, before it has put a row.
    Between its units a version reads rows of its parent (the summary and tags its pieces carry, the pieces it
    writes again with their vectors). **Those reads and a retirement agree by the source's pointer**: a retirement
    clears the names of a lineage's vectors only in a unit that reads the source's published generation off that
    lineage, so a snapshot that shows cleared names shows the moved pointer, and a read of the parent checks the
    pointer, in its own snapshot, before it reads a name. A parent that a root replaced while the publication was
    under way therefore stops the parts and never reads `projection`: the publication goes to its switch, which
    finds the parent no longer published, abandons the staged generation and answers false, as the port says of
    the switch (`ClickHousePublicationTest`, with `retire` and with the maintenance's `retire`). No operation of a
    port has a second job of one source and profile claimed beside a current claim on this store yet; an owner's
    profile switch (A5) will.
  - **`publicationParent`**: one unit that only reads the source, its published generation's row and the extents of
    that generation's revision and of the claim's, by the port's conditions. No run is a rebuild's until A5.
  - **`retire`, and `sweepStaged` and `retire` of `StorageMaintenance`** (`Retiring`): logical deletes and rewrites
    of rows of `control`, in units that change at most `StorageLimits.maintenanceRows` recorded parts, 500, and one
    row more to end their entry. `sweepStaged` deletes each staged generation that no run continues (abandoned, or
    its job not Queued or Running with the run that staged it), in a unit that reads it and its job again and
    advances the security epoch, and then the recorded parts of every deleted staged generation. A retirement takes
    the names of the vectors' stages from the parts of a lineage that a root's switch replaced; its pieces, passages
    and spans stay, and a view of a replaced generation reads as before. **Two things are called retirement, and
    this is the one place that tells them apart.** A *retirement*, `retire` of the port and of the maintenance and
    every sentence here that says "retire" of a lineage, of parts or of stages, removes what a switch left without a
    reader and changes no read (the port's paragraph *Retirement*: "Neither changes what a read of a session ...
    answers"; `StorageMaintenanceContract`, "a retirement that nothing ran after the switch is completed by retire,
    and the replaced generation's view reads as before"). A generation is *retired*, unreadable and answered
    `indexed-view-retired`, only under the marker `retired` of its row, which the switch of an explicit rebuild's
    publication sets for every other generation of its source (A5: no run of this store is a rebuild's yet, so only
    the suites' fixture sets it; a reader's unit reads the marker with the view it selects). **What a pass leaves
    for the separate collection step**: the superseded versions and tombstones of the rows it
    deleted or rewrote, and the staged rows under stages that no row names any more (of a deleted staged generation,
    of a part whose record never committed, of discarded pieces, and the vectors of a replaced lineage). Not
    unnamed: the vectors of the pieces that a later version of a lineage wrote again, which share a stage with
    vectors that the latest version reads, until the lineage is replaced. The other steps have no work on this store
    as built, except for `deletePurged` (below): there is no candidate mask, uploads are not built, and `tune` stays
    a no-op; physical collection runs separately from logical upkeep.
  - **The passages and chunks of a view** (`Generations`): `pageChunks`, `passages` and `passageSpans` read what a
    version of a lineage holds by one statement each, which joins the lineage's segments valid at the version, the
    recorded parts of their origins and the staged table, and compares each row's point with both ranges. Both joins
    say `ALL`: a join without a strictness takes the server's `join_default_strictness`, which a profile of the
    server's user can set to `ANY`, and a page across two recorded parts then read `projection`; the engine sends
    no setting of SQL's meaning for an adapter's statement, so the statement says it. A view's
    generation is read by its key after the source: one that is not `published` of this session and revision is
    `not-found` (a staged one is none), then `indexed-view-retired`, `unavailable` (not a current format),
    `indexed-view-disabled`. A chunk's cost is stored beside it, so an admitted read charges a page before it
    fetches a chunk. The statement of a passage by its id reads the ids of the generation's passages, and each of
    these statements reads the segments and recorded parts of the lineage for one kind of row: they grow with the
    lineage's versions and parts, not with the archive.

  Of `SessionArchive` and `SessionReads` no member is left in `UnbuiltPorts`, which holds
  `SearchIndex.embeddingProgress` alone (slice A4b-3). `windowDecision` raises `NotBuilt` where a second embedding
  space of the claim's annotation identity is registered (slice A3-4).

  - **Accounts and run authorization.** `ClickHouseAccountUnits` joins the shared account store to the archive
    projection in one engine unit. Start reconciles the projection, fingerprints, sessions and managed tokens
    together, checking imperative login collisions before retained projection logins. The imperative account counts
    read the shared rows in their own snapshot. A successful pin participates in the commit fence even without other
    writes. Capture and verification judge the credential and read the security epoch from one snapshot. For a
    session with an expiry, they fail closed with `unavailable`: the engine exposes a checked opening timestamp,
    but not a fresh checked clock read inside that snapshot. Chronicle's sign-in issues sessions without an expiry.
  - **Owner mutations so far.** Sharing, invitations, indexing choice, sessions and tokens, and retrying one job
    write in one account unit with the operation's receipt. `OwnerUnit.attempt` drops the failed step's changes
    through the engine scope, before returning a named refusal. The combined unit can exceed the engine's limits:
    startup reconciliation and queue repair can touch the whole archive; revoking sessions can touch every session
    of one owner; group deletion includes retained invitations as well as current members; retry clears all kept
    annotation partials of the job. Callers can also combine multiple otherwise small effects in one unit. None of
    these writes are split or partially committed. `ClickHouseAccountUnitsTest` and `ClickHouseOwnerMutationsTest`
    exercise the built members while `StorePart.Accounts` remains disabled until its other operations are built.

  - **`SearchIndex`** (`SearchPorts`, `SearchStatements`; slice A4b-1): `search` in its three modes, `facets` and
    `tags`, each under a `SessionScope`. A read is one unit that only reads, and the port's last step, a second
    unit that reads the indexing epoch again.
    - *The corpus* is the eligible published sources the enabled reader owns or shares directly with an enabled
      owner. The source owner's indexing choice decides eligibility. The scope rows (`ch.pub`) are read **inside
      the statement that ranks, counts or lists**, once, into arrays of the statement (a common
      table expression would be read again by each reference): the sources that pass the filter and the scope,
      each with its view and its runs of pieces. So the filter (project and branch exactly, the bounds of the
      start as the microseconds of `SearchPolicy.microsecond`, every tag among the session's tags in `ch.pubtag`)
      and the scope stand before every limit and every count. The staged tables are read through the stages those
      runs name, in the same statement, each within its run's range of ordinals: a repeat's copies and the rows a
      later version replaced lie outside it.
    - *What a switch writes for it.* The record of a part of pieces counts the tags of the pieces the part adds
      (`ch.gcount`; a version less the parent's pieces they replace, read in the record's unit); the switch folds
      the counts into its lineage's (`ch.ltag`) and writes the scope row and the tags' row, also for a generation
      without pieces, whose session is in the corpus and is a hit of no text. A switch that fails leaves none of
      them. The removals are bounded units: discarded embedding parts and a deleted staged generation lose their
      counts with their recorded parts, a replaced lineage with its vectors' names.
    - *The lexical language is `words`* (`chronicle.SearchWords`, which is also the in-memory reference's): a word
      is a longest run of letters and digits of the port's fold; a piece matches a text when it holds every word
      of the text, and scores the number of its words that are words of the text; the empty text matches every
      piece, a text without a word none. The match is asked of the engine's text index over the stored words
      (`hasAllTokens`), the score is computed from the stored words. `ClickHouseSearchTest` holds the store equal
      to the reference over generated texts (capital sigma, dotted capital I, sharp s, digits of other scripts,
      combining marks).
    - *A semantic leg is exact* (owner decision Q261): the cosine distance of every vector of the corpus's runs,
      the nearest 1,000 pieces, under a scope too, so no read fails for a leg that came short. A hybrid search adds
      the 1,000 pieces that match the text best and scores a candidate the reciprocal of 60 plus its rank by
      distance plus, where it matches, the reciprocal of 60 plus its rank by lexical score.
    - *A scope* is resolved by one statement before the ranking one: the ids that are sources of the reader
      (`ch.srcby`, by their keys) and the sources that carry a producer's session id (`ch.producer`, under the
      id's prefix), published or not, at most 1,001 rows; more than 1,000 sessions are refused `invalid`
      (`SessionScopePolicy`), never cut, and nothing is charged for it.
    - *Charges and refusals* are the port's, in its order: the page's references; each hit's view, charged and
      then refused as a session read refuses it (`indexed-view-retired`, `unavailable` for an old format); the
      hits' rows from stored costs (a revision's description from the scope row, a piece's from `ch_pieces`),
      before a revision's row or a chunk is fetched. `facets` and `tags` are one statement each; a publication of
      the corpus that is not in a current format (and not retired) fails them `unavailable`, which the same
      statement tells; their at most 300 and 100 values are measured in the process before one is returned.
      Every statement of the storage's own in an admitted read is ended after 5 seconds (`DeadlineExceeded`); the
      reads by key that the engine makes for it (the reader's row, the rows of the page's sources, the revisions)
      run under the engine's bound of a statement, 20 seconds in production, and fail `Unavailable`.

**What an operation costs** (statements on the engine's wire, each row held by one of the nine suites that
"Tests." below names for it: `ClickHouseStartTest`, `ClickHouseIngestTest`, `ClickHouseSessionReadsTest`,
`ClickHouseFindTest`, `ClickHouseJobCostsTest` for a claim and the operations of a claimed job,
`ClickHousePublicationCostsTest` for a publication, a retirement, a sweep and the reads of a generation,
`ClickHouseCollectorsTest`, `ClickHouseActivityTest` and `ClickHouseSearchCostsTest` for the reads of the search
index; a unit
that only reads is its opening read and its reads, a unit that writes adds
its block and the block's read-back when it put a row). Three statements are the engine's own beside the
storage's: `clock`, its read of the server's clock for the stages of a staging call outside a unit; the read of
the engine's row by a unit that records a stage whose age passes (the stage floor of its head); and `floor`, its
statement after a statement of the storage's own and after a staged read, which holds the recorded floor of collection
against
the unit's head (the engine's README, "Collection"). The times are of one run each on the suites' owned server, on
a shared host whose 1-minute load was 75 for the ingests, 44 for the reads and 56 for the claims and the operations
of a claimed job: they show the order and no more. The reads of the search index have a table of their own under
this one, with the rows the server read for them at two sizes of an owner.

| Operation | Units | Statements | Time |
|---|---|---|---|
| `security()`, `indexing()` | 1, reading | 2: the opening read, the counter's key (3 where the counter is not there: the layout's key) | |
| `start`, empty store | 1, writing | 12 `CREATE TABLE IF NOT EXISTS` (the engine's two, nine staged tables, one of vectors for each dimension); the engine's two reads after them (the tables' definitions, once for an engine, which verifies the tables it starts on; and what collection recorded in the store, at every start); then 4: the opening read, one statement for the layout, both counters, the profiles and spaces and the first page of users, logins and targets, the block, its read-back | |
| `start`, laid out, the declaration as the store holds it | 1, writing nothing | the 12 and the engine's read of what collection recorded (15 in all: the definitions were read at this engine's first start), then 2: the opening read, the reads; no block | |
| `start`, laid out, a user changed | 1, writing | the 12 and that read, then 4 (17 in all) | |
| a user enabled or disabled (the building block of the account plane's projection; a test hook today) | 1, writing | 4: the opening read, the user and the counter in one statement, the block, its read-back; 2 when the user is as asked | |
| `ingest`, a source's first revision (one message) | 1 reading, 1 writing | 13: 2 (the opening read; the owner, its target and the source key in one statement); the clock, once, and 5 staged `INSERT`s (messages, raw, records, fragments, metadata fragments); 5 (the opening read, one statement for the owner, the source, the receipt, the head's description and the source's jobs, the engine's row, the block of 12 rows, its read-back; 11 rows before the search's: the twelfth is the source under its producer's session id, `ch.producer`) | 197 ms |
| `ingest`, a revision that extends its head | 1 reading, 1 writing | 13: 3 (a second statement for the source's rows), the clock and 4 staged `INSERT`s (the metadata fragments are the head's), 5; the block is 14 rows where it ends the head's Queued job | 178 ms |
| `ingest`, a revision that replaces its head, with other metadata | 1 reading, 1 writing | 14: 3, the clock and 5, 5 | 180 ms |
| `ingest`, 10 000 messages and 4 MiB of raw in a request of 8 MiB (the example configuration's bounds) | 1 reading, 1 writing | 14: 2, the clock and 6 staged `INSERT`s (the messages in two), 5 | 940 ms |
| `ingest`, a repeat of a request | 1, reading | 3 | 41 ms |
| `session`; `readSession` of the default view | 2, reading | 4: the opening read, the source, the reader and the indexing epoch in one statement, the revision's key; the last step's opening read (2 where the head moved meanwhile) | 38 ms; 37 ms |
| `readSession` of a pinned view; of the default view, admitted | 2, reading | 4, as of the default view (the revision's key after the source); 6 (the cost of the description, a statement of the storage's own, and the engine's `floor` after it, before the revision) | 35 ms; 53 ms |
| `messages`, a page of 100 (112 KiB) of the default view; of a pinned view | 2; 1, reading | 9: the opening read, the source, then the extent of the view's revision, the costs and the values, each followed by `floor`, and the last step; 8 for a view without a generation, which has no last step | 85 ms; 74 ms |
| `locateMessage` | 1, reading | 6: the opening read, the source, the extent of the view's revision and one statement over the revision's message ids, each followed by `floor` | 48 ms |
| `searchSessionMessages`, a page with hits; none | 1, reading | 8: the opening read, the source, then the extent of the view's revision, Find's statement over the folds (positions and costs) and the ids of the page, each followed by `floor`; 6 where nothing matches | 71 ms; 57 ms (load 35) |
| `readMessageContext`, within the anchor's message; across four messages | 1, reading | 10: the opening read, the source, then the extent, the anchor's message, the costs of the excerpts and the excerpts, each followed by `floor`; 12 where a side goes on: the messages beside the anchor, and `floor` after them | 104 ms; 120 ms (load 35) |
| `statuses`; admitted | 2, reading | 5: the opening read, the reader and the indexing epoch, the count and the page in one statement and `floor` after it, the last step; 7 (the costs first, then the jobs, `floor` after each) | 40 ms; 58 ms |
| `claim`, `claimInLane`: a poll that finds no job | 1, reading; **no block** | 4: the opening read, the users and their targets (two keys for one owner), the claim's statement over the queue's index and the engine's `floor` after it | 166 ms (load 56) |
| `claim`: a job taken | 1 reading, 1 writing | 13: the poll's 4, the rows of the selected jobs and of their sources, the claimed revision's row; then the unit: its opening read, the same 4 reads at its own head, the block of 4 rows (the job under its three keys and its row of the queue), its read-back | 387 ms (load 56) |
| `claim`: an older revision's job ended superseded first | 1 reading, 2 writing | 21: 5; a unit of 8 (one statement more for the windows' rows of a job that kept a part); the take's unit of 8 (with the revision's row, which the read did not know to fetch) | 394 ms (load 56) |
| `renew`, `progress`, `defer`, `fail`, `holdTransient`, `holdProvider` | 1, writing | 4: the opening read, the claim's authority (the job, the source, the user, the target) in one statement, the block of 4 rows, its read-back; 2 where the claim is no longer current | 87 ms (`renew`) (load 56) |
| `authorizeModelDispatch`; `windowWork` or `checkpoint` on a miss | 1, reading | 2: the opening read, the authority with the rows at the key's coordinates | 42 ms (load 56) |
| `checkpoint`, `windowWork`: the run's own work read | 1, reading | 4: the 2, the value from its stage and the engine's `floor` after that staged read (5 through a reference: the checkpoint it names) | 55 ms (load 56) |
| `reserveAnnotation`, `rejectAnnotation`, `discardPartial` | 1, writing | 4: the authority with the window's ledger and its row of kept parts in one statement; the block of 1 row | 78 ms (load 56) |
| `checkpoint` (write); `acceptAnnotation` | 1, writing | 7: the engine's `clock` and the staged `INSERT` of the value, then 5 (the engine's row where the unit records the value's stage); the block is the checkpoint and its content hash's row, and with an acceptance the ledger's row | 138 ms; 118 ms (load 56) |
| `checkpoint` (write) of an embedding part, 16 pieces of 1 024 dimensions (190 KiB of text) | 1, writing | 7 | 137 ms (load 56) |
| `continueAnnotation` | 1, writing | 7; the block is the ledger's row and the window's row, and with a job's first kept parts the job's 4 rows | 104 ms (load 56) |
| `loadPartial`, a partial found | 1, reading | 4: the 2, the kept parts from their stage and `floor` | 49 ms (load 56) |
| `windowWork` that takes another run's work by reference | 1 reading, 1 writing | 10: 5 (the authority with the content hash's rows, the checkpoint the newest names, its value and `floor`); a unit of 5 that decides again (the value is not read twice) and puts the reference | 116 ms (load 56) |
| `windowDecision`: a window no run has decided; the run's own decision; another run's decision taken by reference | as `windowWork` | 2; 4 (5 through a reference); 10 with one block of one row version: `windowWork`'s statements in every answer while the registry fits one page (fewer than 1,000 profiles): its first page is a range of the statement that reads the authority. A larger registry costs one statement more for each further page, a full last page the probe of the empty next one, in the read and again in the unit: 3 and 12 beside 1,000 or 1,500 profiles | 29 ms; 44 ms; 99 ms (load 18) |
| `discardCheckpoints`, a window's two embedding parts | 1 reading, 1 writing | 10: 2 and each part's value with `floor` after it, held to its hash outside the writers' queue; a unit of 4 | 133 ms (load 56) |
| `CollectorProgressStore.update`: a collector the owner did not have; a newer report; a repeat or an older report | 1, writing | 6: the opening read, the user's row and the collector's in one statement, the owner's count and `floor` after it, the block of 1 row, its read-back; 4 for a collector the owner has; 2 and no block for a report that is not newer | 95 ms; 47 ms; 28 ms (load 31) |
| `CollectorProgressStore.status` | 1, reading | 2: the opening read, the range of the owner's collectors | 34 ms (load 54) |
| `ActivityIndex.jobs`, `summary`: an owner of 5 jobs | 1, reading | 9: the opening read, the viewer and its target, the row of the target's profile, its collectors, a page of its heads and a page of its jobs, each followed by `floor`, the revisions' rows by key | 98 ms (load 32) |
| `ActivityIndex.claimOrderSummary`, `claimOrderJobs` | 1, reading | 15: those 9, the targets and the users, a page of the queue's index and `floor` after it, the rows of the other owners' unfinished jobs and of their sources | 152 ms (load 31) |
| `ExpressionHintStore.read`: the archive's values of a field; the job list's or the collectors'; no field | 1, reading | 5: the opening read, the reader's row, a page of its heads and `floor` after it, their revisions' rows by key; 8, an Activity read's; 2 without a field | 42 ms; 74 ms; 13 ms (load 32) |
| a window with one embedding part, annotation continuations off (`windowDecision`, `reserveAnnotation`, `checkpoint`; `windowWork`, `authorizeModelDispatch`, `checkpoint`; `progress`) | 3 reading, 4 writing | 28: 3 × 2, 2 × 4, and for each of the 2 values the clock, its staged `INSERT` and a unit of 5; 10 row versions. The design's 4.1 expected 1 + 2E reads and 3 + E units for E embedding parts: so built | |
| `publishedContent`: nothing published; a generation of the claim's revision; a generation of an earlier revision | 1, reading | 2: the opening read, the authority with the row of the claim's profile; 3 with the generation's key; 5 with one statement for the extents of the two revisions and `floor` after it; one more, the key of the generation's profile, where that is another profile than the claim's. Bounds for a registry of any size. What a job's run gains, once | 27 ms (load 18); 48 ms (load 32) |
| `publicationParent`: nothing published; a published root without a cut; a parent | 1, reading | 2: the opening read, the source's key; 3 with the generation's key; 5 with one statement for the extents of the two revisions and `floor` after it | 25 ms; 28 ms (load 27) |
| `publishProblems`, a root of one part in each phase (3 passages, 12 pieces) | 4, writing | 28: the start's unit of 4 (the authority, the job's staged generations and the security epoch in one statement; a block of 1 row); the engine's `clock` and 3 staged `INSERT`s (passages, spans, Context spans) and the record's unit of 5 (the engine's row where the unit records the part's stages; a block of 5 rows: three recorded parts, the generation's row, the staged generation); the `clock` and 2 staged `INSERT`s (pieces, vectors) and a unit of 6 (one statement more: the staged generation's counts of the tags the part changes; 6 rows: the part, the staged generation and a change of the count of each of the pieces' four tags); the switch's unit of 6 (the runs of pieces the generation holds, by a statement of the storage's, and `floor` after it), a block of 14 rows and two for each tag of the generation's pieces, 22 here (four segments, the version, the generation, the source, the staged generation deleted, the job under its four keys; the scope row and the tags' row of the search; each tag's count of the lineage put and its staged change deleted) | 406 ms at the median of 12 runs, p90 439 ms; its units 53, 66, 80 and 102 ms (load 70; before the search's rows, slice A3: 25 statements, a switch's block of 12 rows; 443 ms and 76, 94, 64 and 58 ms at a load of 27) |
| a part of a publication | 1, writing | the engine's `clock`, once, and its staged `INSERT`s (3 of a part of the passages that has rows of each kind, 2 of a part of pieces), then a unit of 5 (the engine's row where the unit records the part's stages), 6 for a part of pieces that have tags (the staged generation's counts of the tags it changes, in one statement) and 8 for such a part of a version (before it the tags of the parent's pieces that its own replace, by a statement of the storage's, and `floor`); a part is at most 500 rows or 8 MiB by the port's measure (`PublicationRules`) | 64 to 94 ms the unit (load 27) |
| the switch of an incremental version | 1, writing | 10: the opening read, the authority with the staged generation, the generation's row and the staged changes of tag counts, the lineage's latest version (a range of one row), the open segments its ranges meet (one statement) and `floor` after it, the lineage's tag counts (a range), the runs of pieces the version holds (one statement) and `floor` after it, the block, its read-back; 26 rows for an append to a root (4 segments closed, their parts and its own ranges put; the scope row, the tags' row, the changed counts) | 199 ms (load 72; before the search's rows: 7 statements, 18 rows, 86 ms at a load of 25) |
| `publishProblems`, a root of 1 000 passages and 10 000 pieces of 1 024 dimensions | 41, writing | 356: 82 staged `INSERT`s, the engine's `clock` before those of each of the 38 parts that stage rows, 6 units of 5 (the parts of the passages that stage rows; the engine's row where a unit records its part's stages), 32 units of 6 (the parts of the pieces, each with the staged counts of its tags), 2 units of 4 (the start and the passages' last step, which stages nothing) and the switch's of 6; 7 parts of the passages, 32 of the pieces, which the 8 MiB cut at 322 pieces; no block above the switch's 30 rows (14 and two for each of the pieces' 8 tags) | 7.8 s, of which the units 3.3 s (passages 70 ms, pieces 79 ms at the median, the switch 95 ms) and the staged `INSERT`s 4.6 s (load 65 to 69; before the search's rows: 322 statements, no block above 12 rows, 7.3 s at a load of 27 to 36) |
| `retire`, the maintenance's `retire`: nothing to retire; a replaced lineage of one part | 1, reading; and 1, writing, for each 500 recorded parts | 3: the opening read, the live entries' page and `floor`; 9 with a unit of 6 (the entry, source and a range of tag counts in one statement; the parts that name vectors and `floor`; the block and its read-back). A unit removes at most 500 names and counts together | |
| `sweepStaged`: nothing staged; one staged generation whose job ended | 2, reading; and 2, writing | 6: the live staged generations' page, then the live entries' page; 16: the staged generations and their jobs (4), the unit that rechecks the staging, job, source and security epoch and deletes the staging (4), the live entries' page (3), and the unit that deletes recorded parts and staged changes of tag counts (5) | |
| `SearchIndex.search`, in each of its three modes: a page with hits; no hit | 2, reading | 9: the opening read; the reader's row and the indexing epoch in one statement (for a semantic or a hybrid search also the reader's target and one row of its sources); the statement that ranks, counts and cuts the page (the corpus from the scope rows and, of the staged tables, the runs they name) and `floor` after it; the rows of the page's sources in one statement (each hit's view, charged and refused before a row is fetched); the revisions' rows in one; the chunks of the page's hits by a statement of the storage's and `floor`; the last step's opening read. 5 without a hit: nothing is fetched. Four of the nine are the engine's own, which a change of its protocol moves: the opening read of each of the two units and `floor` after each of the two statements of the storage's; each of the three reads by key is one statement of the engine's for what the storage asks | 196 to 413 ms: the table below |
| `SearchIndex.search` under a scope | 2, reading | 11, and 7 without a hit: before the ranking, the scope's sessions by one statement of the storage's (the ids' keys under `ch.srcby`, the producers' prefixes under `ch.producer`; at most 1 001 rows) and `floor` | 159 to 281 ms: below |
| `SearchIndex.facets`; `SearchIndex.tags` | 2, reading | 5 each: the opening read, the reader's row and the indexing epoch, the one statement that counts or lists and `floor`, the last step's opening read; 7 under a scope. Where a refusal of the corpus as a whole comes before that of a malformed scope or filter, the corpus is asked first by a statement of the storage's ("facts of the corpus"): 4 statements, then the refusal | 78 to 83 ms; 64 to 66 ms: below |
| `ExpressionHintStore.read`, a tag field of the archive | 2, reading | the read of a field above and, after the reader's row and before the page of its heads, one statement of the storage's over the tags' rows (the published generations' tags by the fold of the prefix, bounded and ordered by the server) with `floor` after it; the read ends with the last step's opening read | |
| `pageChunks`, a page of the published generation; admitted | 2, reading | 8: the opening read, the source, the generation's key, then the extent of the view's revision and the chunks, each followed by `floor`, and the last step; 10 (the costs first, and `floor` after them) | 148 ms; 192 ms (load 27) |
| `passages`; `passageSpans` | 2, reading | 8 (the passages in the chunks' place); 10 (the passage by its id, then its spans, `floor` after each) | 165 ms; 164 ms (load 27) |
| `readSession` of the default view, a generation published | 2, reading | 7: the opening read, the source, the generation's key, the revision's key, the chunks and `floor` after them, the last step | 116 ms (load 27) |

**Current ClickHouse claim costs.** A simple idle poll is still four statements with no block; a simple take is
13 with one four-version block, fetching just the winner and its source in each of the read and writer. The
supersession example above takes 22 statements (6 + 9 + 7): the preliminary read can prefetch the winner's
revision, the supersession unit pages repairs and the older job's kept window keys, and the take reuses the
revision if it still matches. Exhaustion of one head with no take costs 13 statements and one four-version block.
An idle poll that repairs nothing is different from a call that returns no claim but commits repairs.

`ClickHouseJobCostsTest` measures a one-owner claim at 892 and 8,920 queued heads, all held for idle and exactly
one due for take. Heads were split equally between asked and unasked owners, then concentrated all but one in
the asked owner; planting and the oracle are not timed. Entries are base `2c6d0f628` → ordered selection, with
split / concentrated where values differ. Candidate rows sum server `read_rows` for candidate selection only
(one statement on idle, two on take); total rows include the other statements. Bytes are HTTP answer bodies.
Wall times are single observations (split / concentrated) at one-minute load 61.49–64.74 before and 85.54–96.43
after, not throughput estimates.

| Heads | Order, result | Statements | Candidate rows | Total rows | Answer bytes | Wall ms |
| ---: | --- | ---: | ---: | ---: | ---: | ---: |
| 892 | today, idle | 4 | 64,393 → 24,149 | 83,915 → 43,671 | 537 → 537 | 194 / 133 → 256 / 188 |
| 892 | today, take | 13 | 128,694 → 48,285 | 186,294 → 105,885 | 4,509 → 4,617 | 455 / 327 → 525 / 553 |
| 892 | waiting, idle | 4 | 96,769 → 24,194 | 112,905 → 40,330 | 537 → 537 | 152 / 131 → 189 / 181 |
| 892 | waiting, take | 13 | 193,628 → 48,413 | 266,273 → 121,058 | 4,509 → 4,617 | 449 / 425 → 619 / 491 |
| 8,920 | today, idle | 4 | 150,877 → 52,502 | 166,003 → 67,628 | 538 → 538 | 193 / 271 → 241 / 217 |
| 8,920 | today, take | 13 | 301,814 → 105,029 | 415,145 → 218,360 | 4,511 → 4,619 | 452 / 542 → 679 / 517 |
| 8,920 | waiting, idle | 4 | 226,495 → 52,547 | 239,711 → 65,763 | 538 → 538 | 206 / 240 → 214 / 191 |
| 8,920 | waiting, take | 13 | 453,110 → 105,124 | 586,238 → 238,252 | 4,511 → 4,619 | 539 / 520 → 738 / 542 |

At these sizes the selection examines roughly 2.2 times as many rows at 10 times the queue size, despite its
bounded answer. Prefixing the explicit `SrcBy` join to the asked owner saved **zero** candidate `read_rows`
relative to that same query with all `SrcBy` keys, in either population at either size. The measured key ranges
can narrow the explicit head relation, but not the global live-head guard or the UUID-keyed unfinished-job scan.
One scoped head join replacing the separate guard would require preserving live-source admission at every
snapshot (including marks before physical purge), and would eliminate a live-head traversal, not the queue scan.
A physical claim-order seek would require its own ordered entries and atomic maintenance by job writers, including
eligibility changes, ordered owner/source and waiting-step keys, predecessor blockers and purge; none is built here.

**The reads of the search index at two sizes of an owner** (`ClickHouseSearchCostsTest`, which pins the statements
of each read in a case of its own and prints these: an owner of 100 published sessions of 20 pieces each, 2 000
pieces, and then of 400, 8 000 pieces; a piece of twelve words of a vocabulary of 300, two tags of 50 and a vector of
1 024 dimensions; a page of 20 hits; five reads each, the median; one run on the suites' owned server, at a 1-minute
load of 42 to 44). "Rows" are what the server says it read for a statement (`read_rows`): at these sizes a table is
one granule or a few, so a statement reads every row of each table it names, whatever its scope or filter leaves of
them; what a larger owner's statement reads is not shown here. "In all" is of the read's statements together, the
engine's own among them, with the bytes of their answers.

| Read | Statements | At 2 000 pieces: the statement that ranks or counts; in all; the read | At 8 000 pieces |
|---|---|---|---|
| `search`, lexical, two words | 9 | 4 648 rows in 95 ms; 11 004 rows, 2 978 bytes; 259 ms | 18 671 rows in 100 ms; 46 177 rows, 17 481 bytes; 238 ms |
| `search`, lexical, the empty text (every session is a hit) | 9 | 4 768 rows in 71 ms; 11 119 rows, 42 311 bytes; 204 ms | 18 691 rows in 80 ms; 45 194 rows, 42 313 bytes; 196 ms |
| `search`, lexical, one word, a tag and a project | 9 | 5 451 rows in 97 ms; 11 807 rows, 5 044 bytes; 203 ms | 22 417 rows in 99 ms; 49 923 rows, 36 131 bytes; 201 ms |
| `search`, lexical, two words, under a scope of 10 sessions | 7 (the read measured found no hit; 11 with one) | the scope 820 rows in 19 ms, then 2 729 rows in 85 ms; 5 527 rows, 1 137 bytes; 159 ms | the scope 3 228 rows in 15 ms, then 11 212 rows in 86 ms; 24 284 rows, 1 139 bytes; 171 ms |
| `search`, semantic | 9 | 4 729 rows in 102 ms; 11 888 rows, 42 998 bytes; 229 ms | 19 212 rows in 144 ms; 46 879 rows, 42 989 bytes; 269 ms |
| `search`, semantic, under a scope of 10 sessions | 11 | the scope 1 623 rows in 29 ms, then 4 710 rows in 108 ms; 13 493 rows, 22 599 bytes; 269 ms | the scope 6 454 rows in 27 ms, then 19 133 rows in 121 ms; 53 255 rows, 22 613 bytes; 281 ms |
| `search`, hybrid, two words | 9 | 10 672 rows in 261 ms; 17 851 rows, 43 000 bytes; 413 ms | 43 195 rows in 270 ms; 70 862 rows, 43 042 bytes; 385 ms |
| `facets`, a project | 5 | 1 626 rows in 45 ms; 3 603 rows, 1 232 bytes; 83 ms | 6 457 rows in 45 ms; 16 300 rows, 1 289 bytes; 78 ms |
| `tags`, a page | 5 | 1 624 rows in 30 ms; 3 601 rows, 672 bytes; 64 ms | 6 455 rows in 32 ms; 16 298 rows, 685 bytes; 66 ms |

**What the rows of the search cost a writer** (the rows of the first table; `ClickHouseIngestTest` and
`ClickHousePublicationCostsTest` pin them). The ingest of a source's first revision puts one row more, the source
under its producer's session id (`ch.producer`: a block of 11 rows, now 12), and no statement more. The record of a
part of pieces reads the staged counts of the tags it changes and puts a row version for each (a unit of 5
statements, now 6, and one more for each 256 tags beyond the first 256); for a version it first reads the tags of
the parent's pieces at its ordinals by a statement of the storage's (8). A root's switch computes the runs of pieces
its generation holds by a statement of the storage's (a unit of 4 statements, now 6) and puts the scope row, the
tags' row and, for each tag of the generation, its count of the lineage and the deletion of its staged change (12
row versions, now 14 and two a tag). A version's switch also reads its lineage's counts, a range (7 statements, now
10; 18 rows for the append to a root that the suite measures, now 26: the scope row, the tags' row and the counts
that changed). So a root of 3 passages and 12 pieces is 28 statements
where it was 25, and one of 10 000 pieces 356 where it was 322. A retirement's unit is 7 statements as before (the
source's row and a range of the replaced lineage's counts are one statement) and a sweep 14.

**For the owner's questions on what a read scans** (the design's Q-C6 to Q-C8, which are not asked yet: these are
the figures to ask them with, of the two sizes above and of no larger one; nothing is decided here).

| Question | What is built | At 2 000 pieces | At 8 000 pieces | What the figures do not show |
|---|---|---|---|---|
| Q-C6, the semantic leg at Chronicle's size | The design's (a): the exact scan, the cosine distance of every vector of the corpus's runs in the statement that ranks; no vector index and no bound on a scope's vectors | the statement 102 ms (4 729 rows read), the read 229 ms; under a scope of 10 sessions 108 ms and 269 ms; a hybrid search 261 ms and 413 ms | 144 ms (19 212 rows), 269 ms; under the scope 121 ms and 281 ms; hybrid 270 ms and 385 ms | An owner beyond 8 000 pieces (by these two sizes 7 ms for each 1 000 pieces more: some 0.45 s at 50 000 if that held, which the design's estimate is too); a reader whose groups reach other owners (A5); real vectors; what a scope spares, since at these sizes a statement under a scope reads the whole table as one without it does |
| Q-C7, a source's owner | Nothing changes an owner. This slice adds three rows that are keyed under the owner, beside the staged pieces and vectors the design names: the scope row, the tags' row and the row under the producer's session id (`ch.pub`, `ch.pubtag`, `ch.producer`) | no figure: not a scan | | What a change of owner would cost: those three rows written again and the source's pieces and vectors staged again |
| Q-C8, the literal search at an archive's size | Not this slice's: the archive's text operands are the archive index's (A4b-2) and Find's scan is slice A4a's ("What Find and the context answer" below). What is built here is the lexical leg by words, which asks the text index of the stored words and scans no text | the statement 95 ms for two words (4 648 rows read), 71 ms for the empty text; the read 259 ms and 204 ms | 100 ms (18 671 rows), 80 ms; 238 ms and 196 ms | Anything of a literal's scan; how the text index prunes at a size where the pieces are many granules |

**What Find and the context answer** (`ClickHouseFindTest`: the bytes of the answers, and the server's own count
of what a statement read, `read_bytes` of its summary). In a session of 300 messages of 1.1 KiB a page of Find is
answered in 1,115 bytes by its eight statements, a context of 2048 bytes a side in 5.5 KiB by its twelve (the
excerpts 4,349; the engine's `floor` answers 11 bytes each time). With a message of 1.2 MiB in the session Find's
statement answers 96 bytes, where the server counts 1,234,872 read; the context of 64 bytes a side in that message
is answered in 1,057 bytes by ten statements, three of which read the message (3.7 MiB counted). An envelope of
3 MiB changes no answer by a byte and adds no statement; the server counts its bytes read with every statement of
the read, the engine's and the storage's (`floor` apart, which reads the floor's row alone), the store of a case
being one granule of `control`. Neither read adds anything to an ingest's or a claim's unit: both
read rows that an ingest writes already (`ch_messages` with its `fold`).

**Measured Find (H10a.2).** This supersedes the older extrapolation below of a 2.5–10 GiB cutoff and an
8 GiB scan time. There is no measured text-size cutoff. Find answers exactly from one admitted revision or
refuses the whole read: `read-budget` for a caller's byte excess or the 64 KiB locator ceiling (lookahead
included), and `deadline` when a statement expires. In the scale fixture a two-hit page with a lookahead and
a published head needed 195 charged bytes; 194 returned `read-budget` without sending the ID statement. The extent,
match and ID statements keep the existing 5 s bound. The engine's opening, key and floor reads and the
indexed-view release check still use the engine's bounds; 5 s is not a whole-call deadline.

The owned fixture reached **24,000 live heads** (23,699 under one owner), **2,778,304 messages** and
**9,820,325,026 UTF-8 text bytes**, with the same three-segment, 54,416-message, 150,657,426-byte target at
each checkpoint. It used the real content stager and grouped naming writes, a normal ingest cross-check and a
real publication of the target without pieces. Other publications, pieces/vectors, raw payloads and provenance,
and job history were not populated at archive scale. The serial loader reached 14,368 heads and 1,685,770
messages/5,941,460,148 text bytes in about 40 minutes; four staging workers reached all 24,000 in 28 minutes
13 seconds (21.9 GB on disk at that checkpoint). The largest session answered exactly on source and published
pins: no hit, final hit, short/dense and sparse first and continuation pages. At 24,000 heads the calls took
144–260 ms (host one-minute load 77–79); match statements took 42–153 ms, ID statements 21–33 ms.

For the same four-hit published page spanning the target, cells are **reported `read_rows` / reported
`read_bytes` in decimal MB / response bytes / transport ms**. The first two figures come from ClickHouse's
HTTP summary. `read_bytes` is neither the volume of text searched nor the bytes read from disk. The two
loaders used the same product read; part placement and merges differ. The first call after each planting
step and its immediate repeat were observed without flushing caches.

| Statement | 12,000 serial | 14,368 serial | 12,000 four workers | 24,000 four workers |
| --- | ---: | ---: | ---: | ---: |
| Open | 15,375 / 0.94 / 35 / 11 | 5,296 / 0.25 / 35 / 7 | 15,375 / 0.84 / 35 / 10 | 13,895 / 0.71 / 35 / 8 |
| Source / authority | 21,419 / 2.07 / 741 / 29 | 19,477 / 1.96 / 741 / 28 | 23,451 / 3.76 / 742 / 26 | 23,327 / 3.76 / 742 / 37 |
| Generation key | 16,385 / 0.11 / 588 / 16 | 16,385 / 0.11 / 588 / 12 | 16,385 / 0.11 / 588 / 12 | 16,385 / 0.11 / 588 / 14 |
| Extent | 8,193 / 2.41 / 81 / 16 | 8,193 / 3.98 / 81 / 16 | 8,193 / 3.37 / 81 / 13 | 8,193 / 3.39 / 81 / 15 |
| Match | 71,244 / 6.44 / 108 / 68 | 71,244 / 2.28 / 108 / 61 | 70,705 / 3.54 / 108 / 64 | 70,708 / 3.47 / 108 / 77 |
| IDs | 29,813 / 6.10 / 152 / 29 | 29,813 / 1.94 / 152 / 18 | 29,276 / 3.24 / 152 / 22 | 70,708 / 3.33 / 152 / 22 |
| Floor, three checks | 3 / <0.001 / 33 / 44 | 3 / <0.001 / 33 / 21 | 3 / <0.001 / 33 / 30 | 3 / <0.001 / 33 / 27 |
| Final epoch opening | 15,375 / 0.94 / 35 / 10 | 5,296 / 0.25 / 35 / 7 | 15,375 / 0.84 / 35 / 7 | 13,895 / 0.71 / 35 / 10 |
| Whole call, ms (host load) | 232 (36.79) | 178 (34.37) | 194 (56.97) | 219 (76.98) |

At full scale the source-pin no-hit search starts from the first ordinal and searches all 54,416 target folds:
about 150.66 MB of message text in this fixture. On the repeat, the match statement reported `read_rows` of
63,770 and `read_bytes` of 3.24 MB; no ID statement was sent. The first short/dense page reported 65,573
`read_rows` and 25.08 MB of `read_bytes` for matching and returned 100 locators. The wide page's reported
match `read_rows` barely changed when adding 1.36 million messages from 12,000 to 24,000 heads. The ID
statement's `read_rows` grew by 41,432 but already counted 70,708 at the 14,368-head checkpoint of that
same run. Part/granule effects are not a linear archive-size slope.

The cost is not the size of the reply. A charged
sparse page may read granules in the gap between its first and last hit. In a separate settled-parts native
fixture, adding 96 heads (all of one other owner) and 49,152 matching messages changed neither a two-locator
page nor its one-locator continuation. Per added head, opening gained 12.13 `read_rows` and 498 `read_bytes`;
the other metadata statements gained 6.06 and 1,780–2,169, respectively. Match and IDs each gained 0.012
`read_rows` and 4.24 `read_bytes` per added message, including the segment subquery. Advancing the cursor
reduced `read_rows` by about one for matching and two-thirds for IDs per skipped position; the last segment's
granule still cost work.

A numeric `ordinal IN` did not reduce the ID statement's `read_rows` of 49,286/49,868 at the two archive
sizes. A pinned `(namespace, source, stage, ordinal)` tuple set reduced those to 32,902/33,484 for the
two-locator page, but raised `read_bytes` from 1.09/1.30 MB to 1.81/2.01 MB. Neither counter changed on the
one-locator continuation (`read_rows` of 16,518/17,100). Replies were identical. Neither candidate was kept. There is no new Find index,
layout, runtime protocol, or readable-owner ceiling.

To reproduce, use a short temp parent for the owned ClickHouse runner's Unix socket and keep the fork's
temp files inside the private directory the runner creates. Run `ClickHouseFindMeasurement` with the desired
checkpoints (`--serial` uses one staging worker):

```bash
TMPDIR=/tmp nix develop .#chronicle --command python3 nix/tests/with-owned-clickhouse.py bash -c '
  opt="-Djava.io.tmpdir=$PONYGIRLS_OWNED_CLICKHOUSE_ROOT"
  exec bash scripts/backend-sbt.sh "set chronicleServer / Test / javaOptions += \"$opt\"" "$@"
' -- 'chronicleServer/Test/runMain chronicle.storage.clickhouse.ClickHouseFindMeasurement 202 12000 14368 24000'
```

**Measured Activity and hint reads (H10a.1).** This section supersedes the descriptions of the A4a/A4b-1
implementation and the older `ActivityMeasurement` timings below. No row writer, layout, literal Find or
serving selector changed. Ordinary and claim-order pages do exact selection in one snapshot: count before
seeking, use stable typed positions (NULL last, job UUID or collector id ascending on ties), and fetch only
the selected jobs' bodies in that snapshot. The report-to-head join assigns the longest literal collector
prefix. The queue projects older-revision blockers and exact prefix ranks over all eligible candidates
before the viewer's page is cut; no other owner's identity travels in the answer. The queue count and the
collector summary likewise aggregate on the server. The indexing epoch is checked before an indexed
answer leaves the store. A later page takes a new snapshot, just as on PostgreSQL; an unchanged snapshot
and observation instant have stable ties. Title cursors verify the original revision's sort-key anchor.

The account/target/preference directory for claim order and the reports directory of a read that uses
reports are preflighted as numeric row and byte counts in that same snapshot. The inclusive cap is
6,144 rows and 4 MiB (or less on an engine with a smaller `StorageLimits.rowBytes`), measured as stored UTF-8
rows with the engine's row overhead. A claim-order list charges the directories together. A directory over
either cap gives `DomainError("read-budget", …)` before any directory bodies are returned or the page is
selected (REST 400, no Retry-After); no partial ranks or collector assignment. Inferred collectors from
heads are archive data, not part of this cap. Archive sharing is a relation over all group memberships
and enabled owners, not a bounded list of readable owners.

Hints use distinct `(whole-value fold, value)` ordering and a size-omission marker, even when a late value
is oversized. The server sends only fitting values (at most the request’s 20 available positions per projection and one
lookahead) and omission evidence, never revision envelopes. Published tags still come from the authorized
legacy `ch.pubtag` generation, with the stale-format check and final indexing-epoch fence; only tag hints
use that fence. The tag and head projections merge their first fitting values without dropping a later
value that could precede them. A monotonic five-second cooperative budget starts at entry; each hint-owned
statement gets the lesser of its configured allowance and the remaining whole milliseconds. Expiry at a
checkpoint or in one of those statements is `StorageFailureClass.DeadlineExceeded` (as with PostgreSQL's statement timeout, REST 500 `unavailable`).
The engine's opening, verification, point/range and floor/final-epoch reads still use the engine's own
bounds and can overrun a checkpoint; this is not HTTP cancellation or a hard wall-clock cap. No hint
supersedes a concurrent hint, and no detached reader was added. Activity retains the existing 20-second
statement and 60-second snapshot limits; it does not have a new whole-call timeout.

`ActivityReadBoundsMeasurement` on a suite-owned server (base `2c6d0f628`, then the H10a.1 selection),
one observation per cell on each tree. The fixture uses the store's row writers: 24,000 heads (23,900 of
one user), 30,114 viewer jobs with varied history and unfinished work, 151 collector names, 4,800
published scopes with variable tag fan-out, and a growing synthetic directory. **No pieces were built**;
these reads don't read pieces. Pages request 50 rows. A cell is **statements; examined rows / bytes;
returned JSON rows / bytes; ms @ one-minute load**. Engine overhead and reads of physical granules and
versions count, not just matching logical rows.

| Read | Before | H10a.1 |
|---|---|---|
| jobs first | 230; 7,745,976 / 2,445,532,658; 54,237 / 60,967,347; 21,030 @ 85.86 | 10; 436,857 / 140,590,185; 60 / 116,298; 1,715 @ 81.98 |
| jobs middle | 230; 5,811,451 / 2,348,766,520; 54,237 / 60,967,347; 15,101 @ 96.07 | 10; 408,618 / 127,458,499; 60 / 116,300; 948 @ 82.86 |
| jobs last | 230; 5,811,451 / 2,348,766,520; 54,237 / 60,967,347; 14,011 @ 84.43 | 10; 408,636 / 128,019,241; 60 / 45,659; 632 @ 82.86 |
| claim jobs first | 237; 5,996,224 / 2,388,042,627; 70,242 / 62,094,547; 24,131 @ 93.73 | 10; 589,429 / 180,599,927; 60 / 116,466; 1,377 @ 81.98 |
| claim jobs middle | 237; 5,960,960 / 2,386,567,374; 70,242 / 62,094,547; 20,666 @ 88.10 | 10; 573,476 / 167,822,418; 60 / 116,462; 1,178 @ 82.86 |
| claim jobs last | 237; 5,960,960 / 2,386,567,374; 70,242 / 62,094,547; 21,476 @ 77.26 | 10; 562,330 / 167,730,030; 60 / 45,821; 991 @ 82.86 |
| summary first | 230; 5,811,451 / 2,348,834,187; 54,237 / 60,967,347; 30,196 @ 76.42 | 9; 300,582 / 99,860,826; 59 / 19,420; 987 @ 82.86 |
| summary middle | 230; 5,811,451 / 2,348,766,520; 54,237 / 60,967,347; 30,247 @ 98.01 | 9; 292,390 / 99,777,234; 59 / 19,432; 582 @ 82.87 |
| summary last | 230; 5,811,451 / 2,348,766,520; 54,237 / 60,967,347; 25,638 @ 98.99 | 9; 292,390 / 99,835,037; 59 / 19,420; 578 @ 82.87 |
| claim summary initial directory | 237; 5,960,960 / 2,386,567,374; 70,242 / 62,094,547; 24,079 @ 92.70 | 8; 260,909 / 45,160,482; 8 / 1,362; 624 @ 82.87 |
| claim summary with 64 additional accounts and targets | 237; 7,926,133 / 2,484,797,217; 70,242 / 62,116,588; 23,019 @ 91.19 | 8; 277,166 / 46,209,529; 8 / 1,365; 686 @ 82.87 |
| claim summary with 512 additional accounts and targets | 237; 7,930,261 / 2,485,002,616; 70,242 / 62,272,799; 26,255 @ 93.95 | 8; 283,988 / 46,896,545; 8 / 1,369; 682 @ 82.87 |
| claim summary with 2048 additional accounts and targets | 241; 8,421,053 / 2,571,033,486; 72,344 / 62,895,034; 52,407 @ 92.86 | 8; 323,939 / 53,983,705; 8 / 1,370; 740 @ 81.12 |
| archive fixed | 2; 32,625 / 891,339; 2 / 291; 33 @ 100.71 | 2; 21,083 / 627,068; 2 / 292; 59 @ 81.12 |
| archive project common | 102; 2,398,948 / 589,598,514; 23,999 / 29,033,318; 7,108 @ 100.71 | 4; 173,050 / 54,043,661; 24 / 1,036; 356 @ 81.12 |
| archive project absent | 102; 887,391 / 513,490,637; 23,999 / 29,033,318; 6,753 @ 97.88 | 4; 140,563 / 52,566,672; 3 / 388; 281 @ 81.12 |
| archive project last | 102; 887,391 / 513,490,637; 23,999 / 29,033,318; 6,343 @ 95.57 | 4; 140,563 / 52,566,672; 4 / 418; 271 @ 81.12 |
| archive oversized branch | 102; 887,391 / 513,490,637; 23,999 / 29,033,318; 6,494 @ 95.44 | 4; 140,563 / 52,566,672; 4 / 411; 265 @ 81.12 |
| archive generated tags | 105; 1,024,796 / 544,954,214; 24,002 / 29,033,733; 6,624 @ 92.69 | 7; 267,811 / 84,276,711; 27 / 1,690; 509 @ 81.12 |
| archive dates | — | 4; 140,563 / 52,566,672; 4 / 431; 906 @ 79.75 |
| job hints | 228; 6,210,041 / 2,423,123,134; 54,235 / 60,966,821; 16,267 @ 95.92 | 7; 316,810 / 117,988,152; 7 / 1,302; 509 @ 79.75 |
| job hints last | 228; 6,195,048 / 2,422,533,511; 54,235 / 60,966,821; 15,639 @ 92.64 | 7; 300,426 / 117,550,543; 7 / 1,290; 512 @ 79.75 |
| job date hints | — | 7; 300,426 / 117,642,127; 7 / 1,303; 1,686 @ 79.75 |
| collector hints | 228; 6,195,048 / 2,422,533,511; 54,235 / 60,966,821; 15,786 @ 90.25 | 7; 156,950 / 61,733,357; 27 / 2,157; 437 @ 79.75 |
| collector report times | 228; 6,195,048 / 2,422,533,511; 54,235 / 60,966,821; 15,515 @ 92.11 | 5; 32,923 / 10,124,527; 5 / 1,249; 83 @ 79.75 |

The generated-tag statement alone examined 122,042 rows / 31,468,764 bytes, returned 22 rows / 1,256 bytes,
and took 141 ms at load 81.12. At 12,000 heads (same shape) the middle ordinary and claim lists examined
261,537 and 403,242 rows, versus 408,618 and 573,476 at 24,000. Counts and ranks are not estimates, and no
cap shortens an archive scan. An engine statement or snapshot refusal remains whole; no greater size or
worst-case server-memory frontier was established by these timings.

**Claim-order purge guard — archive-size limit.** Each evaluation of `LiveSources`'s `JobQ` purge guard
passes over the archive's live heads, including other owners' completed sessions, not just unfinished
candidates. The query refers to the guard more than once, and joins the queue to source heads separately.
Examined work therefore grows with the archive's live heads even when the unfinished queue is fixed.
The owned-server isolation case kept one unfinished job, its viewer and the directory fixed, then added
12,000 and 24,000 unrelated live heads with completed jobs and no queue entries. Both complete answers
stayed equal. Projection statements only (one each; rows / read bytes / ms):

| Added live heads | Claim summary | Claim page |
|---|---|---|
| 0 | 206 / 37,209 / 210 | 373 / 72,670 / 273 |
| 12,000 | 136,213 / 31,623,067 / 288 | 130,985 / 32,440,685 / 361 |
| 24,000 | 155,313 / 37,295,437 / 355 | 253,617 / 49,671,036 / 425 |

Relative to zero added heads those are 6.46–11.33 examined rows and 6.04–6.50 µs per head for the
summary, 10.55–10.88 rows and 6.33–7.33 µs per head for the page (load 50.97 when the probe ended).
Physical granules account for variation; these are observations, not timing guarantees. There is no
new live-head admission ceiling or layout change. A narrower purge guard belongs to a separate unit.

The claim summary served a directory of 6,142 rows / 4,003,329 bytes, and then one at the 6,144-row cap /
4,004,634 bytes (650 ms, load 81.12); 6,146 actual rows refused `read-budget` after 5 statements, 89,852
examined rows / 7,802,900 bytes in 117 ms at that load. The native threshold case independently crosses
the data-byte limit by one byte and verifies that the page selection never runs on refusal.

**Exact JobQ live-source preflight.** Claims census the unfinished index for their eligible owner/profile
pairs; claim-order Activity and start/reseed census the whole unfinished index. They price a distinct raw
owner/source census before any queue count, seek, selection or repair. Both the census and exact `SrcBy`
probes read the same snapshot, including the writer's overlay. Counts, ranks and claim rules use only the
resulting live keys and their head revisions; a claim writer prepares them again at its own head. Purged
keys may cost a probe but cannot count, block, win or be repaired. The guard does not follow erasure progress.

The census accepts at most 10,000 distinct raw keys; wider identities can hit its answer or request envelope
sooner. A statement may examine up to 65,536 rows and 32 MiB with a 64 MiB memory guard; these are physical
read guards, not counts of live sources. The guard bounds each census/probe answer to 4 MiB (or the
engine's smaller answer limit) and accepts at most 640 KiB of URL-encoded live proofs. After the census
there is one probe per group of up to 128 full keys (at most 79), or a refusal if a group does not fit
its request or answer budget. Each successful native read has its own engine floor check.
Exceeding the preflight envelope refuses `read-budget` whole. An engine error or expired snapshot does not
answer an empty queue. Physical granules and retained versions still cost reads even for one exact key.

On an owned server, the 10,000-key single-owner claim took the last due job: census plus 79 probes on
both reader and writer, 5.950 s and 4.390 s to selection against the 60 s unit bound. The preflights
examined 2,588,197 rows / 257,090,691 bytes in total, at most 32,662 rows and 10,723,436 bytes per
statement. The complete call took 11.231 s (one-minute load 84.73 to 79.38; run launched at 65.33).
At 10,001 keys, one census examined 24,578 rows / 7,294,470 bytes and returned one refusal marker;
the call refused `read-budget` in 151 ms at load 79.38, before a probe, selection, repair or write.

With one unfinished job, adding 12,000 and then 24,000 completed heads for an unrelated owner left
both complete Activity answers unchanged. Each read still made one exact `SrcBy` probe for the same key;
no queue projection needed an archive-wide `SrcBy` table. Observed rows / bytes examined:

| Added live heads | Summary census + probe | Page census + probe | Summary projection | Page projection |
|---|---|---|---|---|
| 0 | 68 / 12,318 | 30 / 11,508 | 134 / 20,372 | 346 / 58,034 |
| 12,000 | 27,192 / 4,280,803 | 16,386 / 5,851,389 | 29,461 / 11,641,973 | 86,805 / 25,960,663 |
| 24,000 | 32,770 / 7,583,031 | 16,386 / 6,635,959 | 42,469 / 11,664,533 | 148,965 / 24,637,038 |

The sampled read latencies were 384–488 ms for the summary and 481–591 ms for the page (load
119.44–135.20 at the samples' ends). These are not timing guarantees or an archive-size bound: sparse
index granules and other projections, such as the page's revision lookup, still cost reads.

Neither this change nor the measurements make ClickHouse selectable. PostgreSQL stays in production; a
hardening review of the importers is required before any production transfer.

*Historical figures from before H10a.1 follow.*

**An Activity page by the jobs of its owner** (`ActivityMeasurement`, run by hand on the suites' owned server: an
owner whose sources have ten revisions each and a job for every one; one run each, with the host's 1-minute load).
Every read reads all of the owner's rows, so the statements, the bytes and the time grow with them:

| Jobs of the owner | Statements | Bytes answered | A page of the job list | `claimOrderSummary` | Load |
|---|---|---|---|---|---|
| 1,000 | 9 | 1.75 MB | 0.35 s | 0.40 s | 20 |
| 10,000 | 46 | 17.5 MB | 2.4 s | 2.8 s | 20 |
| 20,000 | 86 | 35.1 MB | 6.1 s | 7.7 s | 29 to 41 |
| 30,000 | 126 | 52.6 MB | 9.9 s | 13.3 s | 36 |
| 100,000 | 407 | 175 MB | 38 s | 97 s | 25 |

The table was measured before the engine checked the floor of collection in every read, and not again: on this
engine each page of rows is followed by the engine's `floor`, which is one statement more of a read for each of
its pages of rows (the read of an owner of 5 jobs, in the table of costs above, is 9 statements, two of them
`floor`). The counts are also of the read before one statement of the storage's own was added to it, so a read on
this tree is one statement more than the table's count, beside the engine's `floor`s.

A page passes the 5 seconds of an admitted read between 10,000 and 20,000 jobs of one owner. Nothing ends the read
there: `ActivityIndex` takes no budget and no statement of the read is long (its largest answer is 6.1 MB, a page of
10,000 jobs), so beyond 5 seconds the caller gets the answer, late, or its own timeout. **What ends a read is the
unit's duration.** A read is one reading unit; the engine ends the unit's snapshot 60 s after its opening read
(`UnitLimits.production`), a statement sent later fails `unit-too-long`, and the caller gets the storage failure
`DeadlineExceeded`. By the measured time (38 s of reading for the rows of 100,000 jobs at a load of 25) that is an
owner of about 150,000 jobs, at every read; fewer under load, and for the claim-order reads the store's whole
unfinished queue is read too. What a read evaluates in the process after its last statement has no bound, and the
claim-order reads grow faster than the rows (`claimOrderSummary` 97 s at 100,000 jobs): `MemoryActivityQueue` looks
through the whole queue for what holds up each of the viewer's jobs. A hint of a field of the job list or of the
collectors reads the same rows, at every keystroke. **The heap has no bound at all.** A read keeps every row it
read until it answers: the row of every revision that a job or a head of the owner is of, with its envelope
parsed. The 100,000 jobs measured here, with small envelopes, are 175 MB of answers a read; a revision's row is
bounded only at 11 MB (`StorageLimits.rowBytes`), so a few hundred revisions with envelopes of megabytes are
gigabytes, long before the unit's duration ends the read; and nothing ends an earlier hint's read when the next
keystroke starts another. That is the heap of the server's process, which every user of it shares. Statements
that filter, sort and page on the server, for an Activity page, for `claimOrderSummary` and for those hints, are
what removes the time and the rows; with them belong what one read may hold (a budget of bytes of rows, refused
beyond it) and what becomes of concurrent hint reads. They are a slice of their own, **A4c**, which has to be
merged before a configuration can select this store: until then Activity stops answering in time for an owner of
somewhere between 10,000 and 20,000 jobs, and fails for one of about 150,000.

**What one queue carries.** The units of a claimed job, one after another on one engine (`ClickHouseJobCostsTest`,
24 of each on the suites' owned server; the host's 1-minute load 54 to 63 during the medians and 59 to 104 during
the renewals of several workers; median, and the 90th percentile in brackets), on the engine that checks the floor
of collection in every read and records a stage floor: a poll that finds no job 73 ms (79); a claim that takes a
job 232 ms (261), of which its unit is 7 of the 13 statements; a renewal 59 ms (71); a progress report 53 ms (79);
a reservation 57 ms (70); an accepted annotation of one window, with its staged value, 92 ms (111); an accepted
embedding part 103 ms (128): an acceptance is 7 statements where it was 5, the engine's read of the clock before
the staged value and of its own row in the unit that records it. So one queue carried 4.3 claims, 9.7 to 10.9
acceptances or 16.9 renewals a second one after another, where the design measured 6 to 12 of its shapes of
these units (its 4.3: a renewal 83 ms, an accepted annotation 122 ms, a claim 161 ms, each row by a statement of
its own): the authority is one statement here. (On the engine before those checks the same run gave 61, 176, 36,
43, 43, 56 and 59 ms, at a load of 71 to 96.) Renewals from several workers at once, each of a claim of its own,
for 5 seconds: 13.2 a second from one worker, 15.4 from 4, 19.4 from 8, 19.8 from 16: the writers' queue runs them
one at a time, and more workers add nothing but what the one's own pauses left. An idle lane's poll is no unit of
that queue. These are times of a shared host under load; they show the order and no more.

**Publications in that queue** (`ClickHousePublicationCostsTest`, "how long publications take, and what one writers'
queue carries of them beside renewals". Every measured figure of this paragraph is of one run of that case with the rows of
the search index: the tree 56a0e7542 of slice A4b-1, on the storage engine of that slice's base 6081211b2, on the
suites' owned server, at a 1-minute load of 69 to 74. Each row of the table above states its own load.) A small root,
12 one after another: 406 ms at the median (439 at the 90th percentile), of which 301 ms are its four units in the
writers' queue (start 53, the passages' record 66, the pieces' 80, the switch 102) and the rest its five staged
`INSERT`s, which wait for no unit. So one queue carries some 3.3 such publications a second by its units alone, and
one worker makes 2.5 a second. Beside four workers that each renew a claim without a pause, the same publications
took 909 ms each: 1.0 publications and 10.4 renewals a second together, some 14 units a second in all. A job of the workload the design
assumes (its 4.2: 5 units of a publication a job, 0.2 to 0.8 jobs a second) is 1 to 4 units a second of publications.

**No unit of a publication is near a bound of the engine, but the switch of a generation of very many tags** (a
unit: 60 s, 1 048 448 rows, 256 MiB by the engine's measure, which is 512 bytes and its text for a row version; a
row 512 MiB as it travels). The start's block is the staged generation, the security epoch and, for each other staged generation
of the job, three rows; it reads at most 64 of them and fails beyond. A part's record is at most 5 rows (three recorded parts, the
generation's row and the staged generation) and, for a part of pieces, a row version for each tag whose count the
part changes: at most 16 tags a piece and 500 pieces a part, so 8 000 row versions of 630 to 890 bytes, 7 MB at
the most. Of the five only two grow: the generation's row holds the cut, and the
staged generation the windows before the parent's cut that it wrote again, each some 9 bytes for a window that the
open passage spans (a megabyte at 100 000 such windows, where a session's 2 000 000 messages are 31 250 windows of
64). A root's switch is 14 rows, the scope row and the tags' row of the search among them, and two row versions
for each distinct tag of its generation: the tag's count of the lineage put and its staged change deleted (the
largest generation above: 30 rows, with eight tags). The scope row holds the generation's runs of pieces, at most
16 384 (`StorageLimits.lineageSegments` again: a switch of more is refused `unit-too-large`, state
`published-runs`, before it puts the row). A version's switch is 10
rows, two for each tag whose count its parts changed, its own ranges (one for each window it wrote again that no other adjoins, and four more), and for each open
segment of its lineage that they meet the segment closed and at most two parts of it put again: bounded at 16 384
segments (`StorageLimits.lineageSegments`), so some 50 000 rows of about 700 bytes by the engine's measure beside
its own ranges, a sixth of a block's bytes and a twentieth of its rows; a switch that would meet more is refused
`unit-too-large` before it has put a row (`ClickHousePublicationCostsTest`, under a bound of 3). The staged rows of
a part are outside every unit: at most 500 rows or 8 MiB a part by the port's measure, which counts 24 bytes for
each number of a piece's vector.

**A generation's tags have no bound of this store's own** (the integrator's ruling 4 for slice A4b-1; nothing is
built for it). What bounds them before they reach the store: a passage has at most 16 tags, each of 1 to 64 scalar
values, so at most 256 bytes (`ProblemPassages.maximumTags` and `tagScalars`: the form a model's annotation is
held to, `ProblemPassages.scala:479-484`, and the publication's validation of each passage that closes,
`ProblemsPublication.scala:122-123`), and a revision's metadata at most 32 tags of 128 UTF-16 units
(`UploadValidation.metadata`). How many passages a generation has is bounded by nothing but its revision's size, so
neither is the number of its distinct tags. The first bound of the engine that they meet is the bytes of the block
of the switch: a tag of b bytes costs that block 1 274 + 3b bytes by the engine's measure (622 for its staged change
deleted, 620 + b for its count put, 2b + 32 for the tag and its fold in the tags' row), so a root's switch takes
some 206 000 distinct tags of 8 bytes and 131 000 of 256: a generation of 8 200 to 12 900 passages whose tags are
all different. The block's rows would take 524 000 tags, and the tags' row as it travels far more; the parts'
records stay small (above), and the reads of a search unfold the tags' row on the server and answer a page. A
switch beyond the bound fails with the engine's `unit-too-large` (Chronicle's class `UnitTooLarge`) where its block
is measured, before anything of it is sent: nothing of the switch exists, the parts stay recorded with their
changes of the counts, and made again it fails again; `SessionArchive`'s Scaladoc names "the generation's tags"
among what a store that bounds a unit has to keep within its bounds (`Core.scala:404-406`), and this store does
not yet. `ClickHouseSearchTest` holds the failure and what it leaves, with 320 tags and a writer whose block holds
300 000 bytes, and that the same rows are then published by a writer whose block holds them.

At snapshot ingest and upload open, `title`, `producer`, `project`, `gitRemote`, `gitBranch`,
`gitCommit`, `model` and `workdir` are each limited to 8,192 UTF-8 bytes before the NUL display projection.
A longer value is `invalid` and nothing is written. Existing revisions and their reads are unchanged.

Of the statements above, the opening read, the block, its read-back, the one statement of several reads, and a
key or a range read by itself are the engine's own: a change of the engine's protocol (a statement more in every
unit, for a collection floor) changes every list that `ClickHouseJobCostsTest` and
`ClickHousePublicationCostsTest` pin, and nothing else of the storage. A renewal writes 4 row versions
because a job's body is kept under three keys and the queue's row holds the lease's end; nothing is collected yet,
so the versions of a job's rows, and what a claim's statement reads of the queue's index, grow with every renewal
until the engine's collection runs (the design's section 3).

The first unit of an engine that may write registers its writer and, on a log that holds units, checks the
chain of headers (a statement for each 10 000). Startup reads the archive's projection and the shared account
state before committing their changes in one block; `ClickHouseStartTest` pins its round trips with and without
changes. Beyond 1 000 users a start reads a page more of users, logins and targets for each 1 000. The unit of an ingest reads its source's jobs with the source's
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

**Native raw files.** The whole ingest takes at most 128 MiB of UTF-8 raw files combined, including
an append's retained prefix. This ceiling binds only a deployment that raises `maxBodyBytes` above it
(default 8 MiB, maximum 512 MiB); `maxFileBytes`, HTTP encoding, and the per-row and block limits still apply.
Predictable excess is `UnitTooLarge` before any staged write. Raw payload in `ch_raw` is cut at UTF-8 scalar
boundaries into rows of at most 1 MiB, independently of JSONL records, and inserted in batches of at most 16 MiB
of encoded JSONEachRow. A row is measured with its columns, including JSON escaping; the row cap itself is
in UTF-8 bytes, not escaped bytes. `ch.rawspan` keeps one offset reference per intersected 64 KiB logical
bucket. With `F` nonempty deltas, `R` new raw bytes and `P` physical payload rows, the reference count is at most
`floor(R/64 KiB) + F + P`: small files contribute separately and each row cut inside a bucket adds a reference.
The preflight charges the actual references, control JSON row bounds and the head switch including the header,
revision and jobs known beforehand; the engine still judges the block at publication.

On an owned 26.10.4.207 server, a 128 MiB ingest took 5.0 s: 134,241,994 encoded payload bytes in nine statements
(at most 15,731,510 bytes each), and 2,048 offset versions measuring 1,427,456 bytes, in a 1,014,509-byte encoded
commit including the head switch. On a scaled engine a 128 KiB ingest fit a 15-version block exactly; one byte
more needed another reference and was refused, with no stages or control changes. Fetching 61 bytes late in a
40 MiB merged stage read one of three payload primary-key granules (10 rows / 10,486,870 bytes in the separate
payload measurement; 222 encoded answer bytes with the naming check). A window costs up to a granule of
payload for each granule its rows touch, whatever the window's size. At a 1 MiB row size the selected granule
here held 10 rows (about 10 MiB). The naming relation separately read 673 control rows / 148,157 bytes; the
bucket lookup read 673 rows / 148,894 bytes, answering 260 bytes. These are MergeTree scan costs, not the
number of bytes returned by byte-oriented SQL `substring`. With 67 real appends and scaled 16-row control
marks, the index seek selected one control granule versus five for the full offset history (17 rows / 5,118
bytes read, 257 bytes answered); the payload check above did not scale its granularity. Windows are at most
1 MiB and scale down with the wire bound, without lowering `maxRawReadBytes`. Missing offsets or a mismatch
between a revision's typed and bound extents fail `internal`, not by scanning payload. Raw ingest reads
bounded pages of unfinished jobs only after admission; a replay does not query job history. Logical purge
removes offsets before segment names; collection reclaims their old control versions and eligible unnamed payload.

**Native part uploads.** The writer's queue admits a whole ingest after any in-flight upload commit, then the ingest
stages outside the queue and checks again on publication. Admission reads the live attempt by owner and canonical source
key, even before a source exists. An ingest that actually switches the head also records any expired attempt it displaces.
Each accepted part names its native messages, raw, record keys and fragments in one private ordinal row, with its frontier
and renewed lease. The block is fenced by its predecessor snapshot and by the server's clock against the old lease. A part
refused at that lease check leaves the attempt unchanged. Lost replies are resolved by replay of the ordinal and digest,
or of the commit receipt, not by resending or replacing staged rows inside the adapter. Promotion transfers the existing
stage names to contiguous segments and raw offsets in the block of the revision, head, jobs and receipt. No partial content
is visible to readers. Purge aborts in the owner unit and records the canonical source key for cleanup, including private
attempts that predate the first revision's source id. This lookup survives revision erasure. Purge cleanup and upload sweep
detach private names without touching names held by another attempt or a committed prefix; physical collection respects
retained control versions and the stage floor. A terminal attempt keeps no resumable SHA state, which includes literal
raw bytes. Cleaned noncommitted attempts and their part receipts are forgotten after retention, along with each such
attempt's intent binding; a surviving attempt keeps its binding.

Part uploads do not use the whole-ingest raw ceiling. A part can stage at most 67,108,864 encoded bytes across 32,768 rows;
JSON escaping, structured data and framing count. It can ask about 4,096 distinct parent or message keys and leave up to
4,096 unresolved parents. An attempt can name at most 128 parts and 4,096 raw offset rows, including bucket duplication.
These are additional store bounds on units, not declaration limits. Excess is `UnitTooLarge`: `upload-part-stages`,
`upload-lookup`, `upload-parents`, `upload-parts` or `upload-offsets`, before staging. The part also checks individual
staged rows, answerable ordinal rows and its naming block (`staged-row`, `upload-part-row`, `upload-part-block`).
A wide declaration stays in one atomic attempt row. If a bounded point lookup cannot answer that row, the adapter
reads its typed columns and bounded byte slices at the same snapshot. A 24 KiB answer engine could admit, replay,
and clean a declaration with seven 4,096-byte display fields; the independently bounded revision still refused promotion.
The promotion's revision, answer and versions can refuse `upload-revision-row`, `upload-promotion-answer` or
`upload-promotion` respectively. The engine is the final authority on its 1,048,448-version and 268,402,943-byte measured
block, 60 s unit, 20 s server / 25 s client statement and 64 MiB answer limits. An oversized promotion or sweep sends no
block (`unit-too-large`), leaving the old head and private names; a read or unit that exceeds its deadline fails whole.

On an owned server, the exact encoded byte boundary was a 67,096,572-byte raw record: 65 staged rows in six inserts,
67,108,864 staged bytes, five control versions (4,472 encoded bytes), 2,568 ms end to end. The row boundary staged 32,768
rows in 791 ms (7,623,782 encoded bytes); one byte or one row more was refused before staging. A 4,096-key query fixture
resolved 2,048 parents in 12 lookups (8,464 rows and 1,397,974 bytes scanned, 161,792 answer bytes; 1,230 ms for the part).
Promotion of eight parts totalling 268,435,456 raw bytes took 544 ms: 4,096 offset versions for 256 raw payload rows
(16 references each), eight segment names, eight part receipts released, nine job/queue versions, and nine other
versions including the header (4,130 total, 2,040,761 encoded bytes). Only the head's metadata fragments were newly staged.
Sweeping one expired attempt at the 128-part bound detached 256 private stages in one block of 133 versions
(70,312 encoded bytes), in 232 ms; it did not perform physical deletion. With scaled blocks, a representative part,
first promotion and sweep fit at five, 19 and four versions respectively, and each refused on an engine with one fewer.

**Filesystem raw files.** This placement is selected by `files: "filesystem"` with `data_dir` (the [ClickHouse page](docs/clickhouse-operator.md)).
The archive first commits a root reservation (`ch.fileroot`: archive ID, nonce, format, device and inode).
Only that reservation can finish adoption on disk; once ready, a missing or different marker or directory is
refused, not adopted again. An archive with any state (accounts, profiles, counters, sources: its layout row need not
survive), a different root, and a revision of the other placement (including one with only empty files) are refused.
A native handle over an archive bound to a root refuses to ingest, a fresh source included, and the check is made again
where the publication is judged, from the same grouped reading of the head switch: an adoption that commits after a
native ingest's admission cannot be followed by that ingest's publication. A filesystem ingest whose head names another
placement or root is refused by binding before its shard's physical scope is entered. The resource uses one exclusive serving root in this
cut; neither a second writer beside collection nor standby, transfer, uploads or deployment is enabled.

One immutable object is installed per nonempty file delta; an append keeps the old prefix. Bytes are written to an
exclusive temporary file, the inode is forced, its final name is installed without replacement, and the directory
and its ancestors are forced before preparation returns. No `ch_raw` rows are staged. Before sending the head
switch, the writer commits a point reservation for each prepared ID in a separate block. The shard's physical
scope covers the install through the naming decision; the head switch re-admits the request and checks the
reservation and its lease. It commits the names, revision, head, job and receipt together. A stop before the
point reservation leaves an unnamed temp or final; a stop before a confirmed name leaves a pending reservation.
After a committed name, a replay returns the receipt without installing another object.

Filesystem windows seek `ch.filespan` under just the intersected 64 KiB logical buckets. The object indexed by
`ch.fileobject` must still belong to that source, epoch, file and revision's segment range in the read snapshot.
The adapter pages the proof rows and checks each page's coverage before reading that page's bytes; it hashes each
intersecting slice before returning any bytes, and returns nothing when any page fails. Disk
I/O is bounded by the intersected proofs (one proof up to 64 KiB at either edge of a window), plus a length check
per touched object. A reader admitted before a purge can finish with the original bytes or fail; erasing and
reappearing under the same ID cannot substitute other bytes. Metadata and whole-read refusals do not read payload.
SHA resumption keeps only the chaining words and length in the revision; it verifies the state using the authorized
persisted tail (at most 63 logical bytes). The whole-ingest raw cap is 128 MiB; windows take at most 1 MiB. A window
has no limit on its number of proof rows, so a file of many short appends reads whole and by pin: the rows are fetched
in pages of at most 1,024 (fewer under a small wire bound), each page with its own statements. Predictable block and row excess is refused before
installation. Structured rows still use ClickHouse staging; the engine's ordinary bounds still apply.
On the owned server, the ceiling case installed 134,217,728 disk bytes in one object in 4,753 ms end to end,
with zero native raw rows and 2,048 proof rows. The ingest sent 15 statements, including a 1,163-byte
reservation block and a 1,111,759-byte head-switch block. A 61-byte window near the end sent eight statements
and received 2,243 wire bytes (control and admission); it read one 65,536-byte proof from disk plus its length
check. On a scaled engine, 128 KiB fit a 17-version head switch; one more byte needed another proof row and
was refused before changing either inventory. These are measurements of the owned fixture, not a deployment
or a power-loss test.

Known purge work is found through `ch.fileowned` independently of revisions. The tombstone hides the source first.
Under shard exclusion a committed claim fences the ID; durable erase then precedes acknowledgement. A disputed
claim is not authority to erase. An interruption after claim or unlink leaves work to resume; acknowledgement
retains the ID fence. The separate orphan scan is unscheduled and visits pages of at most 32 entries in one shard.
A shard's outstanding orphan ticket is also discoverable via `ch.fileorphan`, even when unlink already removed
its last directory entry; acknowledgement clears the ticket and keeps the ID fence. A first observation in `ch.fileobserved` dates eligibility on the archive clock: seven days is necessary, never
sufficient. A never-reserved ID or an ID proven not submitted may be claimed. A naming block that the engine or the writers' queue
refused (`lease-ended`, an admission refusal, a conflict, a deadline or a layout or availability failure: the engine
documents that nothing of such a unit exists) settles its IDs as `Failed`, which age out; a failure after the commit
(a caller's hook) does not settle anything. Where the settling unit itself is refused (the same queue is still full,
the server still unavailable), the IDs stay `Pending` although the refusal was definite, exactly as after an
interruption between reserving and settling. A `Pending` row in `ch.fileobject`
quarantines the ID even after seven days: check its key and `owner.length` to identify the object and its bytes.
This can retain one prepared object per unresolved file delta. If such a block lands late on an already purged
source, its name is confirmed: the scan puts the source's queue marker back (`ch.purgeq`, body the owner from the
tombstone) and the ordinary purge claims, erases and acknowledges it. The scan does not update the pending row: after an
unknown result, absence does not prove that a block the server has already judged will never name the object.
No automatic reconciliation or operator tool clears such reservations in this cut.

**Filesystem part uploads.** The same placement also supports uploads; a standby is not offered, and a directory
that a transfer handed off is served by its own entrance (the ClickHouse page). A native handle cannot start or promote
an upload into a filesystem archive, even for an empty revision; the filesystem handle must match the ready root
and, on an append, the base revision. Committed receipts still replay without looking for the private bytes.

An open attempt keeps its root, SHA-256 chaining words and length, and the same logical frontiers and ordinal
receipts as native. A fresh nonempty part reserves its exact object ID and writer generation in `ch.fileobject`
**before** creating either filename. It forces the inode and installs without replacement, then forces the shard,
objects directory and root. One acceptance block rechecks the old lease on the server and names private proofs
(`ch.uploadfileproof`), structured stages and the ordinal, with the renewed frontier. It writes no native raw
rows. The hash can resume with at most 63 logical tail bytes, across the committed base and several private
parts; it reads and verifies the bucket slices that hold those bytes. Promotion creates ordinary `ch.filespan`
and `ch.fileowned` names for the existing IDs, with the segment, job, head and receipt in the same block that
releases the private names. Neither promotion nor a replay copies or installs the bytes. A terminal attempt
has the native form, with no placement or private hash retention.

Sweep and purge keep the exact private ordinal as a cleanup cursor. They acquire its shard, commit the ID's
claim, durably unlink and acknowledge; no age wait applies to known work. Interrupted claims or unlinks resume.
The orphan rules above also apply to uploads: an unresolved `Pending` reservation in `ch.fileobject` with an
`upload` member identifies the attempt and ordinal, and `owner.length` is the reserved byte count (there may
be no file if the reservation's reply was lost). Up to one object can accumulate per unresolved naming; age
alone does not release it. A positively confirmed late private name outside the current frontier can be reclaimed
by a committed ticket without exposing it through an upload or revision. The scan is not scheduled by this change.

Per nonempty part the raw object cap is 128 MiB (`upload-file-bytes`); the neutral record, body and revision
bounds still apply. The private proofs cap is 4,096 per attempt (`upload-offsets`), and the native 128-part,
32,768 structured-row / 64 MiB structured-stage, and 4,096-key/parent bounds still apply. The part preflights
its reservation and acceptance, and the eraser refuses an acknowledgement that cannot fit (`upload-erase`)
before unlink. Promotion charges both release and ordinary proof rows as well as the head switch; the engine's
unit and answer bounds still apply. A 24 KiB answer could open, replay, accept and reclaim the wide declaration
above, but the revision row was too large to promote.

On an owned server (one-minute load about 80), the first 128 MiB part used a 12-statement, 1,238-byte reservation
block (two versions) and four forces, 700 ms from the confirmed reservation to the durable install, and a
13-statement acceptance with 2,054 versions (908,301 encoded control bytes), one structured staged row (213 bytes)
and no native raw rows; the call took 4,942 ms with validation. Two such parts reached the 4,096-proof boundary and
promoted in 1,231 ms: 36 statements, 8,218 versions, 3,758,284 encoded control bytes, and only the head's metadata
newly staged. Sweeping two such abandoned parts (268,435,456 bytes, two forces) took 1,665 ms in 72 statements and
4,111 versions. One more raw byte at the object bound, or another proof at the attempt bound, was refused without a
new object. A late 63-byte pin read one 65,536-byte disk slice in eight statements; resuming the hash for a 63-byte
tail read one 65,535-byte slice. Scaled one-part acceptance, promotion and erase acknowledgement used seven, 22 and
four versions and refused one fewer without accepting a part or changing the head.

**The limits are the engine's, and a wiring states them.** `ClickHouseStorage` takes its limits without a default,
and there is no constant of production's: a wiring makes them by `StorageLimits.of(engineConfig)`, from the one
`EngineConfig` it opens the engine with (the design's slice A7; the suites' fixture does so). That takes the
engine's answer bound (`maxAnswerBytes`), the block row and byte limits, and the most the engine lets a statement's own time bound be (how long its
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
- **Time.** The unit of an ingest that names a new stage is five statements (the opening read, its reads, the
  engine's row, the block, its read-back), or seven for a source of more than 64 jobs (the statement for the
  unfinished ones and the engine's `floor` after it); the 60 s of a unit do not bound the staging, which is
  outside it, each `INSERT` under the engine's bound of a statement (20 s). A request of the example
  configuration's bounds (10 000 messages, 4 MiB of raw, 8 MiB) took 0.8 to 1.7 s.

**Two processes.** An engine is a writer; a second process is a second engine. Nothing waits between them: of two
units that read the same head, the one that commits second fails with the engine's `conflict-with-writer`
(`ponygirls.storage.StorageFailure`, Chronicle's class `ConflictWithWriter`), nothing of it exists, and made again
it reads what the other wrote (`ArchiveLifecycle`: "a store that cannot make the later of two wait fails it with the
store's `conflict-with-writer`"). So a start, and so an ingest: one that loses leaves no source, no revision, no job, no
moved epoch, and its staged rows under stages that no row names; made again it stages anew. A unit that has nothing
to put cannot fail so, and a read never does: it answers of its snapshot, a page read across an ingest of its source
is of one revision. So a claim and every operation of a claim: of two engines that claim at once each job has one
holder, and the claim whose block came second took and ended nothing; a claim's unit that another engine overtook
after its opening read (the job claimed, a newer revision stored, the owner disabled) is refused whole and, made
again, decides on what is there. A worker makes such a unit again at once, a bounded number of times, the attempt
not charged (`StoreUnits`). Nothing is reserved for renewals: a renewal waits for the unit in front of it in its own
process, and between processes is refused like any unit, the lease as it was.

**Failures of the store** reach a caller as `chronicle.StorageFailure` with the engine's code as its state:
`store-unavailable` and the admission's two as `Unavailable`, `outcome-unknown` as `OutcomeUnknown`,
`unit-too-long` as `DeadlineExceeded`, `runtime-closed` as `Closed`. `conflict-with-writer` and `unit-too-large` are
passed on as the engine raised them, the stores' common type, which every caller takes for Chronicle's classes
`ConflictWithWriter` and `UnitTooLarge` (`StorageFailure.classOf`): a route makes a refused ingest again inside the
request, a bounded number of times (`StoreUnits`), and answers a unit too large 413 `too-large`. `store-fault` is
passed on too, and a service stops after it. An ingest whose commit was in doubt at its unit's deadline is `OutcomeUnknown`: the
revision is whole or absent, and the request made again answers the first receipt or stores it. One whose server
died after its rows were staged and before its block is `Unavailable`, and nothing of it exists. So a claim and an
acceptance: after an unknown outcome the job is taken once, under a fence that no caller holds, and the claim made
again takes nothing until that lease has ended; the work is accepted once, and the same acceptance made again
compares and writes nothing. The engine's `lease-ended` is no failure of the store: a unit that relied on a
claim's lease and was refused for it answers what its operation answers a claim that is no longer current (`renew`
and `progress` false, the ledger and the accepted work `stale-claim`, a failure's record nothing). A try of a
failure's record that its `deadline` cut is `OutcomeUnknown` (state `deadline`).

**Purging a source.** The owner mutation removes the two live-head entries (`ch.src` by source and `ch.srcby` by
owner and source), advances the security epoch once, and records the irreversible tombstone and the erasure queue
entry in the same commit as its mutation receipt. An unknown source or another owner's source is not purged; a
repeat purge of the owner's tombstoned source succeeds without moving the epoch. `ch.source` still reserves the
identity; `ch.receipt` keeps only the request digest and identifiers. An exact ingest replay answers its original
receipt, reuse of that request id with another payload is `conflict`, and a fresh request is `gone`.

The live head is the admission gate. Direct session and worker authority reads use `ch.src`; the storage's
snapshot view (`LiveSources`) admits dependent search, producer, job and maintenance index rows only where their
source still has a live head. The SQL applies that relation before it counts, ranks, pages or selects work, including
the queue reseed. There is no scan of `ch.purgeq` or `ch.tombstone` and no list of purged ids in these statements.
This does not make ClickHouse's MergeTree version scan free: a source with `J` jobs, `U` of them unfinished, leaves
the latest `J` rows of `ch.jobby` and `U` rows of `ch.jobq` to scan, plus their earlier versions (including deletes
of old queue entries); erasure adds `J` and `U` deleted versions, respectively. The admission query also scans the
source's head versions and their one deleted version. None contributes live rows to snapshots opened at or after
the purge; after eligible versions are collected they no longer contribute to the scan. Reads above an uncollected
backlog still pay for those versions, as they do for versions of all other deletes and rewrites.

The purging operation writes **five control rows**, of engine-measured size `2,756 + UTF8(encoded owner key) +
2 × UTF8(owner id)` bytes, plus the enclosing unit's account fence, optional mutation receipt and engine header.
It neither reads nor writes the source's messages, pieces or vectors. The 80,096-piece source with roughly 130 MB
of text fits the purge's one unit (1,048,448 rows, 256 MiB in production); its cleanup need not fit one unit. An
ingest or worker write opened after purge finds the live head gone; one already open in another process loses the
head-slot fence if purge commits first. Inside one engine the commit units are serialized and decide again from their
own heads. Staged rows from a losing ingest, publication or checkpoint have no committed name.

`deletePurged` consumes the persistent queue. A range step deletes at most `maintenanceRows` keys (500 in
production), further capped by the engine's row and measured-byte limits, with one row and 512 bytes reserved for
the commit header. Every selection is bounded in SQL by its JSONEachRow answer bytes, and a key or cursor that
cannot fit alone is reported as a configuration fault. A cursor step deletes one key. It leaves each job,
generation and retirement cursor until its dependent keys are gone. The next pass resumes at what remains; other
retirement and sweep work leaves purged sources to this queue. Future uploads and raw-file work can add a bounded file
step to `PurgedSources.eraseSource` before the entry is retired without changing the purge's admission gate.

**Physical removal.** `ClickHouseStorage.collect(logger)` runs one pass on the writer's engine: `control` and
all staged tables in `ChronicleTables.all`, including vector dimensions registered by previous deployments. It is
separate from `StorageMaintenance.tune`: even a persistent collection failure (such as missing privileges) must not
prevent `sweepStaged` and `retire`, and a pass can keep running mutations long after the `tune` contract's bounded
units. The wiring that makes the store selectable must schedule the pass in the writing process, once per
`ClickHouseStorage.collectionInterval` (one control horizon, ten minutes or ten logical maintenance ticks, rather
than rewriting parts every minute), log failures without stopping upkeep or the next invocation, and release the
collection loop before closing its engine. The pass already logs; the scheduled caller should consume its error
without logging the exception or its data again. An operator command at that wiring must invoke the same step,
report failure with unsuccessful exit status, and not run a separate collector beside the serving one. The engine
serializes passes on one engine; it does not coordinate collectors in different processes.

The staged inventory also includes canonical `ch_vectors_<dimension>` tables visible in the service's own
ClickHouse database catalog. Startup can create one before registering its space. Registered widths are
still in scope when their tables are missing; a failed catalog read stops the pass before any floor write or
delete rather than treating the catalog as empty. A second writing process beside the serving collector is
unsupported; the operator command must refuse while the service holds the store.

A successful pass logs `Collected.line`. If the floor unit loses every attempt, the engine collects at the recorded
floor and the line reports the conflicts. A table with an ended or unfinished mutation gets no further deletes in
that pass; the other tables are still processed and the line is logged as incomplete. A failed statement stops the
pass at that point (sent mutations are not rolled back). The first floor write after a server restart can fail
`Unavailable` for an already registered writer; the next scheduled pass can register anew. Failures are logged by
class, without server text or row data. A privilege failure names every missing grant before the engine records a
floor: collection needs `ALTER DELETE` on the database's tables and `SELECT ON system.mutations`. No provider grant
changes are made (owner decision Q565).

The purge first hides the session; `deletePurged` then writes its remaining logical deletes. A control version
can go once the slot floor reaches a newer version of that key (ten-minute horizon); the delete itself can go
once it is alone at or below the floor. A stage can go as soon as the pass has removed every version naming it
and its stamp is below the stage floor (two hours behind the server clock in production); an unnamed stage need
not wait for logical cleanup. These conditions can be met before the rest of the source is eligible. The tombstone,
source identity reservation and digest-only replay receipts remain. From purge, the time to finish reclaiming the
whole source from active parts is `max(C + 10 min, S + 2 h) + W + R`: `C` is time to finish logical cleanup,
`S` is the latest relevant stage's stamp relative to purge, `W` is the wait for the next successful pass
and `R` is that pass's time to finish the deletes. For stages stamped by purge, cleanup by the next minute tick
and a successful pass at the first opportunity, the worst scheduling window is 130 minutes plus pass time
(`max(1 + 10, 120) + 10` minutes). There is no hard wall-clock maximum: ongoing staging, long cleanup, failed
passes, unfinished mutations and delayed starts can add time. Removal from active parts is not a guarantee of disk
erasure: ClickHouse reclaims inactive copies separately. Check `ch.purgeq`, the collection floor and pass results,
`system.mutations`, and the active/inactive parts; an empty queue alone proves no disk erasure.

Only the floor's unit competes for a write slot. In one process it queues with the writers. In another process a
writer that loses can be told `conflict-with-writer` when the slot resolves to the pass (Worker repeats a claim or
publication unit; HTTP repeats an ingest from its first read). If a constraint refuses the block or its deadline
elapses without resolution, the normal constraint failure or `outcome-unknown` applies instead. An admitted
snapshot at or above the floor keeps its rows, including stages still named by that snapshot, subject to the
engine's slot-token invariant (see “What remains believed” in `shared/clickhouse-runtime/README.md`); a snapshot
below the floor is refused rather than answered with a partial read. The engine's restart behavior is not a
power-loss durability guarantee for mutations.

**ClickHouse bulk retry (A5 handoff).** The preview joins owned job-index rows to the owner's live heads before
counting; it streams the selected IDs and fences in key order into the owner/profile/indexing-epoch hash. Counts
for the other populations are not hashed. Apply repeats the selection inside the joined owner mutation, checks
the canonical jobs in bounded groups, and reuses the established digest-bound receipt: the account fence, jobs
and receipt commit together. The global writer head fences a commit that would otherwise use a superseded snapshot.
The WebSocket's existing retry of a definitively refused browser writer conflict is unchanged; neither the bearer
path nor this operation automatically repeats an execution of uncertain outcome.

For *N* jobs, a normal receipted apply has `4N + 3` row versions: job by ID, owner, and source, and its queue row,
plus the account fence, receipt, and header. The measured size is 512 bytes for the header plus `Measure.of`
for each of the other versions (512 bytes and UTF-8 field bytes per version, with 16 extra bytes per array item).
The engine measures the final block, including the actual receipt returned by the callback, and enforces the block
and per-row JSON limits before sending it. The request digest identifies the payload, not the receipt size.
The 1,048,448-version cap would allow 262,111 jobs alone, but even the fixed
row overhead would exceed the 268,402,943-byte cap there. On owned engines a three-job bearer apply with a
multibyte failure code used 15 versions, 14,524 measured bytes and 11,615 HTTP body bytes, in 440–643 ms end to end
(not including preview). On scaled engines the same work fit at 15 versions or 14,524 measured bytes and was
refused whole with one fewer version or byte, respectively. A shorter receipt with the same apply digest fit at the
smaller byte capacity. An owned, paged browser apply of 257 jobs took 380 ms
and 16 statements, with 1,031 versions, 1,064,276 measured bytes and 865,068 HTTP body bytes. These samples are
not a throughput guarantee.

Production allows 30 s to enter the engine queue, a 60 s unit window from the opening snapshot, and individual
statement caps of 20 s on the server and 25 s on the client. A preview returns a single counts row and pages of
up to 256 compact selections; apply also fetches up to 256 canonical jobs at a time, keeping each read within
the engine's answer budget. Those pages share a snapshot, but the join scans the owner's jobs, including history,
so reads or work can hit the deadline well before the byte cap. A read or deadline failure is not a partial plan
or a stale-selection receipt. See `CONTRACT.md` for the whole-refusal result.

Owner decision Q600 (12 December 2026) sets the `ClaimOrderReplayClickHouseTest` leg's bound to 40 minutes;
newly registered ClickHouse cases get a bound based on their first reported measurements. The 892-job T10 shape
ran for 969 s unprofiled at a host load of 56 to 103, exceeding the former 300 s bound. The separately profiled
T10 body (1,288 s, load 78.11 at launch and above 100 later) spent 306 s in 489 product claims: 13 statements, about
430,000 server rows read and 625 ms per call on average. These are physical reads, not distinct jobs. At
893–909 total logical jobs the median was 342,000 rows per claim; it reached 519,000 at 936–968 and fell to
337,000 at 969–997, so the scan cost did not grow monotonically with the live queue. The fixture spent 25 s
advancing leases, 94 s reading queue snapshots and 119 s planting job states. The bulk apply itself took
0.7 s for the 892 jobs, leaving about 744 s outside those measured operations. With the declared bound and
unchanged leases, T10 passed in 1,093 s (launch load 81; sampled range 69–156).

**Second-space decision reads (H7a).** A registration uses one block (or none on equivalent JSON replay), without
moving any target or changing the running process's executable profiles. Provisioning a new vector width is repeatable
DDL, separate from the logical registration. The scaled registry draft fit at four versions including the header,
8,027 measured bytes and 3,821 escaped JSON bytes for its largest line (apart from the slot digits); one short at any
of the three ceilings refused the whole draft. The production engine admits up to 1,048,448 versions and 268,402,943
measured bytes per block, plus its separate escaped row-JSON ceiling and 60-second unit bound, not a guaranteed number
of profiles or a return-time promise. Vectors are per piece only, not distinct-text stored form.

An existing handle reads the committed registry in its next snapshot. For two compatible spaces, exact work wins,
then the current other-space publication, then compatible hash work on nonexpected windows only. A candidate scan
pages the hash postings and either selects over the whole scan or refuses. In the native fixture, the winning
root-referred decision was on the second page of 257 postings (877 ms including the reference commit); this is a
measured case, not a row-count guarantee. The second-page registry discriminator used five statements and no
block to exclude Annotation/1, which the same lookup took under the one-space rule. An expected miss never borrows
a decision from replaced work. Retargeting at start, predecessors and ended embedding-part retirement remain
unbuilt. The older inventory below predates these decision reads.
`LVer` locates versions above zero: rows are removed only after generation retirement or during lineage purge,
so a missing row for a live published generation above the root is corruption outside this guarantee.

**Ended-run embedding parts (ClickHouse).** The worker unlinks only its claim's run after the switch, separately
from lineage and cohort cleanup. Maintenance visits all jobs with a durable wrapping checkpoint cursor (32 keys
per unit, up to eight steps per pass). Both use the writer's head: a missing or inconsistent job/source, a Failed
head, or a Queued or Running holder of the same run (even if its lease expired) is not evidence that a run ended.
Only the part, its exact stage-qualified hash posting if named, and its ended inbound embedding references go.
Annotation, published content/vectors and epochs stay. Purge owns the retained rows of a purged source. The staged
value is unnamed, not physically deleted by retirement.

The native key is a holder address, so each writer page with eligible work scans `CkRef` at its fenced head,
grouping exact inbound edges by donor before applying result limits. A donor beyond 4,096 edges or 4 MiB of
measured reference metadata (or the engine's smaller safe answer bound) is refused whole, without using other
donors' result budget. Fitting groups beyond the cumulative page budget are revisited, never treated as empty.
The query asks ClickHouse to throw at its 131,072 native rows, 64 MiB read or 96 MiB memory guards. Up to 512 job/source proof keys and 8 MiB
of proof and checkpoint metadata are charged separately. The engine's statement and unit deadlines and commit
budget still apply. The limit per deletion unit is 500 tombstones, in
addition to the commit header and a cursor change when needed, both charged to the engine. A direct nonfit raises
`UnitTooLarge`; background maintenance warns with safe coordinates and the limiting meter, advances separately
past a refused group, and continues. It never splits a group or uses a reverse index.

In one owned-server run, two parts of one completed job each staged one small value row and had a hash posting.
Edges came from one older run of that job. That census had 997 reference rows (904,279 measured bytes). The fitting
498-edge group committed in 384 ms at one-minute load 75.92: 502 versions including header and cursor reset,
313,711 measured bytes and 207,815 wire bytes. A 499-edge group needed 501 tombstones and refused in 238 ms
(`part-delete-rows`), with no block and all rows intact. The pass logged it, removed the fitting group, and reached
index collection. These are measurements of this shape, not archive capacity or timing guarantees. The complete
embedding-part contract leg awaits the joined second-space start implementation. A hardening review of the importers
is owed before any production transfer; production stays on PostgreSQL.

**ClickHouse owner rebuild, mass retry and same-space profile switch.** The adapter implements these operations;
serving selection remains refused. Browser previews and cohort status judge credentials in their read snapshot. An apply
judges credentials before it looks up the digest-bound receipt, reselects inside its writer if it executes, and
commits the final job/cohort changes and receipt together. A rebuild or mass retry with a stale selection keeps the
refusal, not its abandoned writes. Other failures, including a stale switch and an unknown commit outcome, are not
stored as stale. To recover a landed apply after reply loss, present the same owner, request ID and payload.

A rebuild queues fresh runs for every owned live head, increments the target epoch and fences obsolete claims. A
mass retry only queues owned live failed heads at the target, keeps ordinary runs, and records a cohort just for
renewed runs. A same-space switch ends obsolete unfinished work but creates no jobs and changes no publication.
Rebuild and mass retry reserve retirement per source at acceptance; a refusal of any member refuses the whole
operation. No stage is prepared by acceptance. A qualifying replacement root's committed ticket retires the earlier
pins at once; a staged, failed or abandoned replacement does not. A later run can fulfil retirement without
completing an older captured member. Purge removes admission immediately and folds members before erasing their
witnesses, so the finite cohort totals survive cleanup and reopening.

The three browser applies include the header, account fence and receipt. Retirement preparation is a separate block:

| Operation | Row versions |
|---|---|
| Rebuild of *N* heads | `5 + 7N + K + 4E + P + [latest changes]`, for *K* new job keys, *E* ended non-replacements and *P* deleted partial rows. |
| Mass retry of *N* jobs | `3 + 4N + 3U + [U > 0] + [latest changes]`, for *U* renewals. |
| Switch ending *N* jobs | `4 + 4N + P`, for *P* deleted partial rows. |
| Retirement prepare for one source | `3 + G + D`, for *G* earlier pins and *D* distinct member updates; the header, guard and ticket are fixed. A lone exact member without prior pins can be completed in the ordinary switch. |

Direct calls omit any companion they do not write. The handlers check their drafts and the known account fence
before buffering changes; the engine checks the final distinct rows, including the real receipt. The production
limits are **1,048,448 versions**, **268,402,943 measured bytes**, and **536,870,848 bytes per escaped JSON line**
(slot digits excluded). Measured bytes include 512 per version (including deletes and header), UTF-8 field bytes
and 16 per array item. Bytes bind before versions even without field bytes, so there is no fixed safe job count.
The draft's separate escaped-line ceiling allows for worst-case header metadata. Admission (30 s), snapshot-to-commit-start
(60 s) and individual server/client statement deadlines (20/25 s) are not size limits.

The native handler fixtures fitted a 257-head rebuild at 1,933 versions, 1,775,436 measured bytes and a 2,689-byte
escaped-line ceiling; a 257-job switch with one partial at 1,033 versions (the three-job byte/JSON fixture fitted at
17,920 and 3,196 bytes); a three-job mixed mass retry at 23 versions, 20,792 measured bytes and a 2,770-byte
escaped-line ceiling. Through real Auth a one-source rebuild, renewing mass retry and same-space switch fitted at
13 / 12 / 8 versions and 11,303 / 10,796 / 6,816 measured bytes, respectively. Their handler-and-fence escaped-line
ceilings were 2,822 / 2,822 / 2,848 bytes (actual longest lines: 1,095 / 1,095 / 1,121). One fewer version or byte
refused each final block without sending it; one fewer byte in the respective draft line ceiling refused before
buffering the handler's rows. These are fixture edges, not guaranteed input counts. The 18-version contract engine
keeps its account and bulk-retry sizes. The separate 32-version retirement fixture allows 28 pins and one member or 27
pins and two members for one source, not one more pin. With Unicode keys, the 28-pin, one-member prepare fit at
23,013 measured bytes and a 2,730-byte escaped-line ceiling. One byte less at either ceiling refused before staging.
These are fixture edges, not production pin limits. For two members of different sources, acceptance used 20
versions for rebuild and 19 for mass retry; the tagged replacement switch used 18 in both fixtures. The executing
engine checks the prepare budget before changing staging; a later oversize switch leaves dormant work without
retiring pins. Purge folds one member in five versions.

**What is not built.** A publication's
resume hint, which this store never has (it has no last phase: the port's sentence). Of a change of the embedding space
(U7): the rule of a window's decision where a second embedding space of an annotation identity is registered, the
start's retargeting under another space with its record, and the runs that a run continues (A3-4). A start under
another embedding space registers its profile for good (the registered rows are immutable) and retargets nobody
here, so from that start on a job of that annotation identity that reaches an annotation window ends at the read
of its first window's decision (`NotBuilt`, each attempt recorded as `worker-fault`, no model called) until that
slice, and a job without windows (an empty source) reads no decision and does not meet the refusal: it is binding
before this store can be selected. `SearchIndex.embeddingProgress` and the widths of a session's vectors are A4b-3's. In the
reuse of accepted work the second
precedence, of a checkpoint that the published lineage's root took by reference, is not built (PostgreSQL prefers
it; this store keeps no row by which a reference is found from the checkpoint it names). Activity's reads and the
hints of the job list and of the collectors as statements on the server (A4c, before a configuration may select this
store: above), and with them, also A4c's: what one read may keep in the heap (today every row it read until it
answers: 175 MB of answers at 100,000 jobs with small envelopes, a revision's row bounded only at 11 MB; to be a
budget of bytes of rows, refused beyond it), what becomes of a hint's read when the next keystroke starts another
(today nothing ends the earlier one), and the 5 seconds for every statement of a hint (today only its own
statements have them: the engine's reads of a hint, which are the reader's row, the collectors' range and the
revisions' rows by key, take no bound of their own and keep the engine's 20 seconds; A4c replaces them by
statements of its own); an index for Find, which is one scan of the revision's folds that the server ends after 5 seconds: by
the design's figures (5.2: about 1 ms a MiB of folded text above a floor of 13 ms; Q-C8: 0.5 to 1 s a GiB on four
threads, 2 s a GiB read by one) a session of more than 2.5 to 10 GiB of folded text answers `deadline` to every
Find, and the harness's session of 8 GiB and 2,000,000 messages takes 4 to 8 s. No session of that size was
measured here. PostgreSQL turns to its epoch's trigram candidates after 1 s of scanning; here the index is the
design's 5.3, which waits for the owner's answer to Q-C8;
the archive index (A4b-2: `browse`, `sourceSearch`, the lookup by a producer's session id; the head's description,
`ch.srcby`, holds no sort key yet; the search index is built, "`SearchIndex`" above); uploads and raw files (A6), so no
ingest is refused `upload-busy` and a revision's raw is read by the suites' fixture alone; the configuration that
selects the store, the wiring and the native image (A7), including the serving schedule and operator command for
physical collection.

**Tests.** `nix develop .#chronicle --command chronicle/scripts/test-clickhouse.sh` (the part `clickhouse` of
`scripts/test.sh`; the check `chronicle-clickhouse-jvm`, a member of `verify-chronicle`) runs the suites whose names
hold `ClickHouse` (sbt configuration `ClickHouseSuites`) against ClickHouse servers it owns
(`nix/tests/with-owned-clickhouse.py`); they are in no other lane, and a case fails without the runner's server.

The lane runs in groups, as the PostgreSQL lane does: one run of the fixture, so one server, and one forked test JVM a
group; the suites of a group run one after the other on its server, the groups side by side
(`CHRONICLE_CLICKHOUSE_TEST_GROUPS`: by default as many groups as processors and at most 6; `1` is the serial lane).
One group runs while no other does, before the others or after them as sbt orders its tasks (after them in ten earlier
runs, before them in one of slice H14-4): that of `ClaimOrderLargeClickHouseTest` (`chronicleClickHouseSerialSuites`
in `build.sbt`). Measured with that suite beside the five other groups instead (slice H14-4: three lanes at
a14946bf4, each passed), its case "T5: a Running incremental job whose lease ended …" took 152, 146 and 184 s of
its bound of 300 s, half of the bound or more in two of the three, where it takes 89 to 139 s in the exclusive group
(eleven runs). Those three lanes are judged against the bounds of this tree: "T5 worker run" took 148, 178 and 164 s
in them, half or more of the 300 s it had when measured in two of the three and under half of the 600 s that this
slice declares for it on the leg; the three other cases stayed under half of their bounds, which did not change. The
suite took 858 to 936 s against 607 to 786 s. So the group stays. The race that it was made for is gone: the 700
claims of "T11 (25 Nov restart),
flag off" had to be made within the 300 s of the leases they gave, and since the owner's decision Q387 that case
gives its own bound on this leg (20 minutes) as the lease. The waits of "T5 worker run" for its worker, two minutes
each in the case, are that case's bound on this leg (10 minutes) since slice H14-4: they took 56 to 67 s and 84 to
108 s beside the other groups, 46 and 81 s in the exclusive group; with the rows of the search index (slice A4b-1),
which make a publication a tenth longer in statements, 69 and 136 s in one run of the case alone at a load of 50 to
149, and the case 167 s in the lane, in the exclusive group at a load of 32 to 137. The servers of the groups that have ended stay,
idle, beside it (where the group runs first, the five others are fresh and as idle): by the lane's own samples the
six servers together use 2.2 to 2.4 processors and 2.7 to 3.3 GiB
then, of which that suite's server takes about 1.4 processors and 0.5 to 1.1 GiB (what it takes in the serial lane),
so the five idle ones about 0.2 processor and 0.45 GiB each (a fresh server that nothing uses: 0.2 processor and
285 MiB). Measured on the 46 suites at a host of 128 processors: 25 to 28 minutes in 6 groups (1,529 s at a
1-minute load of 17 to 55 and 1,653 s at 22 to 222: the five groups side by side 751 to 870 s, then that suite alone
763 to 772 s), against 48 minutes serially (2,890 s at a load of 21 to 354); with that suite beside the other groups
16 to 19 minutes (986, 1,074 and 1,132 s at loads of 23 to 56, 20 to 84 and 41 to 109), where a lane with the group
took 27 minutes in the same hours (1,603 s at 21 to 102). With the three suites of the search index (slice A4b-1:
49 suites and 496 cases then, 498 since the first review) the lane took 31 minutes on a busy host (1,863 s at a load of 32 to 137: the five groups side
by side 813 s, then that suite alone 1,048 s). Every run of the fixture lasts as long
as the lane, so the bound on a command that the lane gives the fixture (lane_seconds in the lane's script; the fixture's own default is an hour) bounds the lane. Every server
is removed when the lane ends, whatever ends it: the suites, a server or sbt that does not start, a signal to the
script (SIGTERM, SIGINT, SIGHUP, SIGQUIT), the fixture's bound. A signal that the script inherited as ignored ends
nothing: a shell without job control starts a background command with SIGINT and SIGQUIT ignored, and a caller that
starts the lane so ends it with SIGTERM, or restores the signal's default action before it starts bash. No run of
the fixture is signalled while it creates its server, and the script waits for every run, which ends only after its
cleanup: a lane that is told to end while servers start ends when each start has succeeded or failed and each
cleanup has ended, and neither the fixture's 120 s for a server to answer nor, with `--docker`, its 300 s for each
docker command is a deadline for that. With `--docker`, a docker command of the cleanup that fails or runs out of
its time can leave a container, also one whose creation the fixture recorded. A second
run of the lane in the same worktree is refused while an earlier one can still write the reports (the script's head
says how, and what it cannot guarantee).

#### Historical registration census (before H1)

The following tables and totals describe an earlier tree, not the H1 base or candidate.

The contract suites take a third backend, `ClickHouseAdapter`, beside `MemoryAdapter` and `PostgresAdapter`. A contract case names the
parts of the archive it needs beside a store's start, users and epochs (`StorePart`: content, jobs, publications,
accounts, uploads, search, Find, the context of a message, the raw files) and is a case of the backends that have them. This store
has the content, the jobs, the publications, the search index (since slice A4b-1), Find and the context of a message, so
the contracts of the first table
have a leg here, which runs their cases of those parts with the assertions of the other two legs. A registration
that waits needs the account plane (A5: sharing, an owner's indexing choice, a purge, a retry, a rebuild), uploads
(A6) or the archive index (A4b-2, `StorePart.Archive`: one, `SearchIndexContract`'s case of a scope's bound, which waits
for accounts as well; `ClickHouseSearchTest` holds the bound on this store until then). Or its expectation rests on the
removal of the embedding parts of ended runs by the archive's and the maintenance's retirement
(`StorePart.PartRetirement`: two registrations of `StorageMaintenanceContract` and six of `StoreFailureContract`): this
store retires the lineage alone until a slice of its own builds the removal. Or it needs a second registered
embedding space of an annotation identity (`StorePart.SecondSpace`: two registrations of `IndexCheckpointsContract`,
one of them for one of the two values it is written over, whose other case runs): this store refuses a window's
decision there until slice A3-4. Or it is a case of the stored form of an embedding space's vectors
(`StorePart.StoredForm`: four registrations of `SearchIndexContract` and four of `StorageMaintenanceContract`): this
store keeps a vector for each piece and has no form, and the specification of the forms builds nothing here
(`docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md`, SV.R24). Or it plans or applies the owner's mass
retry of its failed jobs (`StorePart.UnchangedEpochCohort`: one registration of `ClaimRuleContract`, which waits for
accounts as well): this store has neither the bulk retry nor the rebuild that the mass retry is made of (A5). A
row's numbers need not add up: a registration that is written over several values is several cases, and a PostgreSQL
leg may have cases of its own. A number written as a sum is of a contract that has two legs on that store.

| Contract | In memory | PostgreSQL | ClickHouse | Registrations that wait on ClickHouse, by the part they wait for |
|---|---|---|---|---|
| `AccessEpochsContract` | 13 | 13 | 3 | 10: Accounts 10 |
| `ActivityClaimOrderContract` | 18 | 19 | 14 | 4: Accounts 4 |
| `ActivityContract` | 20 | 21 | 20 | none |
| `AnnotationAttemptsContract` | 6 | 7 | 5 | 1: Accounts 1 |
| `AnnotationContinuationContract` | 14+14 | 34+34 | 12+12 | 2: Accounts 2 |
| `ArchiveContract` | 10 | 10+10 | 10 | none |
| `ArchiveLifecycleContract` | 17 | 17 | 7 | 10: Accounts 10 |
| `ClaimOrderColumnsContract` | 8+8 | 15+15 | 2+2 | 6: Accounts 6 |
| `ClaimOrderLaneContract` | 4 | 7 | 3 | 1: Accounts 1 |
| `ClaimOrderLargeContinuationContract` | 1 | 2 | 1 | none |
| `ClaimOrderLargeContract` | 5 | 5 | 5 | none |
| `ClaimOrderQueueContract` | 7 | 7 | 5 | 2: Accounts 2 |
| `ClaimOrderReplayContract` | 4 | 4 | 1 | 3: Accounts 3 |
| `ClaimOrderRerunContract` | 5 | 6 | 3 | 2: Accounts 2 |
| `ClaimRuleContract` | 7 | 7 | 4 | 3: Accounts 3, UnchangedEpochCohort 1 |
| `CollectorProgressContract` | 2 | 3 | 2 | none |
| `ExpressionHintsContract` | 11 | 12 | 8 | 3: Accounts 3 |
| `IndexCheckpointsContract` | 11 | 16 | 7 | 3: Accounts 1, SecondSpace 2 |
| `JobHoldsContract` | 34 | 34 | 31 | 3: Accounts 3 |
| `MessageContextContract` | 15 | 16 | 13 | 2: Accounts 2 |
| `ProviderBackoffContract` | 8 | 8 | 8 | none |
| `ProviderCoolDownContract` | 9 | 9 | 9 | none |
| `ProviderHoldContract` | 52 | 57 | 46 | 5: Accounts 5 |
| `PublicationContract` | 16 | 16 | 5 | 5: Accounts 5 |
| `SearchIndexContract` | 48+48 | 48+48 | 26 | 16: Accounts 13, Archive 1, StoredForm 4 |
| `SessionMessageSearchContract` | 15 | 20 | 12 | 3: Accounts 3 |
| `SessionReadsBoundaryContract` | 2 | 2 | 2 | none |
| `SessionReadsContract` | 33 | 34 | 22 | 11: Accounts 11 |
| `StorageMaintenanceContract` | 18+18 | 18+18 | 3 | 15: Accounts 8, Archive 1, PartRetirement 2, StoredForm 4, Uploads 4 |
| `StoreFailureContract` | 33 | 33 | 21 | 11: Accounts 5, PartRetirement 6 |
| `TransientRecordContract` | 25 | 25 | 24 | 1: Accounts 1 |
| `WindowReuseContract` | 6 | 16 | 2 | 3: Accounts 3 |

| Suite of the ClickHouse storage alone | Cases |
|---|---|
| `ClickHouseAccountUnitsTest` | 8 |
| `ClickHouseActivityTest` | 9 |
| `ClickHouseClaimRuleTest` | 2 |
| `ClickHouseCollectorsTest` | 3 |
| `ClickHouseDecisionsTest` | 9 |
| `ClickHouseFindTest` | 6 |
| `ClickHouseIngestTest` | 21 |
| `ClickHouseJobCostsTest` | 3 |
| `ClickHouseJobsTest` | 19 |
| `ClickHouseKindsTest` | 12 |
| `ClickHouseOwnerMutationsTest` | 4 |
| `ClickHousePublicationCostsTest` | 5 |
| `ClickHousePublicationTest` | 25 |
| `ClickHousePurgeTest` | 11 |
| `ClickHouseSearchCostsTest` | 2 |
| `ClickHouseSearchTest` | 9 |
| `ClickHouseSessionReadsTest` | 13 |
| `ClickHouseStartTest` | 12 |
| `ReadBudgetClickHouseTest` | 3 |

The ClickHouse lane: 53 suites, 526 cases: 34 legs of 32 contracts with 350 cases, and 19 suites of the storage alone with 176.
The ClickHouse storage has the parts Content, Context, Find, Jobs, Publications, Search. Registrations that wait, by part (one that waits for two counts for each): Accounts 107, Archive 2, PartRetirement 8, SecondSpace 2, StoredForm 8, UnchangedEpochCohort 1, Uploads 4.
Contract suites without a leg on ClickHouse: `ArchiveClauseSearchContract`, `ArchiveIndexContract`, `ContextWorkerRecoveryContract`, `CredentialsContract`, `EmbeddingPartRetirementContract`, `EmbeddingSpaceJobContract`, `EmbeddingSpaceSearchContract`, `EmbeddingSpaceStartContract`, `IndexingReadPolicyContract`, `OwnerMutationsContract`, `OwnerProfileContract`, `PassagePersistenceContract`, `PassageWorkerContract`, `PublishedDecisionContract`, `RawStoreContract`, `RebuildRetirementContract`, `SearchMaintenanceContract`, `UploadStoreContract`.

#### Built account contracts (H1)

The ClickHouse test adapter now declares `Accounts`, not `BulkRetry`, `OwnerRebuild`, `OwnerProfileSwitch` or
`UnchangedEpochCohort`. The existing account-dependent legs use real permissions, preferences, epochs and mutations.
The six new legs cover Credentials (13 cases), OwnerMutations (12), RunAuthorization (9), IndexingReadPolicy (the
historical-pin and raw-read case), OwnerProfile (forged claims), and OwnerOperationBound (3). The standalone refusal
to capture authority for an expiring session is unchanged. This tests the built storage; it does not enable serving.

**Expected registrations (not lane results).** The H1 base (`8ab9a3f50`) registers 54 suites and 546 cases:
34 contract legs with 356 cases and 20 standalone suites with 190. H1 adds **39 cases in the six new legs**
listed above and **105 cases in 25 existing legs**, with no change to the standalone suites. The candidate should
register **60 suites and 690 cases**: 40 contract legs with 500 cases and 20 standalone suites with 190.

| Existing ClickHouse leg | Added cases | Expected cases |
|---|---:|---:|
| `AccessEpochsClickHouseTest` | 14 | 17 |
| `ActivityClaimOrderClickHouseTest` | 4 | 18 |
| `AnnotationContinuationClickHouseTest` | 2 | 15 |
| `ArchiveLifecycleClickHouseTest` | 9 | 17 |
| `ClaimOrderAnnotationContinuationClickHouseTest` | 2 | 15 |
| `ClaimOrderClickHouseTest` | 2 | 7 |
| `ClaimOrderColumnsClickHouseTest` | 4 | 6 |
| `ClaimOrderColumnsWaitingClickHouseTest` | 4 | 6 |
| `ClaimOrderLaneClickHouseTest` | 1 | 4 |
| `ClaimOrderRerunClickHouseTest` | 2 | 5 |
| `ClaimRuleClickHouseTest` | 2 | 6 |
| `ClickHouseAnnotationAttemptsTest` | 1 | 6 |
| `ClickHouseIndexCheckpointsTest` | 1 | 8 |
| `ExpressionHintsClickHouseTest` | 3 | 12 |
| `JobHoldsClickHouseTest` | 3 | 34 |
| `MessageContextClickHouseTest` | 2 | 15 |
| `ProviderHoldClickHouseTest` (both back-off settings at line 366) | 5 | 51 |
| `PublicationClickHouseTest` (both metadata horizons at line 316) | 3 | 8 |
| `SearchIndexClickHouseTest` (seven unplaced start variants at line 278) | 17 | 43 |
| `SessionMessageSearchClickHouseTest` | 3 | 15 |
| `SessionReadsClickHouseTest` | 9 | 32 |
| `StorageMaintenanceClickHouseTest` | 5 | 8 |
| `StoreFailureClickHouseTest` | 5 | 26 |
| `TransientRecordClickHouseTest` | 1 | 25 |
| `WindowReuseClickHouseTest` | 1 | 3 |

The bound contract uses an 18-row ClickHouse unit (including its commit header) over the normally seeded database.
The tested neighbors were 5 vs. 6 sessions revoked together, 2 vs. 3 remaining group members for the contract's
invitation history, and 11 vs. 12 kept windows on a single retry. The larger inputs refused as `UnitTooLarge`
without any partial effect; the smaller inputs committed. These are fixture measurements, not arbitrary-input or
production ceilings. The runtime production block limits are 1,048,448 rows and 268,402,943 bytes.

Remaining account-related registrations, by owner (line numbers in `chronicle/server/src/test/scala/chronicle/`,
including every variant of a listed registration). Bulk retry and the owner-operation legs above are registered;
their cases with another prerequisite still wait:

| Unit | Registrations still waiting |
|---|---|
| Rebuild and retirement | `PublicationTest:394` also needs a last phase; `SearchMaintenanceTest:161` needs Archive. |
| Mass retry | `OwnerMutationsTest:758,889,929` still need `SecondSpace`. |
| H5 — raw windows | `RawStoreTest:78,111,134,173,193,224,244,262,282,298,320,372,416,437`. The historical-pin case uses the prior fixture read, not the RawStore port. |
| H6 — uploads | `OwnerMutationsTest:541`, the atomic compound write with an open upload. |
| H10b — Archive | `IndexingReadPolicyTest:60`, `SearchIndexTest:901`, `SearchMaintenanceTest:114,161,189,216`. The first and third search maintenance registrations also need a last phase. |
| Q596 — no `StoredForm` on ClickHouse | `SearchIndexTest:1015`, `StorageMaintenanceTest:438,465,482`; 482 also needs Archive. |

The partial handoff below records the state before H1.

#### Partial Accounts handoff

The adapter still omits `StorePart.Accounts`, so **all** registrations below wait, even when the product behavior is
implemented. The remaining fixture work in `ClickHouseAdapter.scala` includes `accounts`, both `auth` overloads,
`mutations`, `share`, `revokeSharing`, `indexing`, `chooseIndexing`, `retry`, `receipts`, `endInvitation` and
`arriving` (for account/mutation contention as well as uploads), and the `purge` and `leftBehind` fixture hooks.
`retryFailed` and `reindex` also need deferred product operations. Standalone ClickHouse suites exercise the built
members in the meantime.

This inventory uses registration line numbers in `chronicle/server/src/test/scala/chronicle/`; each line means
all its parameter variants and all applicable legs. The middle column needs the Accounts gate and fixture or leg
wiring, but no additional deferred operation is identified. The last column needs that wiring **and** the reason
shown: **B** bulk retry, **R** rebuild/retirement, **A** Archive, **U** Uploads, **X** Raw,
**V** StoredForm, **L** a last publication phase, **M** the owner's mass retry (`StorePart.UnchangedEpochCohort`,
which needs B and R), **S** a second registered embedding space. A request rejected before dispatch does not by itself need the
implementation of the rejected operation.

| Test file | Accounts gate and wiring | Additional blockers |
|---|---|---|
| `AccessEpochsTest.scala` | 44, 59, 68, 86, 113, 125, 134, 155, 184, 207 | — |
| `ActivityClaimOrderTest.scala` | 140, 207, 343, 416 | — |
| `AnnotationAttemptsTest.scala` | 54 | — |
| `AnnotationContinuationTest.scala` | 433, 489 | — |
| `ArchiveLifecycleTest.scala` | 72, 312, 346, 368, 395, 426, 460, 496 | 144, 166 (R) |
| `ClaimOrderColumnsTest.scala` | 93, 122, 152, 182 | 162 (B); 171 (R) |
| `ClaimOrderLaneTest.scala` | 84 | — |
| `ClaimOrderReplayTest.scala` | — | 48, 136, 141 (B) |
| `ClaimOrderRerunTest.scala` | 75, 86 | — |
| `ClaimOrderTest.scala` | 80, 101 | — |
| `ClaimRuleContract.scala` | 104, 116 | 179 (M) |
| `CredentialsTest.scala` (no leg) | 33, 65, 89, 111, 124, 159, 177, 206, 215, 235, 259, 294, 305 | — |
| `ExpressionHintsTest.scala` | 86, 108, 124 | — |
| `IndexCheckpointsTest.scala` | 85 | — |
| `JobHoldsTest.scala` | 89, 275 | 228 (R) |
| `MessageContextTest.scala` | 212, 220 | — |
| `OwnerMutationsTest.scala` (no leg) | 82, 107, 169, 186, 203, 234, 294, 342, 466, 533, 565, 589 | 253, 312, 360 (B); 389, 410, 423, 449 (R); 482 (U); 696, 740, 797, 825, 838, 863, 916, 949 (M); 758, 889, 929 (M, S) |
| `ProviderHoldTest.scala` | 366, 378, 436, 443 | 451 (B) |
| `PublicationTest.scala` | 316, 449 | 346, 431 (R); 394 (R, L) |
| `RawStoreTest.scala` (no leg) | — | 78, 111, 134, 173, 193, 224, 244, 262, 282, 298, 320, 372, 416, 437 (X) |
| `SearchIndexTest.scala` | 123, 174, 259, 321, 459, 475, 494, 511, 694, 799, 823 | 849 (A); 958 (V) |
| `SearchMaintenanceTest.scala` (no leg) | — | 114, 189 (A, L); 161 (A, R); 216 (A) |
| `SessionMessageSearchTest.scala` | 123, 159, 166 | — |
| `SessionReadsTest.scala` | 118, 131, 147, 384, 470, 496, 565, 646, 662, 691 | 481 (R) |
| `StorageMaintenanceTest.scala` | 115, 128, 145, 163, 185 | 438, 465 (V); 482 (A, V) |
| `StoreFailureTest.scala` | 540, 554, 559, 564, 575 | — |
| `TransientRecordTest.scala` | 168 | — |
| `WindowReuseTest.scala` | 83 | 108, 149 (R) |

**Purge evidence while the Accounts gate remains closed.** All former P entries above now have the purge
operation. The standalone `ClickHousePurgeTest` checks their purge-specific behavior as follows:

| Former P registrations | Standalone ClickHouse coverage |
|---|---|
| `AccessEpochsTest:59,113` | The epoch moves for unpublished and published sources; replay and erasure do not move it. Not the full account/epoch sequence at 113. |
| `ExpressionHintsTest:108`; `MessageContextTest:220`; `SessionMessageSearchTest:166`; `SessionReadsTest:131` | A shared reader loses previously visible hints, Context, Find (even with a valid cursor) and session/pinned reads immediately. The other authorization changes and absent-message branch are not duplicated here. |
| `OwnerMutationsTest:253,466,482` | The product unit rolls back a purge on failure, commits the operation with its receipt, refuses other/missing sources, and is idempotent. No signed-out dispatch at 253 or open-upload compound operation at 482. |
| `SearchIndexTest:123,321,694,799,958` | All three modes lose hits and counts, including scoped reads by source and producer; facets and tags omit the source. Not the other authorization and malformed-time variants, nor StoredForm at 958. |
| `RawStoreTest:134,416` | No Raw port case. |
| `SearchMaintenanceTest:114,189` | The built search and cleanup paths are covered; neither the Archive assertions nor the last-phase fixture are run. |
| `StorageMaintenanceTest:115,128,145,163,438,465,482` | `deletePurged` alone finishes removal of the logical keys, preserves the other source and is idempotent; no full timed loop or StoredForm/Archive case. |
| `StoreFailureTest:540,554,559,564,575` | Restarting cleanup after an interrupted unit is covered. Worker and maintenance-loop log assertions are not duplicated. |

Three requested legs also have cases **without** an Accounts gate and remain unregistered because the legs do not
exist: `OwnerProfilesTest.scala:16,32,58,72` need rebuild; `:50` tests forged claims without a rebuild.
`RunAuthorizationTest.scala:25,35,50,62,76` need a fixture including sharing, revocation and purge. The checked-clock prerequisite applies to expiring sessions independently of that
fixture. `IndexingReadPolicyTest.scala:60` needs Archive; `:92` can use the existing fixture's raw read and needs
the account hooks. Profile-switch implementation remains deferred; the signed-out assertion at
`OwnerMutationsTest.scala:253` tests its credential check, not a successful switch.

**The two census tables and the census lines are the output of `python3 chronicle/scripts/clickhouse-legs.py`**
over the JUnit XML of the PostgreSQL lane and of this lane (the script's head says where the lanes leave it; with
`--waiting` it lists every registration that waits, with its parts). The script keeps no list: it reads the legs,
the storage's own suites, the storage's parts and each case's parts from the test sources. A slice that adds a leg,
a case or a part runs it again and replaces them, and edits no number by hand.

A case of a publication's last phase (a fault of its search entries, the resume hint, the two cases that stop a
publication between its last part and its switch by such a fault, and the case of a claim that is no longer current,
whose second half stops a publication so and which waits for accounts as well) is a case of the stores whose
publications have that phase (`StoreAdapter.lastPhase`); this store has none, and holds what the two cases of a stop
hold by a stop at the switch (`ClickHousePublicationTest`). Three of the five cases of `SearchMaintenanceContract` are
registered so as well (they assert search entries of what is not published, or stop a publication in its search
entries): the cases of a maintenance pass, of the worker's retirement after its switch and of a purge. That contract
has no leg here yet: each of its cases reads the archive index (A4b-2). A case's bound on this leg is 5 minutes; five cases have
a declared bound of their own there, each stated beside it with its measurement (owner decision Q328): the two cases
of the restart's queue of `ClaimOrderLargeContract`, 20 and 15 minutes, its case "T5 worker run", 10, the case of
`ClaimOrderLargeContinuationContract`, 15, and the case of `PublicationContract` of a repeat after a failed part of
the passages, 15.

`StoreFailureHttpContract` has no leg here: its routes are built on PostgreSQL's `Auth` (until the credential
store, A5), and six of its seven routes are the uploads' and the collectors' (A6, A4a); what the route's repeat does
with an ingest that lost to another writer is held at the port (`ClickHouseIngestTest`, by `StoreUnits`).

What only this store has, by suite:

- `ClickHousePurgeTest`: standalone purge admission inventory; owner and receipt rules, both ingest replays,
  status and reseed SQL with uncollected purges, both claim orders with a full probe window of purged jobs, and stale
  writes and held answers. The cleanup cases stop and resume on engines with actual row and byte ceilings.
- `ClickHouseKindsTest`: the declaration and the codecs, without a server.
- `ClickHouseStartTest`: the layout written and refused, the layout before this one among them, refused starts, the
  readings on a store no start prepared, two engines.
- `ClickHouseIngestTest`: the block and the staged rows, epochs, the refusals and the repeat, the jobs of a head
  switch and of a long history, a second writer of another source and of the same one, an answer lost at the commit
  and the server killed before the block, the bounds of a revision's row, of a staged row and of a block; and the
  unit's second decision, on one engine: an ingest whose request another ingest stored, whose source another
  request advanced or first stored, whose owner was disabled or whose source was purged between its staging and its
  unit.
- `ClickHouseSessionReadsTest`: the port's sentences for views without a generation, the charges and that a read
  charges before it fetches, the bytes the server answers for a page of a revision whose envelope is megabytes, the
  5 seconds of an admitted read's statement, pages across segments, the last step, a read beside a writer, the
  messages a claim reads.
- `ReadBudgetClickHouseTest`: the stored costs against the port's measure.
- `ClickHouseClaimRuleTest`: the claim's rule over generated queues, in both orders: what `ClaimRule` says a claim
  does to the queue as the store shows it whole is what the storage's claim does, which reads of the queue only
  what its statement selects. They are `ClaimRuleContract`'s two generated cases without the owner's indexing
  choice, for which those wait (A5).
- `ClickHouseJobsTest`: what stands in the place of PostgreSQL's row locks, and what only this store has: two
  workers and two engines that claim at once, a claim's unit that another writer overtook, a claim and an acceptance
  whose outcome was unknown and that are made again, the server killed after a value was staged, a hold judged by
  the store's clock and a lease at a unit's read and at its commit, the ledger of a job's new run, what a claim's
  statement offers the rule and that a claim does not read the jobs in work, a head's job that waits for a Running
  job of an older revision, a job parked for its owner's indexing, what a superseded job loses, the reseed of the
  claim order.
- `ClickHouseJobCostsTest`: the statements and the block of a claim and of every operation of a claimed job, pinned
  in their order; their times, printed with the host's load and pinned nowhere.
- `ClickHousePublicationTest`: an incremental version read as a root of the same revision through every page; two
  engines that publish one job; a switch whose outcome is unknown, found published and found absent, and one whose
  block landed unanswered while the server stayed, read whole through another engine before its caller is told; the
  server killed between a part's staged rows and its record; a lease that ends between two parts and inside the
  switch's unit; a claim whose job ended superseded and a claim of a replaced run; the two answers of a switch that
  need a retry or a rebuild elsewhere (a published generation of a newer revision: the job ends superseded; a
  parent that is no longer published: the staged generation is abandoned); a parent replaced by a root and its
  lineage retired before a version reads the parent's pieces; two calls of one claim that overlap, in five places; what a generation holds under a profile whose joins are `ANY` by default; a reader beside a
  retirement; the maintenance's bounded units, what it deletes and what it leaves; a recorded part as progress of
  its attempt; discarded embedding parts; the published lineage's precedence in the reuse of accepted work.
- `ClickHousePublicationCostsTest`: the statements of a publication, of a version's switch, of a retirement, of a
  sweep and of the reads of a generation; a generation of 10 000 pieces; the refusal of a switch beyond the bound of
  its lineage's segments.
- `ClickHouseFindTest`: Find and the context of a message across the segments of an epoch and page after page; a
  message of megabytes, read in answers that do not grow with it; both reads of one state while a revision lands;
  that Find matches a message's text and nothing else of it; a reader who may not read the session; what the two
  reads cost, the time bound each statement travels with, and `deadline` for a statement that the server ended.
- `ClickHouseCollectorsTest`: what a report costs, and that one which is not newer sends no block; who may report;
  the order of an owner's collectors, whatever their ids hold; the limit of an owner's collectors between two
  engines.
- `ClickHouseActivityTest`: a read of more rows than one statement answers; what Activity shows of a job, written
  in the unit that changes the job; a read's one state while an ingest lands; the hints over the rows that Activity
  reads, and the 5 seconds of a hint's own statements with the bound that every statement of a hint travels with; a
  registered profile that this deployment does not execute; the ranks of the claim-order reads in the store's own
  order of owners, against real claims; what the reads cost.
- `ClickHouseSearchTest`: the store's lexical rule against the port's reference of it over generated texts, words
  that the fold and a plain lower-casing cut differently among them; a lineage's tag counts after an uninterrupted
  root, a repeated part, discarded embedding parts and a version, each against the pieces the published generation
  holds; a switch that fails, which leaves nothing for a search; the retirement that removes a replaced lineage's
  counts, by the worker's call and by the maintenance's, in bounded units; a generation of more tags than a block of
  the engine takes, refused at its switch; the bound of a scope at 1,000 and 1,001 sessions, also for a reader whose
  indexing is off; the tag catalog's pages under a lower bound of the start.
- `ClickHouseSearchCostsTest`: the statements of each read of the search index, pinned, and each read at two sizes
  of an owner, with the rows the server read for it.
- `ClickHouseDecisionsTest`: what a job reads of its source's publication, in each answer: nothing before a
  publication, the generation of the claim's revision and of an earlier one of its epoch, nothing across an epoch or
  for a published revision that holds more messages, and nothing of a generation whose profile is of another
  annotation identity or was never registered; a window's decision read as `windowWork` reads it where one embedding
  space is registered, with the reference it records; and where a second space is registered its refusal, by the
  read and by the unit at its own head (a start registers the space between the two, or while the unit is open),
  which leaves the store's rows as they were, and a worker's attempt there; a second space of another annotation
  identity, which is none of the claim's; and the lease of a claim judged by the server at the commit of the unit
  that records a reference.

Nine of them hold the rows of the cost table above, each pinning the statements of its rows in their order:
`ClickHouseStartTest` (`security`, `indexing`, `start`), `ClickHouseIngestTest` (`ingest`),
`ClickHouseSessionReadsTest` (the reads of a session and `statuses`), `ClickHouseFindTest`
(`searchSessionMessages`, `readMessageContext`), `ClickHouseJobCostsTest` (a claim and the operations of a claimed
job), `ClickHousePublicationCostsTest` (a publication, a version's switch, a retirement, a sweep and the reads of a
generation), `ClickHouseCollectorsTest` (`CollectorProgressStore`), `ClickHouseActivityTest` (`ActivityIndex`,
`ExpressionHintStore`) and `ClickHouseSearchCostsTest` (`SearchIndex`, and the hints' published tags).

### ClickHouse source and tombstone readback (transfer kind 18)

The offline PostgreSQL-to-ClickHouse transfer view reads product rows at one witnessed native head. It is not a
new export direction, and it does not select a store or reserve a target. The caller supplies the import control's
**unfiltered** read unit: the ordinary serving projection hides producer entries left by an in-progress purge.
Each preparation, page and reverse check authenticates that unit's actual database identity, then compares the
native commit token and sequence, including at EOF. The product census checks both live and dead authority,
the permanent reverse mapping, and independent whole-kind coverage. It keeps only bounded locators. A live source uses its assigned head epoch (including a private legacy
assignment), the first revision's producer and the head's description, time and exactly named metadata fragments.
A versioned published pointer is joined to its own session and revision, even when indexing is disabled. A flat
published pointer refuses `SourceLayout` at the source's range until publication supports the flat serving form.

A permanent tombstone uses its unique owner/key/session mapping and the greatest positive revision of the group's
permanent receipts, including committed uploads. Frozen preflight must check **every** declared tombstone against
that maximum. Missing or inconsistent evidence, or a tombstone with a published pointer, refuses the whole transfer;
no live row or cleanup request is created to remember the deletion. Files placement refuses before reservation,
even without extents. Keep PostgreSQL if the archive exceeds these limits or needs flat publication; investigate
inconsistent source evidence before another transfer rather than dropping records.

The admission ceilings are **64 sources total, 32 per owner and 8 receipts per tombstone**, with 128 KiB charged
locators, an independent 8 KiB native receipt-group projection, a 16 KiB selected semantic-value budget,
32 metadata fragments / 64 KiB of escaped fragment values, and 128 KiB of encoded metadata INSERT frames. The native point projection is capped at 80 KiB, separate from
the selected field check before a dependency payload can be returned. Frozen admission and preparation require
the same target answer allowance even for an empty family (1,065,216 bytes at these ceilings). Readback checks
bounds again; it does not change a prepared page. Separate execution guards bound whole-kind statements at
65,536 rows / 16 MiB and prefix statements at 32,768 rows / 8 MiB. They are not frozen admission thresholds
or measured supported population sizes. A single whole-kind statement over 48 mappings in three retained
versions each reported 167 physical rows / 19,709 bytes in ClickHouse's summary. Those settings pass, but
one short of the summary still returned the mappings: it is not an exact admission counter, and frozen
preflight does not certify historical physical work. `LIMIT` does not stop these scans at the last
returned row: ClickHouse reads retained versions and adjacent granules. Pages merge the UUID-leading live and
tombstone prefixes; the census audits the whole kinds, including receipt parents not reached by a session prefix.
Mapping/description/producer groups use the escaped owner and separator, receipt results use the session prefix,
latest intents use the owner/key/request prefix, other dependencies use exact native keys, and metadata uses
the exact owner/session/named stage and ordinals.

Owned ClickHouse sample: 64 sources in two skewed groups, five control parts / 617 physical rows / ten marks,
one source with eight receipts, and 92,416 charged locator bytes. The table counts physical rows and bytes over all
product statements in each call, **excluding** the runtime snapshot and physical witness statements:

| Call | Product rows / bytes | Answer bytes | Seconds |
|---|---:|---:|---:|
| Whole-kind census | 6,906 / 655,154 | 37,141 | 1.256 |
| Early seek (eight receipts) | 3,250 / 339,119 | 3,846 | 0.688 |
| Gap seek | 4,367 / 55,159 | 2,681 | 0.444 |
| Late seek | 3,110 / 388,025 | 801 | 0.361 |
| EOF | 0 / 0 | 0 | 0.117 |
| Full page | 122,902 / 15,006,680 | 56,189 | 11.882 |
| Reverse check (eight receipts) | 8,034 / 398,244 | 3,846 | 0.910 |

The full page averaged 5.4 sources/s, and the census 51.0 sources/s. Full-page snapshot/witness cost was
1,090 / 2,690 rows (44,412 / 207,585 bytes); at EOF it was 817 / 1,672 rows (44,139 / 108,344 bytes).
At the exact source and receipt counts the sample read back; the 65th mapping and ninth receipt refused `Limit`
with 5,850 / 2,142 product answer bytes and no page. One live plan cost five versions / 3,165 charged bytes
including the product header, and seven metadata frames / 1,090 encoded bytes; a tombstone installs two rows and
no fragments. Control prices the reservation, intents, receipt and other journal work separately. These are sample
costs, not an outage estimate or end-to-end admission: the already measured kind-27 archive ceiling (319 receipts)
is unchanged. No index, layout or protocol is added to raise any ceiling.

### ClickHouse publication core readback (transfer kinds 41 and 42)

The publication verification reader is offline and unregistered; published flat pins own their batches but have
no wire lineage or parent rights. Replaced pins remain pinnable until explicit retirement. Verification admits
complete groups only under its measured native row, byte and working-set limits; Files placement and flat
stages or an open resume are refused before reservation. Production-shape comparison is not migration readiness.

Measured once on an owned store: 10,000 intervals of one group fit at 7,147,807 native bytes and 10,001 refuse
(production's largest measured group has 1,595); a canonical cut of 1,051,429 bytes needs 1,053,597 combined
bytes. A pointed retired pin refuses the frozen preflight as `ManifestMismatch` at kind 41: finish the
replacement before freezing. A hardening review of the importers is required before any production transfer.

**Dark importer extension.** The default Store entrance now registers kinds 41 and 42 as one Publication
part. It installs generations, live lineage versions and exact interval endpoints (including exclusive
version ends and adjacent equal-origin boundaries), without consuming other families' frames. The source
pointer, scope and metadata tags name the generation's own revision, not the source's later head. Tags
supplies counted tags and Pieces must supply named runs. Verification re-reads native generations, versions,
interval groups and cut windows at the checked target head, including reverse coverage on empty streams.

Historical flat pins retain their optional format and run without inventing a lineage. A pin without a
stored format answers `unavailable` on both stores. The joined entrance still refuses a live flat pointer,
a flat stage/open resume, and blocked cuts (Tags' frozen census). Blocked-cut readback is checked in isolation;
job and piece-bearing transfers require those import parts, not the test-only job parent.
A hardening review of the importers must precede any production transfer.

The offline core admits at most 32 generation-plus-interval records; an over-cap small-page stream requires
`Limit` at kind 42 before reservation. The owned 32-row isolated run installed and read back a 1,051,309-byte
cut in two windows (1.02 s install, 10.62 s readback, 79,250 active bytes). Other guards bound the dependency census
(256 records, 6 MiB charged), the native directory (128 locators), a flat pin's pieces (64), and the work of a
native scan (32,768 physical rows / 8 MiB); these are guards, not independent measured capacities.
The owned five-core-row PostgreSQL pair recorded 0.063 / 0.121 / 0.182 / 0.151 core rows/s across copy,
validation, promotion and independent readback (including the other parts' work), with a sampled peak of
131,396 coexisting scratch and product bytes. Both coexist until collection after Complete. No production
sizing is inferred from this run.

## Storage on MongoDB

`chronicle.storage.mongodb` (main sources of the server) is Chronicle's storage in one database of a MongoDB replica
set, on the shared store of units of work (`shared/mongodb-runtime`; owner decision Q519). Its design is
`docs/drafts/20261208-0130-chronicle-mongodb-design.md`. It has archive startup, epochs, content, Find, the context
of a message, jobs, publications, the search index, Activity, expression hints, collectors, publication upkeep,
account units, run authorization, owner mutations with the rebuild and the mass retry of failed jobs, part uploads and raw files. The storage
object itself answers `NotBuilt` for the archive index and `SearchIndex.embeddingProgress`; a serving process takes both
from the shared index's doors (`ManifestArchiveMongoDoor`, `MongoManifestSearch`). Not built on MongoDB: the rule of a
second registered embedding space, and the models' readings. Nor is the stored form of an embedding space's vectors built
(`StorePart.StoredForm`): this storage keeps a vector for each piece, as the storage on ClickHouse does.
Whether `storage: mongodb` is admitted, its standing, its codes and every limit: the
[MongoDB page](docs/mongodb-operator.md).

### MongoDB metadata heads and preparation evidence

The joined assembly installs a words-only metadata head in the writer that names a native or filesystem
revision, not while staging data or replaying a receipt. The install uses the index incarnation and its
complete prior head, independently of the archive revision. Native and extent writes and the single head
switch share the runtime document and index-entry budget; the existing BSON and deadline bounds still apply.

On an owned replica with a 64-document / 256-entry unit budget, one filesystem append through upload committed
in 175 ms end-to-end. Its 35 changed surviving BSON images occupied 14,799 bytes (not cumulative write BSON).
An ingest of the next revision with 26 additional tags exceeded the combined budget and returned `UnitTooLarge`;
the old head, revision, receipt inventory and named extents stayed put. One prepared object on disk remained
unnamed. This is a fixture envelope, not a production capacity claim.

The pieces preparation journal records evidence, not piece payloads, with the corresponding retrieval mutation.
Each candidate admits 16 open attempts; a seventeenth refuses as `UnitTooLarge` even when prior receipts are
retained. A history read above one BSON document's worth of data refuses instead of returning a prefix.
A serving start makes the journal collection with the other collections of the joined start; a stopped command and a
strict reopen make none. The transfer importers need a hardening review before any production transfer.

### MongoDB embedding standing

The native `EmbeddingStanding` reads the archive's authoritative users, memberships, preferences, targets, sources,
registered profiles, generations and jobs in one majority snapshot. Visible follows direct sharing edges and
fences delivery against a fresh indexing epoch. Archive counts the named generation's logical pieces (including
carried pieces for a lineage pin and only its own pieces for a flat pin). Rebuilding stops at a valid pending
witness; `false` needs exhaustion. Point status first establishes visibility, then reads the exact head/target job
and reports a parked Running job as Queued without changing it. None of these reads use a search projection, pull
publication membership arrays or alter serving selection.

Each fold admits up to 16,384 work credits (visited range rows, range seeks, and exact probes even for missing
keys) and 8 MiB of projected BSON. Source seeks use `(owner,key)` and count tombstones; job batches seek exact
`(source,revision,profile)` keys independent of older jobs. Archive and rebuilding use the Models five-second
budgets, tightened by the runtime. Capacity refuses the whole answer as `UnitTooLarge` (`standing-keys` or
`standing-bson`); expiry is distinct (`DeadlineExceeded`). There is no separate readable-owner cap.

On an owned replica with one dominant owner, overlapping groups, tombstones, historical jobs and mixed standing,
all broad reads answered at 500 and 1,500 heads. At 1,500, absent/late rebuilding took 100/87 ms versus 13 ms for
an early witness. At **16,384 work credits**, the reads measured these fits and first refusals (heads here count
source rows, including tombstones; timings are under the profiler, with one-minute load 84–92):

| Read | Heads fit / refuse | Projected BSON fit / refuse | Time fit / refuse |
|---|---:|---:|---:|
| Dominant owner's visible | 7,581 / 7,582 | 4,306,474 / 4,307,253 B | 360 / 856 ms |
| Shared reader, overlapping groups | 7,510 / 7,511 | 4,278,036 / 4,278,564 B | 333 / 314 ms |
| Archive | 7,675 / 7,676 | 4,411,920 / 4,412,264 B | 293 / 317 ms |
| Rebuilding without a pending witness | 7,675 / 7,676 | 4,342,848 / 4,343,192 B | 284 / 252 ms |

Rebuilding still answered `true` at 7,676 heads with an early witness, after 285 credits and 72,965 B (8 ms).
At the production BSON limit, 32 KiB producer identifiers gave an archive fit at 286 heads (8,357,304 B, 27 ms)
and first refusal at 287 (8,388,660 B, 33 ms). A point denial with 102 planted memberships completed at 208
scaled credits (11,664 B, 4.8 ms); 207 refused whole. None of these refusals was a timeout. Physical index-key
counts include seek work beyond the returned rows; `MongoStandingMeasurement` prints keys, documents,
calls, getMore and load. A smaller run with `--scaled` measures the same work boundaries at 2,048 credits.
These are fixture bounds, not a head limit or capacity promise. For an archive of 24,506 heads with about 23,700
under one eligible owner, even the source rows alone exceed the production work cap. Broad visible/archive and
an exhaustion scan for rebuilding therefore refuse whole, not with partial counts; point status, a smaller admitted
corpus, or rebuilding with an early witness can still answer.

```scala
// One store for a process and a database.
val store = MongoStore.open(MongoEndpoint(uri, database, login), MongoLimits.production, "chronicle")
// ArchiveLifecycle & AccessEpochs & SessionArchive & SessionReads & JobClaims & IndexCheckpoints & SearchIndex,
// as far as built.
val storage = new MongoStorage(store, config, catalog, Limits.production, UnitSeam.none)
// The ports that are objects of their own.
storage.maintenance; storage.collectors; storage.activity(order, clock); storage.hints(order, clock)
storage.uploads(config, UploadPolicy.production); storage.raws(windowBytes)
```

### MongoDB Manifest collection

The MongoDB collector paces both Manifest queues of the shared index in the adapter's queue order, up to
256 steps a namespace a pass, on the owning runtime's writer queue. It reports the backlog and the ages of the
oldest work and of the oldest purge from one majority snapshot; there is no erasure deadline. Serving
constructs exactly one collection lane per MongoDB store in one process: the lane holds a permit of its own
through the recovery of an unknown outcome, and a second lane object over the same store, like a second
writing process, is unsupported during collection and can report one commit twice. Upkeep composes
`MongoSearchUnits.piecesCollection.run(logger, clock)` with the sweep; scheduling and the refusal of the
standalone command while a service holds the store belong to the serving unit.

Measured once: reclaiming an origin of 1,024 Float32 pieces charged 1,027 documents and 1,027 index entries and
took 26.17 ms through commit; a budget of 1,026 documents returned `UnitTooLarge` with the task and the
checkpoint unchanged. The runtime's limits are 25,000 documents, 100,000 index entries and 45 seconds a unit.

**What every concern stands on** (unit S0 of the storage's build; the units after it built one concern each, and each
has a part of its own below):

- `MongoStorage`, the one object over one store that implements the storage ports. Each concern is a trait in a file
  of its own, mixed into it: `LifecyclePorts` (the start and the epochs), `ContentPorts` and `FindPorts` (unit C1:
  content, Find and the context of a message), `JobPorts` with `CheckpointPorts` (C3: the queue, its claims, the
  operations and the records of a claimed job, the annotation ledger and the accepted work), `PublicationPorts` (C4:
  publications, the reads of a generation, the retirement and the upkeep), `SearchPorts` (C5: the search index and
  the hints of an expression), `ActivityPorts` (C7: Activity and the collectors) and `UnbuiltPorts` (what this
  storage is not to have). The rest of the storage names little of a concern's file: its trait, the collections that
  the trait's companion declares, the concern's limits, and of the jobs their step of a start (`JobPorts.startJobs`).
  A concern's building blocks are in further files of its own, and another concern reads and writes its documents
  through them (a job through `JobDocs`, a source through `Sources`, the generation of a view through
  `PublicationPorts.forView`).
- **What answers `NotBuilt`.** `archiveIndex` and `SearchIndex.embeddingProgress`. (The uploads and the raw files'
  port, the owner's mutations, its mass retry of failed jobs among them, and the rebuild are built.) And `IndexCheckpoints.windowDecision` does where a second embedding space of the
  claim's annotation identity is registered, by its read and by its unit (`CheckpointPorts`), as on ClickHouse: the
  rule of that state is not built.
- The units (`StorageUnits`): `reading`, `writing`, `unit(name)`, `within(deadline, name)`, and `direct`, the calls
  outside any unit, which are for the layout alone: nothing of the archive is written outside a unit, and the
  runtime's `Direct` has no call that writes a document beside the store's own head. A unit that only reads reads one
  state and waits for nobody; a unit that may write takes effect whole or not at all; in a process such units run one
  at a time, and between processes the one of two open units that ends first commits while the other fails
  `conflict-with-writer` and is made again by its caller (`StoreUnits`); a unit that wrote nothing cannot fail so.
  Each classifies the store's failures where it ends (`Failures`): `store-unavailable` and the admission's refusals
  are `Unavailable`, `runtime-closed` is `Closed`, `outcome-unknown` is `OutcomeUnknown`, `unit-too-long` is
  `DeadlineExceeded`, `conflict-with-writer` and `unit-too-large` pass as the stores' common type, and `store-fault`,
  `store-layout` and `stored-row` are `Fault`, with the store's code as the failure's state.
- The named units and their seam. A named unit is one a case can stand around (`UnitSeam`; the names are `Units`,
  those of the storage on ClickHouse, and a concern's own where `Units` has none: the four units of an ingest,
  `Ingest.FirstUnit`, `ClearingUnit`, `ContentUnit` and `NamingUnit`, and `CheckpointPorts.ClearEnded`): the suites'
  double of a failing store fails the unit of an operation inside it, after its work and before its commit, or once
  it has committed (whether a unit wrote is the unit's own word, `WriteUnit.wrote`); the unit that records a part of
  a publication tells the seam the part (`StagedPart`) before it writes. `within(deadline, name)` is a named unit for
  a try that a deadline bounds, its wait for its turn included: a try that is overdue before it begins is refused
  `Unavailable` (state `deadline`) and nothing of it exists; otherwise the unit runs on a thread of its own, and a
  caller whose deadline passes is told `OutcomeUnknown` while the unit goes on to its end, also where it still waits
  for its turn (ClickHouse's engine withdraws such a unit). The same call made again runs after it.
- The limits (`Limits`, a value of the storage's constructor, so that a suite makes them small): what any unit may
  write (`UnitBounds`: in production 25 000 documents and 100 000 index entries, the bounds that
  `shared/mongodb-runtime/README.md` states under "What a unit can hold"), and a type for each concern, declared in
  the concern's file with production's values and the reason for each. `ContentLimits`: the bytes of a text that one
  piece holds (64 KiB) and of its fold's slice (128 KiB), a stride of a raw file (1 MiB), a statement of inserts
  (8 MiB and 10 000 documents), the bytes of content that one unit of an ingest writes (32 MiB), and the bound of a
  statement of an admitted read, of Find and of the context (5 seconds). `JobLimits`: the Running jobs that one claim
  judges (4 096) and the owners that one of its statements names (1 000), and `CheckpointLimits`: a chunk of a value
  (2^20 UTF-16 units) and the chunks of one value (16), the parts of a window that one unit discards (10 000), the
  candidates of a reuse (256), and the documents that one unit removes of what ended jobs kept (4 096).
  `PublicationLimits`: the keys that one unit of a removal takes (500), the runs of a generation (16 384), the tags
  whose counts one switch changes (12 000), the tag arrays of a scope document (8 MiB) and a generation's cut
  (4 MiB). `SearchLimits` has no bound of its own: no unit of the search index writes. A unit that would write more
  than `UnitBounds` admits is refused by the storage itself, `UnitTooLarge` (state `unit-bounds`), before its first
  write (`UnitBounds.admit`); what is beyond a concern's own bound is refused as the concern's part says. One
  document holds at most `MongoStore.DocumentBytes`. The storage's count is the one that bounds its units: it
  uses its own bounds for archive operations. Startup declares its projection and job writes to the runtime as well
  so the runtime can bound them together with the shared account writes. A storage
  whose `UnitBounds` admit more than its store's limits do is refused where it is made, `IllegalArgumentException`,
  with both numbers.
- The catalogue (`Catalogue`) declares the Chronicle collections and indexes made by startup; these begin with
  `ch_`. The shared account adapter declares its own collections. The `_id` of a document is its key as text: a key of one component as it is, a key of several as `Keys` writes it (the
  components joined by `/`, a text with `%` as `%25` and `/` as `%2F`, a number zero-padded so that keys order as the
  numbers do, in the digits `0` to `9` whatever the locale of the process).
  The start's own collections: `ch_layout` (one document, `chronicle`: the layout's number,
  `Layout.Number`, 1), `ch_epochs` (`security` and `indexing`: `value`), `ch_users` (under the user's id: login,
  enabled, admin, credential hash; a unique index on the login), `ch_targets` (under the owner's id: profile, epoch),
  `ch_profiles` (under the profile's name: space, policy, descriptor) and `ch_spaces` (under the space's id:
  descriptor). A descriptor is kept as its JSON text and compared as a JSON value. A stored document that cannot be
  read is a `StorageFailure` of the class `Fault` (state `stored-row`), never a default.
- **`AccessEpochs`.** `security()` and `indexing()` are each a unit that only reads; it waits for no unit that
  writes, of this process or another. The security counter advances in the unit of the change it counts
  (`Epochs.secure`): changed projection rows, removed browser sessions, deleted staged generations, and effective
  indexing changes. Effective Chronicle preference changes advance the indexing counter in that same unit. On a database
  that no start laid out a reading is a `StorageFailure` of the class `Fault` (state `store-layout`), and
  `security-state` on a laid-out store without the counter.
- **`ArchiveLifecycle.start`.** The database is laid out as a store of units; a store of another layout number is
  refused, `migration-required`, before anything of it is made. The catalogue's collections and indexes and the
  shared accounts' collections are made where missing. The directory installation and the authorization projection
  commit together: a serving process may still hold the previous declaration, but reads the live projection to gate
  tokens, claims and sharing. Each new user gets its target in that commit, so no enabled user can lack a target.
  Existing users keep their targets. A changed login, credential or enabled flag advances the security epoch; a new
  user does not. Active imperative accounts are enabled exactly while the master switch is on. The preferred profile
  and space, at most one of each, are registered or compared (`config` on a descriptor mismatch).
  Only this installation is limited by the size of the directory. It does not write jobs or sources. A size refusal
  leaves the installation unchanged and the server reports `stage=migrate code=unit-too-large` without account data.
  After installation, queue repair scans job keys by ID in batches of at most 500, fewer under small unit
  limits. It ends jobs of older revisions and queues their excess window cleanup; it fills missing claim-order
  values without changing existing ones. After an interrupted pass, the next start scans again and skips jobs already
  repaired. A repeated start without account changes, invalid sessions or repairs does not move the head.
  **A collection that exists with a collation of its own** is refused
  where the start makes the catalogue's collections, a `StorageFailure` of the class `Fault` (state `store-layout`),
  and the unit does not run: the keys of this storage compare as their bytes, and under another collation two ids
  that differ can be one key (the runtime's `Direct.ensure`).
- **Accounts.** `MongoAccountUnits` joins the shared account adapter and Chronicle's user projection in the same
  unit. A successful credential pin participates in the runtime's commit fence, even without any other write.
  Required epoch writes cannot be abandoned while committing the account change. `RunAuthorization` checks a browser
  credential and reads the security epoch from one snapshot. An enabled
  reader can read its own sources and those of enabled users in a shared group; indexed reads and claims consult
  the source owner's preference in that same unit. `MongoOwnerMutations` uses the account unit for receipts,
  sharing, invitations, retries and credential changes. A refused attempt rolls back its single-document writes,
  including the shared adapter's, before recording a refusal. Receipt replay never returns a token secret.
  `MongoOwnerReindex` captures a fixed cohort in its receipt's unit. Its runs start from a root and do not reuse
  another run's work. Publication completes the exact member; it fulfills source-level retirement once even if a
  newer revision superseded the member. A same-space profile switch moves the target without queueing backfill.
  The owner's mass retry of its failed jobs (`OwnerRetry.massPlan`, `OwnerRetry.mass`) selects what the bulk retry
  selects and queues every selected job as the bulk retry queues one. A job whose recorded failure is
  `annotation-decision-unmatched` gets another run and no recorded failure and is a member of a cohort under the
  request's id, kept in the documents of a rebuild's cohort (`Rebuilds.renewed`) at the owner's target profile and
  epoch as they stand: the mass retry moves neither, so its members can stand at target epoch 0, where no rebuild's
  member stands. The worker and the publication therefore ask for the member of a job's run at every target epoch
  (`Rebuilds.exact`: the run of a member takes no other run's work and reads nothing of its source's publication)
  and read every member of a session at the claim's target (`Rebuilds.requiresRoot`, `Rebuilds.published`): a
  session has one more each time a mass retry renews a job of it, and the first publication at their revision or a
  later one, by whichever job, is a root that fulfils every member still waiting and retires the session's earlier
  publications once. The plan's hash is the contract's formula (`CONTRACT.md`, "Mass retry of failed indexing
  jobs"), and the apply refuses in the port's order (`OwnerUnit.massRetry`). A request id under which a cohort's
  request of the owner stands is, where a job is renewed, the storage's own failure of class `Fault` (state
  `cohort-request-held`), raised before the first write. `MongoMassRetryTest` holds what the contract cases cannot
  show on this storage: the order of the refusals and what a mass retry leaves, each with the one state planted that
  the contract's case makes by a process of another embedding space, the hash against the formula, the cohort's
  documents beside a rebuild's and the two kinds of job as the unit stores them, that failure, what a renewed run
  takes and reads at target epoch 0 and above, a later revision's publication that fulfils a waiting member, the
  purge of a source with members of two requests, the two counts of the apply's bounds, and, of a session with
  several members at one target, that an earlier revision's publication retires no member of a later revision, that
  a job which is no member publishes a root and reserves that root's retirements at its start while a member of its
  revision or an earlier one waits, whichever member a read answers first, and that the reservation of its switch
  counts a document for each member, where the documents alone bind.
  The owner-wide write inventory is:

| Operation | Class and deciding write | Production size ceiling | Owner/operator answer if refused |
|---|---|---|---|
| Rebuild | (c) `MongoOwnerReindex.rebuild`: target, rebuild record and receipt (3 documents/5 entries); each head adds a job and a member (2 documents, 8–10 entries), each additional obsolete unfinished job 1 document/7 entries, plus actual ended-window work. | 12,498 sessions with new job rows (documents first); 11,110 replacing fresh queued rows (one changed waiting key); 9,999 replacing rows whose state changes (both queue keys); the latter two hit index entries first. Obsolete jobs or window work reduce these ceilings. | Browser `too-large`. |
| Same-space profile switch | (c) `MongoOwnerReindex.switch`: target and receipt (2 documents/3 entries), 1 document/7 entries per obsolete unfinished job, plus ended-window work. No backfill or pin retirement. | 14,285 obsolete jobs without window work (index entries first). | REST 413 `too-large`. |
| Mark old publications retired | (c) `Rebuilds.admitRetirements` checks every source before the owner rebuild commits, and `Rebuilds.admitRenewals` every source whose job a mass retry renews before the mass retry commits; the worker checks the same limit before staging. `Publication.admitRetirement` reserves 7 documents and the index entries of a root switch including its member and lineage marker, plus 2 documents/2 entries per allowed tag, and 1 document/3 entries for each further member of the source that waits for the same publication (a mass retry adds one each time it renews the source's job). Nothing is reserved for a root that retires no publication and writes its one member alone: that is an ordinary root's switch with one document more, checked at the switch as every publication is. `Rebuilds.published` adds 2 documents/4 entries per old pin in the switch. | 496 old publications of one source (documents first, with 12,000 tags reserved), one fewer for every two further members that wait; not a limit on the owner's total pins across independent sources. | The entire rebuild or mass retry returns browser `too-large`; no cohort member or receipt is committed. |
| Remove retired rows | (b) `Retiring.step`: up to 500 keys per unit, further cut by both bounds; its marker moves in the removal's commit. Ordinary replacement keeps the old pins readable. | No archive-wide size ceiling. | A later pass picks up remaining markers. |
| Bulk failed-job retry | (c) `OwnerRetry.failed`: receipt (1 document/2 entries), one replacement (1 document/7 entries) per eligible job. Keeps accepted and partial work. | 14,285 jobs (index entries first). | REST 413 or browser `too-large`. |
| Mass retry of failed jobs | (c) `OwnerRetry.mass`: receipt (1 document/2 entries), one replacement (1 document/7 entries) per selected job; for each renewed job also its member (1 document/3 entries), and the request once where a job is renewed (1 document/2 entries). A re-queued job keeps accepted and partial work; a renewed job's new run takes none. The retirement that a renewed job's publication makes is reserved as well, where it retires a publication or writes another member that waits ("Mark old publications retired"). | 14,285 jobs when none is renewed; 9,999 when all are (index entries first). | Browser `too-large`; no job is queued and no cohort or receipt is committed. |
| One job retry | (c) `OwnerRetry.one`: the job and receipt plus all kept window and kept-chunk rows (1 document/1 entry each). | 24,998 window and chunk rows (documents first), e.g. 12,499 windows with one chunk each, or 1,470 with 16 each. | REST 413 or browser `too-large`. |
| Revoke every session | (c) `Accounts.revokeSessions` and `AccountWrites.effects`: 2 documents/4 entries per session (deletion plus epoch advance). | 12,500 browser sessions (documents first) for revocation alone, fewer alongside other writes in the same unit. | Account REST 413 `too-large`; the operation does not take effect. |
| Revoke every token | (a) `Accounts.revokeTokens` under `OwnerTokens.Gated`: no writes; current owner eligibility gates each token. | No size ceiling for this operation. | No size refusal. |
| Delete group | (c) at the port: `MongoOwnerMutations.Owning.deleted` removes members (1 document/3 entries each) and writes group deletion, marker, epoch and receipt (4 documents/5 entries). (b) `Sharing.clearDeleted` removes up to 500 retained invitations per unit on the durable marker after they are already hidden. | 24,996 members at the port (documents first). Browser rules admit at most 199 members: fewer than 100 at invite creation and at most 100 more open invitations. | Beyond the port ceiling, browser `too-large`; invitation history does not count towards it. |
| Shared start installation | (c) `LifecyclePorts.install` and shared `Accounts.install`: see cost below. | E.g. 8,331 newly declared users on an empty store; 25,000 configured token row changes alone; 12,500 swept sessions alone (documents first). | `stage=migrate code=unit-too-large` (no account data); startup ends. |
| Queue repair at start | (b) `QueueStart.repair`: up to 500 job keys and 4,096 deleted window/chunk rows plus a cleanup list per unit, smaller under scaled bounds. Restarts traverse again, skipping already repaired jobs. | No archive-wide size ceiling. | A later start can resume after interruption. |
| Sweep expired enrollments | (c) Shared `ImperativeRows.deleteExpiredEnrollments`: one document/four entries per expired row, in the same unit as every request that runs the sweep: a valid signup, enrollment inspect and redeem, and the directory-scoped administration (the lists of users and of enrollments, approve, reject, enable or disable, reset, invite, revoke an enrollment). | 25,000 expired rows when sweeping alone (both limits); less when the request also writes. The store holds at most one enrollment a username, only an administrator creates one, and each of these requests sweeps what has expired, so the limit is met only when more than that many invitations expire between two of them. | Account REST 413 `too-large`; no sweep prefix commits, so repeating the request does not clear the backlog: that needs an authorized offline clean-up of the expired rows. The nine boundary cases do not cover this sweep at scaled limits. |
| Purge one session | (b) `PurgedSources.mark`: the source's tombstone, the cleanup marker and the security epoch (three documents), and, where there are such, the published scope, the ingest's ownership document and the open upload attempt ended `Aborted` (one each, three more), so at most six documents, and the receipt of the owner's request is the seventh; the unit's admission counts those six; `PurgedSources.step` removes dependent rows with the cursor retained until they are gone. | No archive-wide size ceiling. | Logical purge takes effect first; maintenance resumes erasure. |

These are size budgets, not timing guarantees. MongoDB's unit budget is 25,000 documents and 100,000 index entries;
32 MiB is the ingest adapter's batching budget, not an aggregate runtime limit. Individual documents and concerns
such as publication tags can have separate byte bounds. Journaled job replacements include old index keys that
change as well as the new keys. Rebuild and switch window work counts removed windows/chunks and one cleanup entry
per ended run with work left; the limits quoted for jobs with no window work do not include that extra work.

**Startup write budgets.** Accounts install once and atomically; the archive queue is a separate, resumable pass.
In the installation, let `L` be the layout, epoch initialization and registration writes (at most six); `F` the
fingerprint rows written; `P` the changed user projections; `U` the new targets; `E` one epoch write if an existing
user's login, credentials or enabled state changed (otherwise zero); `T` configured-token inserts, replacements and
deletions; `R` any excess retained revoked issued-token rows pruned on a fingerprint change; and `S` swept browser
sessions. The unit charges:

- **Documents**: `L + F + P + U + E + T + R + 2S`.
- **Index entries**: `L + F + 2P + U + E + 3(T + R) + 4S`.

There is no term for groups, memberships, sources, revisions or publications in this unit, and none for jobs unless
the start retargets owners to another embedding space: then the retarget's target, job, continuation, change-record
and cleanup writes are charged to this same unit ("Atomic second-space start (MongoDB)" below gives their cost). Two
index entries are charged beyond the formula: one for each changed login, and one for each configured token replaced
under the same id with another digest (the removed key). When fingerprints
change, `F` is the union of declared and retained declarative identities, including unchanged ones; otherwise it is
zero. The authorization projection and epoch must commit with this change so a stale serving process cannot grant
access using the previous projection. A new enabled owner gets its target in that same commit. `S` counts all sessions
made invalid by removal, disablement, ineligibility, a changed password identity, or turning off imperative accounts,
plus expired sessions even with an unchanged declaration. A login change alone does not invalidate sessions whose owner
and password identity remain the same. Unchanged configured tokens are not rewritten; there are at most 100 active
issued and configured tokens per owner together.

Documents bind each installation term first under the production limits: in isolation `F`, `P`, `U`, and `T + R` each
have room for 25,000 rows, and `S` for 12,500 sessions. The terms share the budget: 8,331 newly declared users on an
empty store (`L = 6`, one fingerprint, projection and target each), 12,499 existing declared users changing their
projection and fingerprint with one epoch write and no sessions, or 12,497 sessions with five other writes. Scaled
cases check new users, token changes and a session sweep at and beyond their limits. If refused, use the previous
directory if it still fits. That does not help if expired sessions alone exceed the bound: there is no batched shared
installation or operator command. An offline, authorized database repair must remove enough invalid session rows.
Large declaration changes can be split only where intermediate declarations preserve the desired access rules and the
surviving fingerprint set fits every changed declaration.

A separate queue repair unit charges `J + W + M` documents and `5J + W + M` index entries: `J` filled or superseded
jobs (at most 500 keys read), `W` removed window/chunk rows (at most 4,096), and `M` one cleanup list if needed.
That's at most 4,597 documents and 6,597 entries per batch, regardless of archive size; the start uses as many batches
as needed. It writes no source, revision or publication. `reseedClaimOrder` is a separate operator command, not startup.

A refusal aborts the transaction including its receipt; no earlier owner mutation unit exists. A rebuild with an
oversized member retirement is refused before it changes the target epoch, the jobs or either receipt, and a mass
retry with one before it queues a job or writes its cohort or its receipt. If a worker
with smaller limits takes a previously accepted claim, its check refuses before writing a staged marker. Physical
cleanup begins only after the atomic switch. REST `too-large` is HTTP 413 with detail
`the request changes more than the store takes in one unit of work`. The browser socket sends a request-correlated
error with the same code and detail (no HTTP status on a socket frame). A fresh token's job request still consumes
its in-process job budget even if the storage unit refuses it; that budget is not a storage write.

The account HTTP handler gives that same 413 to a storage size refusal. Under production limits:

- `GET /api/account/v1` and `GET /api/maintenance/v1/profile-switch` only read. `POST /api/account/v1/login`,
  `/logout`, `/tokens`, `/tokens/{id}/revoke` have bounded writes; none can reach this size refusal.
- `POST /api/maintenance/v1/profile-switch` can reach it. The shared indexing routes (`GET` and `POST` of
  `/api/account/v1/indexing` and `/api/account/v1/admin/indexing`) cannot: reads or a single owner's choice and epochs.
- Under `/api/account/v1`, the imperative `POST /recover`, `/profile/password`, `/profile/totp-required` (turning
  it on), `/admin/users/{username}/enabled` (disabling), and `/enrollments/redeem` (reset) can reach it when revoking
  sessions.
- Every imperative route that runs the shared sweep of expired enrollments can reach it during that sweep (one
  document/four entries per expired enrollment; at most 25,000 in the sweep alone, both limits): a valid
  `POST /signup`, `/enrollments/inspect` and `/enrollments/redeem`, and the directory-scoped administration:
  `GET /admin/users` and `/admin/enrollments`, `POST /admin/users/{username}/approve`, `/reject`, `/enabled` and
  `/reset`, `POST /admin/enrollments` and `/admin/enrollments/{enrollment}/revoke`. The sweep and the rest of the
  operation share the unit: a refusal aborts both, no deletion commits, and repeating the request does not clear
  the backlog (an authorized offline clean-up of the expired rows does). The limit is met only when more than
  25,000 invitations expire between two of these requests.
- The remaining imperative routes cannot reach it: `GET /policy` and `/profile`; `POST /profile/email`,
  `/profile/totp` and `/admin/users/{username}/admin`. They read or change a bounded number of rows.
  PostgreSQL's failure classifier never raises `unit-too-large`, so this branch leaves that backend's answers unchanged.

Statement counts and timings below that predate account integration are baseline measurements: authorization and
owner preferences add indexed lookups. The profiler suites check the actual statement sequences.

**Content, Find and the context of a message** (unit C1 of the build; `MongoContentRows.scala`, `MongoContent.scala`,
`MongoIngest.scala`, `MongoReads.scala`, `MongoFind.scala`). Built: `SessionArchive.ingest`; of `SessionReads`
`session`, `readSession`, `messages`, `pageChunks` (its frame: the page of a generation's chunks is the
publications'), `locateMessage` and `statuses`; `MessageSearchReader` and `ContextReader`; and what a claim reads of
its revision (`Content.claimed`).

- **Seven collections.** `ch_sources` (`<source>`: owner, source key, head, `tombstone`, the producer's session id,
  and the published generation that a publication's switch sets; the indexes `keyed` on owner and source key,
  unique, and `produced` on owner and producer), `ch_revisions` (`<source>/<revision>`: binding, the revision that
  began its epoch, the count of messages, the files, the message chain, the latest time of its messages, what its
  description costs a read, and the request without messages and files as its JSON text; written once),
  `ch_receipts` (`<source>/<request id>`: canonical request digest, revision and job id), `ch_messages` (`<source>/<base>/<position>`: a message without its text,
  its id and its role also as fields of their own, with what a read charges and cuts by, and `bytes`, its own size in BSON;
  the index `named` on epoch and message id, and `sizes` on key and `bytes`, which a clean-up reads alone), `ch_message_pieces`
  (`<source>/<base>/<position>/<n>`: the text), `ch_raw` (`<source>/<base>/<file>/<byte>`: strides of 1 MiB) and
  `ch_ingests` (`<owner>/<source key>`: who owns the content that no revision holds). An epoch is the content of
  revisions that each extend the one before; it is named by its source and the revision that began it. A revision
  holds the messages below its count and the bytes of each raw file below that file's size, and **every read reads
  a revision below its counts**.
- **A text is pieces**: the bytes of its UTF-8 form in steps of 64 KiB, each byte stored as the code point of its
  number, so that the server cuts and measures a text by bytes (it cuts a string only between characters, and has
  no operator on binary); and beside each step a slice of the text's fold (at most 128 KiB) followed by the next
  12 288 bytes of the fold, the longest fold of a literal that Find takes, so that an occurrence lies whole in the
  piece where it begins. A byte above 0x7F takes two bytes in the store.
- **`ingest`.** A unit that only reads decides (the port's refusals in PostgreSQL's order, or the receipt of a
  repeat) and reads what the request may extend; the content is cut in the process; then the units that may write,
  each of which decides again at its own state before its first write. An ingest that fits one unit (25 000
  documents, 100 000 index entries, 32 MiB of content) is one unit of inserts: content, revision, source, the jobs'
  head switch and the receipt together. **A larger one writes its content in units of its own, each within those
  bounds, and names it in a last one**, so an ingest is bounded by the configuration alone. Meanwhile the document
  of `ch_ingests` says that the source holds content that no revision holds, and no reader finds any of it. An
  ingest that meets that document, of an attempt in flight or of an abandoned one, takes the ownership over in its
  first unit, deletes in bounded units what no revision holds, writes its own content and names it; the attempt it
  took over fails at its next unit, `ConflictWithWriter` (state `ingest-owner`), and is made again by its caller.
- **Uploads and raw files.** Layout 1 adds `ch_uploads` (attempts, indexed by intent, live owner lease, source phase and, for the purge, not cleaned),
  `ch_upload_parts` (accepted part markers), `ch_upload_bytes` (private parts), and `ch_upload_message_ids`
  (duplicate checks across accepted parts). Both private parts and revision
  files use binary pieces of at most 1 MiB. A part larger than a unit is copied under its next ordinal and accepted
  by one marker/lease transaction; an interrupted copy is hidden and the next writer clears it. A commit checks the
  declaration, reserves the ingest's unnamed tail and copies the accepted parts to it in bounded units. Only its last
  transaction switches the head, queues work and records the receipt and Committed phase. Repeating an interrupted
  commit clears the unnamed tail and copies again; the upload sweep clears abandoned contents and forgets old
  noncommitted attempts. Every deletion of unnamed content or of private parts (the sweep, a commit's replay, an ingest's takeover, the
  clean-up of a refused part) is bounded by the unit's bytes as well as its documents and index entries, and counts
  them without reading a document: a piece, a stride, a private part's piece and a name at the largest size their
  writer allows (`ContentLimits.pieceDocument` and `strideDocument`, `UploadRows.NameBytes`), a head at its own `bytes`,
  which the index `sizes` answers by itself. A probe reads at most as many index entries as the unit may delete
  documents, one more (production: 25 001), and no document; the bytes of a unit are the sum of what it selected
  (a document beyond the bound goes alone, as the unit's first), and the unit also writes at most the ownership
  document and the attempt's. A piece counts as its maximum (production: 320 KiB), so a clean-up deletes about a
  hundred pieces a unit, whatever they hold. Nothing of this storage is deployed, so a head without `bytes` is no
  document of it and no path reads one. The unit that names a committed upload deletes no piece, stride, head or name: it removes the ingest's
  ownership document and the job checkpoints that the naming supersedes, documents of bounded size; the attempt's
  private parts are removed in the units of the sweep's clearing that follow at once, and a storage failure of those
  leaves the rest to the sweep. The document of `ch_ingests` also names the upload whose
  copied tail the source holds (`uploadTail`) until the clearing that removes it has ended, so that the sweep
  keeps that upload's maintenance, also when another writer took the ownership over and stopped. A part that is
  refused after some of its units committed (a lease that ended, a lost race) answers the refusal that ended it,
  whatever its clean-up meets: the clean-up of that writer's pieces and names is attempted once, in units of its own,
  and a storage failure of one of them (a conflict with another writer included) ends it. What stays is read by
  nothing: a piece is read only under the writer that the marker of an accepted part names, and a name counts only
  where its writer is that one, so the copies of a writer that stopped, or whose clean-up failed, remain only until the
  attempt's terminal clean-up (the sweep) and are never a part. An attempt that has ended keeps its receipt and
  digests, and no resumable hash state, which holds up to 63
  bytes of the raw. A delta's parents that name base messages are looked up in batches of 512 ids a read unit; an id
  longer than a message's is looked up in the base's raw records only. A raw window seeks the piece covering its start and reads the following pieces up to its
  end, clipping both edges. Each window judges the session and visibility again in one snapshot.
  **A purge and the files.** The unit of the purge tombstones the source and ends its open attempt `Aborted` with the
  failure `purged`. Nothing of the source's files is readable from that commit, by two checks that read different
  things. A raw byte (`raw`, a manifest, a pin, a window) is read only for a source that `Sources.readable` answers,
  which refuses a tombstoned one: that is the one predicate for the raw files. A staged byte of an upload is read
  only by that upload's commit, in units that only read, each of which first reads the attempt and refuses one that is
  not writable, so an `Aborted` attempt reads nothing. A unit of a commit that writes (the copy of the parts into the
  source's unnamed tail, the naming) checks, in the unit, the attempt, the source (a tombstoned one is `gone`) and
  that its attempt still owns the ingest's ownership document, which the purge removed. Writing units are serial
  across processes through the store's head, so a unit that began before the purge committed conflicts with it, one
  that begins after it meets these checks, and no unit of an upload writes after the purge: that is the fence.
  `deletePurged` then removes the rest in units of its own: one call of the uploads' clean-up takes, under one budget
  of documents, index entries and bytes for the whole unit (a piece, a stride and a revision row at the largest size
  their writer allows, a head at its stored `bytes`, none read), the source's revision rows, pieces, heads and raw
  strides and then the staged parts, bytes and names of the first attempt of its key that is not cleaned, and marks
  that attempt cleaned (one document more) when its staging is gone. A unit that wrote something ends there, the batch
  that took the last of the files included, so no unit removes more than `unitBytes` of files and content together,
  nor more documents and index entries than a unit may write (`UnitBounds`), and a stopped pass is resumed by the next
  with nothing repeated. Nothing is held back for an attempt that is not there; where there is one, the mark costs
  `UploadRows.CleanedWrite` index entries (the document's, and one more for the changed key of `uncleaned`: both its
  old and its new value, as the storage counts a changed key), and ending it in the purge's unit `UploadRows.EndedWrite`
  (`source_phase` and `owner_lease` change). A unit that wrote nothing and still finds a row of the files left, because its
  bounds take none, fails as a fault of the configuration (`unit-bounds`), and the marker stays: it is removed only when
  no row of the source is left. One row cannot be split, so a row whose counted size alone exceeds the cap is deleted
  alone, as its unit's only deletion; at production's limits it cannot occur: the cap is 32 MiB (33 554 432 bytes) and
  the largest counted size is 16 MiB (16 777 216: a revision row or a head, one document), against 320 KiB for a piece
  (`2 * 65 536 + 131 072 + 65 536`), 1 088 KiB for a stride and 4 096 for a name. The attempt is found by the index `uncleaned` (owner, source key, cleaned), which examines
  one entry whatever the cleaned history of the key holds. What stays is the attempt's document, its receipt and
  digests (see above). `MongoFilePurgeTest` (11 cases) holds each sentence.
- **Mongo external file placement.** The same raw, upload and maintenance contracts run on the native
  and immutable-byte placements on owned MongoDB. External ingest joins its prepared raw objects to the same
  revision/head/job/receipt switch; uploads join the ordinal and bounded SHA state to their private extent tail and
  promote it at commit without another raw copy. Reads authenticate containing blocks after rejudging access and
  checking the pin, and do not consult native strides. Purge and upload sweep use a committed erase claim, physical
  erase and committed acknowledgement; a busy shard defers cleanup. Existing prefix extents and committed receipts
  stay. With `F` files, `P` nonempty deltas and `D` new objects in the switch, the placement adds `2F+P+2D` writes
  and `8F+2P+6D` index entries (both images for replacements) to archive naming; on upload commit `D=0` whatever
  the number of parts. For an ordinary first ingest with one object per nonempty file, the 25,000-document unit
  admits up to 4,999 such files (`5 + 5F`); other companion costs may lower that bound. The shipped 16-file default
  fits. An over-budget request is refused before preparing bytes. Root admission and collection registration at
  start, selection, real disk acceptance and recovery of strictly unnamed bytes are not built here. The archive
  retains one payload-free object fence per erased object, one fence per owner/file generation, and its slot,
  tail, epoch, segment and purge cursor rows; this integration does not compact them.
- **The reads.** One unit that only reads, of one state, which waits for no writer; a read that can return indexed
  content reads the indexing epoch again in a second unit and is `unavailable` when it moved. Every charge is made
  of stored numbers, or of numbers that a statement computed, before the statement that fetches what was charged.
  A page of messages reads the numbers of its positions, is cut and charged by them, and then reads the heads and
  the pieces by two ranges of keys. A status page admits owners before counting, paging and charging live jobs. Find is
  statements over the pieces' folds that the server matches by bytes, in the order of the keys. The context of a
  message is computed in the process from numbers: whether a byte continues a scalar, and what a part of a text
  measures; of a message it fetches the parts of the text that it charged, the id and the role (which the rules of
  a request bound: 256 and 64 UTF-16 units), and nothing of its other fields, which no rule bounds. Every statement
  of a read under an admitted budget, and of Find and the context whatever their budget, is ended after 5 seconds
  (`DeadlineExceeded`; `deadline` from the two), the reads of the reader's user and of the indexing epoch among
  them.
- **Other than on ClickHouse.**
  - Nothing is staged: a revision's content is written inside units. So a unit of an ingest lasts as long as its
    content takes to write, the process's other writing units wait behind it (a renewal of a lease among them),
    and of two processes' open units the one that ends later is refused and its ingest made again by the caller
    (`StoreUnits`: 20 times): a large ingest beside a second process that commits often can use its repeats up and
    is then answered as an unavailable store. Two ingests of one source that are both larger than a unit take the
    ownership from each other until one of them names its revision or one caller's repeats are used up.
  - What an abandoned attempt of a large ingest wrote (a process that ended between two of its units) stays, read
    by nobody, until the next ingest of that source deletes it or the purge of the source removes it. Nothing else
    sweeps it.
  - One document holds 16 MiB (`MongoStore.DocumentBytes`). A text and a raw file are cut and have no bound of
    their own; a request whose revision's document (the request without messages and files) or one of whose
    messages without its text would measure more is refused whole, `UnitTooLarge` (states `revision-row`,
    `message-row`), before anything is written. On ClickHouse a revision's row holds 11 MiB; PostgreSQL has no
    such bound.
  - Not stored, because no member that is built here reads them: the fragments of the lexical projection
    (`ArchiveProjection.fragments`, which `ingest`'s port states and the archive index reads) and the keys of raw
    records (which uploads read). The first would be a collection keyed as the pieces are, the second one keyed
    `<source>/<base>/<record>`. Nor the archive projection of a head and the digest state of a raw file.
  - A source is removed by the owner's purge (`PurgedSources`), which sets `tombstone`; it is read by its owner and
    by the readers that `Users.canRead` admits. The raw files' port is `MongoRawStore` (the uploads' part below).
  - The rows that a context read charges between its view and its excerpts are those of the storage on
    ClickHouse, not PostgreSQL's (the port leaves them to the backend).
- **What does not hold, as on ClickHouse.** Find has no index: it reads every fold of the revision past its cursor
  until its page is full, half a GiB of folds a second in the run below, and answers `deadline` for a revision
  whose folds take longer than 5 seconds. A status page's count reads every key of the reader's jobs in their
  index, and a page at an offset skips the keys before it.
- **What it costs** (`MongoContentMeasurement`, run by hand on an owned server under production's limits; one run,
  load 90 to 106; medians of 51 ingests and of 21 reads). An ingest of 20 messages of 300 bytes: a first revision
  16 statements, in a unit that reads and one that writes, 28 ms; an append of two messages 20 statements, 21 ms.
  10 000 such messages: one unit of 20 004 documents, 1.0 s. 100 101 messages without a text: 6 units, 2.2 s. 50 000 messages of 1 KiB (121 MiB of texts and raw): 9
  units, 7.7 s. One message of 20 MiB of two-byte letters with as much raw: 4 units, 1.2 s. `session` 3.9 ms; a
  page of 100 messages 7 to 9 ms, at any position; `locateMessage` 2.3 ms; a status page 4.4 ms; the message of 20
  MiB read back in 166 ms. Find over 50 000 messages (59 MiB of folds): 126 ms where no message matches, 105 ms
  for a page of every 500th, 5.8 ms where every message matches. The context of a message, 2 048 bytes a side
  across four messages or 64 bytes a side inside the message of 20 MiB: 10 ms.
- **Find at production shape** (`MongoFindMeasurement 12000 24000`, owned MongoDB, three reads per case).
  The same largest session had 54,416 messages, 150,657,426 UTF-8 text bytes and 55,266 pieces holding
  155,265,426 fold bytes including overlap. The archive grew from 12,000 sessions / 1,407,404 messages /
  4.88 GB of text to 24,000 / 2,760,404 / 9.62 GB (23,701 sessions under one owner). This was synthetic
  transcript content, not a transfer: no raw archive, embedding pieces, job history or concurrent writes.
  Planting took about 3 min 23 s and 6 min 31–38 s respectively. Find now coalesces matching pieces while
  reading the cursor and does not send their shared key prefix; it still seeks past a message when
  duplicate pieces fill a batch, rather than scanning past the real lookahead to fill a larger speculative batch.

  | Read of the largest session | Fold statements | Fold keys and docs examined (each) | Fold response bytes, before → after | Port median ms at 12k / 24k, before → after |
  | --- | ---: | ---: | ---: | --- |
  | Absent | 1 | 55,266 | 302 → 302 | 109 / 173 → 99 / 124 |
  | Final hit, published pin | 1 | 55,266 | 401 → 355 | 149 / 229 → 144 / 93 |
  | Short dense page | 1 | 101 | 10,393 → 5,747 | 6 / 8 → 7 / 5 |
  | Sparse | 1 | 55,266 | 5,392 → 3,046 | 123 / 113 → 138 / 99 |
  | Duplicate-heavy page with a distant lookahead | 14 | 55,182 | 49,517 → 28,633 | 122 / 140 → 113 / 97 |
  | Continuation of that page | 1 | 54,188 | 401 → 355 | 98 / 83 → 83 / 75 |

  The profiler counts include further batches (zero `getMore` here). Adding the unrelated sessions changed
  neither keys nor documents examined, for any of the measured Find reads. An exhaustive search of the
  remaining pin examined one key and one document per remaining piece in these runs; a sparse continuation
  cut that from 55,266 to 28,519. The frame uses four queries (plus a generation and two epoch reads for an
  indexed pin), and a nonempty page one query for its IDs after charge. These timings are observations at a
  one-minute load of 77–95 before and 53–90 after, not a speedup or a latency bound. Response bytes are not
  bytes examined; for example, the first absent scan at 24k recorded 316 MB of physical reads after the
  change and returned 302 bytes from the scan.

  A deployment of this shape gets exact pinned pages for the measured reads, including absence and the
  last hit. On this fixture with scaled statement allowances, absence returned whole `deadline` at 10 and
  50 ms, and answered exactly at 250 ms and 1 s. The unchanged production allowance is 5 s per statement;
  the 45 s snapshot bound can shorten it, and there is up to 5 s of client answer margin and up to 30 s of
  admission wait per snapshot (a separate one for the final indexed epoch check). This is not a five-second
  bound on a call and no message-count cutoff is promised. Storage expiry is `DeadlineExceeded`, answered
  by Find as `deadline`; an indexing fence mismatch is `unavailable`. A short caller budget or an excess
  over the unconditional 64 KiB locator ceiling, including the lookahead, is whole `read-budget`, before
  IDs are fetched. Neither refusal returns a page or a cursor.
- Tests: the legs `ArchiveMongoTest` (10 cases), `SessionReadsMongoTest` (33), `SessionReadsBoundaryMongoTest`
  (2, one of them an ingest of 100 101 messages), `SessionMessageSearchMongoTest` (15) and
  `MessageContextMongoTest` (15), declared in `MongoContentLegs.scala`: the contracts' cases whose parts this
  storage states. `MongoContentRowsTest`: each document field by field, a document that is not this store's
  (`stored-row`), who may read a source, the ranges of keys, what a document measures, and a revision cut and read
  back. `MongoIngestTest`: what a first revision, an append, an equal and a replacing revision write; the refusals
  and the replay; the jobs of a head switch, and that it reads none of the finished jobs of its source's history;
  the decision of the unit that writes; two stores; the bound of a document at its last byte; a message of 20 MiB;
  and an ingest larger than a unit under small bounds: its units, an attempt abandoned for a source that exists and
  for one that does not, a take-over that asks nothing of a head that no revision may extend, a take-over between
  two units in one process and with two stores, and that every unit decides again. `MongoSessionReadsTest`: who
  reads, the views, the charges and that the statements before a charge answer numbers, pages across the appends
  of an epoch, the status page, the last step, a read beside a writer and beside an ingest in flight, a claim's
  reads and that its reader refuses a message beyond the fetch's budget at every read, octets that are no UTF-8,
  the bound of an admitted statement, the read of a view's generation among them. `MongoFindTest`: Find over
  generated texts and literals against the port's rule and the context over generated anchors and budgets against
  the in-memory reader, in texts of many pieces; a message of megabytes, and one whose other fields are megabytes;
  one state while a revision lands; the costs, the bounds and `deadline`. No case waits for the server to end a
  statement at its bound: a case holds a read's unit beyond its store's bound of a unit instead. `CaseSeam`
  (`MongoIngestTest.scala`) is a case's place before a named unit or inside it before its commit.

**Jobs: the queue, its claims, the operations of a claimed job and the records of a failure** (unit C3a of the build;
`JobDocs.scala`, `MongoAttempt.scala`, `Authority.scala`, `Claims.scala`, `ClaimOperations.scala`, `Records.scala`,
`QueueStart.scala`). Built: of `JobClaims` both claims; of `SessionArchive` `defer`, `renew`, `authorizeModelDispatch`,
`progress`, `fail`, `holdTransient` and `holdProvider`; of `ArchiveLifecycle` `reseedClaimOrder` and what a start does
with jobs (`JobPorts.startJobs`). The annotation ledger and the accepted work (`IndexCheckpoints`) are the second part
of the concern, in files of their own (`CheckpointPorts.scala`). Every rule is the ports' own (`ClaimRule`,
`FailureRecord`): the storage reads the facts in a unit, asks, and applies the answer.

- `ch_jobs` holds a document a job under the job's id, and `JobDocs` is the one object that writes it (`put` a job
  whole, `putLeased` a job whole only while its lease has not ended at the write, `queued` a new one, `superseded`,
  `reseed`): the ingest's head switch, the claims, the operations, the records, a publication's switch and the
  start change a job through it. A document whose order keys are not its job's is `stored-row`, as one without a
  field is. Beside the job's own fields (source, owner,
  profile, run, revision, state, fence, attempts, the end of its lease or hold, its last failure with its stage, its
  window counts, the epochs of its last take, since when it waits and its class; a time in microseconds, what a job
  lacks as null) each write derives two order keys (`sized`: Queued with a window count; `since`: the time since
  which it waits, the largest number for a job without one) and what the job costs a status page as it is kept and
  as it is shown parked. Four indexes, each over every job (the runtime has no partial index): `key` (source,
  revision, profile; unique), `queue_today` (state, profile, owner, source), `queue_waiting` (state, profile, sized,
  bulk, since, source) and `owner` (owner, `_id`). A renewal and a progress report change no key of any.
- **Job visibility.** Every job selection uses the same snapshot anti-join on `ch_purged_sources._id`. It costs
  one indexed probe per candidate examined; no statement names the purge backlog, nor scans unrelated markers.
  A single indexed existence probe allows a batch of reads to use the ordinary hinted cursors when the queue
  is empty. With pending markers, the server chooses the aggregation plan and filters out purged jobs before
  counting, paging or applying claim probe limits. Only `deletePurged` visits hidden job rows as cleanup cursors.
- **The judging instant** (`JobDocs.judged`). The store's clock has whole milliseconds, and so has every stored end
  of a lease or a hold. A unit judges them a microsecond after its reading of the clock, and counts a new end from
  the reading itself: an end that equals the reading has been reached and passed, so a lease of no seconds has ended
  for the next unit while the clock stands, as in the in-memory archive. Every concern that judges a lease or a hold
  judges it there.
- **A claim's authority** (`Authority`, `Standing`) is four documents of one state, each read by its id: the job,
  its source, the owner's user and the owner's target, with the owners' indexing and the profiles the deployment
  executes. The source stands for the revision, whose document is written once and never changed. A unit judges
  the claim's lease at its judging instant. No other unit takes effect between a unit's reads and its writes, so
  the job it writes is the job it read; but a lease ends by the clock and needs no writer, so **an operation that
  writes the job on the strength of the claim's lease judges the lease again at the write itself** (a renewal, a
  progress report, a deferral, a failure's record): its statement writes the job only while the job is Running
  under the claim's fence and run and the stored end of the lease is later than the server's clock at that
  statement (`JobDocs.putLeased`: `$$NOW`, which moves on inside a unit). A lease that ends while the unit runs
  leaves the job as it was, and the operation answers what it answers a claim that is no longer current; its unit
  has then sent a write that changed nothing, and ends as a unit that wrote. A parking needs no lease. A claim
  whose attempt this storage did not hand out is refused, `internal`, by every operation that reads the attempt
  (`MongoAttempt.of`).
- **A claim is a unit that only reads, and then units that write only where that read found work** (`Claims`). The
  read asks the users and their targets (two reads by id for one owner, both collections whole for all), then for
  each target profile the Running jobs of the asked owners, whole, with the sources of those the rule can end or
  replace, and the first `ClaimRule.maxProbes` Queued candidates in the claim's order: today's order by
  `queue_today`, the waiting order for each step of the lane by `queue_waiting`, where a step that admits several
  classes or sizes is a merge of at most six ranges of the index and no sort; then the sources of the Queued jobs
  found. A Queued job of a source with a Running job is offered only where the rule ends that Running job
  superseded in the same state, so a unit that ends a job takes the job that waited for it when that is the rule's
  first. `ClaimRule` is asked over exactly these jobs. A poll that finds nothing writes nothing. Otherwise one unit
  ends superseded what the rule ends before it selects, where the read found any, and one unit ends the
  lease-exhausted jobs and takes the job; each reads the queue again and decides in its own state. The document of
  the revision to take is read outside the units that write: by the opening read, or, where the claim first ends
  jobs, by a unit of its own after they are ended, so that they stay ended whatever becomes of that read and of the
  take. In a process the
  units that write run one after another; between processes the one that ends later is refused
  `conflict-with-writer`, has taken and ended nothing, and its caller makes the claim again. Nothing is ever held,
  so no candidate is passed and no claim ends `Contended`.
- **The operations of a claim and the records of a failure** are one unit each: the authority's four reads and the
  job's one document. A unit that finds its claim no longer current, or nothing to change, writes nothing and moves
  no head. A record keeps the job's fence, so a repeated call finds the job as the record left it and answers the
  record. A provider's record that is repeated is answered as the in-memory archive and the other stores answer
  it: the owner's indexing is asked of a claim whose owner is enabled and has the claim's target (parked, or `Ended`
  where the claim no longer holds its job), and every other claim that is no longer current is answered with its
  record. A hold's end is the unit's reading of the store's clock and the delay. A hold is a try that its deadline
  bounds (`within`): refused `Unavailable` before it begins, or answered, or cut with `OutcomeUnknown` while its
  unit goes on; the same call made again runs after it.
- **A start and the renewal of the claim order.** After installing the directory, a start repairs unfinished jobs
  with their source's heads in bounded keyset pages. `reseedClaimOrder` counts and admits
  live unfinished jobs, reads them whole for classification, then updates those IDs in batches of at most 1 000,
  still in one unit. Malformed job documents fail it before any update.
- **Bounds.** Every unit that can write many documents counts them before its first write and is refused
  `UnitTooLarge` beyond the bounds of a unit: a job written is one document and five index entries, so production's
  bounds admit a renewal of the claim order of 20 000 unfinished jobs. A claim judges at most `JobLimits.running` Running jobs of the owners it asks
  (4096; `internal` beyond, because each decides what the rule may take), so its largest unit writes 4097 jobs,
  and of what the jobs it ends kept for their windows what the ledger's bound of a supersession lets it remove
  (`CheckpointLimits.superseded`, passed by every unit that ends a job); it names at most `JobLimits.asked` owners
  in a statement (1000) and reads more in groups.
- **Other than on ClickHouse.** An operation of a claim judges the lease the second time in the statement that
  writes the job (there: at the commit of its block), and a unit whose lease had ended there has sent a write that
  changed nothing, so the store's head moves on (there: no block is written). A lease of no seconds has ended for
  the next unit at once (there: once the store's millisecond has passed). A claim reads every Running job of the
  owners it asks (there: those the rule can act on), which grows with the jobs in work, and its candidates of the
  waiting order pass by the Queued jobs of owners it does not ask. The renewal of the claim order and a start's
  jobs are bounded by the documents of one unit. A job is one document with its indexes (there: five rows), and a
  time is kept in microseconds.
- What it costs, in statements of the storage's collections as the server's profiler keeps them (`MongoJobCostsTest`;
  a unit reads the store's clock by one statement more, and a unit that wrote ends with its commit): a poll that
  finds no job 4 for today's order (the users, the targets, the Running jobs, the candidates) and 5 for a lane (a
  statement for each of its two steps); a claim that takes a job 13 (the poll's four with the job's source and its
  revision, then the unit: the same reads again, the job's document, the store's head); `renew`, `progress`, `defer`,
  `fail` and a hold 6 (the authority's four reads, the job's document, the store's head), and 4 where nothing
  changes; `authorizeModelDispatch` 4, before account and preference integration. A poll and a reseed each add
  one marker probe. A reseed reads the layout, the live count, the jobs and their owners' targets, then writes its
  nonempty batches and the store head. A claim that finds a Running job whose lease has ended, or of another indexing epoch, reads that job's
  source by a statement of its own, before the candidates. With no pending markers the candidates are read by an
  `IXSCAN` of their index in its order: a read examines the keys it answers, those it passes by (held jobs, jobs
  without attempts left, jobs of owners that are not asked) and at most one more for each range. In that case the
  status count reads only keys; with pending markers the count must read the candidates' source IDs for the join.
- Tests: `MongoJobDocsTest` (the document and its types, the keys and costs a write derives, the writes, the reads,
  and the candidates of both orders against the rule's order and conditions over generated jobs), `MongoAuthorityTest`
  (what each of the four documents must say for a claim to be current), `MongoJobsTest` (two workers of a process and
  two processes never hold one job; a claim's unit that another process overtook is refused and has taken nothing; a
  claim decides again in its unit, and a take that ends a job takes the job that waited for it; the three answers
  of a record with a deadline; a record, a renewal, a progress report and a deferral whose lease ends inside their
  unit; a provider's and a transient record repeated, beside the in-memory archive's answers; a claim with another
  kind of attempt;
  a hold by the store's clock; a lease of no seconds; parking; the bounds of a claim's reads and of its units, and
  the bound of a supersession at every unit that ends a job; a start's step and the renewal of the claim order with
  their bounds), `MongoClaimRuleTest` (over generated queues, a claim of either order does what
  `ClaimRule` says of the whole queue and writes a unit only where the rule changes a job) and `MongoJobCostsTest`.
  Their sources, revisions and jobs are made by the storage's own ingest and its head switch.

**Jobs: the annotation ledger and the accepted work** (unit C3b of the build; `Values.scala`, `Ledger.scala`,
`Work.scala`, `CheckpointPorts.scala`). `IndexCheckpoints` is built as far as the storage on ClickHouse has it: the
ledger of a window's annotation calls with its partial answers, the accepted work of a run with its reuse by content
hash, `publishedContent`, and `windowDecision` where no profile of the claim's annotation identity is registered on
another embedding space. Every rule is the ports' own, in PostgreSQL's order and with its refusals
(`AnnotationAttempts`, `AnnotationPartials`, `IndexCheckpoints`).

- **The documents.** `ch_ledger` holds a document an authorization under
  `<job>/<run>/<budget epoch>/<window>/<attempt>`: the input it was reserved for, the claim's fence, and what its
  answer left (a reason, the hash and the chain of a kept answer, the kept answers before an acceptance). `ch_windows`
  holds a document a window with an unfinished chain under `<job>/<run>/<budget epoch>/<window>`: its partial answer
  and its chain marker; it is there from the window's first kept answer until the window is accepted or its job ends
  superseded, and a discard leaves it without either. `ch_work` holds what a run holds at its coordinates under
  `<job>/<run>/<stage>/<window>/<part>`, its own checkpoint or its reference to another run's, never both, and is
  never changed; its one index, `content` (content hash, source, `_id`), answers the candidates of a reuse. A
  window's ledger, a window's parts and everything of a job are ranges of keys. A document that was not written so
  (a field missing, of another type, of the other kind, a key that is not the document's) is `stored-row`.
- **Values. Nothing is staged.** An accepted answer, a part's vectors and a window's kept parts are text, cut into
  chunks of at most 2^20 UTF-16 units that end inside no character, a document each in `ch_values` under the key of
  the document that names the value (`<job>/work/...` or `<job>/kept/...`) and the chunk's number. The unit that
  writes the name writes the chunks, and the unit that removes or replaces the name deletes them, so a chunk exists
  exactly while its name does: there are no stage ids, no write outside a unit and nothing to sweep. A value of more
  than 16 chunks (`CheckpointLimits.valueChunks`: 16 MiB of ASCII, 48 MiB at the most) is refused before its unit,
  `UnitTooLarge` (state `value-chunks`), before the claim is judged. A reader holds a value to the hash that its
  name states: another value there is a corrupt part, `internal`.
- **Units.** An operation that only reads is a unit that only reads; one that writes is one unit under the
  operation's name. Each judges the claim's authority first (`stale-claim`), then reads what its rule compares and
  decides every refusal, and writes last: a unit that is refused, or finds nothing to change (a rejection repeated,
  an exhausted ledger, the same work accepted again), writes nothing and moves no head. The lease is judged once,
  at the unit's judging instant. `windowWork` and `windowDecision` are a read, and a unit only where the read found
  another run's work to take: the unit decides again in its own state and records the reference, one document.
  `discardCheckpoints` reads and verifies the window's parts outside the writers' order, and its unit reads the
  range again and verifies what the read did not hold. A kept answer, an accepted answer and an accepted part are
  progress of the claim's attempt.
- **The order of reusable work** is the port's: of the checkpoints that jobs of the claim's source and profile
  accepted for the key's content hash, the published lineage's first (one that the run of a version of the lineage
  accepted, of the versions up to the published one, or one that the run of the lineage's root took by reference),
  then the newest revision's. What the root took it took by its coordinates, which its reference names, also among
  the decisions of one run. The lineage is read only where the source has published and there is more than one
  candidate: its versions by one statement, and the root run's references that name a candidate by one range of
  that run's work. The statement selects the candidates (the key's stage, another run than the claim's) and reads
  at most `CheckpointLimits.candidates` of them (256), the first in the order of their keys: what the run itself
  accepted for the content takes no place among them.
- **`publishedContent`** reads the source's published generation and answers it for a claim whose profile and the
  generation's are registered profiles of one annotation identity (policy and descriptor) and whose revision
  continues the published one: the two profiles by their names, the two revisions' extents by one statement.
  **`windowDecision` with a second registered embedding space of the claim's annotation identity is refused**,
  `NotBuilt`, by the read and by the unit, and writes nothing, as on ClickHouse.
- **Discarded embedding parts** may be what a run's staged pieces were written from: the unit that discards them
  has the run's staged generation write its pieces again from the first step (`Publication.invalidate`).
- **What a superseded job kept.** A unit that ends jobs superseded (an ingest's naming unit, a claim, a start, a
  deferral or a failure's record under a newer head) removes what the store keeps for their windows with them,
  within `CheckpointLimits.superseded` documents (4096: windows and the chunks of their kept parts), which it reads
  in the order of their keys and counts before it writes. A job that a worker drove keeps one window, 17 documents
  at the most, so every such unit ends with nothing left. The port does not bound what a caller keeps, so beyond the
  bound the unit removes the jobs before the first that does not fit and lists that job and those after it in one
  document of `ch_window_leftovers` (`_id` the first job's id, `jobs` their ids, not indexed): what it writes for
  the windows is at most 4097 documents however many jobs it ends. What a listed job kept is read by no port (every
  read of a window is under a current claim of its job, and a superseded job has none again), and
  `CheckpointPorts.clearEnded()` removes it, for the maintenance to call until it answers false (the pass of unit
  C4): a call is one read where nothing is left, and else one unit that removes the next windows in the order of
  their keys, at most the bound's documents and no more than a unit holds beside the list's write, and takes the
  jobs that have none left off the list. So a step is within the bounds of a unit, whatever they are, for what
  units of those bounds kept, and removes at least a window; an ending unit writes up to the bound and its list
  beside what ends the jobs, so the bound is to leave a unit that room (4097 of 25 000 documents in production).
- **Bounds** (`CheckpointLimits`, in `JobLimits.checkpoints`). Every unit counts what it writes and is refused
  `UnitTooLarge` beyond the bounds of a unit before its first write. An acceptance writes the checkpoint with at
  most 16 chunks and the ledger's document and removes the window's documents; `continueAnnotation` writes and
  removes at most 2 + 2 × 16 documents; `discardCheckpoints` removes the parts of one window and stage, at most
  `windowParts` (10 000; `internal` beyond): 20 001 documents and 30 001 index entries where each value is one
  chunk, and a window whose parts and chunks are more than a unit holds is refused and stays. The port makes each
  of these one atomic unit, so none is cut.
- **Other than on ClickHouse.** Values are written inside the unit that names them and are bounded (there: staged
  before the unit under a stage that a row names, of any size). A reuse prefers what the published lineage's root
  run took by reference, as the port says and PostgreSQL does (there it is left out), and its bound is of the
  checkpoints that the run may take (there: of all of the content hash). What a superseded job kept is
  removed within a bound, and beyond it by the maintenance (there: all in the unit that ends the job). The
  operations judge the claim's lease once, at their unit's judging instant, and not again at the commit (there a
  lease that ends inside a unit leaves nothing of it). A claim of another store's attempt is refused `internal` by
  every operation.
- What it costs, in statements of the storage's collections (`MongoCheckpointCostsTest`; the authority is four
  reads by id): a reservation and a rejection's record 7 (the authority, the window's ledger, the document, the
  head), 8 or 9 for the whole window of a run with continuations (the window read, and written where its marker is
  cleared); `loadPartial` 6, and 7 with the kept parts of a partial answer; `continueAnnotation` 10, and 11 where
  it replaces kept parts; `acceptAnnotation` 12 with the window's document removed; `checkpoint` 5 or 6 to read, 8
  to accept a part; `windowWork` 5 for a key without a content hash, 6 for a miss, 15 where it takes another run's
  decision (the read's 7, then the unit: the authority, the coordinates, the candidates, the reference, the head);
  `windowDecision` one more in each unit, the registry of profiles, which is read whole; `discardCheckpoints` of
  two parts 16. An ending unit reads the windows of its jobs by one statement for every hundred jobs, and no more
  of them than its bound and one. Every other read goes by the key's index, or by `content` for the candidates of a
  reuse: the checkpoints of one content hash and source.
- Tests: `MongoValuesTest` (the cut, the bounds, a value's chunks beside its name, a refused value), `MongoLedgerTest`
  (the documents and their types; a ledger a window's, a run's and a budget epoch's own, dense, also between two
  processes; a kept answer's parts written, replaced and removed with their name; what a claim of an older revision
  may still write; a claim of another kind of attempt; the bounds of a unit), `MongoWorkTest` (accepted work put if
  absent and compared if present, its reference and what reading one verifies, the candidates and the order of a
  reuse, a decision that a second process took first, `discardCheckpoints` with a corrupt part, its bounds and the
  staged pieces of a run), `MongoDecisionsTest` (`publishedContent` across revisions, epochs and annotation
  identities; `windowDecision` with one space and its refusal with a second, also one registered between the read
  and the unit; the published lineage in the order of a reuse, with its root's references),
  `MongoWindowLeftoversTest` (within the bound nothing is left; beyond it the list, what stays, that no port reads
  it, and the steps of `clearEnded` to the last, also between two processes; both through an ingest that ends a
  claimed job; a step under bounds of a unit that are no more than the storage's own), `MongoCheckpointCostsTest`
  and `MongoReferenceSequencesTest` (sequences that no worker makes, each through the ports on the in-memory
  archive and on this store, which answer alike: a kept answer recorded after its window was asked whole again;
  what a lineage's root took among the decisions of one run; a run with hundreds of decisions of one content that
  takes a donor's). The other suites plant their sources, revisions, jobs and generations through the documents'
  own writers. Of the contract suites, `AnnotationAttemptsMongoTest`, `AnnotationContinuationMongoTest`,
  `IndexCheckpointsMongoTest`, `WindowReuseMongoTest` and `StoreFailureMongoTest` hold the ledger and the accepted
  work; cases requiring a second embedding space or the removal of embedding parts are not registered. `PublishedDecisionContract` has no leg, as on ClickHouse: its cases need a second embedding
  space.

**Second-space decision reads (MongoDB).** Registering only a profile and its embedding space does not retarget
owners or change jobs, epochs or publications. It inserts only new registry rows, atomically: zero to two documents
and as many `_id` entries per declaration, cumulatively at most 25,000 documents and 100,000 index entries in a
unit. Equivalent JSON descriptors replay without writes; a conflicting declaration or a unit that does not fit
leaves no registry prefix. The persisted registry selects the rule even for a process still using its original space.
With a matching annotation identity on another space, `windowDecision` checks exact own work first, isolates exact
rebuild and renewed mass-retry runs on a miss, then verifies the governing decision of the current other-space
publication. An expected miss reports `Unmatched`; otherwise lookup by content can page past the first batch of
candidates. A successful reuse writes one direct reference, not a second value. Only `IndexCheckpointsMongoTest`
advertises the register-only capability; `PublishedDecisionContract` and the owner retarget cases still wait for
start to retarget owners. This work does not add predecessor lookup, embedding-part retirement, or search.

**Atomic second-space start (MongoDB).** The installation now retargets matching owners in one snapshot and
commit, with a record and links to the pre-switch runs. A governing other-space publication has precedence even
when the caller says the window is not published. Only a nonpublished window can take a continued run's verified
decision, nearest first and never across sources or annotation identities. The whole `PublishedDecisionMongoTest` leg and the three second-space owner-mutation cases run on
MongoDB. This does not add archive search, embedding standing or embedding-part retirement. MongoDB keeps one
single-precision vector per piece (including pieces with equal text), not the `text` stored form.

The install shares one 25,000-document, 100,000-index-entry, 45-second unit with the account and registry writes;
see `CONTRACT.md`, “A change of the embedding space”. On an owned server, 640 queued heads changed 1,924
application documents and committed in 371 ms; 8,324 index entries is the calculated cost, not a measured
admission boundary. The scaled two-owner test fits at 36 entries with a managed-token insert and at 37 with
its same-ID rotation, each refusing one entry below. No partial retarget is visible if the installation does not fit.

**Publications, the reads of a generation, the retirement and the upkeep** (unit C4 of the build; `Runs.scala`,
`PublicationDocs.scala`, `Generations.scala`, `Published.scala`, `Publication.scala`, `PublicationPorts.scala`,
`Retiring.scala`). Of `SessionArchive`, `publishProblems`, `publicationParent` and `retire` are built; of
`SessionReads`, `passages` and `passageSpans`, and what `pageChunks` reads of a generation
(`PublicationPorts.forView`, `chunkPage`); and `StorageMaintenance` (`MongoStorage.maintenance`). Not built: the Context
spans of a publication, which no member of a port reads.

- **Collections.** `ch_staged`, a run's staged generation under `<job>/<run>`: the generation, its source, lineage
  and parent, the metadata horizon, the phase and the step at which a repeat starts, the last point that a recorded
  part added of each kind of row, the passages that are open, and a revision that every unit of a call advances.
  `ch_generations`, a generation under its id, staged (no version) or published (its version of its lineage and
  what it holds), with its cut; indexes on lineage and version, and on source. `ch_passages` (`<generation>/<ordinal>`; an index
  on the passage's id), `ch_spans` (`<generation>/<passage>/<ordinal>`) and `ch_pieces` (`<generation>/<ordinal>`:
  the chunk, what its row costs a read, its passage, where it lies in the source), each row under the generation
  that wrote it. `ch_words` and `ch_vectors`: what makes a piece searchable, under the piece's key. `ch_tag_deltas`,
  a staged generation's changes of its lineage's tag counts, and `ch_tag_counts`, the pieces of a lineage's latest
  version that carry a tag: a document a tag, under the SHA-256 of the tag. `ch_published`, the scope document of a
  source that has published. `ch_leftovers`, what is left to remove. A row is written once, by the unit that
  records its part and under its final key: nothing is staged anywhere else, and nothing is renamed.
- **What a generation holds** is runs (`Held`, `Runs`): for the pieces, the passages and the spans, ranges of
  points, each with the generation that wrote the rows there. A root holds one open run of itself for each kind; a
  version holds what its parent holds outside its own ranges (`PublicationRules.ownRanges`) and its own rows inside
  them. The switch computes the runs once and writes them on the generation's document. A page of ordinals is one
  statement over the ranges of keys of a few runs, by the collection's own index, and examines no more keys than
  it answers documents, at 10 000 pieces as at 10 (`MongoPublicationCostsTest`); a passage by its id goes by the
  index of the ids. A version shares its parent's rows and copies none: no row that a published generation holds
  is ever removed, and a view of a replaced generation reads as before.
- **A publication is units of work** (`Publication`), each a named unit: its start; the parts of its passages and
  of its pieces; where embedding parts were discarded, the removal of the pieces it had written; its switch. A part
  is the port's (500 rows or 8 MiB) and is written with the step at which a repeat starts in one unit. A part of
  pieces is cut further by the bounds of a unit: a piece is three documents (the piece, its words, its vector) and
  an index entry for each key and each word, and each tag whose count the unit's pieces change is one more
  document. A unit writes the pieces above the last one recorded, as many as the bounds admit (500 of ordinary
  size, 58 of the largest that the profile admits), and records the point above which the next unit writes; a
  single piece that the bounds do not admit is refused `UnitTooLarge`. So a repeat after any unit, by the same
  claim or by a later one of the run, asks its rows from the recorded step and writes no row twice. A passage's row
  is written when the passage closes; while it is open the staged generation keeps its id and its ordinal.
- **Invisible before the switch; the switch is one unit.** A view names a generation by its document, which has
  no version before the switch; a session's default view is `published` of its source's document; a search
  selects by the runs of the scope document. The switch writes all three, the lineage's tag counts, what it leaves
  to remove, the staged generation's removal and the job's completion together. The job is the unit's last
  statement and is written only while the claim's lease has not ended by the server's clock at that statement: a
  switch whose lease ends inside its unit is given up whole and answers false (the port: "the claim must be current
  when the unit ends"). The start and a part judge the lease once, when their unit begins: the port lets a store
  write a part that was in flight when the lease ended. A call holds the staged generation by its revision:
  another call of the claim, or discarded embedding parts, between two of its units make it stop, having written
  nothing more. Of two processes that publish one job the later is refused `conflict-with-writer` and, made
  again, finds the job published.
- **The tags.** A part of pieces adds the tags of the pieces it writes to the staged generation's changes and, for
  a version, takes the tags of the parent's pieces at their ordinals. The switch folds the changes into the
  lineage's counts and writes the session's generated tags, those with a count, into the scope document.
- **Limits of this store** (`PublicationLimits`; a publication beyond one is refused, a failure of the class
  `UnitTooLarge`, before the unit that would write beyond it and as often as it is made; the parts it recorded
  stay, and such a generation is never published). **One switch changes the counts of at most 12 000 tags** (state
  `generation-tags`): a changed tag is two documents of the switch's unit, its staged change removed and its count
  written, so 24 000 of the 25 000 documents of a unit. Measured at that bound on the suites' server, at a load of
  45: a root's switch is one unit of 24 005 documents and took 0.41 s; a version's, which removes 6 000 counts and
  inserts 6 000, is one of 24 006 and took 0.49 s. PostgreSQL and ClickHouse have no bound of a switch's tags. A
  generation holds at most 16 384 runs (`generation-runs`), as the storage on ClickHouse bounds a lineage's
  segments; the tag arrays of a scope document measure at most 8 MiB (`published-tags`); a generation's cut at
  most 4 MiB as JSON (`generation-cut`). A start reads at most 64 staged generations of a job (`internal` beyond;
  a job has one for each of its runs that staged).
- **Retirement and upkeep** (`Retiring`, `MongoMaintenance`). A unit that deletes a name by which readers select
  records what is left to remove as an entry of `ch_leftovers`: of a deleted staged generation, its rows; of a
  lineage that a root's switch replaced, the words and the vectors of its versions' pieces and then its tag counts;
  of the pieces of its parent that a version put pieces of its own in the place of, their words and their vectors.
  `retire(claim)` completes the entries that the switches of the claim's source left. `StorageMaintenance.retire`
  completes those of every source and then removes what ended jobs kept for their windows
  (`CheckpointPorts.clearEnded`, step by step until nothing is left). `sweepStaged` deletes every staged
  generation that no run continues, each in a unit that reads it and its job again and advances the security epoch
  by one, and completes their entries. A unit of a removal takes at most 500 keys (`maintenanceRows`) and what the
  bounds of every unit admit, counts the words of what it takes before it takes it, and moves its entry on or
  deletes it: a pass may end between any two units, and a later pass does the rest. A replaced lineage is removed
  only in a unit that reads the source's published generation off it, and a publication's read of its parent asks
  that pointer in its own state before it reads a row: a version whose parent a root replaced under way reads
  nothing of a retired lineage, stops its parts, and its switch abandons what it staged. Rebuild retirement erases
  prior generations' payload and search rows; the old pins still answer `indexed-view-retired`. Deferred rebuild
  cleanup keys windows by the ended run and budget, not by the replacement run's reused job ID.
  A purge commits its tombstone, job and search exclusion, receipt and security epoch together. It fences unfinished
  ingest and publication and new claim-content fetches. `deletePurged` drains the durable queue in bounded units,
  cancellable between commits, deleting content, raw files, upload staging, derived rows, vectors and job data. `sweepStaged` uses the same
  server-side exclusion before paging staged generations, leaving purged cursors to `deletePurged`. As on PostgreSQL, ingest
  checks the receipt before the tombstone: an exact replay returns the identifiers of the original receipt, the same
  request ID with another payload conflicts, and a new request for the purged source is `gone`. Only the receipt's
  identifiers and digest survive, not the payload. Receipt rows already erased by older code cannot be replayed.
  Owner-mutation receipts also remain replayable and can retain source or job IDs. Group deletion removes
  sharing and makes invitations unusable in its unit; `deletePurged` removes the invitation history afterwards.
  `pruneCandidates` and `tune` have no work on this store and succeed; `sweepUploads` expires and cleans uploads.
- **Ended-run embedding parts (MongoDB G2a).** After the publication switch the worker retires only its claim's
  run, separately from the source's lineage upkeep. Maintenance visits all runs, up to eight units per pass
  and 256 candidates per unit, resuming from a durable wrapping keyset cursor. Exact legacy references from
  live or unprovably ended holders pin the named part. A deletion group is the checkpoint, its `c` chunks
  and its `r` inbound embedding references: `1+c+r` documents and `4(1+r)+c` index entries, plus a cursor
  mutation if needed. The unit counts those against 25,000 documents and 100,000 index entries, and bounds
  measured BSON preimages to 64 MiB without returning chunk texts. The runtime's 45-second bound still applies.
  A group that cannot fit stays whole and reports `UnitTooLarge` (`unit-bounds`); only background bookkeeping
  can advance past it. Groups beyond one unit are reported and retained whole; MongoDB never splits them.
  **G2b result.** The MongoDB leg runs all 24 shared cases, including all three real other-space starts.
  On an owned replica set under production limits, `MongoPartRetirementMeasurement` measured these boundaries
  for legacy references from one earlier run of the same completed job. The one-chunk payload was a small vector;
  the sixteen-chunk payload filled the production chunk sizes with three-byte UTF-8 scalars and JSON quotes.

  | Chunks | Inbound references | Documents / index entries | BSON preimage bytes | Claim retirement (1-minute host load) |
  | ---: | ---: | ---: | ---: | --- |
  | 1 | 24,998 | 25,000 / 99,997 | 14,724,453 | committed in 986 ms (118.14) |
  | 1 | 24,999 | 25,001 / 100,001 | 14,725,042 | refused by both counts in 243 ms (114.61) |
  | 16 | 24,983 | 25,000 / 99,952 | 65,049,460 | committed in 657 ms (110.18) |
  | 16 | 24,984 | 25,001 / 99,956 | 65,050,049 | refused by document count in 119 ms (111.05) |

  The lane started at load 89.78; the table gives the load during each call, including its commit when it wrote.
  The committed rows are the measured upper limits for those shapes, not a guarantee of transaction time or of
  fitting other payloads or holder distributions. Neither the 64 MiB preimage meter nor the 45-second unit
  deadline bound those commits; a deadline failure is not a size refusal.
  Direct retirement refuses an indivisible oversized group with `UnitTooLarge` (`unit-bounds`); it does not undo
  completion or any earlier committed group. Background retirement also refuses the group, but advances its cursor
  in a separate bookkeeping unit even on the last candidate step. The epoch-maintenance warning names the part's
  job/run/stage/window/part and the exceeded meters; the observed numbers are lower bounds, not a census of its
  links. The next pass resumes after the refusal, so fitting work and later maintenance steps can run. The group
  stays whole; there is no split deletion or larger-group mechanism.
- **Other than on ClickHouse.** There are no stage tables: a part's rows and its record are one unit, so no rows
  exist that nothing names, and a retirement deletes documents where ClickHouse renames stages. The lease at the
  switch is judged by the statement that completes the job (there: the server refuses the unit's block). A switch
  is bounded in the tags it changes (above). A search entry is two documents, the words and the vector, and a
  retirement of a replaced lineage removes both and the lineage's tag counts.
- What it costs, in statements of the storage's collections (`MongoPublicationCostsTest`; a claim's authority is
  four reads by id, and every unit of a call reads the staged generation by its key): a root of one part of
  passages and one of pieces is 50 (the start 7, the part of the passages 10, a read of the staged passages 6, the
  part of the pieces 12, the switch 15); a version of one part of each that writes pieces of its parent again is 76
  (two reads of the parent's pieces, 8 and 9; the part of its pieces 14; its switch 22, which reads the lineage's
  latest version, the parent, the counts it changes and the scope document, and writes what it leaves); a
  retirement of a range is 7 in its unit; a pass of the maintenance without work is 4 reads. `passages` is 7 and
  `passageSpans` 8, each with the two reads of the indexing epoch, every statement under the store's bound: the
  port gives the two reads no budget.
- Tests: `MongoRunsTest` (5 cases, no server: a version's runs over generated lineages against a model that keeps
  every version's rows whole, the superseded ranges, a page cut into runs), `MongoPublicationDocsTest` (14: the
  documents and their types, the reads of a generation across runs, `projection` for a page that is not whole,
  `stored-row`), `MongoPublicationCostsTest` (4: above, and that a unit of a version's pieces reads of its parent
  the pieces at the ordinals it writes and no other, however far apart they lie) and `MongoPublicationTest` (26):
  a stored cut that cannot be read, which is `stored-row` to the publication that asks for its parent; a root in
  parts, read whole; a part that the store refuses, in each phase, and the repeat; a part cut by small bounds, a
  repeat after one of its units, and a piece that no unit admits; the worker's publications of a session that
  grows, under the default horizon and under one of two windows, each read as a root of the same revision; a
  version over a version; a root that replaces a lineage, its retirement ended between two units and completed by
  the maintenance, with a reader beside it; the stored publication of the contract's hook; two processes that
  publish one job; a lease that ends between two units of a part, and one that ends inside the switch's unit; a
  superseded job and a replaced run; a newer published revision and a replaced parent at the switch; a parent that
  a root replaced before a version read it, retired by the port and by the maintenance; two calls of one claim
  that overlap, at each unit; discarded embedding parts; the sweep's bounded units; the four refusals beyond a
  bound. After each of them the entries that a search may select are exactly the pieces of the published
  generations, and after a retirement no other entry exists. The legs, declared in `MongoPublicationLegs.scala`
  run their cases that need the parts of this adapter. Last-phase cases remain unregistered.

**The collectors' reports** (unit C7 of the build; `MongoCollectors.scala`). `CollectorProgressStore` is built
(`MongoCollectorProgress`, which `MongoStorage.collectors` gives).

- `ch_collectors` holds a document for each of an owner's collectors under `<owner>/<collector>`: `sequence` (64
  bits), `report` (the report as it came, as the text of its wire JSON, so that a number beyond 2^53 stays what it
  was) and `received` (microseconds). The collection has no index beside the one of `_id`: the documents of an owner
  are the keys under the owner's id, read and counted by that index.
- A report is one named unit (`collectorReport`). It reads the owner's user and the sequence kept of the collector,
  each by `_id`, and decides every refusal before its write: `unauthorized` unless the owner is an enabled user; a
  report whose sequence is not above the kept one is acknowledged with the kept sequence and writes nothing, so its
  unit commits nothing and moves no head; a collector the owner does not have is counted in by one statement more,
  which reads no document, and refused `invalid` beyond a hundred; then the document is put. The unit writes one
  document, which is one index entry.
- The count and the document are of one unit. Of two processes' reports that would each make an owner's hundredth
  collector, the one whose unit ends later is refused `conflict-with-writer` and nothing of it exists; made again, as
  the route makes it (`StoreUnits`), it finds a hundred. Two processes that report one collector meet at its
  document.
- `status` is one statement of a unit that only reads. An owner's collectors are answered in the order of their
  ids' bytes, as PostgreSQL answers them by `ORDER BY collector_id` under the C collation: they are put in that order
  in the process, because the keys' own order is another one for an id that holds `/` or `%` (the port's caller
  admits neither in an id). No user is asked: what a disabled owner's collectors reported stays readable.
- Other than on ClickHouse: a time of receipt is kept in microseconds, cut (PostgreSQL keeps microseconds, the
  storage on ClickHouse the instant as it came); a collector's id of any length is kept, as on PostgreSQL, where the
  storage on ClickHouse refuses one beyond what a key holds (the port's caller admits 128 characters); a report
  beyond what a document holds fails its unit `unit-too-large`.
- What it costs (`MongoCollectorsTest`, by the server's profiler; medians of 51 on the suites' owned server, one
  run, load 46): a newer report 4 statements (the user, the kept sequence, the document, the store's head) and the
  commit, 10.8 ms; a collector the owner did not have 5 (the count); a repeat or an older report the 2 reads and no
  commit, 6.9 ms; `status` 1 statement, 3.4 ms. Every read goes by the index of `_id`.
- Tests: the leg `CollectorProgressMongoTest` (the contract's two cases, which name no part), declared in
  `MongoActivityLegs.scala`, and `MongoCollectorsTest`: what a report's unit reads and writes and that one which is
  not newer moves no head; who may report; what a document holds, and that a document which is not this store's is a
  storage failure (`Fault`, state `stored-row`) while a newer report still takes its place; the order of an owner's
  collectors and whose they are, whatever the ids hold; the limit between two processes, at the end of the unit that
  ends later and at one collector's document; the precision of a time of receipt, and a report beyond what a
  document holds. `StatementLog` (`MongoStatements.scala`) reads the statements of a unit, each with its plan, from
  the profiler of the case's database.

**Activity** (unit C7 of the build; `MongoActivity.scala`). `ActivityIndex` is built (`MongoActivity`, which
`MongoStorage.activity(order, clock)` gives), as far as the storage on ClickHouse has it.

- Activity keeps no document of its own. A read is one unit that only reads, of one state, over documents that the
  units of what it shows write already: an owner's collectors (`ch_collectors`), its sources that were not removed
  (`ch_sources`, by the index of an owner's source keys), every job of those sources (`ch_jobs`, by the index of an
  owner's jobs) and the description of every revision that such a job or a head is of (`ch_revisions`, by their
  keys, a thousand a statement, each answering its envelope and its latest time and nothing else of the revision).
  The claim-order reads also read, in the same unit, every target and every user, every job that is Queued or
  Running (by the index that a claim reads) and the sources of the other owners' such jobs, by their ids. So
  Activity adds nothing to an ingest's or a claim's unit.
- **Evaluated in the process**, as on ClickHouse: the expression's predicates, the sorts with their keyset cursors,
  the collectors' union and counts and the claim-order view's reasons and ranks are `ActivityEvaluation`'s and
  `MemoryActivityQueue`'s, over all of an owner's documents, which are read for every page.
- The viewer is an enabled user with a target whose profile the store has registered (`ch_profiles`, read in the
  read's unit). Whether this deployment executes that profile is asked of its catalog by the job list and the
  summary, which are `unavailable` otherwise, and not by the claim-order reads, which show such an owner's jobs as
  `ProfileNotRun` without a rank, as the other stores do. A read is judged at the instant of the clock it is given
  and never asks the store's clock. The ranks of today's order are counted owner by owner in the store's own order
  of owners' ids, the bytes of their ids (`JobDocs.textOrder`). A source that was removed is not shown, nor are its
  jobs; a job or a head whose revision the store does not hold is left out, as on the other stores.
- What the hints of an expression read of the job list and of the collectors is `MongoActivity.read(owner, now,
  within)`: of an enabled owner whatever its target, every statement of the read under `within`, the reads of the
  viewer by its id among them.
- Other than on ClickHouse: a job row shows the revision that its source has published
  (`SessionInfo.indexedRevision`) while the owners' indexing is on, from the source's document and at no statement,
  as PostgreSQL shows it (the storage on ClickHouse leaves it out); an owner's rows are found by indexes of the
  jobs' and the sources' collections, where that storage keeps rows of their own for it; a statement's answer has
  no bound of bytes here, so nothing is paged by key.
- **What does not hold, as on ClickHouse.** Every read reads all of its owner's documents and keeps them until it
  answers: what a read holds has no bound. What it evaluates after its unit has no bound of time: the claim-order
  view looks through the whole queue for each of the viewer's jobs. A hint of a field of the job list or of the
  collectors reads the same documents at every keystroke. A read's unit lasts at most the store's bound of a unit
  (45 s in production), beyond which the read fails `DeadlineExceeded`. Statements that filter, sort and page on
  the server, with a bound of what one read may hold, are not built, and would have to be before a configuration
  could select this store.
- What it costs (`MongoActivityTest`, by the server's profiler; medians of 21 on the suites' owned server, one run,
  load 32): a page of the job list and the summary of an owner of 5 jobs, 7 statements (the viewer's user, its
  target and the target's profile, each by its id; the owner's collectors, its sources and its jobs; the revisions'
  descriptions), 5.2 and 4.7 ms; `claimOrderSummary` and `claimOrderJobs`, 11 statements (those, and every target,
  every user, every unfinished job and the other owners' sources), 5.6 and 7.0 ms. Every statement goes by an index
  but the two that read the targets and the users whole. By the jobs of the owner (`MongoActivityMeasurement`, run
  by hand on an owned server: an owner whose sources have ten revisions each and a job for every one; one run each,
  with the host's 1-minute load; the page's and the claim-order read's times of the storage on ClickHouse beside
  them):

  | Jobs of the owner | Statements | Documents answered | A page of the job list | The summary | `claimOrderSummary` | Load | On ClickHouse |
  |---|---|---|---|---|---|---|---|
  | 1,000 | 7 | 2,103 | 54 ms | 43 ms | 62 ms | 42 | 0.35 s, 0.40 s |
  | 10,000 | 16 | 21,003 | 0.18 s | 0.18 s | 0.43 s | 41 | 2.4 s, 2.8 s |
  | 100,000 | 106 | 210,003 | 1.8 s | 3.3 s | 50 s | 32 to 41 | 38 s, 97 s |

  At 100,000 jobs the read's unit, which is its statements and the decoding of their documents, is within the
  page's 1.8 s (2.7 s in another run); the 50 s of `claimOrderSummary` are the claim-order view's own work after
  the unit, which grows faster than the rows.
- Tests. The legs `ActivityMongoTest` (the contract's 20 cases, which name no part: an index over a seed that
  `MongoActivitySeed` plants) and `ActivityClaimOrderMongoTest` (18 cases), declared in
  `MongoActivityLegs.scala`. `MongoPlanting` (`MongoActivityHooks.scala`) plants a revision, a source, a job and a
  report, each through the writer of the concern that keeps it. `MongoActivityTest`, over planted sources,
  revisions and jobs and over the real claims and failure records of those jobs: a read of more revisions than one
  statement names; what the reads cost, that each statement goes by an index, and the bound of time that the
  statements of a hint's read travel with; what Activity shows of a job after the units that change it (a queued
  job, the job that a claim took under its lease, a Running attempt of another indexing epoch listed parked, the
  code and the stage of a failure's record), the latest time of a revision, a source's published revision and that
  it is not shown where the owners' indexing is off, and what is left out; a registered profile that this
  deployment does not execute, an unregistered one, a disabled and an unknown owner; the ranks of the claim-order
  reads in the order in which this store's claim asks the owners, against successive real claims, for two owners
  whose ids order one way by UTF-16 units and the other way by UTF-8 bytes. Not held by a case of this store: a
  read's one state while a write lands between its statements (the runtime has no seam between the statements of a
  unit; the sentence is the runtime's, which `MongoStoreSuite` holds).

**MongoDB Activity and hint read limits (12 December 2026).** The following supersedes the older Activity sizing
and hint timing notes. On an owned MongoDB (base `3394ebcb`, before changing hint timing), `MongoActivityMeasurement`
planted 24,000 sessions of one owner and 32 of another; one session in four had a history revision, giving the
main owner 30,000 jobs, with 9,600 claimable, 24 collector reports and 12,000 published scopes with eight generated
tags each (one additional late match). Metadata lengths and values varied; no pieces, production traffic or data.
Run `chronicleServer/Test/runMain chronicle.storage.mongodb.MongoActivityMeasurement 24000` through
`nix/tests/with-owned-mongodb.py` and `scripts/backend-sbt.sh` in the Chronicle shell.

| Read | Statements + getMore (each) | Documents / keys examined (each) | Reply bytes (each) | Elapsed ms, first / middle / last if paged | 1-minute load range |
|---|---:|---:|---:|---|---|
| Collector summary pages | 40 + 32 | 84,029 / 84,059 | 52,622,240 | 9,016 / 9,540 / 7,261 | 78.18–85.02 |
| Ordinary job pages | 40 + 32 | 84,029 / 84,059 | 52,622,240 | 1,022 / 1,225 / 737 | 78.18 |
| Claim summary, SourceId | 48 + 33 | 96,067 / 96,106 | 58,830,936 | 9,658 | 75.95–78.18 |
| Claim job pages, SourceId | 48 + 33 | 96,067 / 96,106 | 58,830,936 | 6,624 / 6,459 / 6,152 | 73.13–75.95 |
| Claim summary, Waiting | 48 + 33 | 96,067 / 96,106 | 58,830,936 | 12,039 | 72.15–74.96 |
| Claim job pages, Waiting | 48 + 33 | 96,067 / 96,106 | 58,830,936 | 8,425 / 8,473 / 8,564 | 72.15–87.68 |
| Hint with no field / fixed hint | 2 + 0 | 1 / 1 | 745 | 35 / 15 (two requests) | 87.68 |
| Archive project hint | 27 + 25 | 48,001 / 71,240 | 31,092,861 | 663 | 87.68 |
| Archive tag hint | 31 + 25 | 60,003 / 83,242 | 31,094,387 | 867 | 87.68 |
| Activity collector hint | 37 + 32 | 84,026 / 84,056 | 52,620,875 | 871 | 87.68 |
| Activity job hint | 37 + 32 | 84,026 / 84,056 | 52,620,875 | 1,326 | 87.68 |

These are one profiled call per page or hint; bytes are profiler response lengths, not retained heap. All job
pages sort by ascending `JobId`, including the two claim modes. Dynamic hints use the narrow prefixes
`unique-late` (archive project and tag, Activity job project) or `collector-23` (collector id). The fixture
checks page IDs, selected totals and claim entries' IDs, and the presence of the expected hints. The contract
suites, not these measurements, cover rank and full hint semantics. The examined work grows with the input relations, not the page size: in this shape ordinary Activity read one
document/key per source, one per job and one description per job (one additional revision index key per batch
of 1,000). Claim reads additionally read one document/key per unfinished job, even when it belongs to the viewer,
and one document per distinct other owner's unfinished source, plus the account/target directory. Archive's
metadata pass read one source and one head document per visible session (about 1.97 revision keys per head with
older revisions interspersed); tags added one document/key per eligible published scope and processed its tags.
These are linear **document-pass** factors, not a linear elapsed-time guarantee: collector aggregation and queue
blocker checks in Scala can take superlinear time.

All measured reads completed and passed those checks. There is no 25,000-document or 100,000-key cutoff: those numbers
bound writes. Activity keeps the runtime's 20 s server statement and 45 s snapshot-unit limits; an expired
statement or unit fails the whole read as `DeadlineExceeded`, not as a short page or a partial summary. The
limits do not preempt Scala evaluation or bound retained bytes. No size beyond the measured shape is promised;
indexed filters and sort keys, or maintained collector/queue projections, could avoid these whole-corpus passes
but are not built here.

Hints use one cooperative 5 s budget at `MongoExpressionHints.read` (including both indexing epoch reads for
generated tags). A new step checks the remaining time, statements take no more than the remaining whole
milliseconds at their step's start, and an expired hint fails whole as `DeadlineExceeded`. A step that would
need a statement when less than 1 ms remains also refuses. Runtime admission can still wait up to 30 s; a
single statement can still use the driver's 5 s answer margin; a shared helper can reuse its initial bound for
multiple statements. From the last checkpoint, the database-side excess is at most the larger of an admission
wait (30 s) and the residual snapshot-unit allowance plus answer margin (at most 45 + 5 = 50 s for a helper).
Those waits are not additive after expiry: the next checkpoint refuses rather than starting another step.
This is not a hard wall-clock limit: JVM scheduling, decoding and local work within a step cannot be preempted,
and parsing and response assembly outside the store are not covered.

**The search index and the hints of an expression** (unit C5 of the build; `SearchEntry.scala`,
`SearchStatements.scala`, `SearchPorts.scala`, `MongoExpressionHints.scala`). Of `SearchIndex`, `search` in its
three modes, `facets` and `tags` are built, each under a `SessionScope`, and `ExpressionHintStore`
(`MongoExpressionHints` behind `CorpusExpressionHintIndex`, which `MongoStorage.hints(order, clock)` gives).
`SearchIndex.embeddingProgress` and the archive index are not built.

- **No collection of its own, and no unit of it writes.** A read is one unit that only reads, of one state, and ends
  as every read that can return indexed content: the indexing epoch read again in a second unit (`Reads.answered`).
  It reads what the units of a publication wrote. `ch_words`, a piece's search entry under the piece's key
  (`SearchEntry.of(chunk)`): `w`, the words of the piece's text, summary and tags by the lexical rule, each once;
  `c`, how often each stands there; `id`, the chunk's id; and the index `owned` (owner, `w`), the one index that
  holds a word. `ch_vectors`, the piece's vector in single precision, with no index beside the key's. `ch_pieces`,
  the chunk and what its row costs a read. `ch_published`, the scope document of a published source: its view, the
  cost of the published revision's description, the values a filter asks, the runs of pieces that the generation
  holds, and the session's tags with their folds; an index on the owner. And content's `ch_sources` and
  `ch_revisions`. A piece's search entry adds one index entry for its key and one for each word that differs, one
  for a piece without a word, to the unit that writes it (`SearchEntry.entries`, which the server's own count of the
  keys confirms): 1 708 for a piece of the largest size that the profile admits (695 words of a fragment of 2 048
  bytes, 500 of a summary, 512 of 16 tags), so a unit of the largest pieces holds 58 of them.
- **The corpus** is the published sources of the owners whose sessions the reader may read (`Users.readable`), while
  the owners' indexing is on. It stands inside every statement that ranks, counts or
  lists: `owner` among those owners, the filter (project and branch exactly, the start between the bounds'
  microseconds, each tag among the session's tags) and the scope. **A piece is of the corpus exactly when a run of
  its source's scope document holds its generation and its ordinal**: an entry of a staged generation, of a replaced
  lineage or of a piece that a later version wrote again is in no run, whether or not a retirement has removed it. A
  scope's sessions are taken among the sessions the reader may read, published or not: by archive ID, by the
  reader's own producer IDs, then by shared producer IDs not shadowed by the reader's. More than 1,000 distinct
  results are refused `invalid`, never cut, also for a reader whose indexing is off. Semantic search verifies
  that eligible owners with visible sources have registered targets, including unpublished sources outside the scope.
- **Lexical.** The language is `words` (`chronicle.SearchWords`), as on ClickHouse, and `MongoSearchTest` holds the
  store equal to the in-memory reference over generated texts. One statement over the entries: by the index, the
  owners' entries that hold the first word; of each fetched entry the other words and the scope; the score from
  `c`; the scope document of the entry's source joined by its id, with the filter, and the test of its runs, once
  an entry (two entries of one source and generation can differ in being held); a session's best entry, the count
  of the sessions and the page in the port's order. The server reads the index by the first word it is given, so a
  text of several words first asks, of at most 8 of them, how many of the owners' entries hold each (counted off
  the index, up to 100 000) and puts the rarest first: that changes what a read costs and no answer. The empty text
  is one statement over the scope documents, a text without a word none.
- **Semantic and hybrid.** A semantic leg is exact, under a scope too: one statement goes from the corpus's scope
  documents to the vectors of each of their runs, a range of the vectors' keys (`<generation>/<ordinal>` orders a
  generation's vectors, so `ch_vectors` needs no index of its own: the statement examines the vectors of the runs
  and no other, `MongoSearchCostsTest`), compares each with the query's vector (`$similarityCosine`) and answers
  the nearest 1,000 pieces. A filter and a scope cut what it compares. A hybrid search adds the 1,000 entries that
  match the text best, the similarity of those that the window does not hold and the lexical score of the window's
  pieces that match. The sessions, their scores (for a hybrid search the reciprocal of 60 plus a piece's rank by
  similarity plus, where it matches, the reciprocal of 60 plus its rank by lexical score) and the page are computed
  in the process, over at most 2,000 pieces.
- **Facets, the tag catalog and the hints.** `facets` and `tags` are one statement each over the owners' scope
  documents: the answer, and beside it what the read asks of the corpus as a whole (a publication that is not in a
  current format, and not retired, refuses them `unavailable`). The hints of a field of the archive read the
  reader's sources and the descriptions of their heads, a thousand a statement, at every call; for a tag field
  also the tags of what is published, by one statement that asks their stored folds for the prefix and orders and
  bounds them on the server. The hints of the job list and of the collectors read what Activity reads
  (`MongoActivity.read`).
- **Refusals, charges and bounds** are the port's, in its order: the query's bounds; for a semantic leg the reader,
  its target and the profiles of the corpus; a malformed scope or filter; the scope's bound; the vector. Then the
  page's references, each hit's view (charged, then refused as a read of the session refuses it), and the hits' rows
  from stored costs, before a revision or a chunk is fetched. Every statement of a read under an admitted budget,
  the reads by a key among them, and every statement of a hint is ended by the server at the bound of a statement
  of an admitted read (`ContentLimits.admittedStatement`, 5 seconds in production), a statement of a read without
  a budget at the store's bound of a statement (20 seconds): the read fails `DeadlineExceeded` and returns nothing.
  A document of these collections that this store's units do not write (folds that are not as many as the tags, a
  label that is no flag, a word without its count) fails the read that reads it, `Fault` with the state
  `stored-row`.
- **Limits of this store** (accepted for now and reported to the owner; the figures are of the table below, at a
  load of 31 to 51):
  - *The semantic leg is linear in the vectors it compares, on one thread*: 40 to 46 µs a vector of 1 024
    dimensions, so 0.34 s for an owner of 8 000 pieces and 1.8 s for one of 40 000. By that rate a statement of an
    admitted read ends at some 110 000 vectors and any statement at some 450 000; beyond, the read fails and
    answers no partial window. The storage on ClickHouse compares the same vectors on several threads: its
    statement takes 144 ms at 8 000 pieces (the table of "Storage on ClickHouse") and 712 ms for 200 000 vectors
    in its design's measurement (`docs/drafts/20261201-1717-chronicle-clickhouse-design.md`), for which this
    store's rate gives some 8 s. What a configuration that selects this store would need first: a runtime in which
    one read asks several statements of one state at once, so that the leg is cut into parts that run side by
    side. It is not built: a unit of `shared/mongodb-runtime` sends one statement at a time.
  - *A lexical read costs the entries that hold its rarest word*: 28 to 33 µs for each entry that holds every word
    of the text (its fetch, its score and the join of its scope document), a few µs for one that holds the rarest
    word and not the others, and about 1 µs for one that a scope leaves out. A word in nearly every piece takes
    0.23 s at 8 000 pieces and 1.1 s at 40 000; by that rate one owner's most frequent word passes the 5 seconds
    of an admitted read from some 150 000 entries on. The storage on ClickHouse asks the engine's text index,
    whose cost does not grow so: its statement takes about 100 ms at 2 000 and at 8 000 pieces (the same table),
    and its design measured 12 ms for a lexical search of 800 000 pieces. PostgreSQL met the same at a word in 1.5
    million pieces and, above 200,000 matching pieces, ranks a session by its first 8 (`LexicalRanking`); every
    matching piece is ranked here, and no such rule is built.
  - *A filter and a scope do not narrow a lexical read*: they are asked of each fetched entry and of the joined
    scope document, so a scoped read costs at most what the unscoped one does (28 ms against 506 ms for a frequent
    word under a scope of 10 sessions) and never less than the index's keys of the word. The semantic leg is
    narrowed by both.
  - *The hints read every head of the reader at every keystroke*, as on ClickHouse and as Activity's reads: 30 ms
    for 500 heads, 138 ms for 2 500.
- **Other than on ClickHouse.** The words of a piece are an indexed array of a document of their own beside the
  piece, an index entry a distinct word, where that storage asks the engine's text index over a column of the
  piece's row; so what a part of a publication writes is bounded by its words (above). A lexical page is ranked,
  counted and cut by its statement, a semantic and a hybrid one in the process after the legs' statements, where
  that storage does each in one statement; a search with hits is 7 to 20 statements where that storage's is 9, or
  11 under a scope. Every statement that the server ends fails the read `DeadlineExceeded`, also a read by key
  (that storage's reads by key fail `Unavailable` at the engine's bound). The limits above.
- **What it costs** (`MongoSearchMeasurement`, run by hand on an owned server, by the server's profiler: an owner of
  500 published sessions of 16 pieces, 8 000 pieces, and then of 2 500, 40 000 pieces; a piece of 80 words drawn from
  100 000 by Zipf's law, a tag of 5 000 and a vector of 1 024 dimensions; a page of 20 hits without a budget; five
  reads each, the median; one run, at a 1-minute load of 31 to 51. It stops at a statement that reads a collection
  without an index and at a read that is not answered whole; `MongoSearchCostsTest` pins each read's statements and
  holds the two over the same reads at 1 600 pieces). "Examined" is what the server says the statement that ranks or
  counts examined: for a text with words the index's keys of the word it is read by and one key for each joined scope
  document, each with its document; for the others the scope documents and, for a semantic leg, the vectors of their
  runs. A read under an admitted budget is one statement more, the stored costs of the page's chunks.

  | Read | Statements | At 8 000 pieces: examined; the read | At 40 000 pieces |
  |---|---|---|---|
  | `search`, lexical, two words, one of them rare (2 and 24 sessions found) | 9, two of them the counts | under 100 keys, after counts of 3 598 keys and of under 100; 7 ms | under 100 keys, after counts of 18 048 and of under 100; 8 ms |
  | `search`, lexical, two words of medium frequency | 9 | 400 keys, after counts of 539 and 372; 10 ms | 1 842 keys, after counts of 2 533 and 1 733; 14 ms |
  | `search`, lexical, two frequent words | 9 | 3 112 keys, after counts of 3 598 and 2 174; 41 ms | 15 693 keys, after counts of 18 048 and 10 849; 172 ms |
  | `search`, lexical, one frequent word (in 3 598 and 18 048 pieces) | 7 | 7 197 keys; 118 ms | 36 097 keys; 506 ms |
  | `search`, lexical, the most frequent word (in nearly every piece) | 7 | 15 995 keys; 232 ms | 79 943 keys; 1.1 s |
  | `search`, lexical, one frequent word, under a scope of 10 sessions | 8 | 3 665 keys; 12 ms | 18 123 keys; 28 ms |
  | `search`, lexical, one frequent word, a project of ten | 7 | 7 197 keys; 169 ms | 36 097 keys; 624 ms |
  | `search`, lexical, the empty text (every session is a hit) | 8 | 500 documents; 9 ms | 2 500 documents; 15 ms |
  | `search`, semantic | 12 | 8 500 documents; 340 ms | 42 500 documents; 1.8 s |
  | `search`, semantic, a project of ten | 12 | 1 300 documents; 44 ms | 6 500 documents; 180 ms |
  | `search`, semantic, under a scope of 10 sessions | 13 | 170 documents; 19 ms | 170 documents; 21 ms |
  | `search`, hybrid, two words of medium frequency | 18; 20 at the larger size, where two more answers come in two parts | 8 500 documents and 399 keys; 345 ms | 42 500 documents and 1 841 keys; 1.7 s |
  | `facets`; with a project | 4 | 500 documents; 7 ms; 3 ms | 2 500 documents; 25 ms; 25 ms |
  | `tags`, a page of 100 | 4 | 500 documents; 9 ms | 2 500 documents; 49 ms |
  | `ExpressionHintStore.read`, a tag field of the archive by a prefix | 8; 12 at the larger size (the heads' descriptions a thousand a statement) | 500 sources, 500 revisions and 500 scope documents; 30 ms | 2 500 of each; 138 ms |

  The statements of a lexical search of two words under an admitted budget are ten: the reader's user; the two
  counts; the search; the page's sources; the stored costs of its chunks; the revisions' descriptions; the chunks;
  and the indexing epoch twice, of the read's state and of a second unit. A semantic search under a budget is 13:
  the user and its target; the corpus as a whole; the window, whose answer comes in two parts; the chunks' ids and
  the scope documents of the page's sessions by their keys; then the six that end a lexical search. A scope adds
  one statement or two.
- The shared Manifest transaction seam is internal and not selected at startup. `MongoSearchUnits` borrows one
  snapshot for Chronicle, accounts, pieces and heads, and checks the indexing epoch again before returning an
  indexed result. In an already prepared layout, both namespaces' admission facts commit with account changes,
  group changes and startup reconciliation. This does not move either serving search door or the publication
  writers. The initializer used by the owned fixture writes the database layout marker; it does not bind an empty
  namespace or establish serving readiness.
  The joined assembly requires matching Chronicle and runtime document and index-entry bounds. Native views are
  callback- and thread-confined. A native budget refusal aborts the whole write even if the caller catches it,
  including when both Manifest switches have already run.
- Joined write limit, on the owned MongoDB fixture with production unit limits: **24,979** revision documents fit
  alongside a source-head update, a named insert and its undo, an account disable (with epoch and admission), and
  two reserved Manifest switches. That is **25,000 charged documents and 25,003 index entries**. With **24,980**
  revisions, the combined change refuses `unit-too-large` and an independent handle sees the original archive,
  search and admission state. The native change and the Manifest switches each fit separately. At one-minute load
  84.03 the joined commit took 0.434 s; refusal and readback took 0.462 s. These counts describe the fixture's
  document and index-entry shape, not a general publication limit. On the separate 3,000-account/3,000-edge case,
  reconciliation applied 12,000 facts across the two namespaces in one start (4.158 s); a warm start wrote none
  (0.152 s; load 96.66 during both measurements, suite launched at 66.00).
- Tests. The part Search is stated (`MongoSearchHooks.parts`). The legs, declared in `MongoSearchLegs.scala`:
  `SearchIndexMongoTest` and `ExpressionHintsMongoTest` (over the seed `MongoHintSeed` plants).
  `MongoSearchTest` (14 cases), against the in-memory index under one configuration, with the charges of
  both. Over documents that it plants through the writers of the publications (`MongoSearchCorpus`: `PieceWrite`, a
  generation's document with the runs of a root or of a version, `Published.of` and `put`): the largest piece's
  entry and the server's count of its keys; the lexical rule over generated texts; semantic, hybrid and lexical
  searches, facets and tags over a corpus of more pieces than a leg's bound, under filters and scopes; that the
  entries of a staged generation, of a replaced lineage and of pieces that a version wrote again contribute no hit,
  score, place in a window, count or tag, before and after the switches; the tag catalog's pages under a bound of
  the start; a scope at 1,000 and at 1,001 sessions, also for a reader whose indexing is off; the hints' published
  tags, and `unavailable` while a publication is stale; `stored-row`; and the bound of an admitted read's
  statement, which a suite makes one millisecond. Over real ingests, claims and publications: a root, the next
  version of its lineage, which writes pieces of its parent again, and a root that replaces the lineage, each
  stopped before its switch and then switched, and a retirement; at every point each read answers what the
  in-memory index answers of the pieces that a read of the published view shows. Taking the test of the runs out
  of the lexical statement fails both of those cases. `MongoSearchCostsTest` (3 cases): the statements of each
  read with their plans; that every statement of an admitted read and of a hint travels under the admitted read's
  bound, by the bound that the server's profiler kept of each; and, over the sixteen reads of the table above at
  1 600 pieces of three dimensions in 100 published sessions, that no statement reads a collection without an
  index and that every read is answered whole. A vector is in no index, so its width is in no plan;
  `MongoSearchMeasurement` asks the same reads at the table's two sizes, is run by hand and is in no lane.

**Tests.** `nix develop .#chronicle --command chronicle/scripts/test-mongodb.sh` (the part `mongodb` of
`scripts/test.sh`; the check `chronicle-mongodb-jvm`, a member of `verify-chronicle`) runs the suites whose names
hold `Mongo` (sbt configuration `MongoSuites`) against MongoDB servers it owns (`nix/tests/with-owned-mongodb.py`:
one member of a replica set of its own on a loopback port, its data in a private temporary directory); they are in no
other lane, and a case fails without the runner's server. The lane runs in groups, as the ClickHouse lane does: one
run of the fixture, so one server, and one forked test JVM a group, the suites of a group one after the other on its
server, the groups side by side (`CHRONICLE_MONGODB_TEST_GROUPS`: by default as many groups as processors and at most
6; `1` is the serial lane). Every server is removed when the lane ends, whatever ends it: the suites, a server or sbt
that does not start, a signal to the script, the fixture's bound of an hour on a command. A second run of the lane in
the same worktree is refused while an earlier one can still write the reports (the script's head says how, and what
it cannot guarantee). One suite on a server of its own, from the repository root:

```bash
nix develop .#chronicle --command python3 nix/tests/with-owned-mongodb.py \
  bash scripts/backend-sbt.sh 'chronicleServer/MongoSuites/testOnly chronicle.storage.mongodb.MongoStartTest'
```

The contract suites take `MongoAdapter` as a backend, beside `MemoryAdapter`, `PostgresAdapter` and
`ClickHouseAdapter`: an empty store for each case, in a database of its own on the group's server, with the hooks of
each concern in a file of its own (`MongoContentHooks`, `MongoJobHooks`, `MongoPublicationHooks`, `MongoSearchHooks`,
`MongoActivityHooks`; `MongoUnbuiltHooks` for the parts this storage is not to have). A contract case names the parts
of the archive it needs (`StorePart`) and is a case of this backend when `MongoAdapter.parts` holds them. The parts
are those that the concerns state, each in the file of its hooks: Content, Find and Context
(`MongoContentHooks.parts`), Jobs (`MongoJobHooks.parts`), Publications (`MongoPublicationHooks.parts`) and Search
(`MongoSearchHooks.parts`), Uploads and Raw (`MongoFileHooks.parts`), Accounts, and a cohort at its owner's
unchanged target epoch, which is the owner's mass retry (`UnchangedEpochCohort`). The legs use the same assertions as the other stores. Remaining parts
include the archive index or the stored form of an embedding space's vectors (`StoredForm`); and a case of a publication's
last phase is no case of this store, which has none
(`MongoAdapter.lastPhase`), as on ClickHouse. No leg states a bound, a lease or a wait of its own.

A leg is declared once it defines a case, because the lane's gate fails a run that holds a suite without one, and in
the file of the concern whose part completed it: `MongoLegs.scala` (the three of the skeleton, whose first cases need
no part: `AccessEpochsContract`, `ArchiveLifecycleContract`, `StoreFailureContract`), `MongoContentLegs.scala` (five:
the archive's ingest, the reads of a session and their boundary, Find, the context of a message),
`MongoJoinedLegs.scala` (eleven, of content and jobs together: the annotation attempts, the claim order's columns
under both orders, its lane, its large jobs, its queue and its rerun, the claim rule, the checkpoints, the holds and
the windows' reuse), `MongoPublicationLegs.scala` (ten: the publication, the storage's maintenance, the transient and
the provider's records with the back-off and the cool-down, the replay of the claim order, the annotation
continuations under both claim orders and at the large size), `MongoSearchLegs.scala` (two: the search index and the
expression hints), `MongoActivityLegs.scala` (three: the collectors, Activity and its claim-order reads),
`MongoFileLegs.scala` (part uploads and raw files), `MongoOwnerProfilesTest.scala` (owner profiles, rebuild
retirement and the indexing read-policy case without Archive), `MongoRunAuthorizationTest.scala`, and `MongoAccountLegs.scala` (credentials and owner mutations). The
bounded owner-operation contract runs on stores with the capability, using scaled document and index-entry limits.

The legs by contract, beside those on ClickHouse (the column ClickHouse of the first table under "Storage on
ClickHouse", whose columns In memory and PostgreSQL are of the same contract suites). A number written as a sum is of
a contract that has two legs. A registration that waits is counted from the contract's source as it is there: an
`on(parts)(name)` with a part that `MongoAdapter.parts` does not hold, where one that is written over several values
is several cases.

| Contract | ClickHouse | MongoDB | Registrations that wait on MongoDB, by the part they wait for |
|---|---|---|---|
| `AccessEpochsContract` | 3 | 17 | none |
| `ActivityClaimOrderContract` | 14 | 18 | none |
| `ActivityContract` | 20 | 20 | none |
| `AnnotationAttemptsContract` | 5 | 6 | none |
| `AnnotationContinuationContract` | 12+12 | 15+15 | none |
| `ArchiveContract` | 10 | 10 | none |
| `ArchiveLifecycleContract` | 7 | 19 | none |
| `ClaimOrderColumnsContract` | 2+2 | 8+8 | none |
| `ClaimOrderLaneContract` | 3 | 4 | none |
| `ClaimOrderLargeContinuationContract` | 1 | 1 | none |
| `ClaimOrderLargeContract` | 5 | 5 | none |
| `ClaimOrderQueueContract` | 5 | 7 | none |
| `ClaimOrderReplayContract` | 1 | 4 | none |
| `ClaimOrderRerunContract` | 3 | 5 | none |
| `ClaimRuleContract` | 4 | 7 | none |
| `CollectorProgressContract` | 2 | 3 | none |
| `ExpressionHintsContract` | 8 | 12 | none |
| `IndexCheckpointsContract` | 7 | 8 | 2: SecondSpace 2 |
| `JobHoldsContract` | 31 | 35 | none |
| `MessageContextContract` | 13 | 15 | none |
| `ProviderBackoffContract` | 8 | 8 | none |
| `ProviderCoolDownContract` | 9 | 9 | none |
| `ProviderHoldContract` | 46 | 52 | none |
| `PublicationContract` | 5 | 10 | 4: publication last phase |
| `RawStoreContract` | — | 14 | none |
| `SearchIndexContract` | 26 | 43 | 5: Archive 1, StoredForm 4 |
| `SessionMessageSearchContract` | 12 | 15 | none |
| `SessionReadsBoundaryContract` | 2 | 2 | none |
| `SessionReadsContract` | 22 | 34 | none |
| `StorageMaintenanceContract` | 3 | 12 | 6: Archive 1, PartRetirement 2, StoredForm 4 (includes overlapping parts; one also needs the last phase) |
| `StoreFailureContract` | 21 | 26 | 6: PartRetirement 6 |
| `TransientRecordContract` | 24 | 25 | none |
| `UploadStoreContract` | — | 30 | none |
| `WindowReuseContract` | 2 | 6 | none |

| `CredentialsContract` | — | 13 | none |
| `IndexingReadPolicyContract` | — | 1 | 1: Archive |
| `OwnerMutationsContract` | — | 30 | 3: SecondSpace 3 |
| `OwnerOperationBoundContract` | — | 9 | none |
| `OwnerProfileContract` | — | 6 | none (includes one MongoDB profile-switch case) |
| `RebuildRetirementContract` | — | 4 | none |
| `RunAuthorizationContract` | — | 9 | none |

| Suite of the MongoDB storage alone | Cases |
|---|---|
| `MongoAccountUnitsTest` | 9 |
| `MongoActivityTest` | 5 |
| `MongoAuthorityTest` | 6 |
| `MongoCheckpointCostsTest` | 2 |
| `MongoClaimRuleTest` | 2 |
| `MongoCollectorsTest` | 5 |
| `MongoContentRowsTest` | 10 |
| `MongoDecisionsTest` | 8 |
| `MongoFileCommitTest` | 13 |
| `MongoFilePurgeTest` | 11 |
| `MongoFindTest` | 9 |
| `MongoIngestTest` | 19 |
| `MongoJobCostsTest` | 4 |
| `MongoJobDocsTest` | 12 |
| `MongoJobsTest` | 24 |
| `MongoKeysTest` | 5 |
| `MongoLedgerTest` | 14 |
| `MongoMassRetryTest` | 17 |
| `MongoOwnerAttemptTest` | 2 |
| `MongoOwnerRebuildCleanupTest` | 2 |
| `MongoPublicationCostsTest` | 4 |
| `MongoPublicationDocsTest` | 14 |
| `MongoPublicationTest` | 26 |
| `MongoPurgeTest` | 10 |
| `MongoReferenceSequencesTest` | 3 |
| `MongoRunsTest` | 5 |
| `MongoSearchCostsTest` | 3 |
| `MongoSearchTest` | 14 |
| `MongoSessionReadsTest` | 15 |
| `MongoSharedSearchTest` | 2 |
| `MongoStartTest` | 22 |
| `MongoValuesTest` | 6 |
| `MongoWindowLeftoversTest` | 11 |
| `MongoWorkTest` | 13 |

The MongoDB lane registers 77 suites and 927 cases with the parts Accounts, Uploads, Raw and UnchangedEpochCohort on: 38 suites that are
legs of contracts with 571 cases, and 39 suites of the storage with 356 (five of these, `MongoIndexingReadPolicyTest`,
`MongoOwnerOperationBoundTest`, `MongoOwnerProfilesTest`, `MongoRebuildRetirementTest` and `MongoRunAuthorizationTest`,
are counted with their contracts above). Counted from the JUnit XML of a
run that the gate passed. The cases that still wait depend on parts this store lacks:

- Archive: the Running-work case of `IndexingReadPolicyContract`; the 1,000-session scope case of
  `SearchIndexContract`; the searches unchanged after maintenance, rebuild retirement, purge erasure, and reads
  fenced by an indexing epoch in `SearchMaintenanceContract` (maintenance and purge erasure also need the last phase).
- Publication last phase: `PublicationContract`'s lost claim while staging; its resume-hint, progress and
  discarded-embedding-parts cases also wait on this phase, independently of Accounts.
- StoredForm: the per-owner vector ranking case of `SearchIndexContract`; the two purge/erasure cases of
  `StorageMaintenanceContract` (SV.R20 and N4); and its SV.R17 purge-before-maintenance case, which also needs Archive.
- SecondSpace, of the owner's mass retry: three cases of `OwnerMutationsContract`, each of which needs a second
  embedding space beside the mass retry's part (`UnchangedEpochCohort`, which this store has): that a mass retry
  writes nothing but its selection, with a failed job of another profile among what it leaves (K9, MR.R1), and
  the whole order of the refusals of its apply (MR.R12), both of which `MongoMassRetryTest` holds with that one
  state planted; and the apply of a plan made before a start under another embedding space moved the owner's
  target (MR.R12, MR.R16), a state that does not arise on this store, whose start retargets nobody.

Contract suites without a leg on MongoDB: those that have none on ClickHouse (the list under its tables), except
`RawStoreContract` and `UploadStoreContract`. Counts come from the JUnit XML for the MongoDB lane;
`chronicle/scripts/clickhouse-legs.py` only counts the ClickHouse legs. Other unregistered cases of the running legs
are counted by the parts they lack in the table above.

What only this store has is said with each concern above, suite by suite. The skeleton's two suites:
`MongoStartTest`, the layout written and refused; that a start whose declaration the store holds writes nothing, and
a refused start nothing either; a start on a database in which a collection exists with a collation of its own; what
a reading answers on a database that no start laid out; two stores on one database, as two processes, on an empty
database and on one that is laid out; the users' reconciliation, with a login that passes from one user to another,
and the security epoch's advances, which no reader finds without the change they count; who may read a source; a
directory installation at and beyond the bounds of a unit, with production's two numbers, and a storage whose bounds are beyond its
store's, refused where it is made; how each failure of the store reaches a caller; a case's place around a named
unit; the three answers of a try with a deadline; and that what this storage does not have says so and names no
unit. `MongoKeysTest`: that a key of several components has one reading, that a number of a key is its ASCII digits
under a locale of other digits, that the keys under some components are exactly theirs as the server compares them,
and that the server orders text by its code points, the order the ports state.

**Limits of this store**, each with its number and where it was measured. No configuration selects the store, so no
deployment meets one; the parts of the concerns above say more of theirs.

- *The semantic leg of a search is an exact scan on one thread*: 40 to 46 µs a vector of 1 024 dimensions, so 0.34 s
  for an owner of 8 000 pieces and 1.8 s for one of 40 000, and a read that fails `DeadlineExceeded` with no partial
  answer from some 110 000 vectors under an admitted budget (5 s a statement) and from some 450 000 without one
  (20 s) (`MongoSearchMeasurement`, the table of the search index above; the storage on ClickHouse compares 8 000 on
  several threads in 144 ms).
- *A lexical read costs the entries that hold its rarest word*: 28 to 33 µs an entry that holds every word of the
  text, so a word in nearly every piece takes 0.23 s at 8 000 pieces and 1.1 s at 40 000, and one owner's most
  frequent word passes the 5 s of an admitted read from some 150 000 entries on (the same table; the text index of
  the storage on ClickHouse does not grow so).
- *A unit writes at most 25 000 documents and 100 000 index entries* (`UnitBounds.production`; with a cache of 1 GiB
  a transaction failed from about 200 000 of the two together, and not with one answer:
  `shared/mongodb-runtime/README.md`, "What a unit can hold") and is refused `UnitTooLarge` beyond either before its
  first write. What follows from it:
  - an ingest that does not fit one unit (those bounds and 32 MiB of content) is several units under an ownership
    document (`ch_ingests`): 6 units and 2.2 s for 100 101 messages without a text, 9 units and 7.7 s for 50 000
    messages of 1 KiB (`MongoContentMeasurement`); what an attempt that was abandoned between two of its units wrote
    stays, read by nobody, until the next ingest of its source;
  - a part of a publication's pieces is cut into units by its index entries: 500 pieces of ordinary size a unit, 58
    of the largest that the profile admits, each of which is 1 708 entries (`SearchEntry.entries`, held to the
    server's own count of the keys by `MongoSearchTest`);
  - one switch changes the counts of at most 12 000 tags (`PublicationLimits.tags`: two documents a changed tag,
    24 000 of a unit's 25 000; at the bound a root's switch took 0.41 s and a version's 0.49 s,
    `MongoPublicationCostsTest`), and a publication beyond that is refused each time it is made and never published,
    where PostgreSQL and ClickHouse bound no switch by its tags;
  - what a superseded job kept for its windows is removed by the unit that ends the job within 4 096 documents
    (`CheckpointLimits.superseded`; a job that a worker drove keeps 17 at the most), and the rest by
    `CheckpointPorts.clearEnded()`, a bounded unit a call, which the maintenance calls until nothing is left
    (`MongoWindowLeftoversTest`).
- *A process that dies between a unit's last write and its commit holds every writer for up to 60 s*: every writing
  unit of every process fails `conflict-with-writer` until the server ends that transaction at its
  `transactionLifetimeLimitSeconds`, 60 by default (experiment 04 of the design document saw the server end a
  transaction at that limit, set to 3 s there; a process that lives ends the session of such a unit itself,
  `MongoCommitSuite`).
- *Nothing waits between processes*: of two processes' open units the one that ends later is refused
  `conflict-with-writer`, nothing of it exists, and its caller makes it again after 50 ms, 20 times at the most
  (`StoreUnits.Repeats.production`); a long unit beside a process that commits often, a large ingest's (1.0 s for
  10 000 messages, `MongoContentMeasurement`), can use its repeats up and is then answered as an unavailable store.
- *A document holds 16 MiB* (`MongoStore.DocumentBytes`; a unit stores a document of exactly that size and fails
  `unit-too-large` at one byte more, `MongoStoreSuite`): a text, a raw file and a value of a job are cut into
  documents (pieces of 64 KiB, strides of 1 MiB, at most 16 chunks of 2^20 UTF-16 units, which is 16 MiB of ASCII),
  and a request whose revision's document or one of whose messages beside its text would measure more is refused
  whole, `UnitTooLarge`, before anything of it is written.

## Durability and authorization

Ingest validates bounded exact JSONL files/digests and normalized source provenance, CASes archive head and writes immutable revision + durable job + payload-bound receipt in one transaction before ACK. A collector namespace/discovery-root/format/producer/subagent identity distinguishes copied sources. Historian episodes use the same source/revision/job/index/read path with `SourceFormat.Historian`, normalized `historian` summary messages and structured raw JSONL containing evidence references/metadata, not underlying evidence bodies; no separate domain parser or evidence fetch is performed. Retrying an unchanged lost acknowledgement returns the same receipt; changed payload or stale head conflicts. Pi parent edges may point to preserved metadata records, not only normalized messages. recordIndex is in the concatenated nonempty JSONL records in files order.

Sessions too large for one request upload in parts (`/api/ingest/uploads`, [contract](CONTRACT.md#part-uploads-additive-in-190)): an open declares the whole revision (digest, sizes, message chain), parts of at most 8MiB (one record of up to `4 × maxRecordBytes + 1MiB` alone, admitted like a large ingest) are validated and stored one at a time where no reader reaches them, and the commit checks them against the declaration and switches the head in one short transaction. An append sends only what follows the head. A declaration's title, project, git fields, producer, model and tags may hold U+0000, as a snapshot's may: the open stores the declaration after the same display projection as `/api/ingest` (the six characters `\u0000`), compares a repeated open in that form, and the committed session reads as the ingested one would (a server before this answered such an open 500 `unavailable`; a collector retries that `maxAttempts` times, 8 by default, and then stops the upload, which blocks its source: after the server is upgraded an upload that is still pending proceeds by itself, and a stopped one needs `chronicle-collector --retry REQUEST_ID` with the daemon stopped). A revision holds at most 2,147,483,647 records, its base included (record counts are 32-bit; a part that would pass that is 413 `too-large` before it is stored). Upload attempts expire one hour after their last part; the epoch maintenance loop deletes the staging of attempts that ended. The historical storage rollback (put collectors on `uploadProtocol = "whole"`, stop the server and run [`scripts/down-025-uploads.sql`](scripts/down-025-uploads.sql), whose header has the invocation) does not restore JSON wire compatibility. That rollback is closed once an embedding space of the form `text` is registered ([the one-way step](docs/operations.md#vectors-of-a-text-space-migration-044)).

Groups grant only direct same-group read visibility, never transitive access. Authorization precedes SQL rankings, counts, limits/facets/status and raw/message/ref reads; missing and unauthorized IDs are indistinguishable. There is no authorization-result cache. Open sockets authenticate each operation and heartbeat. A bounded32-entry per-socket queue serializes application work and reauthenticates at execution; a full queue returns an observable unavailable error. Captured ordinary replies recheck the same owner/credential at outgoing pull; only explicitly tagged committed Logout receipts can acknowledge their own revoked session. An unavailable delivery-time auth store closes retryably without falsely reporting logout. MCP runs retain their additional security-epoch/resource checks. Hello/Ping/Pong remain inline so a valid slow model request cannot prevent heartbeat consumption. Server Hello/heartbeat deadline expiry closes with retriable1013 (Try Again Later), allowing bounded automatic replacement after suspension; genuine protocol4400, authentication4401 and version4406 failures remain terminal. Invitations target existing stable user IDs, require affirmative sharing acceptance, expire after24h and are consumed once. Owner cannot leave: delete group. Revocation/removal is immediate for subsequent reads. Mutation request IDs bind full typed operations durably. Minted secrets return once; an uncertain mint's receipt is Result.Token with metadata only. The dashboard recovers that token ID for revoke/remint, never secret replay.

Purge is owner-only, deletes raw/messages/index/jobs and leaves an irreversible source tombstone; a stale collector cannot recreate it. Existing receipts remain to resolve lost acknowledgements. To deliberately restore, change collector namespace and use a new request ID.

On memory and PostgreSQL, the owner unit (with or without a mutation receipt) also detaches the live incarnations
in `chronicle-pieces` and `chronicle-heads` in that commit. The memory archive’s direct purge uses the same detach.
A live incarnation without a head is detached too; an absent or detached one is not written. Consent, admission,
enablement and the presence of a publication do not gate erasure. A receipt replay does not run the purge again.
The detach invalidates the old stages and install receipts without walking them; the Chronicle preparation journal
is left intact but no longer authorizes work. Legacy maintenance deletes purged data and retires replaced
generations as before. The separate [shared-index collection step](#shared-index-collection) reclaims detached
index storage after logical detachment.

PostgreSQL retains the owner mutation mutex → open upload row → source row → legacy deletions (with security-epoch
updates) → receipt → pieces then heads order, on the same read-committed connection. The preparation journal’s
source key-share is no-wait when it conflicts with a source lock; a purge never holds retrieval source guards while
waiting for legacy rows. Startup checks the compatible namespace markers without taking source guards. Its
admission reconciliation holds the directory’s locks and writes only admission facts, not source incarnations. In
memory, the archive lock and undo scope (with account undo for an owner unit) enclose the retrieval rows unit; no
nested commit is used. A rolled-back owner step discards its pending detach, and a refusal of either namespace
aborts the whole joint unit.

The offline PostgreSQL purge in `chronicle/scripts/down-024-epoch-layout.sql` refuses before writing if a selected
source still has a live incarnation in either namespace. It reads `pony_retrieval_mf_lives` in every schema
(including headless incarnations), regardless of the operator’s search path. Purge those sessions through the
current server before following the [rollback sequence](docs/operations.md#upgrading-to-streamed-indexing-migration-026).

## Indexing and recovery

On memory and PostgreSQL, every start (`serve`, `serve-standby`, and PostgreSQL `migrate`) reconciles admission in `chronicle-heads` and `chronicle-pieces` in the same first unit that installs the account directory. Each namespace ends with exactly the final enabled accounts and every group membership, including disabled accounts' edges. The start reads the index through pages of at most 1,024 facts and adds or removes only differences. An unchanged index gets no admission writes. The memory archive lock, or PostgreSQL's existing migration 009 table locks on `ch_users` and `ch_members`, exclude serving admission writers until this unit ends. Failure in the first unit leaves the directory and both namespaces unchanged; later PostgreSQL phases do not undo a committed first unit.

For `N` known accounts (`E` enabled) and `M` membership edges, the comparison scans the directory and holds sets of its `E + M` facts and one namespace's readback at a time, independent of the number of sessions or sources. PostgreSQL adds two directory queries. With an empty admission index it also makes four empty page reads and `2(E + M)` single-fact writes. With an already correct index it writes nothing and makes `2(P(E) + P(M))` page reads, where `P(k)` is the number of pages of `k` facts (at least one per scan; normally `ceil(k / 1024)` for nonempty Chronicle keys; pages can be shorter at the byte bound). Memory makes the same logical reads and writes without JDBC. These are reconciliation costs, not the existing costs of migrations, directory installation or retargeting. The later source fill and reader cutover are separate.

To keep document embedding running during an annotation outage, and vice versa, set `indexing.embeddingSessions` to the number of dedicated embedding workers (1–8). Omitted or zero preserves combined scheduling. `annotationSessions` then controls the annotation pool; `embeddingRequests` still limits document and query calls together. Only accepted decisions produce vectors, and search sees complete publications only. See [Independent indexing workers](docs/operations.md#independent-indexing-workers-migration-072).

Indexing is streamed: each worker holds one window of its revision at a time, keeps each window's accepted annotation and embedding parts as durable checkpoints, and publishes from them in bounded batches into a staged generation that becomes visible at one short switch; `maxIndexingBudgetBytes` bounds one window and one message, and `maxSmallJobBudgetBytes` is retired (accepted without effect, logged once at start). Details: [Oversize guards](CONTRACT.md#oversize-guards); upgrade, settings and rollback: [operations](docs/operations.md#upgrading-to-streamed-indexing-migration-026). A new run takes an earlier run's annotation decisions by reference and embeds its pieces itself: a `RetryJob` of a Complete job calls no annotation model and embeds again. A run's accepted embedding parts are removed once it has ended (its job was given another run, is Complete, or is Failed at a revision below its source's head), by the worker after its switch and by the background upkeep in bounded statements, except a part that a reference of a run that has not ended still names (earlier releases wrote such references); a run that has not ended keeps them, that of a job Failed at its source's head included, and the decisions stay as long as their job: [operations](docs/operations.md#embedding-parts-of-ended-runs-migration-038). An append publishes only its tail as the next version of the published generation (`indexing.incrementalPublication`, default true); every piece keeps its passage's final summary and tags unless `indexing.metadataHorizonWindows` (default 2147483647) sets a finite metadata horizon, which bounds what an append writes again inside a long open passage and changes what search matches in its older pieces (opt-in; its effect on real-model relevance is not measured (scripted mechanism result only: reports/ingest-c/REL/RESULTS.md); on the clone it would save ≈ 2 % of append work). Limit: append publication work = the addition plus the passage still open at the cut (clone: p99 20 windows / 1,210 pieces, max 64 windows / 3,858 pieces): [operations](docs/operations.md#incremental-publication-migration-028). A transient storage failure holds a job with back-off instead of charging its attempts, and publication statements run under `indexing.publicationStatementTimeoutMs` (default 300000): [operations](docs/operations.md#publication-after-a-database-restart-migration-029). The worker and the HTTP layer decide on the class of a storage failure (`StorageFailureClass` in `server/src/main/scala/chronicle/StorageFailure.scala`: what a caller may assume of the failed operation, whatever the backend), never on what the backend reported. A job's transient classes are `Unavailable` (the store cannot be reached or admit the work now), `Overloaded`, `DeadlineExceeded` (the store ended a statement at its time limit) and `LeftoverStaging` (an earlier attempt of the job still writes its staged rows); a try of a failure record is made again after these, after `LockTimeout` and after `OutcomeUnknown` (a try cut at its deadline); REST answers `Unavailable` and `Closed` 503 `unavailable` with `Retry-After`; every other storage failure is a `Fault` (charged, not tried again). What a hold is, is stated by the archive's port (`SessionArchive` in `server/src/main/scala/chronicle/Core.scala`): the job is Queued and no claim of any claimer takes it before the hold's end, a time on the store's clock; a record is written only for a claim that is still current, and a repeated record is answered, not written again. What the record of a failed attempt decides (terminal, superseded, held or queued again; the count of consecutive failures, the back-off's delay, the refund) is one pure function for every store (`FailureRecord`), which the PostgreSQL archive applies with its fenced statements and the in-memory archive of the contract suites with its own state. The PostgreSQL adapters classify at one boundary, the transaction methods of `Database` (`PostgresFailures`): a restart or a lost connection (SQLSTATE 08xxx, 57P01-57P03), no connection by the acquisition deadline and a full or timed-out admission are `Unavailable`, a statement timeout (57014) is `DeadlineExceeded`, a lock timeout (55P03) is `LockTimeout`; a storage failure keeps the SQLSTATE and the JDBC failure for the log lines (`sqlState=`, `exceptionClass=`), which are unchanged.

On memory and PostgreSQL, a publication prepares an **uninstalled** version of its pieces in `chronicle-pieces` after writing the legacy search rows and before switching the legacy publication. The version is the generation UUID plus the full content digest, not a manifest pin. The index handle identifies the session projection and the embedding space, so publications from different annotation profiles of that space are searchable together. The journal still records the claim's Chronicle profile. A candidate can carry slots only from its immediate legacy parent, where its plan inherits those slots and that parent's installed journal receipt still names the live incarnation and installed pin. The receipt and its sealed checkpoint bind the owner, Chronicle profile (which must resolve to the handle's embedding space), component form, count and digest under the namespace's lexical rule. Chronicle's legacy lineage requires the exact same Chronicle profile for parent and child, so an annotation profile change starts a new lineage. A receipt that matches the live pin and incarnation but contradicts its own sealed count or digest is a fault, judged before coverage; a consistent parent that is too short for the inherited slots is a miss. No receipt (including a restore without an installation receipt), different pin or incarnation, incompatible binding, no inherited slots, or no parent means stage whole.

Preflight verifies the complete parent digest against its installed receipt by folding bounded index pages at the parent pin, including slots the child replaces or omits; stored content that differs from what the receipt sealed is a fault (the attempt ends, nothing is switched or staged whole). In the same pass it folds inherited digests and fresh stored vectors (Float32 or exactly widened half) into the child in logical order. This produces the same digest, count and version as whole staging. The candidate plan (including PostgreSQL's exact readiness count) is built once. Each read page checks the same staged write, claim authority, predecessor and journal markers, and pieces incarnation and complete head, including its metadata revision. No snapshot survives a page. Carry reads no inherited piece or vector page from the legacy store. Description pages merge the named revision's metadata with surviving generated tags; their examined-tag seek advances independently of the emitted pair checkpoint, including after an empty page or a partial append. The write unit checks the same witnesses under its publication guards, then commits index changes with the Chronicle journal. Fresh pieces and pairs keep the working bounds of 256 offered rows and a conservative 4 MiB estimate (an indivisible item is tried on its own). One carried append initially offers up to 128 slots inside one inherited run, limiting it to at most 128 intersected leaves. Each unit verifies at most one seal page, separately from any append for carried attempts.

Definite capacity refusals split the offered page in a new unit, without advancing the checkpoint. A single-slot capacity refusal during preflight allows whole staging only before starting the carried attempt. After begin, a singleton carried append refusal fails preparation: storage already accepted those bytes in the parent, so this is not expected. Incomplete or unavailable parent data, a stale claim, or parent replacement during preparation ends the attempt without switching to whole: a parent replaced while its checkpoint is proven is a stale publication (replan), a broken checkpoint at an unchanged pin a fault. The per-candidate journal caps open attempts at 16 and retains their index tokens and progress, without storing payload or tags. It records the carried parent pin, absent for whole and for attempts from before migration 062. A confirmed same-version replacement drops its retired predecessor's record in the same commit, retaining the new token and all independent drafts and stages. A retry rereads the plan and parent, rederives the digest and resumes the matching durable prefix. A new call against a metadata-only refresh of the same proven parent replaces the uninstalled token with one bound to the new metadata fence. In-flight capacity splits retain the original expectation even if the opening unit rolled back.

The switch pins the exact sealed version and records its pin on that attempt in the same unit as the legacy pointer, retirement, cohort and job. It compares a bounded witness of the staged write and the index fences; it does not reread pieces or metadata pairs. Inherited content remains readable through the child's pin after legacy retirement: its ranges name the immutable origins rather than following publication ancestry. If a switch response is lost, a fresh joint snapshot must confirm the receipt, job, pointer and index before acknowledging it. A known rollback may repeat the publication under live authority; a mixed or unavailable observation does not authorize another switch.

The memory and PostgreSQL archives also offer an internal `fillPieces(session, countLimit)` for a session's current
published generation. It does not enumerate sources or take a job. Density, vector and description preflight seek
one bounded page per read unit; only the folds and seek positions cross units. The same whole-preparation projection,
version and seal apply. Preparation takes no source writer lock: its pointer probes must still name that publication.
Only the installing unit compares the publication and the index fences under the owner target, preference and source
locks. The installed pin and its receipt commit together. Migration 063 distinguishes claimed attempts from
published fills: only claims name a job, run, fence and staged tuple. A fill's port proof names its own attempt; no job
transition takes ownership of that token. An ordinary successor can carry from the filled parent or withdraw its pin
if the successor is not indexable. An ordinary candidate overtaken by a fill repeats its publication on the same claim when its index compare-and-swap
is refused, or when a refused preparation write is explained by a freshly witnessed change of the index point.

In PostgreSQL, the first checkpoint of each attempt takes the journal foreign key's source key-share, as ordinary
preparation does. The fill requests it without waiting, before any retrieval write guard. Later checkpoints update
the existing row, without taking a source row lock. While the key-share is held, a waiting-order or source-ID job
claim can pass over that source (`FOR UPDATE SKIP LOCKED`); an owner's retry, bulk or mass retry, rebuild or startup
retarget can wait for that one unit (`FOR UPDATE`). Ingest and publication switch use `NO KEY UPDATE`, and purge
updates no key column, so the key-share does not make them wait. The measured first-checkpoint units, including
commit, took 36.1, 16.4 and 21.0 ms for the three sizes below.

The pieces guard is separate from the source-row locks. A purge or child switch that reaches the index while a
fill preparation unit holds this session's pieces guard is refused with `ConflictWithWriter` rather than waiting
for the guard. Nothing of the refused unit exists. The request answers unavailable and must be tried again; the
worker repeats the switch within its claim. The units of a session's fill follow each other, so these refusals can
recur until that session's fill ends (the Fill wall times below measure that interval).

A fill holds publications whose profile is not executable in the deployment's embedding space (including retained
registry profiles that this deployment does not execute), ones not in the current dense format (in
PostgreSQL, a missing or different legacy ranking ordinal is not a dense slot), disabled owners, and owners whose
indexing preference is off. Holds write nothing; so do an absent publication or tombstone and a confirmed installed
pin. Counts, singleton capacity refusals and invalid vectors can leave a `NotIndexed` receipt with no pieces head;
this never detaches a headless incarnation that another candidate may already share. The heads index, jobs and
legacy published pointer are unchanged. A lost switch reply is resolved only by fresh joint observation; a proved
rollback with unchanged authority is retryable.

**PostgreSQL preparation measurement (768 dimensions, Float32).** `PostgresPiecesCarryMeasurement` uses an owned test cluster with the PostgreSQL runner's non-durable settings. A pair uses the same legacy candidate and parent: stage and seal it whole with the receipt hidden, then replace that uninstalled attempt with a carried one. Both yield the same version and digest. Time is wall time from preparation entry through seal commit, excluding legacy staging and the switch. Statements count JDBC prepared executions; WAL bytes are the cluster's insertion-LSN delta. Carry runs second (potentially warmer), and its numbers include replacing the uninstalled whole attempt. One observation per mode and shape; load is the host's one-minute load at start/end.

| Total / fresh in carried shape | Mode | Committed units | Statements | Wall (ms) | WAL (bytes) | Role `work_mem` | Load |
| --- | --- | ---: | ---: | ---: | ---: | --- | --- |
| 2,643 / 132 (5% tail) | Whole | 49 | 1,625 | 3,455 | 14,637,496 | 4 MB | 50.52 / 50.52 |
| 2,643 / 132 (5% tail) | Carried | 68 | 2,297 | 2,069 | 2,259,528 | 4 MB | 50.52 / 50.15 |
| 20,000 / 200 (three windows) | Whole | 373 | 12,036 | 27,619 | 110,071,360 | 4 MB | 46.91 / 41.49 |
| 20,000 / 200 (three windows) | Carried | 502 | 16,669 | 14,776 | 17,049,648 | 4 MB | 41.49 / 43.42 |
| 80,096 / 336 | Whole | 1,497 | 48,143 | 112,066 | 440,057,248 | 4 MB | 75.50 / 75.01 |
| 80,096 / 336 | Carried | 1,997 | 66,156 | 64,324 | 56,317,792 | 4 MB | 75.01 / 65.74 |

These measurements predate splitting candidate preflight into read units. They include the parent verification: the former preflight unit read every slot at the parent pin in pages of 256 (10, 78 and 312 reads for these parents), folded them against the digest the parent's receipt committed, and took the inherited digests from the same pass. The reads replaced those of inherited slots alone; the additional slots were the few the child replaced or omitted. These runs took more units and statements for carry, but less wall time and WAL. Seal still visits the whole logical version; these observations are not ceilings or production latency estimates.

**PostgreSQL fill measurement (768 dimensions, Float32, role `work_mem` 4 MB).**
`PostgresPiecesFillMeasurement` uses the same owned-cluster settings and PostgreSQL insertion-LSN and JDBC counters.
Both modes use a new root of the given size and the same piece shape. Whole includes preparation through seal but not
its switch; Fill includes the read of the published generation, preparation and install. Legacy staging is excluded
from both. Fill runs second. These are individual observations, not latency or WAL bounds.

| Pieces | Whole units / statements / ms / WAL bytes | Fill units / statements / ms / WAL bytes | Whole / Fill load (start → end) |
| ---: | --- | --- | --- |
| 104 | 1 / 86 / 469 / 557,832 | 8 / 174 / 380 / 567,272 | 41.86 → 41.86 / 41.86 → 41.86 |
| 2,643 | 49 / 1,628 / 3,996 / 14,304,304 | 66 / 1,772 / 3,714 / 14,490,608 | 42.76 → 42.76 / 42.76 → 43.02 |
| 20,000 | 373 / 12,038 / 25,726 / 109,178,176 | 458 / 12,564 / 24,709 / 110,940,272 | 43.28 → 40.18 / 40.18 → 37.09 |

For dense input the bounded-fill contract observed at most 256 legacy rows per unit on either store, whether pieces
or generated tags (a tag seek can examine one additional key for continuation). PostgreSQL also seeks active
lineage intervals in bounded pages, carrying the coverage boundary until they prove contiguous, disjoint membership
through the declared count. It probes at most two chunk matches per slot and checks for rows beyond the count.
With 2,048 extra rows at one slot, it read two rows in the rejecting unit and wrote nothing. With two origins at
one slot, it rejected two interval headers without reading any payload; memory rejected the same malformed
realized membership from its slot count alone.

A stated limit of that proof: it covers the lineage's open intervals, which are the members of the published
version while that version is the lineage's latest, as every publication leaves it (a publication retires its
parent's intervals with its own version and becomes the published version in one commit). A retired interval
that claims an end beyond the published version is written by no writer and is not detected by the fill: its
rows are not installed, and the rest is. Production held none on 11 December 2026 (0 of 22,819 published
lineages; the largest held 566 piece intervals).

Oversized counts or indivisible rows, invalid stored vectors, and claims whose profile does not resolve to the handle's embedding space are not indexable; otherwise authorized publications still publish to the legacy store. The same switch detaches the published predecessor’s pieces incarnation after checking its pin, or detaches a headless incarnation in which this preparation holds its own draft (whichever attempt opened it). A headless incarnation that holds no draft of this preparation stays intact with its drafts: neither serves message content. The journal records the reason, any detachment, and the resulting fence. The next indexable publication stages a whole version, reusing the incarnation if it stayed live. Neither outcome changes `chronicle-heads`. The shared reader for memory and PostgreSQL implements the same
`SearchIndex` port over `chronicle-pieces` only: one joined snapshot for rank or value selection, the
publication, installation pin and piece slot checks, and delivery. A mismatch fails the whole search. The shared
word rule and scores apply; vectors are the components stored at the switch. Publications recorded as not
indexable count for neither hits, facets nor tags. Rank and admitted value reads use a caller-supplied whole-index
call deadline. The search contract exercises ranked expiry only on PostgreSQL: memory's deadline lives inside
its in-process `rank`, which the test cannot hold. A session purge detaches the session from both
namespaces in the tombstone's own commit without scanning the preparation journal.

### Ended preparation attempts

Under either `search.index` setting, PostgreSQL and memory sweep the pieces preparation journal before collecting
index work. An older checkpoint without a receipt cannot resume after a newer row is recorded. For the last row,
the sweep requires permanent loss of authority: a missing, ended or refenced job, a missing or rewritten staged
write, or (for a fill) a different published generation. A changed index incarnation does not end the latest
checkpoint: the pending switch must be able to report the race, and an omission can still finish. Lease expiry
does not retire a dead worker's attempt: its job must be reclaimed or otherwise lose authority. A newer ingest
or a change to head metadata is not enough. An interrupted fill of a still-published generation can still resume.

Each pass first tries up to 32 prune units, then up to 32 open rows, in key order with wrap at the end.
A busy journal row uses one prune unit and advances the seek within its notice; later passes revisit it.
A pointer switch or tombstone queues a notice in its own commit; PostgreSQL upgrades also seed past changes in
bounded, resumable pages. Under the source guard a notice prunes one installed or omission receipt, or one
tokenless retired ordinal, of a superseded publication or a tombstoned source. It changes no index data. A later
retirement that leaves such a marker queues it again, including if a fill checkpoint committed after the notice
was acknowledged. The current publication's receipts stay, including when indexing is held or its pin has changed.

At the upgrade that introduces pruning, stop all earlier processes before the new release runs its first maintenance
pass. If an earlier sweeper retires a late checkpoint after the new sweep acknowledged its notice, there is no new
notice: a tokenless marker stays in the journal. It has no content, takes no open-attempt slot, and has no other effect.

The sweep tries Chronicle's publication permit and locks without waiting. Each open retirement commits the journal
change with abandonment of the stage or draft through the index port. Detached work is already queued for collection,
so no abandonment call is made for it. Collection still runs if either sweep phase fails. The `pieces sweep:` line
reports pruning separately from open retirement and busy work; a port refusal logs the session ID, never its content.

Only open attempts count against the 16-place history limit. The sweep retains the working candidate's latest
request ordinal and one inert replacement token per version staged in the live incarnation, including after index
collection: a retry of the same content needs that token. Successor and tombstone notices also drive a bounded,
source-local walk of replacement rows, with a budget of its own beside receipt pruning and open retirement: an inert
token is dropped only after its incarnation has advanced, the latest ordinal is kept when the candidate could
return, and nothing is acknowledged past a busy row. Still awaiting pruning: historical detached anchors without a
pending notice, the withdrawn omission of a first publication, a PostgreSQL tombstone repair after its notice was
acknowledged, and markers of never-published, non-purged candidates. Empty live incarnations stay open for the next
preparation.

### Shared-index collection

At the end of each epoch maintenance pass (the loop waits 60 seconds between passes), Chronicle gives
`chronicle-pieces` and `chronicle-heads` up to 256 collector calls **each**. A call reads the namespace's checkpoint
and takes one bounded collector step in its own write unit; discovery can advance without reclaiming a part. The
first idle call, a refusal, or the budget ends that namespace's work. A writer already holding the target source
ends that namespace's turn as `busy`, with the checkpoint unchanged. Any other step failure ends the namespace
as `failed`. Both namespaces get their turn before the first failure is raised.

PostgreSQL takes a collector-only namespace lock before reading the checkpoint so replicas do not count a replay
as new work. No Chronicle lock or writer call follows the collector step in that transaction. The adapter lets a
writer of the same source wait for one in-flight collector step. Memory serializes both with the archive lock.
MongoDB and ClickHouse do not yet write these indexes, so this step does nothing on them.

PostgreSQL and memory read `collectionBacklog` once per namespace after both turns, in separate reading units.
They emit one summary if either namespace advanced, stopped behind or busy, or has queued work. For example:

```
index collection: chronicle-pieces steps=256 reclaimedParts=45 end=behind behind=true backlogItems=90 oldestSeconds=82 oldestPurgeSeconds=26; chronicle-heads steps=3 reclaimedParts=1 end=idle behind=false backlogItems=0
```

`steps` counts committed calls, including a final idle probe, but not a refused unit. `behind` means the last
call advanced at the budget, or the namespace ended busy. Ages use the server clock, in whole seconds and never
negative; absent origins have no age field. A failed backlog read is reported as `backlogItems=unknown` if a
summary is due; it does not skip the other read or replace an earlier failure. The summary precedes any pass
failure report. A pass that makes no progress and finds both namespaces idle and empty emits no summary.

Collection follows the port's queue order and preserves parts still reachable from live publications or readers.
Physical reclamation follows logical removal by the queue's length; purges have no priority or reclamation
deadline. PostgreSQL removes the stored rows; reuse of dead tuples and pages follows normal vacuuming.

**PostgreSQL collection measurement (768 dimensions, Float32).** `PostgresPiecesCollectionMeasurement` uses
an owned cluster with the PostgreSQL test runner's non-durable settings. Wall time includes the committed
collector calls, idle probes and backlog reads, not the setup, ingest, publication or purge. The first run includes JVM/IO warmup;
WAL is the cluster's insertion-LSN delta. Steps in this table count only advancing calls, by namespace. These
are single observations, not production ceilings.

| Retired shape | Pieces steps | Heads steps | Wall (ms) | WAL (bytes) | Role `work_mem` | Load (before/after) |
| --- | ---: | ---: | ---: | ---: | --- | --- |
| One superseded head | 0 | 4 | 270.7 | 4,072 | 4 MB | 53.47 / 53.47 |
| Superseded, 104 pieces | 4 | 0 | 27.4 | 26,192 | 4 MB | 53.47 / 53.47 |
| Superseded, 2,643 pieces | 28 | 0 | 153.2 | 621,696 | 4 MB | 51.25 / 51.25 |
| Purged, 2,643 pieces and head | 34 | 10 | 180.1 | 633,376 | 4 MB | 51.07 / 51.07 |

24,000 superseded heads and 24,000 superseded 104-piece publications require 96,000 steps/day in **each**
namespace at these shapes. The 256-step budget gives about 369,000 steps/day per namespace at one pass a minute,
or about 351,000 at 63 seconds between pass starts. That leaves margin for the measured workload. Actual
throughput depends on the work mix, the duration of all maintenance steps and consecutive successful passes.

In a hand-written PostgreSQL or memory server configuration, `search.index` selects `legacy` (the default) or
`shared` at process start for session search and both Archive presentations (Table and Cards).
`search.indexDeadlineMs` is an integer from 1 to 9,223,372,036,854 milliseconds (the largest whole millisecond
value representable by the reader’s duration type), with no default. It is required for `shared`. `search.indexScan`
is `exact` (the default) or `approximate`. `legacy` validates both settings but uses neither, so switching back
requires changing only `search.index`. There is no per-request fallback.
The shared reader uses the same `chronicle-pieces` namespace and deployment profile that the existing archive start
initializes and checks on PostgreSQL and prepares in the same archive on memory; an exact reader can serve a fresh
empty index. On PostgreSQL an incompatible namespace marker or profile prevents startup before listening. A successful
shared start logs `search index=shared indexDeadlineMs=<value>`, appending `indexScan=approximate` only when
selected. The shared session search matches Unicode words rather than substrings, applies English stemming and stop words,
and understands quoted phrases, `or`, and leading minus.
The shared search index serves production-size corpora on PostgreSQL only; see [Corpus limits by store](../shared/retrieval-core/README.md#corpus-limits-by-store).

For PostgreSQL `shared` search, fill the shared index, build and analyze the Manifest ANN **entries** index for
the deployment's embedding dimension, and check `Ready` and the full cursor plan before selecting
`search.indexScan: approximate` and restarting. See the [PostgreSQL adapter’s index instructions](../shared/retrieval-postgres/README.md#operating-the-manifest-vector-index).
Serve and standby refuse to listen with approximate shared search unless the entries index is `Ready`; the old
pieces index is not sufficient. If the required index is lost while serving, broad semantic and hybrid reads
above the exact threshold refuse `unavailable`, with no fallback. Lexical, named-session and small-corpus reads
still rank exactly. Byte-identical stored vectors share an ANN entry (in the `text` form, an owner's equal texts
supply identical stored vectors), but each piece needs its own admission. Approximate ranking can miss a near
piece, and a window still short after the wider pass is refused, never returned as a short answer.

This selects `search_sessions`, `related_sessions`, `list_facets` and `search_tags` in MCP (including the MCP test
model's tools), and `Search`, `ScopedSearch`, `Related`, `Facets` and `ScopedFacets` on the versioned socket. The
MCP catalog follows the selected reader. Archive `Archive` (Table) and `ArchiveSearch` (Cards, also used by CLI `archive`) follow the same boot choice.
Legacy Archive Lexical matches case-insensitive literal substrings in source and metadata.
Shared Archive Lexical matches stemmed words in published piece text, summaries, tags and head metadata, not substrings within words; stop-only and punctuation-only operands match nothing.
Unpublished titles can match, but unpublished, ahead-of-publication and context-only message text does not; Find remains literal.
One-shot commands do not build a session search reader.

The shared Archive reader binds every returned evidence address before choosing pieces.
The request path chooses by the bound reader's type; a reader that does not present the shared door's type, including a forwarding wrapper, uses the legacy request path and its preflight.
 PostgreSQL takes the tie from `ch_search_chunks.ordinal`, distinguishing an unknown ordinal
from a missing or misattributed posting. Binding makes one pass over the serving lineage's piece-range
metadata, keeping only version-valid ranges that contain a requested slot. That pass scales with the range
rows for the lineage, not the number of pieces they cover; only the named chunk and posting keys are probed.
The earlier single-slot probe visited 27 ranges and discarded 26. At 24,000 pieces on an owned PostgreSQL
fixture, binds for either one or 32 early or deep slots visited 0 ranges (flat), 1 (carried), or 24,000
(fragmented), once per bind. The chunk seek uses scalar generation and ordinal equalities: PostgreSQL reduced
the tested row comparison to a generation-only scan, discarding 23,999 chunks on each of 32 probes. The
scalar form used both keys of `ch_chunks_order`; the posting probes used `ch_search_chunks_pkey`. These are
fixture observations, not production ceilings; the 80,096-piece plans were deferred under the host hold.

**Production activation is separate from making the reader selectable.** Before switching, measure representative
PostgreSQL recall, latency and completion against legacy (including selective exact ranking and rescue after a short
approximate window), the Archive's cost at production corpus size, and the installation write hold for the largest
production publication. Fixture verification does not establish those bounds.

The shipped `search-fill` still holds and counts earlier-space publications it cannot install. The separate held
walk is not invoked by that command. Where a proved earlier-space installation exists, shared Lexical can read
its words, and shared Hybrid can match those words; its earlier vectors are not used in semantic ranking.
Per Q620, aggregates of restored publications rely on live index admission and the atomic publication of installation
and receipt; the verifier reports a lost receipt.

Bounded PostgreSQL worker lanes claim `FOR UPDATE SKIP LOCKED`, increment a fencing token, renew300s leases every30s and perform bounded requests. Under the default claim order (`indexing.claimOrder` `source-id`: owners by id, then sources by id) a claim that finds a job and cannot take it, because another lane claimed it first or another transaction holds its row, passes it and asks the same owner for its next job; it tries at most eight jobs of one owner (`ClaimOrder.maxProbes`) before it goes on to the next owner. Short of that bound a lane neither idles nor serves a later owner while an earlier owner has work that this lane's claim may take and that stays free for the whole claim. Five automatic job claims maximum for infrastructure recovery; expired last-attempt leases become visible Failed. Annotation validation has its own durable, per-window limit of five rejected responses, rather than spending one job claim for each rejection at a different window. Raw/status reads do not depend on the index. New archive heads fence unfinished older jobs with `superseded-revision`, except a job Running with a valid lease, which finishes and publishes its own revision; the head job of that source and profile waits for it, and the next claim supersedes an older job whose lease ended. A job of an older revision is never queued again (a retryable failure, stage handoff or large-job deferral ends it superseded), and a publication never replaces a newer revision's published generation. A server start supersedes every unfinished older job, as their leases belong to the previous process. Failed retry preserves its run UUID, accepted work and historical error/stage, advances the annotation retry epoch, and retains prior reservation rows for audit; deliberate Complete recompute and confirmed force-all owner rebuild rotate runs. Every checkpoint read/write and final publication rechecks live owner, target/profile/epoch, immutable source binding, job/run/fence and lease. Accepted annotation decisions and exact-source vector batches survive reclaim/restart; response-before-commit crashes can still repeat an uncommitted provider call. Publication, search replacement and one-shot retirement are atomic and roll back together on lease loss. Ordinary future publications preserve current-policy history; explicit accepted rebuilds may retire obsolete derived pins, never raw revisions/receipts/job IDs.

The sole executable policy is `ContextAwareProblemsV1`: windows of at most64 original-source fragments, each at most2048 UTF8 bytes, explicitly cover every normalized scalar once as Problem or Context. Only Problem slices receive summaries/tags and exact-source vectors; no message joining, role/prefix blanket exclusion or fabricated Context metadata occurs. Context-only/empty sources publish complete zero-problem generations without embedding calls. Context does not close an open problem. Existing-problem carry is bounded to4096 source bytes/16 fragments; **zero Context text is carried across windows**, so older Context-only antecedents are a known bounded-quality limitation. All original normalized bytes/positions remain readable and searchable through selected-history Find.

Annotation requests require explicit `annotation.requestPolicy`; the maximum-reasoning policy retains65536 completion tokens, maximum reasoning and the configured900-second operation deadline. Both header/idle timeouts and whole-request body consumption respect the configured finite deadlines. A provider point written at a fragment's scalar count is read as the next fragment's offset 0 and stored canonically. With `indexing.annotationContinuations` on (default off, read at start), an answer that stops at a fragment boundary keeps its parts: the rest of the window is asked from that fragment on, with the carry after them, and the window is stored as one complete decision; a kept answer counts among the five non-final answers, and kept parts survive a reclaim or restart; off, such an answer is rejected `annotation-partition-incomplete` and the whole window asked again ([operations](docs/operations.md#resumable-annotation-continuations-migration-031)). Annotation `model-output` and exact `model-output/truncated` responses share a five-rejection limit per immutable window/input and explicit retry epoch, with identical input/policy on each local attempt. Transport/deadline failures are not locally retried and retain the five-claim infrastructure limit. Each provider-call authorization is reserved durably before invoking the annotator; cancellation/crash/admission wait may consume an authorization without an observed provider call, but not a validation rejection. A separate ten-authorization backstop bounds unknown outcomes; under the serial-window/five-claim invariant, at most nine authorizations are needed before terminal failure. Accepted checkpoints bypass authorization entirely. Rejection recording is idempotent per reservation and fenced to its original claim. Five rejections yield `annotation-attempts-exhausted`; the authorization backstop yields `annotation-reservations-exhausted`. Logs retain typed safe rejection reasons and bounded structural details, and the reservation ledger retains reason tokens, never rejected text. Annotation telemetry captures usage before decoding and counts decoder rejection as a failed call, not a successful annotation. Every validated decision and accepted embedding batch is durably checkpointed before later stages, not merely buffered in memory. Source/profile/run/input/carry identities are immutable, and corruption fails closed rather than causing a hidden recomputation. Logical revision UUID bindings survive logical restore; physical xmin is not a durable identity. Summary/tag limits use Unicode scalars, and generated NUL/unpaired surrogates are rejected. Annotation metadata is untrusted; collector metadata and source provenance remain distinct. See [CONTRACT.md](CONTRACT.md) for coverage, recovery, retirement and current-wire details.

With the legacy PostgreSQL reader, semantic/hybrid queries require a verified compatible embedding space and use HNSW ANN candidate retrieval, followed by exact cosine reranking on the stored vectors: full-precision PostgreSQL `vector` values in an embedding space of the form `piece`, and in one of the form `text` the `halfvec(dimensions)` value that is stored once for each distinct text of an owner ([operations](docs/operations.md#vectors-of-a-text-space-migration-044)). The HNSW index is an expression index of normalized `halfvec(dimensions)` over the search rows in a `piece` space and an index of the stored values in a `text` space, supporting1..4000 dimensions (including2048); unsupported dimensions fail configuration validation rather than silently using exact scans. Current lexical queries use the GIN `@@` predicate and report exact matching-session totals. They read the pieces' word lists (text, summary and tags cut at every character that is not a letter or a digit and at changes of case, stemmed); a typed term is cut the same way, without the case cut. Hybrid unions up to1000 candidates per lexical/vector leg and uses RRF(k=60); its lexical leg adds candidates of its own only while at most10000 authorized, filtered pieces match the text, and above that the words only give lexical credit to the vector leg's candidates; semantic retains up to1000 chunk candidates. Candidate modes report `countScope=CandidateWindow`, `rankingLimit=1000` or2000, and candidate-session total—not a global total. Counts can be smaller after session deduplication, filters or graph scan budget exhaustion. Candidate offsets must be below rankingLimit. Strict iterative HNSW scanning applies live ACLs and filters before each limit (ef_search1000, max_scan_tuples200000, scan_mem_multiplier4); it does not authorize global topK then postfilter. No exact fallback or old-version API dispatch occurs. The exact search oracle remains available to diagnostics, not negotiated sockets. Lexical is explicitly selectable and never silently substituted for hybrid. All API pages have a hard100 result maximum; GetSession returns the first100 indexed chunks; GetChunks/get_chunks pages every annotation in stable source order. `ContentView{revision,generationId}` binds every annotation, metadata and normalized message to the immutable source that produced it. Null view discovers current published content (or archive head if never indexed); callers then retain the returned view and reuse it for every subsequent page even if a newer generation publishes. SessionInfo separately reports current head/indexed revisions truthfully. Explicit archive-only views use a positive revision and null generationId. Raw null revision explicitly selects latest archive, while a positive revision pins bytes; files and actual revision are read atomically. Historical content is reauthorized on every operation. Accepted explicit rebuilds can retire derived generation payloads: exact full pins then return nonterminal `indexed-view-retired`, never redirect; revision-only reads/Find/raw remain available until purge. Structured tag filtering ANDs tags across the union of source metadata and all published chunk work tags; facets count distinct authorized sessions. Pending head metadata does not relabel older published search content.

Agents can call MCP `search_tags` to discover tag names beyond `list_facets`' popular top100. Supply `query:""` to browse, or a literal case-insensitive Unicode-lower substring; optional project/branch/time/exact-tag filters use the same authorized published corpus as search. Results reuse the generated Facets envelope with tag values and distinct-session counts only. Pages are alphabetical (`COLLATE "C"`), at most100 entries (`limit`, default20); continue using the last exact value as `afterTag`, including an empty string, until `tags` is empty. Pages are live rather than a frozen snapshot. No model/provider call or Raw/browser privilege is required. See [CONTRACT.md](CONTRACT.md) for Unicode, historical-value, authorization and request-budget semantics.

The `embedding` block states the embedding identity in one of two ways. Declared: `model`, `revision`, `dimensions`, `sendDimensions`, `queryPrefix` and `documentPrefix`, as in `config.example.json`. Reported: `manifestUrl` (the URL at which the embedding server publishes its `embedding-manifest-v1` document, of the endpoint's origin) and none of those six, for example `{"endpoint":"http://127.0.0.1:8001/v1/embeddings","credentialFile":"…","timeoutSeconds":60,"maxResponseBytes":1048576,"manifestUrl":"http://127.0.0.1:8001/v1/embeddings/manifest"}`. A block with both or with neither is refused at start. With a reported block a start asks the server what it serves, works under that manifest (or under the one it adopted last while the server cannot be asked), records adoptions in `ch_embedding_manifests`, refuses every embedding answer that does not carry the manifest's stamp, and holds embedding while the server reports another manifest: embedding resumes without a restart when the server reports the bound manifest again, and a restart of Chronicle adopts the other one, which is a change of the embedding model (below). See [operations](docs/operations.md#the-embedding-identity-migration-037).

`embedding.dimensions` validates the expected response and index shape. Separately, `embedding.sendDimensions=false` omits the optional OpenAI dimensions request parameter for fixed-dimension models. Set true only for endpoints explicitly supporting requested dimensional truncation (MRL). Omitted flags in old public JSON configs mean false; new configs should always include the field. There is no400 retry/fallback, and the flag participates in profile identity. A declared `model` and `revision` are 1 to 512 characters and each prefix at most 1,024, without a character of U+007F to U+009F: the bounds of an embedding manifest, as which the identity is recorded. No identity, declared or reported, holds U+0000 in its model, revision or prefixes: the catalogue of embedding spaces cannot store it.

Drain all old workers before deploying the reservation-aware worker: mixed versions still fence publications but old workers do not enforce the new annotation budget. Legacy terminal failures remain Failed until an explicit retry; no startup retry or retarget occurs. This diagnostics/retry change leaves the annotation profile identity unchanged and reuses accepted work.

A change of the embedding identity (model/revision/dimensions/sendDimensions/prefixes), whether the configuration declares it or the embedding server reports it, is acted on by the next start and asks for no confirmation: the start retargets every owner whose profile differs from the deployed one in the embedding space alone and queues jobs that embed published sessions again. An ordinary indexing job then embeds each session's pieces with the new model and takes the annotation decisions of its publication, without a call of the annotation model for published content; a session whose decisions cannot be verified fails `annotation-decision-unmatched` and waits for its owner's rebuild. While a session that a reader can read waits to be embedded again as it stands, that reader's semantic and hybrid searches are refused with the progress in the message, and lexical search answers; of the sessions that are still published under another embedding space than the deployed one, one with a newer revision than its publication, or whose job was retried, is no cause of that refusal: while its publication is of the other space, lexical `Search` finds it by its words, and a semantic or a hybrid `Search` that is answered does not find it, the hybrid one also not by its words. The first such start is a one-way step for the release, and so is the installation of this release itself on a database where a second embedding space of an annotation identity is registered already; the step has preconditions that no gate enforces (a backup of the database before this release is installed, and before every such start; every process of an earlier release stopped; every process restarted, the adopting start first; a process with a declared identity stopped before its endpoint changes), and one of the preconditions of performing a change is that the release has the stored form `text` of a new space's vectors (migration 044): the start that registers such a space is a one-way step of its own ([operations](docs/operations.md#vectors-of-a-text-space-migration-044)). The first of them is a count: `chronicle-server count-embedding-change CONFIG.json`, a command that writes nothing and sends no annotation or embedding request, prints for each owner that such a start would retarget what the start and its jobs do to each of the owner's sessions, the sessions that will not be embedded again without their owner among them: [operations](docs/operations.md#a-change-of-the-embedding-model-migration-040). Changes to the annotation identity (the annotation model, its revision or request policy, the prompt/window/schema identity) require explicit owner intent, as before: deploy the current configuration without retargeting existing owners, then use browser `PreviewOwnerReindex` and freshly confirmed `ApplyOwnerReindex`; no global maintenance CLI or historical annotation executor remains. New ingestion/retry under an unexecutable retained target fails without mutation until confirmed Apply; collectors hold/retry durably, while authorized committed ingest receipts remain observable. Do not change model contents behind an unchanged revision identifier.

A rebuild replaces ALL selected live owner HEADs, including already-current/Running work (`alreadyCurrent=0`). `GetReindexStatus(requestId)` observes the fixed captured cohort, never a moving HEAD scan; complete/superseded/failed/pending sum to its immutable total. Prior publication/search remains until accepted atomic replacement. Retirement consent is one-shot per selected source/target epoch/profile: a superseding revision can fulfill retirement without completing the old exact member, and future ordinary history is not repeatedly retired. There is no ownership transfer, automatic raw redaction or attachment fetching.

Back up the entire PostgreSQL database (raw revisions, receipts, users/auth, groups, index, profiles/jobs together), plus protected config/credential files separately. With imperative accounts the dump also holds their PBKDF2 password hashes, e-mail addresses (pending applicants included) and *encrypted* TOTP secrets; the accounts key file is not in it and must be backed up separately and no less carefully — a dump together with the key allows recovery of every imperative account, and without the key TOTP (recovery, TOTP login) is unavailable for the affected accounts until an administrator reset re-keys them. Restore both before starting collectors. The service applies idempotent SQL migrations at startup under an advisory lock; Baboon codec evolution is separate from database migration. Migration002 backfills a dedicated published-search projection exactly once from current non-tombstoned generations. Publication replaces that source's complete projection in the same transaction as its generation-pointer swap; ordinary historical chunks/generations remain available to pinned reads but are not ANN indexed; explicitly retired derived pins fail with `indexed-view-retired`. Purge cascades into the projection. Under a configured embedding space of the form `piece`, startup creates the configured dimension's partial expression HNSW index under that lock only over at most 1 GiB of search rows; above that a start whose index is missing, and at any size a start whose index is invalid, is refused `migration-required` with the command of the operator's concurrent build ([operations](docs/operations.md#a-change-of-the-embedding-model-migration-040)). Under one of the form `text` it asks for no index over the search rows: the start that registers the space makes the space's two tables with their indexes, and a later start that finds an index of them missing or invalid, or a table or the trigger gone, is refused `migration-required` ([operations](docs/operations.md#vectors-of-a-text-space-migration-044)). Large existing deployments need a maintenance/startup budget for the backfill (not concurrent DDL). Different dimension profiles may temporarily coexist during explicit owner rebuilds and while a change of the embedding model embeds the archive again, but dimension/profile predicates fence semantic candidates. Existing profile-specific dimension indexes can be retained for reuse; no historical generation is backfilled into ANN. Native resource metadata includes all SQL migration resources. Monitor sanitized job state/attempt/error codes and indexing lag (`indexedRevision` versus archive revision); logs exclude transcripts, passwords and token plaintext.

### Shutdown policy

SIGTERM runs the application/resource finalizers. http4s Ember0.23.38's unchanged default shutdown timeout is30seconds: it stops accepting work and waits for active connections to drain, then cancels remaining connections at that deadline. An open WebSocket counts as an active connection; clients need not close voluntarily for the process to exit. Therefore a5second forced-kill oracle is not valid while a test still owns an open socket. Close owned clients before fast restart tests, and separately allow40seconds when testing the active-connection drain deadline. Configure systemd `TimeoutStopSec=60s` (or a larger explicit operational budget); do not rely on an unknown manager default. No backend timeout reduction or JVM fallback is used. After the worker and the listener have ended, the loop of the Models view's readings writes the minutes that wait and the minute in progress while the pool is still open, and waits at most5seconds for that write, once the unit of work that it had in hand has ended under the database's own bounds (`docs/operations.md`, "The Models view"); a process that is killed instead loses, of the view, the minutes that its memory held.

Observed JVM process probe against a fresh local PostgreSQL cluster: with an authenticated/Hello-negotiated WebSocket left open, SIGTERM closed transport at30.017seconds and process exited unforced at30.881seconds (standard SIGTERM exit143); closing the WebSocket first produced unforced exit in0.495seconds. A10second thread dump showed IOApp waiting for cancellation completion with idle compute workers. These observations match the library's bounded drain implementation, not an indefinite finalizer deadlock. A WebSocket remaining until the drain deadline can report abnormal transport close1006; clients must treat server restart as stale/reconnect, never auto-replay mutations.

## Managed tokens and progress

`staticTokens` is a list of `{id,userId,name,scopes,tokenFile}`. Omission in older JSON means an empty list; new configs should specify it explicitly. IDs are stable UUIDs and owners must exist in `users`. Scopes must be nonempty/distinct, from `Ingest`, `Read`, `Raw`, `OperateJobs`; Raw and OperateJobs require Read. Use separate Ingest-only collector and Read-only agent mappings unless additional access is explicitly needed. The runtime file must be private, outside `/nix/store` (including resolved symlinks), and contain a strong randomly generated bearer value (at least 43 token characters). Never embed plaintext tokens in Nix/JSON/logs. NixOS `smind.services.chronicle.staticTokens` accepts the same metadata plus runtime `tokenFile`; systemd LoadCredential transfers the file without copying its contents into the store.

Startup reconciles mappings with user synchronization, in the shared account library's installation (since migration 035 a configured token is a row of `ponygirls_account_tokens`, marked as managed by configuration), preserving ID and creation time for metadata/secret rotations. Removing a mapping deletes its token; rotating its file invalidates the previous bearer. Issued-ID collisions, owner changes, duplicate values, invalid scopes or unreadable/insecure files fail startup transactionally. The API denies static-token revocation. Token lists expose `ListedToken.info` and `source=StaticConfig`/`Issued`, never static secrets; persisted TokenInfo and minted-token receipts keep their existing shapes. Disabled owners cannot authenticate. Each owner may have at most 100 active issued plus configured tokens. Startup rejects mappings that exceed this unified limit; API lists prioritize active/configured entries and use remaining capacity for revoked history, so revoked entries cannot hide usable credentials.

**Job operations for tokens.** A token with `OperateJobs` (with Read) can list its owner's indexing jobs, retry one and run Retry failed through `POST /api/jobs/v1` ([CONTRACT.md](CONTRACT.md#job-operations-for-tokens-additive-in-190)); every other mutation stays browser-session only. No token has it unless given: name it in a configured token's `scopes` (the next start sets it; removing it clears it, keeping the token's id and creation time) or choose "Indexing operations" for a token issued in Settings (`chronicle tokens mint --scopes Read,OperateJobs`). Retry failed re-queues every current Failed job of the owner (no count cap; the preview's `eligibleCurrentFailed` is that count, the windows still to annotate are reported as unknown) and can start many model calls, bounded per job by the existing attempt and annotation limits and in rate by `indexing.annotationSessions`. Tokens are limited per owner and 30-minute window to 120 lists, 20 single retries, 6 previews and 2 applies, and to 2 concurrent requests per process; exact replays are free. Watch `jobs operation` log lines and `ch_mutations.token`. Rollback past this release: remove `OperateJobs` from configured tokens first (an earlier release refuses that configuration), then deploy (a rollback that is closed once an embedding space of the form `text` is registered: [the one-way step](docs/operations.md#vectors-of-a-text-space-migration-044)); no data step (migration 030's columns are ignored by earlier releases; issued tokens act with their typed scopes and regain OperateJobs if the release returns — revoke them first if unwanted).

The collector (`chronicle/collector`, [README](collector/README.md)) uploads through the part-upload API of `chronicle.api` 1.9.0 by default (`uploadProtocol = "parts"`): a file is read only once its stat has stayed unchanged for `quietMs`; a bounded preflight pass that, after the first acknowledged upload, hashes the file's prefix natively against the checkpoint of the committed head and parses only the appended records (an edited prefix takes the full pass and becomes a replacement; Codex files are always read whole), then an append of the new records or a replacement in parts, resumable from its spool. `uploadProtocol = "whole"` keeps one `/api/ingest` request per revision. Both modes require compact Baboon UEBA (`application/x-baboon-ueba`); stop collection while upgrading server and collectors together. Older JSON clients are refused before writes. Keep the spool: whole payloads and declarations retain their JSON and digests locally, and pre-cutover part attempts regenerate their original record boundaries and ordinals. Pending requests resume automatically; use `--retry REQUEST_ID` for a stopped one with the daemon stopped. `whole` is not a rollback to a JSON server; see also [the one-way step](docs/operations.md#vectors-of-a-text-space-migration-044). Both protocols replace unpaired UTF-16 surrogates in derived message text and metadata with U+FFFD (raw unchanged) and refuse identifiers holding one.

`POST /api/collector/progress` requires Ingest bearer transport (no cookies/query secrets), with an independent 64KiB body cap. Generated progress/ack UEBA codecs preserve exact signed 64-bit byte counts and sequence numbers; the local spool keeps its decimal strings. Reports contain sanitized identifiers/error codes, never paths/transcript/error text. Progress is owner-scoped durable latest state, not an ingest receipt. A strictly increasing per-collector sequence advances server-received freshness; duplicates/older reports return the latest sequence and `accepted=false` without refreshing it. At most 100 collector identities per owner are accepted atomically. `CollectionStatus` requires Read/browser access, returns only the caller's collectors, and computes stale after more than 120 seconds without an accepted report. Uploaded bytes mean acknowledged payload bytes, not bytes sent; queued uploads from previous runs need not be a subset of newly enqueued work.

Job `completedWindows`/`totalWindows` count actual source windows, advancing only after annotation and embedding finish. Claim fencing, current revision and target profile gate progress updates; retries/new claims reset to zero/unknown. Historical jobs without measurements remain unknown rather than fabricated 100% completion. Publication still uses the existing generation transaction/fence.

The default ingest body bound remains 8MiB; the named hard maximum is 512MiB. Size the explicit body limit for the full compact UEBA request, including normalized messages, not raw source bytes alone. The observed import needs a 256MiB body limit, 256MiB per-file bound and 100,000-message bound; configure these explicitly rather than raising every deployment's defaults. Only ingestion uses the larger limit. Login remains capped at 16KiB; MCP, WebSocket frames and collector progress remain capped at 64KiB. Each small transport also respects a smaller configured body limit. Request streams remain bounded. Native resources include migrations001–005.

### MongoDB transfer protocol (offline; reached by `migrate-store`)

Whether `migrate-store` carries out a MongoDB request in this revision is stated on the
[MongoDB operator page](docs/mongodb-operator.md).

Before freezing PostgreSQL, the runner opens the import-only target and obtains the MongoDB UUID of its
runtime-head collection. Together with the database name this identifies the successor, including on reopen.
Admission inventories the whole database on the primary: the exact runtime genesis and only declared,
empty schemas are allowed, including empty indexes produced by a racing ordinary start. Collection options
and installed index definitions must agree; even an empty foreign namespace is occupied. `listCollections`
cannot run in a MongoDB transaction. The importer inspects before reservation, after its durable commit,
and before verifying; it refuses newly visible foreign objects without undoing a committed reservation.
Another principal's DDL between inspections can create an empty object, which the next inspection reports.
The guarantee does not cover uncoordinated native DML, an older binary without the guard, or a database
restore. Ordinary Chronicle writers of this build, including maintenance, serialize with reservation at the
runtime head and refuse inside their transaction;
an ordinary start also checks the guard before layout and bootstrap. No reserved, importing or disabled
archive is available to serve. Treat those targets as stores of secrets: their private stages and product
rows can contain credentials. Keep that protection until completion or drop; cancellation does not erase data.

Each copied or maintained unit stores its reservation binding, expected and successor positions, digest,
resulting native head and measured cost, not record payloads, with the data in one majority-journaled
transaction. A refusal advances neither cursor nor head. A lost reply is resolved by standing or the
sequence's stored entry; replay does not apply the writes again. The native counts include the control row,
journal marker, runtime fence, actual indexed keys and BSON. A 4-document/6-key copy of one user includes
all three control writes and the staged uniqueness entries. A separate bounded scan of staged authority
validates its source commitment and links before promotion. Verification reads the actual product rows at
one stable head, then records both that head and the post-verification head. Completion compares the latter
against the runner's matching retirement witness; exact completed retries ignore newer serving writes.

This slice handles authority only (users, groups, members, invitations, mutation receipts, epochs and the
six opaque shared-account kinds). Nonempty deferred kinds, including the admission rows required by enabled
users or group members, and blocked mutation payloads are refused before reservation. Filesystem placement is
not supported by this slice. Later importers must extend the staged closure, product read-back and bounded
link/fill work for those kinds; an ordinary bootstrap is not a substitute for importing registry or admission.

Enrollment linking still reads all existing native enrollments for duplicate detection in the account library.
On an owned replica set, inserting one enrollment and consuming its stage with 10, 100 and 1,000 existing
rows took 72.93, 60.50 and 71.39 ms respectively (one measured unit at each size). The measured writer, stage
deletion, fence and marker charged 4 documents, 11 keys and 1,040 BSON bytes each; the protocol's progress
row is additional. These are sample times, not an elapsed-time guarantee: read work grows with the number of
existing enrollments even though the native write charge does not. No separate enrollment lookup was added.

An ordinary handle stops reading the transfer control row in its writing units only after a guarded unit
has received majority acknowledgement and observed or installed the serving layout in that transaction.
That proof is local to the handle: a laid-out database is no longer a pristine reservation target. An
unconfirmed commit does not grant the proof. Do not replace or restore the database under a running handle.

First copy records the native UUIDs and schemas of the transfer's own and checked collections, including
control. Read-back, verification and the first completion reject missing, replaced or changed collections;
first completion does not re-admit unrelated empty namespaces after retirement. The reservation keeps a
separate durable anchor so that loss of control is not mistaken for an ordinary target. A start cannot lay
out a database over orphaned, unlaid transfer data.

Nobody but the transfer touches the target database from reservation until Complete. MongoDB does not fence
another principal's destructive DDL against the import's data or control namespaces after the last inspection
that precedes a decision. A catalogue change visible before the inspection is refused, not repaired silently.
Reopened importers must match the admitted deployment and account key before new work, and their native limits
must fit every admitted singleton link before promotion. Receipt recovery does not require the deployment to match.

If no surviving record names the reservation, standing reports the remaining target as Empty if pristine, otherwise Occupied.
The identity of a transfer target is the native identity of the runtime's head collection. A database whose head collection
was dropped and created again is therefore another target: it is reported by what it holds (Occupied, and a journal
read for the old reservation answers a wrong reservation), also when records of the old reservation survive in it. In
both cases the transfer does not go on and the source stays frozen until an operator has looked.

#### Family control (supersedes the authority slice's blocked-result restriction above)

Before the first release, a target reserved by an earlier build of the importer is not continued by a later build.

`MongoTransferKindSeam` is the plug-in surface. Only authority is installed by default; a nonempty
kind without its family still refuses preflight. This is not a filesystem importer or a complete native
contract leg. In particular no enabled account or membership bypasses the deferred admission projections.
The family's `stage`/`restore` are reversible scratch codecs, not its product encoder. Preflight walks the
frozen records, including the actual native account documents; a codec can read a field's first block using
the previous real field's last grid key, not an invented cursor. It declares its worst indivisible product
cost and any bounded primary-prefix group. The control charges the focus and its cleanup separately.
The integration caller must pass the runner's same `Bounds` to `MongoTransfer.open`. A reservation records
those row and byte ceilings; another configuration cannot resume its writes. Preflight packs possible pages
under those ceilings, including block checkpoint BSON, the control replacement, and room for both cursor
positions, the runtime fence and the measured receipt. Copy enforces the actual byte total before commit.

Each reference has its own reservation-bound progress row; a full non-final grid window checkpoints SHA-256
at a compression boundary in the same commit as the block. The final window compares the whole hash and
persists no SHA tail. Validation checks the commitment of every stage row and its strong link targets, the
completion of the obligations and the canonical encoding of semantic streams. Registered families then check
reverse coverage, including empty families. Only a committed end of that sweep enables promotion. A partial
promotion resumes at its committed focus and family position; ordinary start and writes remain fenced.
Blocked mutation results go through the native receipt codec under a whole-datum charge (canonical length
at most a third of the production page-byte budget). Opaque fields need no JSON conversion. Readback's
sparse block directory contains bounded, charged parent/field locators from **products**, never copied bytes.

Measurements on an owned replica, using the test family's product-written space and profiles (one blocked
profile descriptor), in documents / index entries / BSON bytes:

| Operation | Measured charge |
|---|---:|
| Profile stage row alone (largest in 256-profile fixture) | 1 / 3 / 1,297 |
| Full grid piece alone | 1 / 2 / 1,049,780 |
| Copy that piece, including SHA progress and receipt | 5 / 6 / 1,053,325 |
| One copy page of 256 profiles (the row ceiling) | 260 / 772 / 334,909 |
| One validation step / first authority promotion | 4 / 4 / 2,946 and 5 / 8 / 3,229 |

At the last copy commit, the 2-profile and 256-profile runs had 19 and 273 stage rows respectively, plus
one block progress document each: 1,062,946 and 1,392,278 BSON bytes; 57 and 819 index entries. This is
logical scratch, not filesystem allocation, journal size or a prediction of the production disk high-water mark.
A prepared copy page commits whole or not at all. Maintenance counts the resulting BSON, including deleted
inputs, the fence and the receipt, before allowing the transaction to commit.

When primary order does not suffice *within* a group, validation may sort that group, not a whole lineage.
For a declared group, the control first journals the completed point probes. Family validation then reads
the focus in a fresh bounded unit and measures the primary-prefix BSON and count before fetching the group. On the measured visible-interval
shape, 844 bytes a row, **9,938** rows fit after reading the focus (8,387,672 group BSON bytes, **173 ms** for
the journaled validation call, 4 documents / 4 entries / 4,553 BSON bytes written). This was a real
import with the interval generation links closed; one additional row was refused in frozen preflight. The limit is bytes remaining in the validation unit,
not a promise of 9,938 for other shapes. Preflight counts both rows and bytes by primary prefix and refuses
an oversized group with `Limit`, kind and range, before reservation. Production's largest measured
(lineage, segment kind) group was 1,595 (99th percentile 25); its largest lineage had 5,554 across kinds.

#### MongoDB publication tag readback (of the transfer)

Publication tags come from the closed passages that the generation wrote and, for parentless publications,
its own pieces. Carried rows and the latest serving scope are not historical tag evidence. A flat publication
can preserve a different exact set on its generation: the historical flattening used the surviving lineage
counts, which can retain tags of an omitted tail. The set, even when empty, drives the flat serving scope;
metadata and folds are made from the bound publication revision. Ordinary replacement keeps the exact set with
the pin; the flat retirement codec clears it and purge deletes the generation. Cohort selection of flat pins
still belongs to the work family. Native publication writes no such field.

Lineage tags are the surviving positive counts, including those of a replaced lineage until retirement drains
them. Delta documents distinguish negative, positive and present-zero counts, but native lineage stages do not
emit wire deltas. The later importer's preflight must refuse a nonempty source delta group as
`UnrepresentableStaging` with its kind and range until there is a compatible flat-stage writer. No applied deltas
are reconstructed. Let in-flight work clear before freezing an unsupported shape. A versioned generation whose
source tags differ from the inverse (for example, an old tag left by a discarded PostgreSQL piece batch)
refuses `ManifestMismatch` with its kind and range before reservation; inspect or repair the source, then seal
it again, rather than dropping the tag.

The view prepares keys from product parents and native `_id` prefixes. Its reverse physical census rereads
flat exception sets, including replaced pins with no live scope. Sizing sends only bounded native key fragments;
a separate tail probe detects nontext keys that a string seek would skip. Pages order unsigned UUIDs and exact
UTF-8 tags, never digests or folded strings. Every page and census continuation checks the same witnessed head
and checks the existence and shape of its predecessor, including at EOF. The ceilings are 12,000 tags per parent, 8 MiB for a
whole counted group or counted-page native payload, and a 512 MiB charged directory (keys and coordinates, no
payloads). Preparation reads one bounded batch at a time. In the owned seek fixture, a 60-byte frame at the
byte cut charged both documents it fetched (285 BSON bytes); late and EOF reads charged 141 and zero bytes.
Sizing and fetching each examined one key and one document for early and late point seeks. The 48 nonemitting
parents contributed to preparation's 18,851 charged bytes, not page work. The exact flat set added 95 BSON
bytes to a 738-byte generation; its scope was 674 bytes. A native group of 12,000 deltas occupied 1,800,862 BSON
bytes and prepared in 454 ms; the next row refused the whole group. A database-free directory measurement
with 977,995 publication tags, 293,965 lineage tags, and 79,720 synthetic parents charged 302,777,015 bytes
(1.26 s; sum of JVM heap-pool peaks 722,659,832 bytes). The directory charge is not a JVM heap cap. Neither
sample measures production tag widths, full census time, or outage.

#### MongoDB cohort readback (of the transfer)

The offline view of rebuild and mass-retry cohorts (kinds 32–33) reads product documents. A request replays
its immutable receipt and keeps the selected profile separately for status. Its ordinary scalar representation
is unchanged when it determines the whole receipt; only non-derivable receipt fields are stored separately.
A member records its original pin, exact completion and retirement independently. A later revision can fulfill
retirement without completing the captured run. A detached history member needs its owner-qualified request,
not an invented source, job or pin. Purge drains members into the existing status aggregates, not into the receipt.
Legacy flags still serve status and retirement but cannot prove missing publication identities for readback.

Admission uses whole inline semantic receipts up to **16 KiB canonical**, and **24 KiB request / 16 KiB member
BSON**. It refuses non-invertible values and native job/run alias collisions before reservation; the latter can
exist in PostgreSQL because its index is not unique. No block or side collection substitutes for a receipt.
An independent, head-bound order admits **10,240 locators and 24 MiB charged order per kind**, with at most
**8 KiB BSON per locator**. It retains keys only and is rebuilt or reused under the same checked native head.
Pages separately charge BSON, decoding/canonicalization (24 MiB), and framed bytes; a member’s parent is a
point read, not a join on live work. No new index or layout is needed. A capacity refusal requires a smaller
or otherwise representable source archive, not dropping members or reserving a partial target.

In owned fixtures, 2 requests and 1,234 members built the order in 20 ms; 10,240 members in one request built
it in 96 ms (4,915,200 member BSON bytes, status read in about 1.0 s). Across 10,240 requests at one source and
epoch, the order took 89 ms and the product retirement check about 0.93 s (9,144,320 combined BSON bytes).
At both the production-shaped fixture and the ceiling the census used `_id` without fetching documents.
A late member sized and fetched one member and one parent; EOF needed no probes after checking the head.
A 16 KiB canonical receipt was 16,636 BSON bytes and allocated about 1.03 MB cumulatively on-thread against
2,133,504 charged bytes. These are fixture measurements, not coverage or an outage estimate for production.

#### MongoDB registry readback (codec and view only)

Registry readback walks Chronicle's adoption ledger, spaces, profiles, owner targets (including disabled owners),
and changes at the checked majority head. It uses simple-collation native keysets and resumes after the last
returned key. It neither registers the deployed profile nor reads the importer stage. An ordinary retarget uses
the greater of the runtime head and the highest preserved change id, then advances it inside the same writer. A
change id need not be dense or agree with the clock. Exhaustion refuses the whole retarget.

Each bounded read sizes at most sixteen BSON candidates before fetching a prefix of at most 8 MiB. The contract's
frame bound is separate. Descriptor depth, decimal expansion and allocation are charged before canonical JSON is
rendered; large admitted descriptors carry references to checked byte windows. Preflight must refuse an over-limit
singleton before reservation, with its kind and range. Smaller pages do not fix an indivisible value. No history is
trimmed or normalized to make it fit; an operator must preserve the frozen source and use a target/build that can
represent the value. The reader and the native codecs are not wired into import dispatch or serving.

A registry read fetches each admitted native row only as rendering reaches it. The first row's allocation charge
therefore does not depend on other sized candidates. Reverse owner coverage charges projected owner keys, not
login or credential bytes.

#### MongoDB registry import (12 December; supersedes the dispatch note above)

The default importer now installs the registry family (adoptions, spaces, profiles, owner targets and space
changes) beside authority. Kind 57 remains control-owned. A new family adds one bounds-taking factory line
in `MongoTransfer.installed`; explicitly injected families replace this list. Targets reserved by a build
with a different set of installed families cannot be continued by this build.

The registry stages typed fields, proves both directions of disabled and enabled user-to-target coverage, and
promotes only after the control reaches Validated. Adoptions use the native ledger writer: compact manifest
bytes, source, microsecond instant and a dense, nonsuppressed ordinal must survive it, including a return to
an earlier manifest. Spaces check the descriptor's derived identity and width; profiles keep their original
space, policy and semantic descriptor. The importer keeps original target epochs and gapped change IDs;
it refuses negative or exhausted target epochs, nonpositive or exhausted change IDs and inexact times.
A later ordinary retarget appends above the maximum preserved change ID, even if its native head is lower.

A sealed row that cannot be reproduced, including a wrong-form or corrupt block reference, is refused
before reservation with kind and range. For indivisible work, `Limit` also includes the kind and range:
preflight charges descriptor expansion, the product document, staged reads and deletes, control and the
receipt. A blocked profile needs room for at least its staged parent and every window together. Smaller copy
pages cannot fix an indivisible value. Preserve the frozen source and use a target capable of keeping the
whole value; do not truncate history or edit the archive to satisfy the check.

On the owned MongoDB fixture, a 229-byte profile frame referenced 1,048,760 canonical descriptor bytes in
one full window and one tail. The least admitted unit byte budget for that shape was **2,106,045 bytes**;
2,106,044 bytes refused before reservation. Eight native document changes fit and seven refused, including
the product, stage and obligation cleanup, control, receipt and fence. Adoption writes measured 168 BSON
bytes plus the exact compact manifest octets (350, 590 and 350 BSON bytes for the three test adoptions).
Wide readback sized and fetched descriptors on demand; adoption seeks fetch one manifest at a time.
Validation budgets stage bytes for the focus with its linked rows, and separately for the registry coverage
continuation. At an 8 MiB unit bound the reserved staged-row envelopes are about 1.17 MiB for a profile and
171 KiB for an owner target; these conservative caps leave room for their linked user even on the largest
admitted authority-row shape. None of these measurements is a capacity or outage claim for the full archive.

Preflight also charges a singleton's cumulative readback allocation: native BSON, render work where needed,
and its emitted frame. With a 256 MiB JVM heap, a change with a 1 MiB ASCII profile label fit, while a
3 MiB label refused before reservation even though its BSON and frame individually fit the unit byte bound.

None of this enables an import command or a storage selection, initializes the shared retrieval layout,
or supports filesystem placement or nonempty archive/work/publication/search kinds. There is no new fence
against independent native MongoDB writes. The two-store PostgreSQL-to-MongoDB rehearsal remains required.

The owned `PostgresToMongoRegistryTest` starts PostgreSQL in one embedding space, moves away and back with
unchanged annotation identity, and compares both observed changes with the frozen history. The default MongoDB
importer reads back the same IDs, instants, profile, space and all seven counts from product state. After a
fixture-only completion, an ordinary MongoDB start on a third space advances the owners' target epochs and
appends above the imported IDs without changing them; an unchanged start adds nothing. This Store-placement
slice has no files, queued work or source retirement and is not an all-family rehearsal. Production stays on
PostgreSQL; the importers need a hardening review before any production transfer.

#### MongoDB authority import (supersedes the enabled-user and membership refusal above)

The default importer now validates and promotes enabled and disabled users and group membership through the
native authority codecs. Readback checks a member's native identity and both parent links, then emits members
in `(group UUID, raw user ID)` order, not escaped MongoDB key order. The PostgreSQL-to-MongoDB pair lane
compares the real authority and registry slice and checks that an imported issued Read token and shared group
work, including reading a fixture session, while a disabled member remains denied.

Member readback sizes and sorts one whole group at a time without a new index. Admission allows at most
256 members and 2,796,202 staged BSON bytes per group, also subject to the run's unit budget. The owned
fixture's 256-member read took 121 ms: 33,316 BSON bytes, 2,450 ordering-key bytes and 14,226 frame bytes.
A 257-member group was refused before reservation with `Limit`, kind `Member` and its manifest range.
Splitting a copy page does not raise the group limit. Search admission rows (kinds 54 and 55), other nonempty
uninstalled kinds and filesystem placement still refuse; the importer never synthesizes Search rows. This slice
does not establish a full archive or authorize retiring its source. A hardening review of the importers is required
before any production transfer.

#### MongoDB committed archive content readback (internal)

The private store-placement view covers sources, revision bindings and cuts, origins, committed messages and
record keys, revision files, files and file blocks. It does not import, expose the view to the server or
change placement admission. The logical epoch UUID is stored once on an imported epoch's base revision;
MongoDB's local source/revision coordinate is not that UUID. A legacy cut is not extendable, even if its raw
file happens to end on a line boundary. Only committed cuts govern the byte views; unnamed data owned by a
writer and payload awaiting purge are not part of the archive.

Before paging, a bounded census checks the product cuts in both directions. Its witness-bound locators
hold keys, ranges, byte lengths and proof digests, not archived text or raw SHA tails. Sparse record-key
ranges seek only windows with keys (up to 64 KiB or 128 keys per range, except for one indivisible line).
Canonical JSON bytes, the product's framed message reconstruction charge, and revision BSON each have
an independent 8 MiB ceiling. Raw lines admit up to 4 MiB including their terminator, and the census
admits up to 128 MiB of charged locator state. These ceilings do not increase native write limits. Files
are read in exact byte windows; a containing legacy file is not subject to an 8 MiB datum limit. A revision's
file manifest is embedded in the revision's document and has no ordinal index. A page of its files returns only the
requested ordinal interval, but the server fetches the whole document and walks the array to the interval, whatever
its position, so the page is charged the stored document's BSON size, not the size of its reply. The stated limit of
one manifest is the bound that admission applies to a revision's document: at most the smaller of the limits' value
bytes (8 MiB) and the store's document bound. A larger document is refused `Limit` before reservation, and one at
the bound is admitted and paged to its end. Within one revision the position is reached by reading the manifest
again: paging N files in pages of P reads the document ceil(N/P) times after the census's read, and a file's own
read (`File`) reads it once for each file. With one-record pages over a large manifest that is quadratic work and
not a shape the transfer uses; so is the census, which reads the document once for each file it holds.

Read counters measure archive query results returned to the client, not server index entries examined,
empty replies or runtime control reads. They include discovery rows, `$bsonSize` replies, product size
projections, whole raw predecessors even when most of a stride lies outside the logical window, and the
stored size of a revision's document for every page of its files.
Oversized or unprovable shapes need a source-side correction or an explicit limit decision before
reservation, not omission during copy.

An owned-replica sample with 38,403 messages and a 146,057,486-byte legacy file wrote 76,956 product
rows, 153,764 index entries and 356,701,577 BSON bytes in bounded units. Its census took 6.13 s over
753 units, returning 192,601 rows and 265,515,157 BSON bytes. A late four-message page returned
20 rows / 554,868 BSON bytes in 61 ms; EOF returned no content rows. A 4,096-byte late file window
read one 305,527-byte stride in 10 ms. The revision-file measurements (load 53 to 64, generated
empty files with 96-byte directories): on a 128-file revision the document is 30,019 bytes; a one-file page is charged
30,019 bytes early (31 ms, first call) and late (10 ms), EOF reads none, the whole revision in one production page
(256 records) is one read of 30,019 bytes in 15 ms, and in one-record pages 128 reads of 3,842,432 bytes in 240 ms.
At the largest manifest admission lets in (8,388,435-byte document, 35,892 files; one more would be 8,388,669, over
the 8,388,608-byte bound) a one-file page is charged 8,388,435 bytes early (42 ms) and late (24 ms); the whole revision
in production pages is 141 reads, 1,182,769,335 bytes, 1.4 s, and in one-record pages 35,892 reads,
301,077,709,020 bytes, 227 s. The census of generated revisions of 128, 512 and 2,048 files charged 3,985,221,
61,546,437 and 978,136,589 bytes in 0.3, 0.8 and 4.7 s; at 35,892 files it is not measured (an attempt had not ended
after eight minutes and was stopped). At the single-line ceiling an epoch key seek
read four strides / 4,194,724 BSON bytes in 50 ms. The 8,388,586-byte canonical message sample used
an 8,388,608-byte product reconstruction charge and cost 2 product documents, 4 keys and 8,388,960
BSON bytes to promote, excluding control and staging. Its final semantic block took 131 ms to reread.
The legacy census's sampled process heap peaked at 669,473,968 bytes. These are sample sizes and times, not an
archive capacity or outage claim; actual locator volume depends on revision counts, file counts and
sparse-key distribution, so the complete frozen source still needs its own preflight.

#### MongoDB accepted-work readback (codec and view only)

The offline product view does not register WORK with the importer. It uses each receiving job's immutable
source, revision and profile, never its current run, to read continuation edges, accepted checkpoints and
references, and annotation history. A continuation can name an absent donor job. A checkpoint reference
must name an own checkpoint of the same source and stage with the stated output hash; its own input hash is
independent. Checkpoint values preserve exact UTF-8 bytes. Kept parts preserve canonical JSON and the
product hash. No old attempt, accepted-zero, or non-resumable kept answer is discarded to make a cut fit.

A window can have no marker, a cleared marker, or a marker naming a chain. A kept answer with no active
chain is not resumable. At the cut all three shapes, including marker-only windows in older epochs, are
read back exactly. After a single retry MongoDB's existing lifecycle removes the combined window rows;
PostgreSQL removes the partials and leaves the old markers. The new epoch's `loadPartial` cannot see either
old form. The shared cases “explicit retry resets only the budget epoch and preserves accepted checkpoints”
and AnnotationContinuation `G2-T5` exercise accepted work and the fresh whole-window request after retry.
Deferred run/epoch cleanup is not a job-wide cleanup ticket. Logical purge excludes a job's work before
physical erasure; other historical runs are not inferred to be garbage from the current job's run or epoch.

On an owned replica, adding 512 earlier checkpoints and 512 opposite-variant rows left the late stage-arm
seeks at zero and one examined index keys, zero documents fetched by either locator seek. Product windows
and attempts use native key order. The source-first continuation keys use a separate size-first census;
12,288 locators fit (15,433,728 charged bytes, about 90 ms for the late page), and one more refused. The
order budget is 16 MiB; the measured source has about 2,880 continuations. Before reservation,
`MongoTransferWorkAcceptedGaps.check` merges the two frozen window streams once, even if one is empty.
A leading or interior gap can skip 511 candidates and still visit its next parent. An EOF tail may skip 512;
513 refuse rather than returning an empty advancing page. Opposite-kind windows only return a fixed-width
type projection, so they do not consume the full metadata budget of a matching row. The window-ticket census is
bounded to 512 lists, 25,000 members and 4 MiB BSON. An independent native sweep checks work variants,
bindings and value ownership; canonical comparison, not a row count, detects live substitutions.

Whole values are capped at 1.5 MiB before reservation, under the target's actual product chunk limit and
at most 64 chunks. Metadata rows are capped at 32 KiB. Reads bound native BSON to 8 MiB, charge 160 times
value BSON and 16 times scalar BSON plus 4 KiB per materialization against 288 MiB, and bound elapsed work
separately. Semantic rendering checks depth and decimal expansion before canonical allocation. Extra canonical
width uses the same cumulative materialization charge (160 times the additional bytes); it cannot bypass the
page's allocation bound by advertising a small blocked parent frame. A
1.5 MiB opaque value cost three product documents, six index entries, and 1,573,708 BSON bytes; the largest
row was 1,048,723 bytes. One more value byte refused. A 1,152,791-byte kept value returned its 104,215-byte
tail after reopening with the marker cleared. The opaque and semantic tail reads allocated 23,614,528 and
93,449,416 cumulative bytes on the read thread, not live peaks. Whole-byte hashes bind every blocked
window; windows are not cached. Production has about 243k checkpoints, 134k references and 267k attempts;
its largest measured checkpoint text was 85,686 bytes. The native seeks bound a page and its discarded
candidates, not those relations' cardinality. These measurements do not estimate the production outage.

The import family must run the gap merge once before admitting its first window cost (partial or marker),
check the exclusive own/reference coordinates, and price the joined window and all its chunks, including
the sibling's stage cleanup, in preflight. It must refuse incompatible or non-fitting
state by type, kind and range before reservation. Smaller pages do not fix an indivisible value or a complete
census over its limit. Preserve the frozen source and use a build or target with measured room; do not trim
history to make the transfer fit.

#### MongoDB publication piece readback (codec and view only)

The transfer expands PostgreSQL's resolved text vectors to individual pieces. MongoDB does not import
its text-vector dictionary. The piece's archive vector is separate from optional legacy search evidence.
The latter can have a NULL rank or no vector; neither is inferred from the membership ordinal or the
archive vector. This leaves ordinary publication documents unchanged. Imported archive bits travel with
the piece during parent rewrites and are removed with it during payload erasure. The legacy word projection
keeps the product's own terms and counts; readback measures that stored evidence rather than replaying an
imported digest. A historical piece can have no passage link. Its piece ordinal and the source revision's
message position are separate coordinates.

Readback takes short snapshots at one witnessed native head. Pieces seek by origin and ordinal; links use
unsigned chunk UUID order within each origin. A link page retains only its candidates and lookahead, and
examines a bounded projection of native locators. A separate bounded seek covers gaps through unlinked
origins, including trailing gaps. No directory survives the page and there is no new index. The family is
not registered for import, and this work makes no claim about production disk usage or transfer time.

On an owned replica, sample product singletons charged the following; these are combined product BSON
bytes, not staged bytes or storage-engine allocation. Chunk payload and vector width change the charge.

| Piece evidence | Documents / index entries / BSON bytes |
|---|---:|
| Archive and legacy vectors, two distinct legacy terms | 3 / 5 / 916 |
| Archive vector, legacy terms but no legacy vector | 2 / 4 / 668 |
| Archive vector only | 1 / 1 / 356 |
| Legacy row with an empty word array and no vectors | 2 / 3 / 577 |

A piece that does not fit is refused whole before reservation when this family is installed. There is no
configuration that enables a larger native document or changes the wire block grid.

The owned-replica test used 100,000 pieces per origin, 3,323 stored BSON bytes each, with reversed UUIDs.
A one-link late page examined 100,001 piece documents (332,303,323 logical stored BSON bytes), returned
3,600,975 charged BSON bytes including its binding, and took 523 ms. A late page of 256 links, including
lookahead and a 136,233-byte binding, examined 109,028 piece documents (362,300,044 logical stored bytes),
returned 3,774,754 charged BSON bytes, and took 764 ms. The latter was at load 102.84, in a suite started
below 90. The 45-second runtime unit bound had 44.24 seconds of measured margin. On the same plant,
kind 46 examined 6 / 4 / 1 keys and 2 / 3 / 1 documents at early / late / end cursors, including key-type
and cursor checks. These are logical BSON and execution-work figures, not disk reads.

At an origin boundary, the page rescans the previous origin to verify its anchor and exhaustion before
ordering the next one. Two adjacent 100,000-link origins fit with the 136,233-byte binding: 200,000
locators, 209,028 piece documents examined (694,600,044 logical stored bytes), 7,200,000 locator BSON bytes,
7,375,549 charged BSON bytes, and 3,203 ms at load 102.84 (41.80 seconds of unit margin). A larger
binding can make the same pair exceed the budget. The one-link successor at EOF after 100,000 links charged
3,601,927 bytes and took 432 ms. Budget debits are actual BSON returned, as for the registry's key-only
sweep; server examination is reported separately. Preflight uses the exact projected generation documents
and frozen census, including both bindings, point reads and lookahead, to refuse an over-budget transition
with `Limit` and the range of the following link. One over the per-origin cap also refuses.

With 256 links per page, 100,000 links require 391 pages and about 39.10 million locator examinations;
80,096 links require 313 pages and about 25.07 million. At the fixture's document size those are 129.93 GB
and 83.31 GB of logical stored BSON examined, respectively, before boundary and point reads. At 764 ms
per late 100,000-link page this models about 299 seconds; scaling the locator work for 80,096 models about
192 seconds. These quadratic estimates are not measurements of a complete transfer or an outage.

A gap of 8,771 unlinked pieces fit; one more refused. Crossing and trailing gaps examined 8,775 and 8,772
piece keys/documents, including their cursor and lookahead work, in 68 and 76 ms. The crossing charged
1,963 returned BSON bytes. There is no persisted locator or new index. Smaller output pages do not raise
these limits; preserve the frozen source and select a supported archive or target rather than trimming rows.

#### MongoDB work import (offline)

The WORK family is now installed beside authority and registry. It promotes jobs and collector progress
(30–31), continuation edges, own checkpoints and references, annotation attempts, kept windows and
active/cleared markers (34–39). It joins a partial and its marker into one native window in one unit,
including consumption of the sibling stage row. Exact checkpoint bytes and canonical kept parts are
read from the product's value chunks. Verification uses the native queue and accepted-work views above;
it never consults the source, scratch or receipts for those values.

Jobs require the archive family's source, revision and origin and preserve those bindings. The default
entrance still refuses an archive with nonempty uninstalled kinds, including cohort requests and members
(32–33). No CLI or full archive transfer is enabled by this registration. The focused rehearsals use a
fixture-only archive seam for empty epoch parents, not a bypass of closure. The readback and admission
limits of the views still apply: no rounding of queue times, no transient range (even zero), and no
blocked collector report or native coordinate collision. A hold one microsecond after a millisecond tick
would be taken early by either native claim order and is refused as `QueuePrecision`. Let the affected
hold pass or clear it in PostgreSQL before a new freeze; let a transient attempt run, retry or end there.

The collector and continuation order limits and the window-gap limit are checked before reservation, as
are the actual product BSON and the shared-window cleanup. The measurements and ceilings of the queue
and accepted-work views above still apply: 128 KiB canonical / 136 KiB BSON per collector report (a
131,142-byte report fixture allocated 13,238,512 bytes cumulatively on-thread against 20,986,816
charged); 2,048 collector locators / 4 MiB charged (2,049 locators were refused from a 54,827-byte
response). The continuation census, window gaps and 1.5 MiB value ceiling use the measurements above.
A capacity refusal (`Limit`) names the kind and range; preserve the frozen source rather than trimming
history. A hardening review must precede any transfer of production.

#### MongoDB committed archive import

The default importer also installs the committed archive family (18–25) for store placement. It preserves
source identity and tombstones; revision bindings, original epoch UUIDs and historical cuts; ordered messages;
and file paths, lengths, hashes and raw bytes. The target derives record keys from committed raw bytes and
re-emits legacy and epoch origins from the actual product revision history. The frozen preflight compares
message chains, message measures, raw states and every file cut; promotion uses product codecs only after
the common controller validates the whole stage. No reserved archive can serve. Recovery uses the journaled
position; an exact replay consumes no second copy. No record-key collection or transfer payload is installed
in the serving layout.

This family does not install extents, retained ingest receipts, terminal uploads or their part markers
(26–29). A source that holds one is refused with its kind and occupied range before reservation. A published
source also needs its generation imported by the publication family; this slice does not install it. Preserve
the frozen PostgreSQL source when a bound or product inverse refuses rather than omitting or editing records.
A hardening review precedes any transfer of production.

Admission uses the archive readback's ceilings above: 8 MiB for a semantic value or reconstructed product
value, and 128 MiB of charged metadata and locators, not a heap or outage guarantee. The run's own BSON,
grid-window and write budgets can refuse a smaller value when its product and staged work must fit together.
The 4 MiB raw line ceiling includes its line ending: the import probe uses a 4,194,305-byte line, and refuses
its File range before reserving. It does not impose a 4 MiB ceiling on a file. Bounded units that resolve an
epoch's native base may visit earlier revisions of that source; the bound is on a unit, not the total number
of units a deep history needs. There is no new index or transfer layout.

#### MongoDB search admission import (offline; supersedes the refusal of kinds 54 and 55 above)

Limit of the readback, stated first: it enumerates admission facts by their canonical keys, through the shared
retrieval adapter's `admissionAccounts` and `admissionMemberships`. A stored edge whose fields were changed
outside the adapter while its key stayed the same is not detected. A fact changed through the adapter's own
admission writes is detected.

The default importer now installs one Search family with the enabled accounts and the memberships of both
retrieval namespaces (kinds 54 and 55). Promotion calls the adapter's `setAdmissionEnabled` and
`setAdmissionMembership` once for each supplied namespace fact, inside the control's unit; it writes no BSON of
its own, does not initialize the retrieval layout and is not the startup reconciliation.

Before anything is promoted, each fact is proved against the staged directory (an enabled user for an account,
a directory member for an edge, a canonical group UUID, one of Chronicle's two namespaces, a key the adapter
admits) and the directory is swept the other way: every enabled user has an account and every directory
membership, a disabled member's included, has an edge in each namespace. The sweep runs also when no fact is
staged. A missing namespace edge, an account of a disabled user, or a group substituted for another is refused
with `MissingLink` and the fact's kind; a fact the adapter would refuse is `InvalidRecord`. Readback emits the
facts in the manifest's order (the adapter's own order is that of its encoded keys) and checks them against the
native directory in both directions again.

The census of one namespace and kind is held in memory: at most 256 facts and 2,796,202 staged BSON bytes. On the
owned fixture, 256 accounts of 1,030-byte keys in each namespace read back in 156.5 ms (two pages); the staged
charge was 1,396,224 and 1,397,504 bytes and the frames 553,216 bytes. A 257th account was refused before
reservation with `Limit`, kind `AdmissionAccount` and its range, leaving the target pristine. Splitting a copy
page does not raise the limit; the operator keeps the frozen source and does not trim the directory.

Still refused with their kind and range: nonempty index expectations, installations, pieces and omissions
(51 to 53 and 56), and file placement. This is no serving or index-content import and no import command. A
hardening review of the importers is required before any production transfer.

#### MongoDB retained archive receipts readback (internal)

The unregistered store-placement view reads retained ingest receipts, terminal upload attempts and their surviving
part markers. It checks each short majority read against the same witnessed head, including cursor resumption and
EOF. Ingest receipts use the source's exact owner/key and tombstone; only an exact committed attempt authorizes
conversion of the `upload:` digest prefix. Jobs and revision payload need not survive. The receipt plan keeps one
address per emitting source and uses the existing receipt primary-key prefix within it. Upload and marker pages
seek canonical UUID and padded ordinal primary keys directly. The independent physical audit does not use a join
that could omit an orphan. Value blocks come from the exact product field at their typed parent and fixed grid.

An installed terminal attempt retains its real epoch UUID, the sub-millisecond expiry remainder, the store SHA
midstate for nonempty raw content, and measures that its declaration and counters do not give back after purge.
The midstate is private; product status does not return it. Terminal markers keep only absolute coordinates that
cannot be derived from the attempt's frontiers. Restored status point-reads the surviving last marker. Purge leaves
these markers; bounded retirement drains only that old noncommitted attempt's markers before removing its header.
Ordinary uploads still scrub SHA and use their cached last part after staged payload is swept.

Preflight charges at most 64 MiB of receipt locator state and 10,240 surviving markers per validated group.
Semantic JSON and individual product BSON each admit at most 8 MiB, with numeric spellings capped at 4,096 characters
before decimal conversion. The usual write-unit document, index-entry and byte budgets still apply. The actual
builders determine promotion cost; control and staging are additional. Over-budget or inconsistent records are
refused whole, by kind and range. Resolve the reported source binding, or keep the source on PostgreSQL if the
shape cannot be represented; do not omit records. No importer, layout, index or selectable transfer was added.

An owned sample of 120,638 receipts, 77,204 attempts and 76,641 markers (up to 45 on an attempt) used respectively
27,677,580 / 207,358,276 / 11,114,925 BSON bytes and 120,638 / 386,020 / 76,641 index entries. The receipt census
returned 169,650 rows / 18,458,064 BSON bytes in 8.9 s, excluding the sort; 24,506 locators charged 9,459,316 bytes.
Sampled JVM heap grew by about 144 MiB during the scan; about 5 MiB remained after collection with the finished plan.
The 1,024 sources with no receipts required no probes. Early pages of 256 emitted records returned respectively
581,912 / 827,845 / 762,692 BSON bytes in 724 / 703 / 520 ms. Late pages returned 5 / 4 / 4 records and
13,577 / 10,012 / 11,028 BSON bytes in 15 / 7 / 11 ms; EOF returned no rows. Separate indexed late address probes
examined 5 receipt keys and 4 marker keys for those results, and the upload EOF probe examined none. The byte and
row counters are client-returned BSON, not a count of all server accesses. An 8,388,608-byte terminal BSON document
was admitted and paged (one byte more refused); at this limit its canonical declaration was 8,387,891 bytes and
its page took 255 ms. Retirement of 10,240 markers (1,945,555 actual marker BSON bytes) took three write units
and 157 ms. These are sample sizes, not an outage estimate or proof that the frozen production dataset fits.

### MongoDB publication import (offline)

The default transfer entrance installs publication kinds 41–49. It rebuilds versioned pins,
including exact interval boundaries and provenance, and promotes native passages, spans and Context.
It preserves opaque summaries, canonical payloads, independent archive and legacy FLOAT32 vectors,
nullable legacy rank, actual legacy postings, positional links, and positive lineage tag counts.
Versioned generation tags must equal the own-origin inverse; discrepant historical tags refuse
`ManifestMismatch` before reservation. A replaced pin remains a pin. An already-retired pin (including
flat identity-only history) needs no `Leftover.Rebuilt` or live scope and has no retained payload to copy.

A non-retired flat generation is imported only when its source points to it. Its scope uses its own
revision and exact generated tag set (including an authoritative empty set), not the latest revision or
its remaining pieces. It has no lineage. The ordinary rebuild can replace it and retire the original pin.
A flat pin does not import a shared-pieces installation or omission receipt. An unpointed live flat,
a queued flat stage (40) or nonempty tag deltas (50) still refuse `UnrepresentableStaging` before
reservation. Refusals identify the kind and manifest range; keep the frozen source.
The one-piece Store rehearsal wrote 1,285 BSON bytes in the generation and scope; its journaled
promotion charged 6 documents, 11 index entries, and 7,138 BSON bytes. This is a sample, not a
maximum flat archive size.

Import keeps the existing native limits. The publication view measured 10,000 intervals in one lane
at 1,229,955 BSON bytes and 1,480,750 charged directory bytes, and refused 10,001. It measured 100,000
linked-piece locators at 3.6 MB projected BSON, and a sparse gap of 8,771 pieces at 8,326,034 bytes.
Larger groups or gaps, combined documents that do not fit, and over-budget readback transitions refuse
`Limit` before reservation; smaller pages do not raise these limits. These are measurements of the
admitted operations, not a capacity or outage claim for production. A hardening review precedes any
transfer of production.

In the owned-store import, a 1,048,707-byte opaque original summary returned in two windows;
its passage occupied 1,049,114 BSON bytes. A 1,145,220-byte numeric cut exceeded the shared lexical
parse budget and refused before reservation. The native tag group measurement was 12,000 rows /
1,800,862 BSON bytes; a group of 12,001 refused whole.

#### MongoDB import of receipts, uploads and part markers (kinds 27 to 29; offline)

MongoDB imports ingest receipts, terminal upload attempts, and surviving part markers (kinds 27–29), including
receipts for purged sources. Where a revision is retained, preflight checks the receipt against its original
request ID. A recovered receipt promotion charged 5 documents, 6 index entries, and 4,879 BSON bytes. A
4,195,026-byte blocked declaration was refused whole before reservation with `Limit(TerminalUpload, range)`
because product and scratch cleanup exceeded the 8 MiB unit. Kind 26 and filesystem handoff remain unsupported.
A hardening review is required before any production transfer.

#### MongoDB import of rebuild and mass-renewal cohorts (kinds 32 and 33; offline)

MongoDB's importer copies immutable rebuild and mass-renewal cohorts (kinds 32–33); it does not rerun
rebuilds. The frozen census retains the 16 KiB receipt, 24/16 KiB request/member BSON, 8 KiB locator, and
10,240-locator and 24 MiB charged-order ceilings per kind. Oversized receipts return `Limit`; repeated native
job/run identities return `Duplicate`. Both identify the kind and range before reservation.

One measured member step took 25.4 ms: 17,579 B of staged focus and parent, a 16,343 B native parent lookup, and
5 documents, 9 index entries and 4,515 BSON B committed. This is not a production estimate. Production stays on
PostgreSQL; an importer hardening review is required before any production transfer.

#### MongoDB import of metadata heads (kinds 51 to 53; offline)

MongoDB transfer carries metadata heads, including expected-but-uninstalled revisions, alongside admission
facts. One 34-slot promotion used 96 documents, 96 index entries, and 32,173 BSON bytes in 81 ms; a 70-document
budget refused it before reservation. Blocked metadata shapes, unattainable lifetimes, publication search
pieces, and omissions are unsupported. Sweep one verification view at a time. Serving activation is outside this
unit; production transfer requires an importer hardening review.

Readback limits, stated and not corrected here (each needs a write past the product's writers):

- an incarnation row for an id absent from the archive is not seen when no head is installed;
- a root range starting at or beyond its declared slot count is not seen (PostgreSQL checks that tail);
- a raw swap of the `slot` fields of two chunk-id addresses of one root leaves the dense samples unchanged while
  hydration returns the other chunk.
