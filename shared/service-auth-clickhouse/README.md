# Shared account storage on ClickHouse

The storage ports of `shared/service-auth` on the ClickHouse engine of `shared/clickhouse-runtime` (owner decisions
Q252, Q261): browser sessions, issued tokens, the fingerprints of the declared directory, imperative accounts and
enrollments, indexing preferences. Haystack's ClickHouse storage (`haystack.storage.clickhouse`) composes it with its
items and the retrieval index over one engine. No service is wired to it yet: the configuration that selects a store
is slice S2-H2's.

```scala
import ponygirls.auth.clickhouse.*
new ClickHouseAccountStorage(engine, clock, history: (ReadView, IdentityHistory) => IdentityHistory)   // AccountStorage
storage.initialize: IO[Unit]                              // the engine's tables and the layout of the account kinds
storage.transaction(work: AccountStore => A): IO[A]       // one unit of the engine that may write
storage.read(work: AccountReads => A): IO[A]              // one unit that only reads, at a snapshot
storage.checked(check: (WriteView, S) => Unit): DeclaredInstallation[S]   // an installation with the service's own rule
// The same over a view of the engine that the caller supplies: nothing here opens a unit.
ClickHouseAccounts.initialize(view: WriteView)
ClickHouseAccounts.writing(view: WriteView, clock, history: IdentityHistory => IdentityHistory)(work: AccountStore => A): A
ClickHouseAccounts.reading(view: ReadView, clock)(work: AccountReads => A): A
// Under the rules a service states about its tokens (`AccountRules` of shared/service-auth); without them the standard ones:
new ClickHouseAccountStorage(engine, clock, history, rules)   // its units and its `checked` installation run under them
ClickHouseAccounts.writing(view, clock, history, rules)(work); ClickHouseAccounts.reading(view, clock, rules)(work)
ClickHouseAccounts.preference(view: ReadView, service, owner): IndexingPreference
AccountKinds; IndexingPreferenceLayout                    // the name space; the preference rows for another adapter
```

## Where it plugs in

Below the module's own logic, not beside it. `Accounts`, the imperative core and the account service run unchanged
over three row-level ports, which the PostgreSQL side implements with SQL and the in-memory side with plain rows:

| Port (`ponygirls.auth`) | Here | Rows |
|---|---|---|
| `AccountRepository` | `AccountRows` | fingerprints, sessions, issued tokens |
| `ImperativeUserRepository` | `ImperativeRows` | imperative users, enrollments |
| `IndexingPreferences` | `PreferenceRows` | one preference for each service and account |

So there is one copy of the account rules for three stores. The composition above the rows (`AccountStore` and
`AccountReads` of one unit: the sessions and the identity history over the rows, the installation, the merged
directory) is `RepositoryAccountStore` in `shared/service-auth`, which `MemoryAccountStorage` is over its rows and
`ClickHouseAccountStorage` over the rows of an engine unit. What the tables refuse of a value is `RowChecks`, and the
epoch's rule is `IndexingPreference.changed`: both shared with the in-memory rows. The package is
`ponygirls.auth.clickhouse`, inside `ponygirls.auth`, because the row-level ports are private to that package.

## What it guarantees, and how each holds

A unit of work is a unit of the engine: `transaction` one that may write, `read` one that only reads. Every read of a
unit is of one state, the one at the head the unit opened at, with the unit's own writes. A unit commits only in the
slot after that head. That one mechanism carries every rule PostgreSQL keeps by a constraint or a lock:

| Rule | Inside the unit | In one process | Between processes |
|---|---|---|---|
| Whole or not at all | the rows of a unit are one block of the log | | a crash of the server or of the process leaves all or none |
| Unique: a session by digest and by id, a token by digest and by id, a user by id, an enrollment by id, digest and username, a preference by service and owner | a read of the key before the write: a second session, token or enrollment is refused as a fault, a second user as `username-unavailable`; a fingerprint and a preference are replaced under their one key | units that may write run one at a time, each on the state the one before it left | of two units that read the same head one commits; the other fails `conflict-with-writer` and nothing of it exists |
| Values: digests of 64 lower-case hexadecimal digits, the username pattern, the e-mail bound in characters, no negative counter, no pending administrator, no U+0000 in a text | `RowChecks`, the rules of the in-memory rows | | |
| A session or token and its owner | the tables have no foreign key and neither have these rows: a session only for a user of standing is `Accounts`' rule, decided on the unit's reads. The owner's entry of a session or token is written and removed with it | as above | as above |
| Compare-and-set (`updateUser` needs its row, `deleteUser` its pending row, `revokeToken`) | decided on the row as the unit reads it | as above | the change lands only if nothing committed since the read |
| Exclusion (`lockOwners`, `lockOwner`, `lockDirectory`, `IndexingPreferences.lock`) | nothing to take and nothing to read: the unit already reads one state | no other unit that may write runs beside it | nothing waits: the unit that commits second fails `conflict-with-writer`, whatever rows the two touched |
| A refused call ends the unit | every later call of the store in it fails, and the unit commits nothing, whatever its work made of the refusal (`UnitRows`): what PostgreSQL does to the transaction of a failed statement | | |

The exclusion is coarser than PostgreSQL's and never weaker: there, two units exclude each other when they name a
common owner; here every two units that write do. A unit that changes nothing commits nothing, takes no slot and is
never refused: what it answers is of its state, as an answer given under a lock is of the state while the lock was
held.

A unit that only reads answers every call from one state (the port lets a store do so and does not ask it), waits for
no unit that writes and holds none back.

Failures of the store are the engine's, passed on as they are: `conflict-with-writer`, `unit-too-long`,
`unit-too-large` and `outcome-unknown` as `ponygirls.storage.StorageFailure`; `store-unavailable` and `store-fault` as
`ClickHouseFailure`; the queue's and the admission's as `RuntimeFailure`. The port has no class for a store that may
take the unit later, so `store-unavailable` carries none: a caller takes it for an unknown outcome, which is less than
the engine knows and safe, and the account plane answers it `503 unavailable` as it answers a database that is not
there. It is never turned into `conflict-with-writer`. `afterCommit` is never true.

## The kinds it owns

Every kind that starts with `account.`, and no other (`AccountKinds`). Another adapter of the same `control` table
takes a prefix of its own. A `control` table belongs to one service, as the tables of `AccountSql` belong to one
database: the rows carry no service name, except the indexing preferences, whose key carries one as
`ponygirls_indexing_preferences` has its `service` column.

| Kind | Key | Body | PostgreSQL |
|---|---|---|---|
| `account.layout` | `version` | the layout's number, `2` | `ponygirls_account_schema`, `ponygirls_imperative_schema` |
| `account.user` | the user id | the fingerprint row | `ponygirls_account_users` |
| `account.session` | the session's digest | the session row | `ponygirls_account_sessions` |
| `account.session-id` | the session id | the session's digest | its `UNIQUE(id)` |
| `account.session-owner` | `<owner key>/<digest>` | the session row | its index by owner |
| `account.token` | the token's digest | the token row | `ponygirls_account_tokens` |
| `account.token-id` | the token id | the token's digest | its primary key |
| `account.token-owner` | `<owner key>/<token id>` | the token row | its index by owner |
| `account.imperative-user` | the user id (the username) | the user row | `ponygirls_imperative_users` |
| `account.enrollment` | the enrollment id | the enrollment row | `ponygirls_imperative_enrollments` |
| `account.indexing-preference` | `<service>/<owner key>` | empty: the preference is the typed columns `s1`, `s2`, `n1` | `ponygirls_indexing_preferences` |

An owner key is the SHA-256 of the UTF-8 form of the id, 64 hexadecimal digits: a key has one reading whatever the id
holds. A body is the whole row as a JSON object, read strictly (a field that is absent or of another type is a fault,
never a default); instants are ISO-8601 texts kept as given, byte strings base64. Only digests of secrets are stored,
as in the tables. In layout 2 the body of a session is `id`, `owner`, `digest`, `passwordIdentity` and `expires` (its
end: an instant, or `null` for a session without one), and the body of a token is `id`, `owner`, `digest`, `name`,
`createdAt`, `revoked`, `scopes` (the list of texts it was given, in its order) and `managed` (whether configuration
manages it). The three rows of a session or token are written and removed together, in one unit; the lookup a
request makes (a session or a token by its digest) is one point read.

The schema is the engine's two tables (`ClickHouseEngine.createTables`): these kinds need no staged table and no
column of their own. `initialize` records the layout version in a unit, or finds it recorded; a store of another
layout is refused as `config`. It is repeatable, and of two processes that record it at once one commits and the other
fails `conflict-with-writer` and, run again, finds it recorded.

**Layout 1 to 2.** Layout 1 had neither a session's end nor a token's scopes and `managed`. A store of layout 1 is
refused by `initialize`, `config`, and left as it is; `current` is false for it, so it gives no export; and a reader
that met its bodies all the same would fail on each (an absent field). There is no upgrade: such a store is made again
(owner decision P7 of `docs/drafts/20261201-1843-chronicle-accounts-on-shared-library.md`). None holds data that
matters: the engine is production's store of no service, and Haystack's stores of layout 1 are those of its suites
and of development.

## The clock

One thing here is judged by the engine's clock (`ReadView.stamp`): the end of a session that has one. Such a session
is live only before its end by the stamp of the unit that judges it, the server's clock at the unit's opening read
(`AccountRows.now`; PostgreSQL judges it by `clock_timestamp()`). The stamp is one instant for the whole unit and no
statement of its own, so a session whose end is the stamp is not live in that unit and one a millisecond later is; a
unit lasts at most the engine's bound (60 s in production), so a session is judged live for at most so long after its
end, by a unit that opened before it. A session without an end never asks, and no operation gives a session one: no
session of Haystack has an end. No account row carries a lease, and tokens do not expire by a time. What else depends
on time (an enrollment's expiry, the locks of the failure counters, the steps of a second factor) is judged by the
clock the imperative core is given with `AccountStore.imperative`, the service's own, as on the other stores; the storage's `clock` stamps the creation time of an issued token
(`SharedAccountStorage` takes the system's clock for it). Two processes with different clocks judge an enrollment
each by its own, as they do on PostgreSQL.

## The indexing preferences for an index

An index that is bound to the accounts' preferences reads them in statements of its own, at its unit's snapshot.
`IndexingPreferenceLayout` is what it needs, the counterpart of `IndexingPreferenceSql.ownerKey`, `allowsAllSql` and
`epochSql`: the kind, the key prefix of a service (`<service>/`), the key of an account (its owner key; `invalid` for
an id that UTF-8 cannot encode), and two expressions over one row's columns: `Enabled` (1, 0, or `NULL` where the
service's default decides; the override before the account's choice) and `Epoch`. An account without a row has the
default and epoch 0. A unit that read a preference and commits later is refused if a change of it committed in
between, which is what `IndexingPreferenceSql.lockRead` is for on PostgreSQL. The retrieval adapter has no dependency
on this module; a service passes it

```scala
PreferenceRows(IndexingPreferenceLayout.Kind, IndexingPreferenceLayout.prefix(IndexingService.Haystack), IndexingPreferenceLayout.key,
  IndexingPreferenceLayout.Enabled, IndexingPreferenceLayout.Epoch, policy.defaultEnabled)
```

## Export and import of the rows

For a service's migration (`shared/service-auth/README.md`, "Export and import of the rows"), in a unit of the engine
that the caller runs, as everything of `ClickHouseAccounts`:

- `ClickHouseAccounts.current(view)`: whether the state holds the layout of the account kinds this code reads
  (layout 2; a store of layout 1 gives no export).
- `ClickHouseAccounts.exported(view, service)`: the rows as `AccountRecord`s, kind after kind (the fingerprints by
  id, the sessions and the tokens by digest, the imperative users and the enrollments by id, the preferences of the
  service by owner key), each piece one bounded read: a range of the kind's keys after a position with a limit. A
  caller whose pieces are units of their own keeps them at one state itself (Haystack's export pins every unit to
  one head). It reads the row a record is; the rows beside a session or a token (`account.session-id`,
  `account.session-owner`, `account.token-id`, `account.token-owner`) are not compared with it.
- `ClickHouseAccounts.imported(view, records)`: one piece through `AccountRows`, `ImperativeRows` and the preference
  rows of the unit, by the calls they have for a new row (so a session's and a token's three rows are written
  together and their keys stay unique). A refusal (`AccountImportRefused`) is raised and the unit must not commit;
  the service's storage commits the piece with its own progress in the same block.

`AccountKinds.All` names every kind of the adapter, for a storage that must know whether a store holds anything of
the accounts. Suites: `AccountTransferContract` of `shared/service-auth` on memory to ClickHouse, ClickHouse to
memory and ClickHouse to ClickHouse (`ClickHouseAccountTransferSuites.scala`, 4 cases each: the fourth carries
sessions with an end and tokens with scopes of their own and `managed`, stored by the row stores' own calls, and
holds that the target has the rows given, value by value). A record's row is written whole, so an import writes
layout 2 and nothing else.

## Where it differs from PostgreSQL

No sentence of the account ports is left unkept: slice S2-P had restated exclusion as its effect, added the unit that
only reads and named the store's failures and bounds (the design's P1, P2, P3, P17, P19, P20; P7 concerns no account
row). What a caller can observe that it cannot on PostgreSQL:

- **Nothing waits between processes.** Where PostgreSQL makes a unit wait for an owner's lock, the unit that commits
  second fails `conflict-with-writer` here, also when the other unit touched other accounts. With one process for
  each service no unit is ever refused so. The account plane answers the failure `503 unavailable`.
- **In one process every unit that may write waits for the one before it.** No unit contains a password
  derivation (owner decision Q266, `shared/service-auth`: "Password derivations outside units of work"): the units
  take the derivations made before them, and a sign-in is two short units with its PBKDF2 between them, where it
  held the queue of the whole service for one PBKDF2 until slice S2-AP ("Measured"). The first of the two ends
  without writing and takes no slot of the log. A lock that starts or ends between the two adds no unit and no
  derivation, nor does a password that ceases or comes to be a refused bearer secret between them; a third unit,
  after a second derivation, is entered only by a sign-in whose hash was replaced in between (and, with imperative
  accounts on, by one that a reload handed from the imperative core to the declared sign-in between its units:
  recorded in `shared/service-auth`, not built).
- **After a restart of the server, the first unit of each process that writes fails `store-unavailable`** (the
  engine's writer is registered with the server that died); nothing of it exists, and the next one runs. Units that
  only read are not affected.
- **`outcome-unknown` is an ordinary answer** of a unit whose commit was in doubt at its deadline. After it, a
  sign-in's session or an issued token may exist although nobody was given its secret (it ends with the owner's
  next revocation, or is revoked from the token list, as the account protocol already asks after a lost
  acknowledgement); an observed lifecycle is told nothing.
- **Refused in addition**: text that UTF-8 cannot encode, in a row and in a lookup (it reaches PostgreSQL as `?`); an
  empty id of a fingerprint, a session, a token or an enrollment (a key is not empty).
- **Bounds.** A unit lasts at most 60 s from its opening read and changes at most one block (1 048 448 row versions,
  256 MiB): `unit-too-long`, `unit-too-large`. No account operation comes near either; the largest is a
  reconciliation, three row versions for each session or token it ends.
- **Order, text and time** as the in-memory rows: ids compared by code unit (the database's collation there), an
  instant kept as given (microseconds there).
- **No constraint of the server stands behind the rows.** What is refused is refused by this code; a row another
  program wrote is checked when it is read (a strict body, its key).
- **Cost of reads.** Every set read answers from all versions of its kind under its prefix, and nothing is ever
  removed from the log (the engine's "not built"): the merged directory, which every resolution of a credential
  reads, costs more with every change of an imperative user's row until collection exists.

## Measured

The account service's units of work as Haystack configures them (bearer secrets accepted as passwords, the shared
installation, no lifecycle), each made 100 times one after another through `DeclarativeAccountService` (90 times for
the token units: an owner has at most 100 active tokens), on this host (128 cores, a 1-minute load average near 30)
on 2026-12-01. ClickHouse: the owned nixpkgs server 26.10.4.207, production's bounds, `fsync` of every part.
PostgreSQL: an owned cluster of the pinned build, one connection, every unit committed, no pool. In memory: the
module's logic alone. Median, 90th percentile in brackets, in milliseconds; the statements of a ClickHouse unit were
counted by a proxy.

| Unit | Statements on ClickHouse | In memory | PostgreSQL | ClickHouse |
|---|---|---|---|---|
| declared sign-in (two units, one PBKDF2 between them; measured again on 2026-12-01 at `5d0d539b`) | 9: the opening read and the merged directory twice, 3 point reads, the commit, its read-back | 135 (145) | 138 (227) | 197 (226) |
| token check (`bearer`; a unit that only reads) | 4: the opening read, the merged directory, 2 point reads | 0.3 (0.6) | 1.1 (1.8) | 24 (26) |
| session check (`browser`; a unit that only reads) | 4 | 0.2 (0.5) | 0.9 (1.6) | 25 (30) |
| account read (the session, the directory, the token list) | 6 | 0.3 (0.5) | 1.0 (1.5) | 37 (40) |
| token issue | 12: 6 point reads and 3 set reads among them | 0.6 (0.8) | 2.3 (3.0) | 85 (97) |
| token revoke | 14 | 0.5 (0.7) | 2.4 (3.0) | 102 (114) |

One PBKDF2 verification alone took 145 ms (186) in the same run. So:

- A statement costs about 6 ms here, as the design measured for the engine (5.9): a unit that only reads costs its
  statements, 24 ms for a token check where PostgreSQL takes 1 ms; a unit that writes costs about 20 ms more for
  its commit and read-back.
- Every request that presents a token or a session pays those 24 to 25 ms. Such units run beside each other (8 at once
  with production's bounds) and never wait for a writer.
- A sign-in no longer holds the queue of the process's writing units for its password derivation (slice S2-AP,
  decision Q266). Before, a declared sign-in was one unit of 190 ms, 135 to 145 ms of it PBKDF2, a wrong password
  too, and about five attempts a second took the whole queue. Now it is two units of two statements each (a right
  one: two and seven) with the derivation between them. Its own latency rose by the two statements of the first
  unit: 196, 191 and 199 ms at the median in three runs before, 197 and 207 ms after (a third run was disturbed), 4
  to 11 ms net of the PBKDF2 measured beside each sign-in; on PostgreSQL 138, 139, 139 ms before and 138, 143, 138 ms
  after, no difference seen. What another unit that writes waits for, measured with N clients
  sending wrong passwords one after another through the production gate (2 derivations at once, 16 waiting), 100
  probes each, median (90th percentile, maximum) in ms from submission until the unit's work begins:

  | N | a unit that writes nothing, before | after | a token issue, before | after |
  |---|---|---|---|---|
  | 0 | 7 (9, 57) | 7 (8, 19) | 7 (9, 39) | 7 (8, 9) |
  | 1 | 102 (150, 196) | 6 (15, 44) | 76 (145, 208) | 6 (15, 128) |
  | 5 | 267 (318, 463) | 11 (30, 151) | 246 (316, 614) | 9 (18, 93) |
  | 20 | 269 (344, 408) | 9 (26, 61) | 248 (353, 645) | 8 (19, 45) |

  The attempts answered rose from 5 to 9 a second at N of 5 and 20, since the gate's two derivations now run
  beside each other. The table is the first of three runs of each on a host with a load average of 25 to 50; the
  three agree in the medians and the 90th percentiles, the maxima are noisy. Raw output, the pooled figures and the
  probe: `.local/storage-ports/evidence/account-derivations/` of the main checkout (`measure-*`).
- Not built: the unit that only finds out which derivation is needed could be one that only reads (it would not
  enter the queue at all); it is a unit that may write, because the account rules that name the material are the
  ones that then decide and write.
- Token issue and revoke read the same rows several times in one unit (the directory twice, the session and its
  owner's fingerprint twice, a token on its way to being revoked twice): a read cache inside a unit would save 3 of 12
  and 5 of 14 statements; not built.

Raw output and the probe (not part of the suites): `.local/storage-ports/evidence/accounts-clickhouse/` of the main
checkout (`measure-native-run1.txt`, `measure-probe.scala.txt`), outside git.

## Tests

```
shared/service-auth-clickhouse/scripts/test-clickhouse.sh            # in nix develop .#backend or .#chronicle
shared/service-auth-clickhouse/scripts/test-clickhouse.sh --docker   # the same against a container (development)
shared/scripts/test.sh accounts-clickhouse                           # the same runner as a part of the shared inner loop
nix build .#checks.x86_64-linux.service-auth-clickhouse-jvm          # the check, a member of verify-haystack and verify-all
```

The suites never start a server: the runner owns one through the engine's fixture
(`nix/tests/with-owned-clickhouse.py`), and each case takes a database of its own on it. Without the fixture's
environment every case fails.

The contracts of `shared/service-auth` run here unchanged, by a test-to-test dependency on that module (nothing was
moved or copied; its in-memory and PostgreSQL legs are as they were):

| Contract | Leg here | Arrangement |
|---|---|---|
| `AccountContract` | `ClickHouseAccountSuite` | a case in one unit, as the PostgreSQL leg runs it in one transaction; the leg also holds that a refused unit commits nothing and that a later unit reads what the case's unit read of its own writes |
| `ImperativeAccountContract` | `ClickHouseImperativeAccountSuite` | every contract transaction one unit |
| `ImperativeAccountContract`, once more | `ClickHouseImperativeOverLibrarySessionsSuite` | the contract's sessions pass every call on to the library's own of the unit (`AccountStore.sessions` of `ClickHouseAccounts.writing`), and the core is `AccountStore.imperativeOver` |
| `IndexingPreferencesContract` | `ClickHouseIndexingPreferencesSuite` | two services in one unit |
| `AccountStorageContract` | `ClickHouseAccountStorageSuite` | units side by side |
| `AccountPlaneContract` | `ClickHouseAccountPlaneSuite` | an engine for each case; the writes of imperative user rows, which the contract's cases on a sign-in's cost count, are the row versions of `account.imperative-user` in `control`, read straight from the table |
| `ServiceCallersContract` | `ClickHouseServiceCallersSuite` | the consumer's records as rows of its own kind, changed in the installing unit |

The three row-level contracts run a transaction's work on the test's thread and assert inside it; the engine runs a
unit's work on a thread of its own. `TestStores.inline` hands the unit's view to the test's thread for the work.

PostgreSQL-only suites of `shared/service-auth` and what stands for them here:

| PostgreSQL only | Here |
|---|---|
| `AccountRaceSuite`: a transaction waits for a lock and decides afterwards | `ClickHouseAccountRaceSuite`: two engines over one database, a unit held after its opening read while the other commits. One name, digest, id or enrollment raced by two processes; a sign-in against the end of the user's standing or sessions, each order, declared and imperative; two installations; one process's queue; a sign-in and a reconciliation started together, and no state of the log in which a user without standing has a session |
| `PostgresDeclaredRefusalSuite`: a refused sign-in writes nothing and takes no lock | `ClickHouseDeclaredRefusalSuite`: a refused sign-in takes no slot |
| `PostgresIndexingPreferencesSuite`, two cases: the SQL forms; a change waiting for a reader | `ClickHouseAccountRowsSuite`: the published expressions against `IndexingPreferences`. There is no wait: see "The indexing preferences for an index" |

`ClickHouseAccountRowsSuite` holds what is this store's alone (the rows and their keys, texts, refusals beyond
PostgreSQL, the end of a refused unit, the layout, set reads beyond one page, a caller's unit, the clock; of layout
2: the fields of the bodies under each of a row's three keys, the strict read of each new field absent or of another
type, a store of layout 1 refused as `config` and left as it is with its bodies a fault of every read, and the end of
a session judged by the unit's stamp whatever the storage's clock says), and
`ClickHouseAccountFaultSuite` the store's failures under the accounts (the engine's proxy and the fixture's kill):
an unknown outcome told as one and a change made again once, a server killed in the middle of a sign-in, an empty
answer that is not the server's, a store that is not there.

## What is not built

- A service wired to it: the configuration that selects the store and the native image (no native image was built
  with this module; it uses no reflection), the migration of existing rows from PostgreSQL. Haystack's storage on it,
  with its items in the same unit, is `haystack.storage.clickhouse`.
- A mapping of owner keys (Manure's): `RepositoryAccountStore` keys owners by their ids, as `SharedAccountStorage`
  does for Haystack and Blabber. What a service with its own credential boundary needs is built: `writing` and the
  storage take the service's `AccountEffects`, and the store of a unit states `install` (managed tokens, the sweep),
  `lockOwners`, `pin`, `endSession`, `live`, `grant`, the library's own sessions as an object to pass calls on to
  (`sessions`) and the imperative core over a caller's sessions (`imperativeOver`); `shared/service-auth/README.md`
  has their sentences. Here `lockOwners` and `pin` take nothing and read the unit's one state: of a unit that pins a
  credential and writes, and a unit that ends that credential, the one that commits second is refused
  (`ClickHouseAccountRaceSuite`, both orders); a unit that only pins commits nothing. A sign-out by the credential
  therefore queues behind a long unit of the same process, as every unit that writes does. A session's end is told
  (`AccountEffects.sessionEnded`) by the unit that removed it: `deleteSession` answers by the row as the unit reads
  it, which is the truth here, because a unit that removed a session which another unit removed first loses its
  commit with everything it told through its view, and a unit that begins afterwards reads no row.
- An effect for a change of an indexing preference: no member of `AccountEffects` is decided for it.
- Fewer statements for a unit: a unit reads a row again each time the logic asks (the engine keeps no read cache), and
  the two reads that keep a session or a token unique are two statements.
- Whatever the engine does not build: collection of old versions, validation of read sets in place of refusal, a
  replicated cluster.
