# Unit U6: Chronicle's embedding identity from a manifest, as built

Design of 2026-12-05 (part A, `972e89fac`), brought to what part B built after the coordinator's rulings
(`unit-U6-partB.md`). Section 7 says where the build left the accepted design and why. The names are those of
`chronicle/server/src/main/scala/chronicle`.

## 1. The configuration

`Config` and `EmbeddingConfig` keep their members: they are the resolved configuration, the only one the server and
the fixtures see. What a file states is new (`Core.scala`):

- `EmbeddingAccess(endpoint, credentialFile, timeoutSeconds, maxResponseBytes)`;
- `enum EmbeddingBlock`: `Declared(embedding: EmbeddingConfig)`, today's block; `Reported(reached: EmbeddingAccess,
  manifestUrl)`, which has no identity member;
- `ConfigFile` (private constructor): the block, what the stages before the resolution read (listen address,
  `jdbcConfig`, `databaseLimits`, `databaseStartWait`) and `resolved(manifest): Config`. It has no `EmbeddingConfig`
  and no profile.

`Main` reads with `ConfigFile.read(path)`. The decoder of the file yields the block and a function
`EmbeddingConfig => Config`, so the keys stay listed once. `manifestUrl` beside any of the six identity keys, and a
block with neither, are decoding failures with fixed messages that name the keys (`EmbeddingBlock.both`, `.neither`).
`Config.validate()` is `validateSettings()` and `validateIdentity()` (`SearchPolicy.dimensions`, and the bounds of an
embedding manifest as `config` with a message that names the bound). A declared file is validated whole where it is
read. A reported file has its settings validated there, on a `Config` whose identity is empty (every identity check
refuses it), which does not leave `ConfigFile.parse`; `resolved` runs the whole `validate()` on its result.
`Config.load` and the decoder of `Config` stay for declared files and refuse a reported one
(`EmbeddingBlock.unresolved`).

## 2. Where the resolution runs

A stage `identity` of `Main` between `database-wait` and `wiring` (`Main.identified`), for `serve`, `serve-standby`,
`migrate` and `reseed-claim-order`:

1. `config`: `ConfigFile.read`, which refuses a reported block that its service would refuse
   (`HttpEmbeddingService.check`: a transport outside its bounds, a manifest URL of another origin). The block's
   `HttpEmbeddingService.reported` is then acquired here for the life of the process.
2. `database-wait`.
3. `identity`: the saved adoption is read in one transaction on a pool of its own (one connection, closed before the
   graph opens the service pool): none when `to_regclass('ch_embedding_manifests')` is null, else the ledger's
   `current`. For a reported block (`EmbeddingIdentity.resolve`), then, with no transaction open, `service.current`,
   bounded by the manifest's deadline; every failure is its code, but `config`, which fails the start.
   `Adoption.decide`; `file.resolved`. With nothing saved and no answer: `stage=identity
   code=model-identity-unknown`. A declared block asks nothing: its manifest is the block's, kept or adopted by the
   same decision.
4. A process that serves binds the service to the manifest (`EmbeddingIdentity.bound`) for its life.
5. `wiring`, `migrate`, `serve`, from the resolved `Config` and the identity.

What is carried on: `EmbeddingResolution(saved, decision, source)`, for the archive's start (`saved`: the adoption
the decision was made on); and `EmbeddingIdentity(resolution, guard, state, told)`, the one value the graph takes
beside `Config` (`told`: where the start tells what it settled). `EmbeddingIdentity.declared(resolution, told)` is
the declared one.

Rejected, placement B: the identity as a component of the graph, from which `Config` is derived. The one-shot
commands have no graph and most suites build the archive from a `Config`, so the resolution must be a function
before the graph anyway.

## 3. The guard, the hold, search

- `OpenAIEmbedder(http, config, identity)` refuses an identity that is not the space of `config.embedding`
  (`internal`) and calls `ModelHttp.postGuarded`: `guard.before` when the call begins and again after admission and
  the credential, before `beforeDispatch`; then `JsonHttp.postCheckedF(…)(guard.answer)`. A refusal leaves as
  `DomainError("model-identity", …)`. `postDecoded`, the annotation's path, runs the same exchange with
  `EmbeddingGuard.none`.
- The hold (ruling 7.1 c): `Embedder.onHold` is `identity.held`, true exactly while the state is `Changed`.
  `Worker.step` asks it before a claim: a held lane claims nothing and waits the idle delay. A job in flight when the
  hold begins is charged the one attempt (`model-identity`, stage `Embedding`). `Unverified` is no hold.
- A refusal outside a hold (an answer without the bound stamp while the service reports the bound manifest) is the
  charged record it was: the job is `Failed` at the fifth attempt.
- Search maps `model-identity` of its query embedding to `unavailable` with one fixed detail
  (`Application.embeddingHeld`); every other failure leaves as before. Archive search answered `unavailable` already.
- The transitions of the binding go through a queue; `Main.served` logs them from the end of the start on.

## 4. The ledger in the start

`chronicle/migrations/037_embedding_manifests.sql`: `CREATE TABLE IF NOT EXISTS ch_embedding_manifests(…)`, the
shared definition but for `IF NOT EXISTS` (a test holds the two equal), and ledger row 37; listed in
`PostgresLifecycle.start` after 033 and in `native-image.properties`. `EmbeddingLedger` is
`PostgresManifestLedger("ch_embedding_manifests", "chronicle")`.

`PostgresLifecycle` is constructed with the resolution and `told`. In its first transaction, under the start lock
(`71393721`) and before the profiles are registered, `EmbeddingLedger.record` makes the decision durable with the
shared `Adoption.record(ledger, saved, decision, source, at)` (the coordinator's ruling of 2026-12-05, in place of
part A's "every start calls `adopt`"):

- the ledger's current adoption must still be `saved`; when another process's start adopted since the identity stage
  read it, the start fails, `stage=migrate code=conflict`, and nothing of it exists (the ledger, the profiles and
  the index of the dimension are as they were). An unverified start so never adopts again a manifest that another
  start replaced. The start made again reads the ledger anew and decides on what it finds;
- then an `Adopted` decision is written, at the database's clock; a kept and an unverified one write nothing.

Every writer of the ledger is a start and holds the start lock, so the comparison is exact. After an adoption the
start counts the owners whose target is a profile of another embedding space and says so in a second line (ruling
7.7). The lines go to `told`, not to the port's `report`, whose contract (one line) and suites are unchanged; `Main`
logs both among the start's lines, and `migrate` prints both. The ledger's lock is of two keys, another key space
than Chronicle's `7139372x`. `ArchiveDeclaration` and `storage/clickhouse` are untouched; that store keeps no ledger.

Fixtures and tools start through `Database.initialize`, which reads the ledger and decides for the declared identity
of its configuration at each call, as a process does; a store's lifecycle of the contract suites does the same.

`EmbeddingLedger.saved` looks for the ledger in the schema where the start makes its relations (`current_schema()`),
not along the search path: with a path of two schemas, a ledger in the later one is another archive's, and the start
makes and reads its own. The full run found this (suites that give a store a schema of its own before `public`).

## 5. Tests

- `EmbeddingBlockTest` (no database): the two kinds; the refused blocks; a declared identity outside a manifest's
  bounds; the settings' failures alike for both kinds; `validateSettings` on an identity that every identity check
  refuses; the production watch; the transport's bounds and the largest request; the service's refusals, where the
  service is built and where the file is read (`HttpEmbeddingService.check`); migration 037 against the shared
  definition.
- `EmbeddingGuardRequestTest` (no database): where `postGuarded` asks the guard and what a refusal leaves undone;
  the embedder's wiring check and `onHold` by state.
- `EmbeddingIdentityStartTest` (PostgreSQL, `Main.served` and `Main.run` against `ProviderStub`, which serves
  `/manifest` and stamps): the first and the second start; the manifest's deadline; declared to reported with the
  same values, unreachable at that start, and back to the declared block; a changed manifest with the refusals of a
  changed block and the rebuild; nothing saved and unreachable; configuration failures; `migrate` and
  `reseed-claim-order`; another start's adoption between the identity stage's read and the start's transaction
  (`conflict`, through `migrate` and for every kind of decision), and the start made again; an archive in a schema
  of its own before another archive's on the search path.
- `EmbeddingHoldTest` (PostgreSQL, one lane, claims and embedding requests counted): the hold and its end; answers
  without the stamp; a service that cannot be asked.
- Existing suites: 25 bindings of `EmbeddingIdentity` beside `make[Config]` in 22 files
  (`ModelFixtures.declared(config)`); seven constructions of `OpenAIEmbedder` through `ModelFixtures.embedder`; two
  constructions of `PostgresLifecycle`, each with the adoption read first. One assertion changed
  (`ClaimOrderMigrationTest`, the lines of `migrate`) and one arrangement (`McpSourceBoundaryTest`, a descriptor
  outside a manifest's bounds is planted by SQL).

## 6. The rulings, applied

7.1 (c) lanes claim nothing while `Changed`. 7.2 nothing for ClickHouse. 7.3 the file says `IF NOT EXISTS`, tested
against the definition. 7.4 a declared identity outside the bounds is refused where it is read. 7.5 the private
`Config`, with the two conditions tested. 7.6 every code but `config`. 7.7 Chronicle's own consequence line. 7.8 the
embedder's bounds are named and are the transport's. 7.9 the call stays, no case. 7.10 the line was merged first.
`reseed-claim-order` resolves the identity and settles nothing. Search maps the guard's refusal to `unavailable`.
`HttpEmbeddingService.check` where a reported block is read. `Adoption.record` in the start's transaction.

## 7. Where the build left the accepted design

1. **`Adoption.record` in place of part A's unconditional `adopt`** (the coordinator's ruling, after the build had
   first decided again inside the transaction). A declared identity therefore reads the ledger before its start as a
   reported one does, and two processes that start together and adopt fail one of them once, with `conflict`.
2. **The start's lines of the ledger go to a sink of their own** (`told`), not to `report`: the port's contract says
   one line, and the contract suite compares the lines of every store.
3. **`Embedder.onHold`**, not a state on `Worker`: the worker asks the component that knows, and its four
   constructors and 22 constructions in suites are unchanged.
4. **`EmbeddingBlock.Declared` holds the `EmbeddingConfig`** itself; the decoder of `EmbeddingConfig`, which a suite
   uses, is the declared block's.
5. **No `HttpEmbeddingService.declared`**: a declared identity needs no service object; it would add an unused HTTP
   transport and its endpoint bounds to today's block.
