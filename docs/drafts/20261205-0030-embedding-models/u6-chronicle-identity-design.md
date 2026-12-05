# Unit U6, part A: Chronicle's embedding identity from a manifest

Design, 2026-12-05; nothing is built. Line references are to `5621ad874`; the ledger was read on `agent/em-ledger`
at `cc565372a` (03:18 UTC), which is not on the line.

## 1. The configuration

`Config` and `EmbeddingConfig` (`Core.scala:66`) keep their members: they are the resolved configuration, the only one
the server and the fixtures see. What a file states is new:

- `EmbeddingAccess(endpoint, credentialFile, timeoutSeconds, maxResponseBytes)`;
- `enum EmbeddingBlock`: `Declared(access, space: EmbeddingSpace)`, `Reported(access, manifestUrl)`;
- `ConfigFile` (private constructor): the block, what the earlier stages read (listen address, `jdbcConfig`,
  `databaseLimits`, `databaseStartWait`) and `resolved(manifest): Config`; no `EmbeddingConfig`, no `profile`.

`Main` reads with `Config.read(path): ConfigFile`; the decoder of `Config` yields `EmbeddingConfig => Config`, so the
keys stay listed once. `manifestUrl` beside any of the six keys, and a block with neither, are decoding failures with
fixed messages that name the keys. `Config.validate()` becomes
`validateSettings()` and the identity's checks (`SearchPolicy.dimensions`; new, the bounds of
`EmbeddingManifest.validate`, as `config`). A declared file is validated whole where it is read. A reported file has
its settings validated there; `resolved` runs the whole `validate()`: the same code and failure, before the graph
exists. `Config.load` stays for declared files (suites and the tools of `chronicle/eval` call it).

## 2. Where the resolution runs

Proposed, placement A: a stage `identity` of `Main` between `database-wait` and `wiring`.

1. `config`: `Config.read`. A reported block's `HttpEmbeddingService.reported` is acquired here for the life of the
   process: the acquisition refuses its transport and a manifest URL of another origin.
2. `database-wait`.
3. `identity`: the saved adoption is read in one transaction on a pool of its own (one connection, closed before the
   graph opens the service pool): none when `to_regclass('ch_embedding_manifests')` is null, else the ledger's
   `current`. Then, no transaction open: `service.current` (a declared block states its own, without a service
   object), `Adoption.decide`, `file.resolved`, and for a reported block `service.bind`.
   The result is the `Config` and `EmbeddingIdentity(manifest, source, guard)`. A `RetrievalError` leaves as a
   `DomainError` of its code: `stage=identity code=model-identity-unknown`.
4. `wiring`, `migrate`, `serve`, from the resolved `Config` and the identity.

`migrate` and `reseed-claim-order` run steps 1 to 3 and give `PostgresLifecycle.command` both values.

Rejected, placement B: the identity as a component of the graph, from which `Config` is derived.

| | A | B |
|---|---|---|
| Readers of `config.embedding` | unchanged | unchanged; `Config` is an effect of the graph |
| One-shot commands | the same steps | have no graph: a second path |
| Tests | constructing a `Config`: no change; building the graph: one value bound | binding `Config`: the file and the component bound, or both overridden |

Both read the saved adoption on a connection of their own: `Database` takes the catalogue, which needs the identity.
Deciding reason: the commands and most suites build the archive from a `Config` without the graph, so the resolution
must be a function before the graph anyway.

## 3. The binding and the guard

`Main` holds the binding's resource around the graph. `EmbeddingIdentity.declared(config)` is the declared identity
(`EmbeddingGuard.none`): `Main` uses it for a declared block and suites spell it. `OpenAIEmbedder(http, config,
identity)` refuses an identity whose id is not that of `config.embedding`'s space (`internal`) and calls a new
`ModelHttp.postGuarded(…, beforeDispatch, guard)`: `guard.before` when the call begins and again after admission and
the credential, before `beforeDispatch`; then `JsonHttp.postCheckedF(…)(guard.answer)(decode)` where `postDecoded`
calls `JsonHttp.postF` (`Models.scala:101`); a refusal leaves as `DomainError("model-identity", …)`. `JsonHttp` lacks
nothing. `postDecoded`, the annotation's path, is unchanged.

`reported`'s sink is a queue: `Main` logs the decision's line among the start's lines and drains the queue into the
service log after the start.

## 4. A failure for the hold

Indexing: `Worker.Windows.embed` (`Models.scala:396`) stages it `Embedding`. In `Worker.attempt` (`:619-641`) it is
not fatal and no storage failure, and `ProviderBackoff.classify` (`ProviderBackoff.scala:45`) knows only HTTP
statuses, `model-timeout` and `model-transport`. So it is `archive.fail(claim,"model-identity",Embedding)`, the
**charged** record (`Database.scala:904`): queued again at once, `Failed` at the fifth attempt. That is not right
for a hold that lasts until an operator acts: point 7.1.

A query: `Application.query` (`:127`) passes the failure on, so Search answers `model-identity` (the design's 4.3 says
`unavailable`); Archive search (`:121`) answers `unavailable`. Lexical search embeds nothing.

## 5. The migration, the table, the lock

`chronicle/migrations/037_embedding_manifests.sql` (other branches hold 035):
`CREATE TABLE IF NOT EXISTS ch_embedding_manifests(…)` with the adapter's columns and key, and ledger row 37. Listed
in `PostgresLifecycle.start` after 033 and in `native-image.properties`; `nix/pkg/chronicle/source.nix` takes the
directory whole. The ledger is `PostgresManifestLedger("ch_embedding_manifests", "chronicle")`.

`PostgresLifecycle` is constructed with the identity; `ArchiveDeclaration` and `storage/clickhouse` are untouched. In
the first transaction, before `IndexProfiles.register` (`PostgresLifecycle.scala:148`), every start calls
`adopt(manifest, source, now)`: the ledger writes nothing for its current manifest (kept, unverified), and writes
when another start adopted a different one after the read. Locks: the start's (`71393721`, one key), then the
ledger's (`71393726` and `hashtext` of table and namespace, two keys): another key space than Chronicle's `7139372x`.

## 6. Tests

- `EmbeddingBlockTest`: both kinds; the mixed and the empty block; a declared block outside a manifest's
  bounds; a resolved configuration fails `validate` as a declared one; the watch's production interval and deadline.
- `EmbeddingIdentityStartTest`, `EmbeddingHoldTest` (PostgreSQL, `Main`'s stages; `ProviderStub` extended by
  `/manifest`, a scripted stamp and call counts): the brief's cases.
- Existing suites: those building the graph from `ChroniclePlugin` (23 files name it) bind
  `EmbeddingIdentity.declared(config)`; seven constructions of `OpenAIEmbedder` and two of `PostgresLifecycle` pass
  it. One that only constructs or decodes a `Config` does not change.

## 7. What does not fit, with options

1. **The hold fails jobs (brief, point 3).** Every job claimed during it ends `Failed model-identity` after five
   unheld attempts, until its owner retries it. (a) As the brief says. (b) A refunded class of `ProviderBackoff`:
   only with `indexing.providerBackoff`, and `Failed` at the tenth hold. (c) Proposed: a lane claims nothing while
   the binding is `Changed`; a refusal outside a hold stays charged.
2. **No configuration selects ClickHouse (point 6):** `Config` has no `storage` key (`chronicle/README.md:173`);
   nothing can be refused or tested. Proposed: nothing; whoever adds the key refuses beside it.
3. **`definition(table)` is `CREATE TABLE`;** Chronicle's migration files run at every start. Proposed: the file says
   `IF NOT EXISTS` and a test compares the two. Else: a definition that runs again.
4. **A declared block is not unchanged:** recorded in the ledger, it must be within a manifest's bounds (model and
   revision of 1 to 512 characters, prefixes to 1,024, no U+007F to U+009F). Else: no record for such a block.
5. **A reported file's settings** are validated on a `Config` with an empty identity, which every identity check
   refuses and which never leaves `Config.read`. Else: a second record of the 27 other members.
6. `Adoption.decide` leaves open which failures of `current` mean "could not be asked". Proposed: every code but
   `config`, which fails the start.
7. `ManifestEvent.Adopted.line` says the index "is embedded again"; Chronicle does not before U7.
8. `reported` wants three client bounds; Chronicle makes no client of the binding: its literals 16 and 16,384 get
   names, `maxRequestBytes` bounds nothing.
9. No manifest has more than 4,000 dimensions: `SearchPolicy.dimensions` cannot fail for a reported identity.
10. The worktree predates U2's landing (`29242f3d8`, seen 03:27 UTC), where `operations.md:703` says "Chronicle does
    not read the document yet"; part B merges the line first.
