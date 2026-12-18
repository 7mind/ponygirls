# Shared service accounts

`serviceAuth` owns password verification, opaque browser sessions, issued API
credentials, the separately versioned account JSON protocol, the mechanisms of the
request boundary (`ponygirls.auth.boundary`), the declared users' account service and
the http4s account plane (below). Each service owns its policy
values: allowed hosts and origins, cookie names, which rule variants it selects, and
the failure codes, messages and statuses of every refusal. It does not own service
permissions, database connections or transactions.
`AccountSql` receives the caller's existing `Connection`; initialize once at startup
and reconcile the complete loaded declarative directory on startup/configuration
replacement before accepting account operations. Reconciliation persists current
account fingerprints and disabled tombstones. Login checks that current state
under the same owner lock: an old request waiting behind removal, disable or a
password replacement cannot recreate revoked authority. Password hashes themselves
are not copied into the directory table. Never invoke a second database
transaction from inside an existing callback.

Use `AccountSql.loginReplacing` when password login replaces an existing cookie.
Its password is verified before the transaction, never on the connection
("Password derivations outside units of work"). It acquires the target and prior
owners in sorted order, matching reconciliation, then creates the new session and
revokes only the valid presented old session.
Wrong credentials leave the old session intact. Its returned prior credential
lets the service invalidate derived grants in the same transaction.

Haystack and Manure use the shared tables. Chronicle retains its scoped-token,
sharing and security-epoch tables and adapts them to the same account boundary.
Password hashes retain Chronicle's `pbkdf2-sha256$rounds$salt$hash` format.
References to password/hash files are runtime secrets, never Nix-store values.

## Storage: ports, in-memory implementations, PostgreSQL building blocks

Business logic (application services, HTTP layers, workers) names the ports of the first table and the values they
carry (`AccountUser`, `AccountCredential`, `AccountSession`, `AccountLogin`, `AccountToken`, `AccountIssued`,
`IndexingPreference`, `LifecycleRecord`, `ImperativeAccounts` and its outcomes), nothing of the third. No port has a
`java.sql` type, SQL text or a PostgreSQL name in its signature. Every port has a PostgreSQL side, a hand-written
in-memory implementation in the main sources, a ClickHouse implementation in `shared/service-auth-clickhouse`, a
MongoDB implementation in `shared/service-auth-mongodb`, and a contract suite that runs on all four ("Verification").

| Port | What it guarantees |
|---|---|
| `AccountStorage` | `transaction(work)` is one unit of work over all account rows: kept whole when `work` returns, not at all when it throws, durable when the effect succeeds. Of two units that change one owner's sessions or tokens, and of two installations of the declared directory, one takes effect after the other, or one fails with the store's `conflict-with-writer`: they never interleave for one owner. `read(work)` is a unit of work that only reads: its view, `AccountReads`, has no call that writes or excludes; it reads what units that ended wrote; a store may give all its calls one state and need not; where the store can, it does not wait for units that write, nor they for it. A unit fails with what `work` threw, and then nothing of it exists, or by the store itself: `unit-too-long`, `unit-too-large` and `conflict-with-writer` say that nothing of the unit exists (after the last it may be run again); any other failure of the store leaves the outcome unknown, the whole unit or nothing, unless `afterCommit(failure)` tells that it came after the commit (`outcome-unknown` where the store knows it could not tell). The codes are those of `ponygirls.storage.StorageFailureClass` (`shared/service-runtime`) |
| `AccountReads` | The reads of `AccountStore`, and the view of a unit that only reads: `directory`, `activeImperativeUsers`, `tokens` and `administrator` each answer from one state of the store; `browser` and `bearer` read the credential and then its owner's fingerprint, without a lock, and a store may read the two at different states |
| `AccountStore` | The view of one transaction, which extends `AccountReads`: sessions, issued tokens, the declared directory's fingerprints, imperative accounts and indexing preferences are read and changed together. A session is unique by id and by secret, an issued token by id and by secret; `tokens(owner)` lists active tokens first, then by creation time |
| `AccountSessions` | The sessions, tokens and owner exclusion of the service the imperative core runs in, in the caller's transaction. One `lockOwners` call per operation, after any directory lock: of two units that name a common owner in it, one takes effect after the other and reads of that owner, after its call, what the earlier one left, or one fails with the store's `conflict-with-writer`. A store that excludes by a lock takes the locks in one order, declared owners sorted, then imperative owners sorted. `establish` creates a session and ends the presented one in the same transaction |
| `IdentityHistory` | Whether the service still holds an identity under a name, read in the caller's transaction |
| `IndexingPreferences` | One preference per service and exact account id. After `lock(owner)` no change that another unit of work makes to that preference takes effect before this unit ends: of two units that lock one owner, one takes effect after the other, or one fails with the store's `conflict-with-writer`. `epoch` never falls and advances exactly when a change turns effective indexing on or off. An id that UTF-8 cannot encode is `invalid` |
| `ImperativeTransactions`, `IndexingAccountTransactions` | One unit of work per call, committed whatever `work` returns (a rejection is a value and may carry a failure counter), rolled back when it throws; the second gives the account core and the indexing preferences the same unit. No call is known to only read before it runs: an operation that answers a read may still exclude the other units of its owner or of the directory and delete expired enrollments, and one that is refused early does neither. A failure of the store itself is as `AccountStorage` states |
| `AccountEffects` | What a service changes beside the account rows, told inside the unit of the change and taking effect with it or not at all: `installing`, `sessionEnded` ("The operations and the hook of a service that keeps its own credential boundary") |
| `AccountRepository`, `ImperativeUserRepository` (`private[auth]`) | The rows beneath the module's own logic (`Accounts`, `ImperativeAccounts`), in the caller's transaction, with the keys that are unique and the refusals that are faults; `lockDirectory` and `lockOwner` exclude as `lockOwners` does, by their effect; a backend implements them inside the package (`ponygirls.auth.clickhouse` does, in a module of its own) |

`PasswordHasher` and `DeclarativeLogin` are ports too, of a derivation's cost and of the service's declared login, not of
storage. The windows and the gate (`AttemptLimiter`, `CredentialGate`) live in the process on every backend, and so do
the derivations (`PasswordDerivations`), which no unit of work makes.

### Password derivations outside units of work (owner decision Q266)

No password is verified or hashed while a unit of work of the account storage is open, on any store. A derivation is
PBKDF2, about 140 ms; inside a unit it held one connection and the owner's lock on PostgreSQL, and on ClickHouse, whose
writing units run one at a time, every other write of the service, for every attempt of an unauthenticated client.

- **The ports have no hasher.** `AccountStore.loginReplacing(users, login, password, derived, previous)`,
  `AccountStore.imperative(settings, declared, directory, derived, clock, record)`,
  `ImperativeTransactions.run(derived)(work)`, `IndexingAccountTransactions.run(derived)(work)` and the PostgreSQL
  building blocks (`AccountSql.login`, `loginReplacing`, `ImperativeAccountSql.accounts`) take `Derived`: the results of
  the derivations made before the unit began. `Derived` cannot be made outside the module and computes nothing.
- **Compare-and-set.** A result is keyed by what it was computed from: the password, the encoded hash it was checked
  against (salt and rounds included; the dummy hash for an account that does not exist), the rule (`Derivation.SignIn`:
  a declared sign-in, always PBKDF2; `Derivation.Check`: the service's hasher; `Derivation.Hash`: a new password) and
  whether the service refuses the password as a bearer secret. The account logic names the material itself, from the
  rows as the unit reads them, and asks `Derived`. A yes or no is used for exactly its material and no other: where one
  decides, a result made against another hash is not found, the question raises `DerivationRequired` through the unit's
  work, and the unit ends without writing.
- **A sign-in costs one derivation, whatever lock starts or ends between its two units.** The rules choose a sign-in's
  material from what its first unit finds: the account's hash, or the dummy hash where the attempt is refused whatever
  its password (a name without an account that stands; an account in its password lock, without a code, or with the
  code counter locked or the secret unopenable); and the password itself, or a random secret in its place where the
  service refuses the password as a bearer secret. The second unit may find something else, and a derivation for each
  such difference would show in the attempt's cost what its reply hides: that the password was right, that the name
  has an account, that a lock holds. So a sign-in asks `Derived.discarded` and `Derived.attempted` (the declared one
  `signInDiscarded` and `signInAttempted`), by three rules, the same for the service's hasher and for the declared rule:
  1. Where the rules discard the result, any check of this password that the operation already made stands for it,
     whatever it was made against and under whatever refusal; only an operation that made none is asked for the dummy
     hash.
  2. Where a result against the hash H decides, one made against exactly H under the refusal the unit finds answers.
     An operation that holds none, and holds a check against the dummy hash, or against H under the other refusal (its
     password ceased or came to be a refused bearer secret between the units), is refused as it was verified:
     `unauthorized`, no factor judged, nothing counted, no step spent, no second derivation. It writes what an attempt
     writes that is decided in the lock without being judged: the account's row unchanged when it carries a code,
     nothing when it carries none.
  3. An operation that holds checks against other hashes only (the hash was replaced) is verified again, against the
     new hash. A replaced hash is the one change for which the rules give a sign-in a second derivation.

  The proofs of a signed-in caller (`Derived.verified`) ask no dummy and are answered for exactly their material.
- **The loop.** `PasswordDerivations(hasher)` runs an operation: `deriving(derived => unit)` (effects) or
  `blocking(derived => unit)`. Both use `PasswordWork` with the same bound: `CheckedIO` on a request fiber,
  `Either` in an existing blocking region. When a unit ends `DerivationRequired`, the derivation it named is made with no unit open
  and the unit runs again, as a new one, with the result added. The dispatcher (`ImperativeAccountApi`) and the
  declared sign-in of `DeclarativeAccountService` run it; a service with its own declared sign-in or its own calls of
  the core runs it itself (Manure's `Accounts.signIn`, Chronicle's `legacyLogin` and `accountLogin`).
- **Everything else is decided inside**, by the unit that needs no further derivation, on the rows as they are then and
  under the store's exclusion: the lock schedules and their counters, the account's status, the second factor's step,
  the standing of a declared user against its fingerprint, the replacement of the previous session, the lifecycle
  record. So several wrong passwords verified at the same time are each counted or meet the lock the earlier ones
  started; a password verified before a lock started is refused in it, without a second derivation (the check it made
  stands for the one whose result the lock discards, and the attempt answers as an unknown name's); an attempt
  verified in a lock that ended before its deciding unit is refused as it was verified, at the same cost, and so is
  one whose password was a refused bearer secret when it was verified and is none when it is decided (its token was
  revoked in between), or the reverse; a sign-in verified against a hash that was replaced meanwhile (a password
  change, a reload) is verified again, against the new one; two sign-ins with one code establish one session.
- **Bound.** One operation is given at most `PasswordDerivations.Maximum` (4) derivations: two for a password change,
  one for every other operation, and one more each time the material changed under it (for a sign-in: its hash was
  replaced; no lock that starts or ends, and no change of whether its password is a refused bearer secret). An operation
  that would need a fifth fails `AccountFailure("unavailable")`: `503` with `Retry-After`, nothing written.
- **Gate and windows.** Where the credential gate brackets an operation (a caller without a session: sign-in,
  sign-up, redemption, recovery) it brackets all of it, its units and the derivations between them, so it still bounds
  the derivations that run at once. The derivations of a caller with a session are made in the gate's second bound,
  one at a time for the derivation alone ("The gate of signed-in callers"). The per-client sign-in window is taken
  before the first unit and settled by the reply, as before.

What an operation costs now. A unit that ends for want of a derivation has made the reads of its operation up to that
point and taken the locks they take on PostgreSQL, and nothing of it is kept: it is rolled back. With the two
exceptions stated after the table it has written nothing; "units" below counts those and the one that decides.

| Operation | Derivations | Units of work, before | after | Rows written |
|---|---|---|---|---|
| declared sign-in: right password; wrong; a login that selects nobody (dummy hash); a refused bearer secret (random secret) | 1 | 1 | 2 | the session, or nothing |
| imperative sign-in: right or wrong password; unknown or disabled name (dummy hash) | 1 | 1 | 2 | the row (counter, step) and the session; nothing for an unknown name |
| imperative sign-in during the password lock: without a code (dummy hash); with a code, whatever the factors | 1 | 1 | 2 | nothing; the row exactly once |
| a sign-in under which a lock started or ended, whose account came or ceased to stand, or whose password ceased or came to be a refused bearer secret, between its derivation and its deciding unit | 1 | - | 2 | as the deciding unit finds it; an attempt that is refused as it was verified (rule 2) stays refused: the row unchanged with a code, nothing without |
| a sign-in whose hash changed between its derivation and its deciding unit | 2 | - | 3 | as the deciding unit finds it |
| sign-up; redemption; recovery with an accepted code | 1 | 1 | 2 | as before |
| recovery with a wrong code, or for an unknown or locked account | 0 | 1 | 1 | as before |
| password change | 2 (1 when the proof fails) | 1 | 3 (2) | as before |
| replacement of the second factor's secret; administrator flag; reset; indexing override (a proof) | 1 | 1 | 2 | as before |
| every operation that derives nothing (tokens, sessions, reads, administration without a proof) | 0 | 1 | 1 | as before |

Attempts the rules make equal in cost stay equal: within each row the derivations, the units and the writes of the row
are the same whatever the password or the factors, and neither a lock that starts or ends between an attempt's two
units nor a token that is revoked between them, its secret having been sent as the password, adds a derivation or a
unit. The differences that existed remain (an unknown name writes nothing
where a wrong password counts; an invalid user name is refused after its dummy derivation without a read).
A password change that clears a failure counter writes that row in its second unit too, which is rolled back.
A Manure declared sign-in that is the first to meet a changed configuration did so too, until owner decision Q304
(slice G3+): Manure reconciles the declared directory in the transaction that first reads it changed
(`Auth.current`), and for such a sign-in that was the unit which then ends for want of its derivation. It took the
directory's and the owners' locks, wrote the fingerprints and deleted the sessions the change ends, all of it was
rolled back, and the deciding unit did it again and committed. Since Q304 the unit of a Manure sign-in that holds
no derivation (`Derived.isEmpty`) does not reconcile: it reads what names the hash (the password files and the
directory) and nothing else, and decides nothing, since a sign-in without a derivation ends `DerivationRequired` or
is refused for its form before any lock and any write. Every unit that holds a derivation reconciles first: the one
that decides, and one before it that asks for a second derivation and is rolled back.

On PostgreSQL, by service (the statements of each service's complete suites before the change and after, two runs of
each): the only units a service gained are the ones that end for want of a derivation, each the first statements of
the unit that follows it, ended by `ROLLBACK`. Haystack and Blabber: a declared sign-in reads the imperative users
first (Blabber the tokens by digest too, for a password of a bearer secret's form), an in-service sign-in or proof
takes the owner's lock and reads the account's row. Manure: the same after its metadata lock, the declared sign-in
with its read of the fingerprints (which Q304 has since taken out of that unit, see above). Chronicle: an in-service sign-in's owner's lock and row, 93 more such units in its
suites and its configured sign-in unchanged at one transaction with its verification inside; the other steady
differences of its trace are the four more server starts of two cases added with the change (every start-up statement
differs by exactly four) and the searches its suites repeat while they wait for the indexing workers, which differ
between two runs of one tree as well.

Recorded, not built: besides a replaced hash, one change between a sign-in's units still costs it a second derivation.
With imperative accounts on, a reload that makes the login a declared one, or switches imperative accounts off, before
the second unit of an attempt that the imperative core had begun hands the attempt to the declared sign-in
(`ImperativeAccountApi.login`), which asks by its own rule and holds none of the core's checks: it derives for
itself. Not decided.

In-memory implementations, package `ponygirls.auth`, main sources. Tests and local experiments only: nothing survives
the process, and production wiring never names them. Each refuses what the tables refuse; its Scaladoc lists where it
cannot equal PostgreSQL (no lock waits or races: one transaction at a time; ids ordered by code unit; text and
instants kept as given; password-hash cost unchanged, since the derivations are the runtime's on every store).

| Type | Implements | Use |
|---|---|---|
| `MemoryAccountStorage(clock)`, `(clock, history)`, `(clock, history, monitor)` | `AccountStorage` | What a service's suites run their account layer on: the module's own logic over the three types below. `history` adds the service's retained identities, as `SharedAccountStorage`'s does; `preference(service, owner)` gives an in-memory index the preference the last finished transaction left. `checked(check)` is the installation with a service's own rule in the installing unit, the counterpart of `SharedAccountStorage.checked` without a handle of the unit: the shared check, the rule, the reconciliation, one unit; a rule that throws refuses it and no row of the storage keeps anything of it. Every unit of work, the export, the emptiness and an import among them, runs under `monitor`. Users today: the suites of Blabber and Haystack, and Blabber's in-memory storage composition (`blabber.storage.MemoryBlabberStorage`) |
| `MemoryMonitor` (`unit`, `held`; `MemoryMonitor.alone()`) | The lock of an in-memory composition of stores | A service that composes `MemoryAccountStorage` with in-memory stores of its own gives all of them one lock: every unit of work of every store runs inside `unit`, one at a time, so that a unit of one store reads the rows of another as the units that ended left them, and none waits for a unit of another store while it holds what that one needs. What the composition keeps of its own rows in a unit (what a rule writes in `checked`) it keeps or undoes in `unit`, with the unit. Without it the storage has a lock of its own. User today: `MemoryBlabberStorage` |
| `MemoryAccountStorage.held` | `AccountReads` for a caller that holds the monitor | A unit of work of another store of the composition (a chat unit that judges its caller) reads the account rows through it as the units that ended left them, without a unit of the storage and without waiting for one; each call is refused for a caller that does not hold the monitor. User today: `MemoryBlabberStorage`, for `blabber.auth.Standing` |
| `MemoryImperativeUsers` | `ImperativeUserRepository` | `accounts(...)` is the imperative core over it with the service's own `AccountSessions` and `IdentityHistory`, what `ImperativeAccountSql.accounts` is on a connection; `transaction` undoes a unit that throws. No user outside the module since slice G3+ (Manure's hand-written in-memory accounts were the last; its tests now hold `MemoryAccountRows`) |
| `MemoryIndexingPreferences` | `IndexingPreferences` (`store(service, policy)`) | For a service whose in-memory store has a unit of work of its own; `transaction` undoes a unit that throws |
| `MemoryAccounts` (`private[auth]`) | `AccountRepository` | The rows under `MemoryAccountStorage` and under the module's suites |

What a store of rows shares, whatever keeps the rows (`private[auth]`): the in-memory implementations above and the
ClickHouse and MongoDB ones below are these over their own rows, so that the module's logic and its composition exist once.

| Type | What it is |
|---|---|
| `RepositoryAccountStore`, `RepositoryAccountReads` | `AccountStore` and `AccountReads` of one unit of work over `AccountRepository`, `ImperativeUserRepository` and a store's `IndexingPreferences`: `Accounts`, the imperative core, the sessions and the identity history over the rows, the installation of the declared directory (`installChecked` with a service's own rule between the shared check and the reconciliation). Owner keys are the user ids. The PostgreSQL side says the same over a connection (`SharedAccountStorage`, `SharedAccountSessions`) |
| `RowChecks` | What the tables refuse of a value or of a row (a digest that is not 64 lower-case hexadecimal digits, U+0000 in a text, the checks of the imperative users' table), for a store without a schema of its own to refuse it. What is unique stays the store's to keep |
| `IndexingPreference.changed` | The epoch's rule for a store that keeps a preference as a row of its own |

ClickHouse implementations, module `shared/service-auth-clickhouse`, package `ponygirls.auth.clickhouse` (its README
states how each guarantee holds on the engine of `shared/clickhouse-runtime`, the kinds it owns and where it differs
from PostgreSQL).

| Type | Implements | What it is |
|---|---|---|
| `ClickHouseAccountStorage(engine, clock, history)` | `AccountStorage` | A transaction is one unit of the engine that may write, a read one at a snapshot; `checked` runs a service's own installation rule through the installing unit's view; `initialize` records the layout of the account kinds |
| `ClickHouseAccounts` | `AccountStore`, `AccountReads` over a view of the engine that the caller supplies | For a service that commits its own rows and the accounts' in one unit: what "on a connection" is on PostgreSQL. `preference` reads one account's indexing preference in such a unit |
| `AccountRows`, `ImperativeRows`, `PreferenceRows` (`private[clickhouse]`) | `AccountRepository`, `ImperativeUserRepository`, `IndexingPreferences` | The rows of one unit of work under `RepositoryAccountStore` |
| `AccountKinds`, `IndexingPreferenceLayout` | | The name space of the rows in a service's `control` table; where the preference rows are and how a statement of another adapter reads them (the counterpart of `IndexingPreferenceSql.ownerKey`, `allowsAllSql`, `epochSql`) |

MongoDB implementations, module [`shared/service-auth-mongodb`](../service-auth-mongodb/README.md), package `ponygirls.auth.mongodb`.
`MongoAccountStorage` opens one unit per call; `MongoAccounts.writing` and `reading` use the caller's existing unit.
The runtime's commit fence orders concurrent writers. `MongoAccounts.preferenceDocuments(service, policy)` supplies
its preference document layout to `shared/retrieval-mongodb`.

PostgreSQL building blocks. Only a service's PostgreSQL adapter and its wiring (`Main`, a migration, a plugin) name them;
each takes a `java.sql.Connection` or builds SQL text.

| Type | What it is |
|---|---|
| `AccountSql` | The shared tables' schema (`initialize`) and the account logic on a connection: reconciliation, sign-in, sessions, issued tokens, owner locks |
| `ImperativeAccountSql` | The imperative tables' schema, and on a connection the imperative core (`accounts`), the merged directory, the administrator flag and the installation of the declared directory |
| `IndexingPreferenceSql` | The preference table's schema, `store` on a connection, owner keys, the SQL forms of eligibility and epoch for a service's own queries, the shared lock of a reader |
| `SharedAccountSessions` | `AccountSessions` and `IdentityHistory` over the shared tables on a connection, with the service's owner-key mapping |
| `SharedAccountStorage` | `AccountStorage` over the shared tables; `checked` runs a service's own installation rule on the installing connection. `SharedAccountStorage.store(connection, history, rules, effects)` is `AccountStore` on a connection whose transaction the caller runs, the view `transaction` gives its own units: for a service that runs the units itself (user today: Manure's `PostgresAuthTxn`; "The store of a unit under a service's own account port"). `reads(connection)` is `AccountReads` on a connection whose transaction the caller runs: for a transaction of the service's own on the database of the shared tables that reads the accounts beside its own rows, with the statements of a unit of work that only reads; it commits, rolls back and closes nothing. User today: Blabber's `PostgresChatStore`, whose chat transactions judge their caller on their own connection (`blabber.auth.Standing`) |
| `ConnectionTransactions` | The service's transactions as functions of a connection; `jdbc(database)` over a `JdbcDatabase` |
| `PostgresAccounts`, `PostgresImperativeUsers`, `ImperativeStatements`, `SqlValue` (`private[auth]`) | The repositories and the statement helpers behind the types above |

The building blocks share package `ponygirls.auth`, and three files, with the ports and their values
(`DeclarativeAccounts.scala`, `IndexingPreferences.scala`, `SharedAccountSessions.scala`): this table and their
signatures are what tells them apart.

## A service's token rules, and the rows they need (`AccountRules`)

For a service that keeps typed scopes, tokens managed by its configuration and sessions with an end in the library
(Chronicle will: `docs/drafts/20261201-1843-chronicle-accounts-on-shared-library.md`). The three services on the
shared tables state no rule: the entry points they call (`AccountSql.*`, `SharedAccountStorage`, `SharedAccountSessions`
and `MemoryAccountStorage` without rules, `ClickHouseAccountStorage` and `ClickHouseAccounts.writing`/`reading` without
rules) mean `AccountRules.standard`, under which every operation does what it did before a rule could be stated,
with the statements it sent before but for the two inserts below.

**The rows.** A token has its `scopes` (the list it was given, in its order) and `managed` (whether configuration
manages it, and no request issued it); a session may have an end. The values of a row are stated by whoever makes it
and read whole by whoever reads it: no row type has a default, and a stored row without one of them is a fault.

| Store | Where | An older store |
|---|---|---|
| PostgreSQL | `ponygirls_account_tokens.scopes text[] NOT NULL DEFAULT '{api}'`, `.managed boolean NOT NULL DEFAULT false`, `ponygirls_account_sessions.expires_at timestamptz` (nullable). `AccountSql.initialize` reads the catalog once and adds a column only where it is missing (the two `ALTER TABLE`, the first time; each holds its table exclusively until the initialising transaction ends). The reads stay `SELECT *`; the two inserts name the new columns | **The account schema's version stays 2.** An older binary starts and serves on a database a newer one initialised: its inserts name their columns, its reads take columns by name, and the rows it writes get `{api}`, false and no end by the defaults. The other way, a current binary on tables without the columns fails its reads until `initialize` has run, which every start does; `AccountExportSql.current` says no for such tables |
| In memory | fields of the rows | none |
| ClickHouse | fields of the bodies: `expires` (an instant or `null`) of a session, `scopes` and `managed` of a token. Account layout 2 | A store of layout 1 is refused by `initialize`, `config`, and no upgrade exists: it is made again (none holds data that matters; `shared/service-auth-clickhouse/README.md`) |

**A first start of this release on a database** (one whose account tables lack the columns). `AccountSql.initialize`
sends, after its three `CREATE TABLE IF NOT EXISTS` and one read of the catalog, `ALTER TABLE ponygirls_account_sessions
ADD COLUMN expires_at timestamptz` and `ALTER TABLE ponygirls_account_tokens ADD COLUMN scopes ..., ADD COLUMN managed
...`, and only then its two `CREATE INDEX IF NOT EXISTS`. Neither `ALTER` rewrites its table: measured once on the
pinned PostgreSQL 18.7, with 1,000,000 sessions (182 MB) and 1,000,000 tokens (135 MB), the whole initialiser took 6 ms and
both tables kept their files and sizes; rows written before read `{api}`, false and no end. Each `ALTER` holds
`ACCESS EXCLUSIVE` on its table from that statement until the initialising transaction ends, which is the service's
migration transaction: for that long every unit that touches the table waits. The order of the locks: `ACCESS EXCLUSIVE`
is asked while the transaction holds nothing on the table (the index statements, each of which takes `SHARE` on its
table and keeps it, come last), so a serving unit that has read a table and then writes it is let through and the
`ALTER` waits for it (two cases of `PostgresAccountSuite`, the order forced by a held unit; with the index statements
first, as this code was for a day, that unit was ended with `40P01` at once). The sessions' table is altered first, the
order in which the account units reach the two tables. One shape remains, run and not removed: a unit that holds the
tokens' table and then needs the sessions' (a sign-in whose password is first looked up as a bearer's secret,
`BearerSecretPasswords.Refused`) beside an initialiser that has altered the sessions' table and waits for the tokens':
PostgreSQL ends one of the two after `deadlock_timeout` (1 s), the start or the request. **So: make the first start of this release with no other process of the service serving on the database (the previous release, a stand-by, a second host): beside one, a single request of that process or the start itself may fail once with a deadlock that PostgreSQL ends (`40P01`), and is made again.** The two `ALTER`s also wait for every session that holds one
of the two tables in any mode, a process of the service or not: a dump (`pg_dump` holds `ACCESS SHARE`; Haystack's
NixOS module runs one by its backup unit, enabled by default), an export of `migrate-store`, a long transaction.
The initialising transaction carries the service's lock timeout (`lockTimeoutMs`, 5 s by default in the modules;
`JdbcTransactionEngine.configure`), so after that long the start fails with a lock timeout (`55P03`) and has
changed nothing; while it waits, every unit that has not yet touched the table queues behind its pending `ACCESS
EXCLUSIVE`. Such a start is made again once the other session has ended. (A start of the releases before passed
beside a dump: it asked `SHARE` only, which `ACCESS SHARE` admits.) On every later
start the initialiser sends the statements of before and the catalog's read, which takes `ACCESS SHARE` on
`pg_attribute` and its indexes and nothing on the two tables; the locks it holds at its end are those of before (`SHARE`
on the two tables, from the index statements).

What the stores refuse of the new values is what the table refuses: U+0000 in a scope (a fault, as in any text). A
list without a scope, an end in the past, any `managed` are rows; what a list of scopes is, is the account logic's
rule. PostgreSQL keeps an end to the microsecond, as a creation time.

**The rules**, one value given where the service builds its account storage (`AccountSql.under(rules)`,
`new SharedAccountStorage(transactions, history, rules)`, `new SharedAccountSessions(c, ownerKey, directory, rules)`,
`new MemoryAccountStorage(clock, history, monitor, rules)` (`MemoryMonitor.alone()` for a storage of its own lock), the ClickHouse
storage and `writing`/`reading` with `rules`). There is
no default: a service states every rule, or the standard value.

| Rule | Standard (what the three services have) | Another value |
|---|---|---|
| `scopes`: which lists a service admits for a token it issues | `AccountScopes.Api` and no other list | the service's predicate. Whatever it admits, a list is one to sixteen distinct non-empty texts without control characters. The library keeps the list in its order and answers it unchanged (`issue`, `tokens`); it compares no scope and derives no right from one. A refused list is `invalid` before any lock and any write |
| `tokenIds`: the id of an issued token | `Prefixed`: `issued-` and a random UUID | `Uuid`: a random UUID in its canonical text. The library never reads an id's form |
| `ownerTokens`: what its owner's state means for a token | `Revoked`: an installation revokes the issued tokens of every owner of its scope that is not eligible, and so does the imperative core when an administrator disables an account; they stay revoked. A bearer authenticates only while its owner is eligible and the owner's entry is the one last installed (the fingerprint) | `Gated`: nothing revokes a token for its owner's state; a bearer is refused exactly while its owner is not eligible in the directory of the check, and authenticates again once it is; the fingerprint is not asked for a token (it still binds every session). **`Gated` does not fence a process whose declaration is older**: one that still has an owner enabled whom a later installation disabled accepts that owner's tokens. A service that chooses it must gate every check of a token, in the unit of the check, by state that the installing unit writes |
| `bearerForm`: which presented values are looked up as a token's secret | `Canonical`: 43 characters of base64url that decode to 32 bytes, the form of the secrets the library makes | `Also(form)`: the canonical form, and besides it what the service's predicate admits. The lookup is by SHA-256 digest whatever the form, so a wider form admits nothing that has no row. The form must cover the secret of every stored managed row: it states the characters and lengths of the configured secrets and no rule the configuration applies besides when it reads one (a count of distinct characters), or a row stored under an earlier rule is never looked up |

"Eligible" is the library's one predicate for an owner: enabled, and a human. No rule changes these:

- **The name of an issued token** is 1 to 128 characters, none of them a control character: another name is `invalid`
  before anything is written. It is the library's one rule of names, for every service (design, section 3 row 23).
- **The revoked tokens kept.** Of an owner's revoked issued tokens the 100 newest stay, by creation time and then id;
  the others are removed when one more token of the owner is revoked (design, section 3 row 22).

- **A session's end.** A session is live only before its end, by the store's clock (`AccountRepository.now`:
  `SELECT clock_timestamp()` on the unit's connection, the rows' clock in memory, the stamp of the unit on ClickHouse),
  at every use: resolution, `live`, a sign-out, an issue, a revocation, the session a sign-in replaces, and an
  installation that changes its scope removes it with the sessions that are not live. The clock is asked last, once,
  for a session that has an end, and never for one that has none. No operation gives a session an end or moves one: a
  session made by a sign-in has none, so no session of the three services has one and none of their units asks the
  clock. The clock given to the account logic judges nothing here.
- **A token that configuration manages** is listed as `configured` with its scopes and its creation time,
  authenticates as an issued one does (refused while it is revoked or its owner's state refuses it), is not revoked by
  its owner (`forbidden`; another owner's is `not-found`), by an installation or by the core, and is not removed with
  the revoked ones. The tables of the three services hold none: their configured tokens stay digest files
  (`ConfiguredTokens`).
- **The limit over both kinds.** An owner holds at most 100 tokens that are not revoked, issued and managed together:
  an issue beyond it is `invalid`.

`DeclarativeAccountService` is built on the standard rules: its refusal of a bearer's secret as a password looks up
canonical values only.

## The operations and the hook of a service that keeps its own credential boundary

For a service that runs the units of work itself, keeps rows of its own beside the account rows and puts sessions of
its own between the imperative core and the library's (Chronicle will; the design's sections 2.5 to 2.9, slice L2).
The three services on the shared tables use none of it: under the standard rules, with no managed tokens and with
`AccountEffects.none`, every entry point they call sends the statements it sent before (`PostgresAccountSuite` holds
`install` against `installDeclared` with `reconcile`, statement for statement).

**Where a service's unit reaches the library.** PostgreSQL: on the service's connection, `AccountSql.under(rules,
effects)` (every operation below takes the connection), `new SharedAccountSessions(c, ownerKey, directory, rules,
effects)` and `ImperativeAccountSql.accounts(c, ..., sessions, history, ...)`; `SharedAccountStorage` takes
`effects: Connection => AccountEffects` for its own units. In memory: `MemoryAccountRows`, the facade for in-memory
rows in a caller's unit (`unit`, `store(history, rules, effects)`, `reads(rules)`), which `MemoryAccountStorage` is
over; the caller keeps one unit at a time under its own lock. ClickHouse: `ClickHouseAccounts.writing(view, clock,
history, rules, effects)(work)` and `reading`, over the view of a unit the service runs. In memory and on ClickHouse
the operations are the members of `AccountStore` and `AccountReads` below; each has a body that refuses
(`UnsupportedOperationException`), so that a view that wraps a store keeps compiling: a view that states nothing of
an operation does not have it, and one that should must pass the call on. Every store of the library states each.

| Operation | Port sentence | PostgreSQL | In memory | ClickHouse |
|---|---|---|---|---|
| `AccountEffects` (`installing`, `sessionEnded`) | Every effect is called inside the unit of the change it belongs to and takes effect with it or not at all: what one throws ends the unit, and nothing of the unit exists. `installing` once in every installation that is not refused, after the owners' exclusion and the refusals and before the first write, also by an installation that changes nothing. `sessionEnded(owner, sessionId)` once for each session a unit removes, whichever operation removes it: `logout`, `endSession`, a sign-in that replaces the presented session, `revokeSessions` (also when the core asks it of the library's sessions behind a service's), an installation, its sweep; and by no unit that removed nothing (below) | on the unit's connection | under the caller's lock | on the thread of the unit's work |
| `AccountStore.lockOwners` | the owners' exclusion of the lock order (`AccountSessions.lockOwners`), for a unit that will call an operation that takes an owner's exclusion after it has taken a credential's: it takes the owners' first, once | advisory locks, declarative owners sorted, then imperative | nothing to take | nothing to take |
| `AccountStore.pin(users, credential)` | takes the credential's own exclusion and answers whether the credential is live; while the unit lasts no other unit ends that credential: of two units that pin or end one credential, one takes effect after the other, or one fails `conflict-with-writer`. It excludes no other credential and no other unit of the owner | a lock on the credential's row, `FOR UPDATE` on a session and `FOR SHARE` on a token; every removal of a session and every revocation, rewrite or removal of a token writes that row and waits for it | one unit at a time | nothing to take; of two units that write, the one that commits second is refused |
| `AccountStore.endSession(users, session)` | a sign-out by the credential under the session's pin alone: it pins, judges and removes. A bearer's credential is `forbidden`, a session that is not live `unauthorized`. It neither takes the owner's exclusion nor waits for a unit that holds it | the row lock and the `DELETE` | as `pin` | as `pin` |
| `AccountReads.live(users, credential)` | whether the credential is live, judged by its kind: one read of the one row, and the owner's fingerprint where the rules ask it | | | |
| `AccountReads.grant` (by the secret, by the credential) | a bearer's credential with its token's scopes, in their order, and whether configuration manages it (`AccountGrant`): the row `bearer` reads, and no further read | | | |
| `AccountStore.install(imperativeAccountsOn, declared, users, managed)` | `installDeclared`, with the tokens that configuration manages (`None`: the service manages none in the store, and no token is read or written for it) and `imperativeAccountsOn`, whether imperative accounts are on: under `AccountInstallation.Sweeping` the merged directory holds the active imperative accounts exactly then. It is the switch, a `Boolean`, and not the accounts' settings (`ImperativeSettings`): an installation reads no key | | | |
| `AccountStore.sessions(directory)` | the library's own sessions of the unit, as an object to pass calls on to; also the library's part of the identity history | `SharedAccountSessions` | the rows' | the rows' |
| `AccountStore.imperativeOver(...)` | the imperative core over the sessions and the history a service gives | `ImperativeAccountSql.accounts` | | |

**The installation's managed part.** A managed token is a row of the token store marked `managed`
(`ManagedToken`: id, owner, the digest of its secret, name, scopes). Under the directory's exclusion and, in the
installation's one call of the lock order, the exclusion of every owner whose rows it writes, an installation refuses
`config`, each judged on the rows as the unit finds them and before it writes anything: a listed id that a row of
another owner holds, managed or issued; a listed id that an issued token holds; a listed digest that a row of another
id holds, issued or managed, a row that the same installation would remove or write again included (a secret moved
between two configured ids takes two installations); two of the list with one id or one digest; an owner whose issued
tokens that are not revoked and listed tokens together exceed 100. A listed token that no row can hold (an empty id
or owner, U+0000 in a text, a digest that is not 64 lower-case hexadecimal digits, a list of scopes that is not one)
is refused before anything is read. Then each token of the list is added, or its row written again with its digest,
name and scopes (`AccountRepository.updateToken`, which names neither the owner nor the creation time: a rotation
keeps both), and is active; a managed token that the list no longer has is removed; issued tokens stay. A name is
kept as the list gives it. A listed token whose row is as the list has it is not written and its owner not held:
an installation that finds nothing to change reads the tokens once and takes no owner's exclusion.

**The sweeping installation** (`AccountRules.installation = Sweeping`; the standard is `Scoped`). Besides the
standard installation it ends every stored session that is not live under the merged directory: the declared users
being installed and, while the imperative accounts are on, the active imperative accounts. With the accounts off no
imperative account is in the directory and their sessions end; with them on, the session of an active imperative
account stays. It reads the sessions once under the directory's exclusion; the owners of those not live join the
installation's one call of the lock order (after the declared scope, as imperative owners are), and the sessions are
read again and judged under it, the fingerprints from what the installation holds and the store's clock asked once.
So a session is ended only under its owner's exclusion. Not covered, and the service's to gate by state the
installing unit writes: a session that a unit of another owner makes after the first reading for an owner the
installing process does not have of standing. An installation that is not given whether the accounts are on
(`installDeclared`, `AccountSql.reconcile`, `DeclaredInstallation.Reconciled`) is refused `config` under this rule;
the storages' `checked` installations are given it by the snapshot (`imperative.isDefined`). What `install` and
`AccountSql.install` are given is that switch itself (`imperativeAccountsOn`), which is all the merged directory asks
of the imperative accounts' settings: the settings hold the vault of the second factors, which exists only once its
key file is read, and an installation is made without it (a command that only migrates, the first phase of a start).

**A session's end is told by the unit that removed it, and by no other.** Every removal of a session asks the store
whether it removed a row (`AccountRepository.deleteSession`), and tells `sessionEnded` only then. It matters on
PostgreSQL alone, and through `endSession` alone: every other remover reads the session by a plain read under its
owner's exclusion, and a sign-out by the credential takes no owner's exclusion, so it can end the session between
another unit's read of it and that unit's `DELETE`, or hold the row while that `DELETE` waits. The `DELETE` then
removes no row (the answer is the count of that same statement: none is added), the unit tells nothing, and it
answers what it answered before: a sign-out by the secret succeeds (the session it was given is ended), a sign-in
answers the presented session as `replaced` (it was live when the unit judged it, and is ended; another unit removed
it), a revocation, an installation and a sweep answer nothing. The account plane calls no `endSession`, so none of
its units meets this. In memory a unit reads no row that an earlier unit removed. On ClickHouse the unit's own
reading is the truth: a unit that removed a session which another unit removed first tells its service inside a unit
that then loses its commit (`conflict-with-writer`), and nothing of it exists, what the effect wrote through the
unit's view included (`AccountRaceSuite`, `ClickHouseAccountRaceSuite`; `AccountOperationsContract` holds each
remover on every store over rows that lose a session between the read and the removal).

**Not built.** An effect for a change of an indexing preference (the design's 9.2 names it for a store without
triggers; the design of Chronicle on the engine has the unit that changes a preference entered through Chronicle's
own bridge and decides no member): `AccountEffects` can gain a member with an empty body. A mapping of owner keys
inside a store: every store keeps a row under the owner it is given, and a service whose ids are not the owners
maps them before it calls (the next section). `DeclarativeAccountService` and the account plane call none of these
operations.

## The store of a unit under a service's own account port (Manure's `AuthTxn`, slice G3+)

Manure keeps its accounts through a port of its own, inside its metadata transactions, and reconciles the declared
directory in each of them. Until slice G3+ that port was implemented twice by hand: over the SQL objects on
PostgreSQL, and as a test double that repeated the library's rules in memory. It is now one class over
`AccountStore`, whatever keeps the rows, and the library gives it that one shape on the four stores:

| Rows | The store of a unit the caller runs |
|---|---|
| the shared tables, on a connection | `SharedAccountStorage.store(connection, history, rules, effects)`: nothing is committed, rolled back or closed by it, and the schema is the caller's to bring up |
| in memory | `MemoryAccountRows.store(history, rules, effects)` inside `MemoryAccountRows.unit` (slice L2) |
| a unit of the ClickHouse engine | `ClickHouseAccounts.writing(view, clock, history, rules, effects)(work)` (slice S2-A) |
| a MongoDB writing unit | `MongoAccounts.writing(view, clock, history, rules, effects)(work)` |

What such a port needs of `AccountStore`. Reused as they were: `directory`, `browser`, `bearer`, `tokens`,
`loginReplacing`, `logout`, `issue`, `revoke`, `indexing`, `imperativeOver` (L2) and `MemoryAccountRows` (L2). Added by G3+, each with a body that refuses in a view that states nothing of it, and
stated by every store of the library:

| Member | Port sentence | PostgreSQL |
|---|---|---|
| `AccountStore.reconcile(users)` | the reconciliation of `installDeclared` by itself: one read when the stored fingerprints are those of `users`; otherwise the directory's exclusion, the scope's owners in one call of the lock order, the fingerprints written, the sessions of the scope that are not live removed, the issued tokens of owners that are not eligible revoked, and the service told as by an installation. It does not make the shared check against the imperative accounts: a start makes it (`installDeclared`), and every read of the directory makes it again (`directory` raises the collision), so a unit that reconciles and then reads the directory writes nothing when they collide. Refused `config` under `AccountInstallation.Sweeping` | `AccountSql.reconcile`, as before |
| `AccountReads.reconciled(users)` | whether the stored fingerprints are those of `users`, which is exactly when `reconcile(users)` takes no lock and writes nothing: the read `reconcile` begins with, compared in the process; no lock, no write, nothing told. For a unit that only reads, which a service runs again as one that may write when the answer is no. No service calls it yet (Manure's slice S2-PM will) | `AccountSql.reconciled`: `SELECT * FROM ponygirls_account_users` |
| `AccountReads.live(users, owner, id, digest)` | whether the credential stored under the digest with this id and owner is live, for a caller that does not hold its kind: the session is read first, and the token only when no live session is stored so. `live(users, credential)` of L2 judges by the kind the credential says, with one read | `AccountSql.live`, as before |
| `AccountStore.sessions(directory, ownerKey)` | `sessions(directory)` for a boundary whose rows are kept under owner keys of its own: the directory, the users and the credentials have the service's ids, the rows and the exclusions the keys, `sessionEnded` the key; `retained` answers for a fingerprint row under the name's key or, without ASCII case, under the name itself | `SharedAccountSessions(c, ownerKey, …)`, as before |
| `AccountStore.installDeclared(declared)(users)` | `installDeclared(declared, users)` with the users it reconciles given by name, for a boundary that derives them by a mapping that can fail (owner keys): they are asked for once, after the directory's exclusion and the shared check against the imperative accounts, where the reconciliation judges them. A collision is `config` and they are not asked for; their failure ends the unit after both, and nothing is written | `ImperativeAccountSql.installDeclared` with its reconciliation by name, as before |
| `Derived.isEmpty` | whether no derivation was made: the first unit of an operation. A sign-in that holds none decides and writes nothing, so a service may leave what brings the store up to date to the units that hold one (Q304) | |
| `MemoryAccountRows.holdsNothing` | whether the in-memory rows are as they were made, for a store that says whether it is pristine | |

**Owner keys.** The library keeps a row under the owner it is given and maps nothing itself. A service whose user
ids are not ids the rows can hold (Manure's are byte-exact UTF-8, U+0000 and any length included) maps each id to an
owner key before it calls: the directory and the credentials it gives are under the keys, and it gives a credential
the store answers its public id back from the directory. That mapping is the service's and lives in the service
(Manure: `OwnerKeys` beside `StoreAuthTxn`), applied to whatever store it is given, so that a deployment's rows are
under the same keys on every store and a migration carries them as they are (a digest cannot be mapped back). The one
place where the library applies a service's mapping is the library's own sessions for the imperative core
(`sessions(directory, ownerKey)`, as `SharedAccountSessions` always has on PostgreSQL): their two reads of their
own, the owner of a presented session and a retained name, name the key and the name together, which a wrapper
outside the library could not ask.

**What did not become public.** No row-level call: `AccountRepository` and `ImperativeUserRepository` stay
`private[auth]`, and so do `Accounts` and the classes that compose them. `reconcile` is the library's own rule with
its exclusions and its effects, and removes a session only through the one removal that tells the service
(`sessionEnded`). `reconciled` and `live` read. `sessions(directory, ownerKey)` gives the object
`sessions(directory)` gives, over the same logic; a mapping that puts two users of a directory under one key is
refused `config` by every operation that is given them. `SharedAccountStorage.store` is the view the storage gives
its own units, on a connection the caller already holds.

## Export and import of the rows (a store's migration)

For a tool that carries a service's store from one backend to another, the library gives its rows and takes them,
whatever keeps them. Haystack's `migrate-store` is the first user (`haystack/server/README.md`); Manure, Blabber and
Chronicle build theirs on the same three pieces.

| Type | What it is |
|---|---|
| `AccountRecord` | One stored row, opaque outside the library: a fingerprint of the declared directory (a tombstone among them), a browser session with its end, a token with its scopes and whether configuration manages it (a revoked one among them), an imperative user with its password hash, sealed TOTP secret, last step and failure counters, a pending enrollment, or an indexing preference of one service's account under its stored key. A caller sees its `kind` (`AccountRecord.Kinds`) and its `fingerprint`, the SHA-256 of an unambiguous encoding of the row's values, by which two stores are counted and compared; neither belongs in a log |
| `AccountExport` | `records(after, limit)`: the rows in the caller's unit of work, kind after kind, in pieces. On PostgreSQL `AccountExportSql.on(connection, service)` (a building block: one statement for a piece, a range of the kind's primary key with a limit; `current(connection)` tells whether the three schemas are at this code's versions, and changes nothing); in memory `MemoryAccountStorage.exported(service)` (all rows as the last transaction left them, read at once); on ClickHouse `ClickHouseAccounts.exported(view, service)` (one range of keys for a piece) |
| The import | `MemoryAccountStorage.imported(records)`, `ClickHouseAccounts.imported(view, records)` and `MongoAccounts.imported(view, records)`, all `RepositoryAccountImport` over the row stores: every row through the call the store has for a new row, so what the rows keep unique stays unique (a session by digest and by id, a token by id and by digest) and what the tables check is checked; where a store's call would replace a row (a fingerprint, an enrollment of the same name, a preference) the row is looked up first. A row is stored as given: a revoked token revoked, a counter with its failures and their time. A refusal is `AccountImportRefused` (`Duplicate`, `Invalid`), and the caller's unit of work then keeps nothing of the piece |

What it does not do: decide whether the target is empty, order the pieces or record progress (the service's storage
does, in the unit that takes a piece); export at one state on PostgreSQL (the caller's transaction decides: a
migration reads at one snapshot); check on ClickHouse that the rows beside a session or a token (by id, under the
owner) agree with it (an import writes them from the row; an export reads the row). The shared tables take no import.

**The snapshot is exactly today's rows.** `AccountRecord` carries what `StoredUser`, `StoredSession`, `StoredToken`,
`StoredImperativeUser`, `StoredEnrollment` and a preference row hold now: a session's end, a token's scopes in
their order and `managed` among them, in the record's encoding too, so that two rows that differ in one of them are
two records with two fingerprints. On PostgreSQL the export reads a session and a token by the row store's own
reader (`PostgresAccounts.session`, `.token`), and `AccountExportSql.current` is false for tables of account schema 2
that lack one of the three columns (a database that an older binary initialised last: a current binary's start adds
them). On ClickHouse an export and an import are of layout 2. A change of the stored rows must extend
`AccountRecord`, its encoding, the corpus (`AccountTransferSupport`) and the contract (`AccountTransferContract`) in
the same slice: a column that is stored and not carried is lost by a migration, and no case fails for it by itself.
Nothing an earlier binary exported is kept anywhere: a record lives in the run that reads it. The content of a store
that a migration records in its target (counts and digests by kind) is of the record's encoding, so a target in the
middle of an import that an earlier binary began holds other digests for the same sessions and tokens and is
refused as another source's; on ClickHouse its account kinds are of layout 1 and refused before that.

The contract, `AccountTransferContract` (4 cases on each pair of stores; the fourth: sessions with an end long past,
far ahead and none, tokens with scopes in an order of their own, managed and not, revoked and not, stored by the
rows' own calls since no operation of the port writes them yet, are exported in pieces of two and imported; the
second store holds the rows given, value by value, and answers of them as the first does; a row that differs in an
end, a scope, the order of two scopes or `managed` alone is another record): a corpus written through `AccountStorage`
(declared users of whom one is removed again, sessions of which one is signed out, an issued and a revoked token,
imperative accounts active with a required second factor and failures on its counters up to the password lock,
disabled and pending, a pending invitation, preferences changed more than once) is exported in pieces of three and
imported into a store that holds nothing; then every answer of the port is the same on both: the directory, the
administrators, each session and token as a credential, the tokens listed, the accounts as an administrator lists
them while the counter locks one and a minute later, the invitation, a profile, a sign-in while the lock lasts, a
sign-in with the second factor (the sealed secret opens with the same key) and the same code again, the
preferences with their epochs, the directory installed again and a declared sign-in. An import refuses a second row
under a stored key of every kind and a row the tables refuse, and a refused piece leaves no row. The pairs: memory
to memory and PostgreSQL to memory here (`MemoryToMemoryAccountTransferSuite`,
`PostgresToMemoryAccountTransferSuite`, the second with the layout check); memory to ClickHouse, ClickHouse to
memory and ClickHouse to ClickHouse in `shared/service-auth-clickhouse`; PostgreSQL to ClickHouse needs both servers
in one run and is held by Haystack's suites of both stores, with the same corpus and answers. Memory-to-MongoDB and
PostgreSQL-to-MongoDB run in `shared/service-auth-mongodb`; MongoDB is an import target, not an export source. Every call of the
sign-in path that the corpus and the answers make is in `AccountTransferSupport.Ports`, the one place to change
when those signatures change. Its two calls that may need a password derivation (a declared sign-in, an operation
of the imperative core) are whole operations of a storage: `Ports` opens their units of work itself and runs them
through `PasswordDerivations`, so a derivation is made between two units and never inside one (owner decision
Q266), and it holds the corpus's test hasher, which no unit sees. Those units and the hasher's calls are told to the
guard (`UnitsOpen`): Haystack's suites of the migration run their cases under it (`DerivationsOutsideUnits`), on
memory, PostgreSQL and ClickHouse.

The in-memory storage's `exported`, `holdsNothing` and `imported` are units of work under the lock of its other units,
which is the monitor it was given (`MemoryMonitor`): `MemoryToMemoryAccountTransferSuite` holds two cases of its own
for that, each with a unit held open by latches while the three are asked from other threads, and a third of one
thread: an import asked inside an open transaction of the storage is refused there (`nested transaction`), and no
row of its piece is kept. Behind an open
transaction of the storage the export and the emptiness wait and are then of the rows as it left them, and an import
waits and is then one transaction after it (refused as a second row under the key that transaction stored); behind a
unit of a composition's lock that is none of the storage's all three wait. A member that took the object's own
monitor would answer beside the open unit: the cases of one thread do not show it.

## Session and token guarantees

- Browser sessions have independent random secrets and **no server-side expiry**: no
  operation gives a session an end. A session row that carries one (written by a
  migration or an operator, for a service that keeps such rows) is live only before
  it, by the store's clock.
  Logout deletes the current session; copied cookies then fail. Sessions survive
  service restart, but removal/disable/password replacement invalidates them.
- Browser-session secrets cannot be API bearer tokens and vice versa. Account
  management requires a current browser session, never an API bearer credential.
- Issued API secrets are random 256-bit values; only SHA-256 digests are stored.
  A secret is returned once, never included in token lists or receipts. In
  Haystack/Manure, removal or disable persistently revokes issued credentials;
  restart does not recreate them. Chronicle retains its existing disabled-owner
  bearer gate and explicit token-revocation lifecycle.
- Configuration-managed token metadata is visible, but only declarative changes
  may rotate/remove those credentials. Services enforce this, not just the UI.
- H/M issued tokens have the owner's existing API authority (`api`). Chronicle
  retains `Ingest`, `Read`, `Raw` and the `Raw`-requires-`Read` constraint.
- Haystack/Manure retain at most 100 active issued tokens and 100 recently revoked
  metadata records per owner. Chronicle retains its existing total active-token
  quota and bounded-list policy. Revoking an issued token rejects its secret.
- Persistent cookies use 400-day browser retention, refreshed on use. This is not
  a session timeout. Browsers may cap/evict cookies or users may clear them; the
  server cannot guarantee retention of client-side storage indefinitely.

## Request boundary (`ponygirls.auth.boundary`)

HTTP-neutral transport and configuration rules; nothing in the package imports an
HTTP library. Request-time rules throw `BoundaryRefused(Refusal)`; configuration
loaders return `Either[ConfigRefusal, A]`. An `OriginPolicy` from `deferred` checks a
configured origin only when a request check first needs it and then throws
`ConfigRefused`; one from `load` (or `checked`) has validated every origin. A service maps each refusal to its own
failure with an exhaustive match, so a refusal added here cannot fall through to a
generic 503. Refusals and failures never carry a presented secret.

| Mechanism | What the service passes |
|---|---|
| `CanonicalOrigin`, `RequestAuthority` | — (canonical `scheme://host[:port]` origins; the authority a `Host` names) |
| `OriginPolicy.load` or `deferred`, `secureCookie`, `validateTransport`, `csrf`, `accountTransport` | allowed host names, allowed origins, opted-in plain-HTTP origins, `cookieSecure` (build the policy once per configuration value) |
| `SessionCookie.serialize`, `select` | cookie name, `SecureAttribute` (`Last` or `BeforeMaxAge`), `CookieValue` (`Trimmed` or `Exact`) |
| `CredentialSelection.resolve` | `SessionCookies` (secure and plain names, value reading), `CredentialAccept` per route, `mutate` |
| `DeclaredUsers.load` | parsed users (`DeclaredUserConfig`), `DeclaredIdRules` (`Haystack`, `Manure`, `Blabber`), `DigestRead` (`Snapshot` or `PerCheck`), `DigestReader` (a bounded file source in production, an explicitly supplied memory source in simulations) |
| `ConfiguredTokens` | — (lookup by secret; liveness of a persisted grant by user id, token id and digest; listing with `source: "configured"` and scope `api`; `configures`: whether a secret is any configured token's, enabled owner or not) |
| `ConfiguredTokens.perCheck` | the users and a `DigestReader`, for a service that validates its users and reads their files at its own start-up. Construction reads no file; `authenticate` of a canonical secret and `live` read the enabled users' digest files, each once; `configures` of a canonical secret reads every declared user's; `authenticate` and `configures` of a non-canonical value, `listed` and `sameFor` read none |
| `ImperativeConfig.settings` | service name, parsed `accounts` settings, the declared directory, `KeyFilePolicy` (`LiteralStorePrefix` or `NormalizedPath`), credential reader |

`DigestReader` supplies token digests, password hashes and vault keys. Only token digest paths can be relative.
Haystack and Blabber read snapshots on startup and reload. Manure rechecks digests and password hashes on
access but acquires its vault at startup. `World.Real` reads bounded files; `World.Mock` requires synthetic
inputs. Selecting an in-memory data store does not select synthetic credentials.

`OriginPolicy` is the origin model of Haystack: host names admitted on any port,
an Origin of the request's own security class, a cookie write proven by an allowed
`Origin` or by `Sec-Fetch-Site: same-origin` without one, and the account plane on
the exact authority, where an opted-in plain-HTTP origin's GET may prove same origin
with `X-Account-Request: 1` instead. Services with another origin model keep it and
use the other mechanisms. Configuration parsing (key names, file layout) stays in the
service; the loaders take parsed values. Users today: Haystack; Manure uses `ConfiguredTokens.perCheck` with
`DigestReader.Bounded` and keeps its own Host, TLS and Origin rules, cookies and start-up validation.

## Account service and account plane

`DeclarativeAccountService[S]` (package `ponygirls.auth`, HTTP-neutral) serves the
declared users' accounts over an `AccountStorage`: credential resolution (configured
tokens first, then issued tokens; browser sessions), liveness, password login, the
operations of the five account endpoints, and the imperative and indexing dispatch.
`S` is the service's configuration snapshot (`AccountSnapshot`: declared users and
directory, imperative settings, configured tokens); every account decision reads it
once through the supplier the service passes, inside the transaction where the
decision has one, so a reload published meanwhile decides it. Refusals are
`AccountRefused(AccountRefusal)`; the service maps them. `SharedAccountStorage` is the
store over the shared tables in the service's `ConnectionTransactions`, with the
service's retained identities as `IdentityHistory`; owner keys are the user ids.

Its units of work that only read are the storage's `read`: the resolution of a credential
(`resolve`, `live`, `identify`, `standing`), the presented session of an account request,
`account`, `suspended` and the directory a reload announces. Everything else is a
`transaction`: it writes, or it is a request of the imperative or indexing dispatcher, of which
none is known to only read before it runs: it may exclude the other units of its owner or of the
directory and write, also when it answers a read, or be refused before either.
A failure of the store is raised as the storage raised it, whatever its class: the plane
answers it `503 unavailable` (with `Retry-After` where the service chose so), and a reload
whose installation failed publishes the failure, so that requests fail closed until a later
reload succeeds. An observed lifecycle is told of what a unit ended only when the unit is
known to have committed (its effect succeeded, or `afterCommit` says so): after an unknown
outcome nothing is told.

The master switch in the unit that writes (owner decision Q280). A request is routed under the
configuration current when the route read it, and decided under the one its unit of work reads.
A session whose imperative account the master switch (`accounts.enable`) suspended between the
route's check and that unit is refused there, and a refused request has written nothing:

| Operation, the switch published off when its deciding unit begins | Answer | Written |
|---|---|---|
| token issue (`issue`), token revocation (`revoke`) | `401 unauthorized`, no secret | nothing: the configuration is read in the transaction. Before Q280 it was read before it, the row (or the revocation) was committed under the earlier configuration, and the route, which renews the session under the current one, answered `401`: a token nobody was sent, listed and counted against the limit once the switch was on again |
| sign-in of an imperative account | `401 unauthorized`, no cookie | nothing: the core's unit declines, and the declared sign-in it hands the attempt to selects nobody |
| sign-up, recovery, redemption, every authenticated imperative operation | `404 not-found` | nothing (the core's `whenOn`; the contract holds a sign-up, a recovery and a change of e-mail) |
| an indexing request | `409 conflict` | nothing: the unit finds that the configuration is not the one the request was admitted under |
| sign-out (`logout`) | `200` and the cleared cookie | the session is deleted: the configuration is the one read before the unit, and the route does not renew a session it ended, so reply and rows agree. A sign-out sent after the switch went off is `401` and keeps the session |

The account read (`account`) reads the configuration before its unit too, and writes nothing.

The switch judged a second time (owner decision Q299). `issue` and `revoke` read the configuration as the first
statement of their unit, and a switch published off after that read was not seen by the unit: while it waited
for the owner's lock, or during its remaining statements. Both now judge the switch again when their write has
returned and before the unit ends (`DeclarativeAccountService.judgedAgain`): the session's owner, if the
directory the unit read has it as an imperative account, must still find the switch on in the configuration
published then. The judgement reads that configuration from memory, so an issue or a revocation that is admitted
sends the store no statement more; when the switch is off the unit is refused with the first judgement's refusal
(`401 unauthorized`, no secret) and nothing of it stays. What the unit holds for the owner at that point is its
store's: on PostgreSQL the owner's advisory lock, taken by the write and kept to the transaction's end, and the
refusal rolls the transaction back, the `INSERT` or `UPDATE` with it; in memory the storage's monitor, under
which one unit runs at a time, and the rows are restored; on ClickHouse a unit holds no lock and has written
into its own view only, so it ends without a block. The lock orders the unit with the other units of the owner;
the switch is published without it, so on every store the second judgement is of what is published at that
instant, no more.

What stays, recorded: a switch published off after the second judgement is not seen by the unit, so also one
published between the unit's commit and the route's renewal of the session (`AccountPlane.authed(renew = true)`,
which reads the configuration again and answers `401`). The row is then committed, or the revocation applied,
behind the refusal without the secret. The contract pins exactly that on the four stores.

Which other units could judge a second time (they write after a read of the switch), and whether they do:

| Unit | Reads the switch | Writes after it | Second judgement |
|---|---|---|---|
| `issue`, `revoke` | first statement of the unit | the token row | yes, when the write returned |
| the dispatcher's units (sign-in, sign-up, redemption, recovery, every authenticated imperative operation) | first statement of the unit | yes | none: the reply is the unit's own outcome and no route judges after it, so reply and rows agree (an operation that ran just before the switch) |
| an indexing request | when the core reads the directory, under the owners' locks and before the write (the admitted snapshot compared) | the preference | none after the write; the reply is the unit's own |
| declared sign-in | first statement of the unit | the session | does not apply: a declared user's standing does not depend on the switch |
| sign-out (`logout`), the end of a replaced session | before the unit; in the unit | the session deleted | none; the reply is the unit's own |
| account read | before the unit | nothing | does not apply |

`AccountReplies.write` (package `ponygirls.auth.http4s`) writes a dispatcher reply after its transaction committed, for a
service that keeps its own account boundary: status and body through the service's responder, `Retry-After`, the
security events, then the cookie effect; what ends with a replaced session is built only for a new session. Users today:
`AccountPlane` (its dispatcher replies), Manure and Chronicle. The events are written one by one, and a cancellation
can fall between two of them; Chronicle runs the writer uncancelable, so a reply's events are written all or
none. `AccountReplies.unavailableRetryAfter` gives a `503` raised outside the dispatcher the protocol's `Retry-After`
(`ImperativeAccountApi.UnavailableRetryAfterSeconds`) unless it has one. Users today: `AccountPlane` (where the service
chose `retryAfterOn503`) and Chronicle.

`AccountPlane[S]` (package `ponygirls.auth.http4s`) serves every request under
`/api/account/`: the five endpoints, the imperative paths (404 with the master switch
off) and the indexing paths, behind one boundary (exactly one `Host`, at most one
`Sec-Fetch-Site`, no query, `OriginPolicy.accountTransport`, bounded JSON bodies) and
with one reply writer (status, body, `Retry-After`, `Set-Cookie`, then the reply's
security events). `AccountPlaneSettings` carries the service's choices: its
transport configuration supplier and origin policy, cookie names and attribute order,
JSON responses, failure codes and statuses, the audit sink, what ends with a session,
the client address, its admission and labelling of authenticated requests, the body
timeout and `Retry-After` on every `503` of the plane. Every password sign-in
(`POST /login`, imperative accounts on or off) passes the boundary, then the per-client
sign-in window (a full one is `429` with `Retry-After`, before the body is read), then
its body is read, then its password is verified in the credential gate (a full one is
`503` with `Retry-After`); the plane writes both refusals itself ("Sign-in window").
The plane normalises a failure code the protocol does not know to `unavailable` before
deriving body and status, and every final response carries exactly one
`Cache-Control: no-store`. Issued and configured tokens carry `AccountScopes.Api`, the
only scope the shared tables represent; the account read offers exactly it.
Users today: Haystack.

Three more choices of the service, without defaults:

- `BearerSecretPasswords`. `Accepted`: a password equal to a bearer secret signs in.
  `Refused`: a password that is the secret of any configured token (whatever its owner's
  state, whether or not its digest is shared: `ConfiguredTokens.configures`) or of a live
  issued token is verified as a wrong password is, on the same path and with the same
  failure (declared logins and every verification of the imperative core). A sign-in is
  decided without the presented cookie: a wrong or refused one reads and locks no earlier
  session; once a sign-in succeeded, the earlier session, if still live, ends in a
  transaction of its own. Offered as a new password (sign-up, redemption, recovery,
  password change), a bearer secret is `weak-password` (`400`) once the operation's checks
  that do not depend on the password passed (a taken name stays `username-unavailable`),
  and the operation's transaction rolls back: nothing kept, no session replaced, nobody
  signed in.
- `DeclaredInstallation`. `Reconciled`: the shared check against imperative accounts and
  the reconciliation. `Own`: the service's installation, for example
  `SharedAccountStorage.checked(check)`, which runs the service's own rule on its declared
  ids on the installing connection, under the directory lock, after the shared check and
  before the reconciliation, so that a refused installation writes nothing. Each storage has
  its `checked`, with the handle of its unit: a connection (`SharedAccountStorage`), the
  unit's view (`ClickHouseAccountStorage`), none in memory (`MemoryAccountStorage`, whose
  rule keeps its own rows under the composition's lock).
- `AccountLifecycle`. `Unobserved`: nothing is told and nothing read for it.
  `Observed(credentialEnded, accountChanged, log)`: `credentialEnded(id)` for the session
  (`session-<uuid>`) a sign-out deleted or a sign-in, sign-up, redemption or recovery
  replaced, and for a revoked issued token (`issued-<uuid>`): the id the committing
  operation itself deleted or replaced. `accountChanged(id)` for an account whose rights
  ended or changed: its sessions or tokens revoked in bulk (told through the account, not
  one by one), disabled or enabled, activated (sign-up, redemption, approval), its
  password or administrator role changed, its declared entry, administrator flag or
  configured tokens changed or removed by a reload (a removed or rotated configured
  token is told as its owner's change: the consumer re-checks that account's
  credentials), its imperative accounts suspended or restored by the master switch.
  Delivery: once the commit succeeded, never after a rollback, in a region that cannot
  be cancelled, and also when releasing the connection afterwards fails (the storage's
  `afterCommit`; `ConnectionTransactions.jdbc(database)` recognises `JdbcDatabase`'s close
  failure). Each callback on its own: one that fails is reported to `log` (one line, kind
  and id, no secret) and changes neither the operation's result nor later
  notifications. **The callbacks run on the operation's fiber, after its commit: they must
  be quick and must not block.** No queue. A reload (`reloaded(next, publish)`) installs,
  then `publish`es its result, then tells; a failing notification does not fail it.

`ImperativeAccounts.administrator` and `ImperativeAccountSql.administrator(c, settings,
declared, userId)` read an account's effective administrator flag (the rule of the
authenticated operations) in the caller's transaction.

## A service's own routes (`ServiceCallers`)

`DeclarativeAccountService.identify(select)` resolves a credential as `resolve` does and
returns an `Identified`: the `Captured` credential, the display name of its directory
entry and `administrator`, the account's effective flag on a browser session and never
true for a bearer token. The whole decision — the transport rule and the credential
selection, the precedence of configured tokens over issued ones, the lookup — is taken
under one configuration: for a configured token the current one, without waiting; for a
lookup, the one read inside its transaction's callback, so that a reload published while
the check waited for a connection decides all of it. `standing(captured)` reads it again (empty once the credential no longer
authenticates the same authority); a live socket asks it.

`ServiceCallers[S, C]` (package `ponygirls.auth.http4s`) takes the callers of a service's
own routes. `ServiceCallerSettings` carries the transport values, `RequestAmbiguity`
(`FirstHostClassCookie`: the first `Host` decides and only the cookie of the request's
security class makes a bearer ambiguous; `OneHostAnyCookie`: exactly one `Host`, and a
bearer beside a session cookie of either name, however often it occurs, is
`AmbiguousCredentials`) and `CallerReads[C]`
(`CredentialOnly`: `Captured`, exactly the reads of `resolve`; `WithAdministrator`:
`Identified`, one more read for an imperative account's flag). Per route the service
passes a `CallerRoute`: `CredentialAccept` (`BearerOrCookie`, or `BearerOnly`, which
refuses a session cookie before any lookup), `RouteCredential` (`Bearer`,
`BrowserSession`, `Either`: the other kind is refused after authentication), `mutate` (a
session cookie needs the same-origin proof of a write) and `ActorRule` (`Required`: a
browser-session request carries exactly one `X-Account-Actor` naming the session owner).
`admit` runs before the body, in this order: the ambiguity rule, transport and the one
credential, its authority, the kind the route serves, the actor. `recheck` runs after the
body and after every wait: the request still presents the admitted credential and it
still authenticates the same authority, with what `reads` names read again. `renewed`
renews a browser session's cookie on the response. Refusals: `BoundaryRefused`,
`AccountRefused`, and `CallerRefused` (`CredentialKindNotServed`, `ActorRequired`,
`ActorMismatch`), each mapped by the service. Users today: Haystack
(`FirstHostClassCookie`, `CredentialOnly`, either credential, no actor; `/mcp`
`BearerOnly`) and the shared suites' test consumer (`ServiceCallersContract`), which is
wired the way Blabber's accounts unit will be.

## What a new service passes (Blabber)

Blabber's accounts unit uses the module without code of its own for these mechanisms. Its
choices, by its contract (`blabber/models/current.baboon`) and design (§4):

```scala
val published = new PublishedAuth(auth)  // what every decision and every caller is judged against
// Everything Blabber keeps, behind one composition (blabber.storage.BlabberStorage); here its PostgreSQL side.
val storage: BlabberStorage = PostgresBlabberStorage(database, projection, space, indexingPolicy, new Standing(() => published.current))
val service = new DeclarativeAccountService[BlabberAuth](storage.accounts, () => published.current, runtime, IndexingService.Blabber,
  indexingPolicy, BearerSecretPasswords.Refused, new DeclaredIds(log).installation(storage.declared),
  AccountLifecycle.Observed(credentialEnded = hub.endSession, accountChanged = hub.accountChanged, log = line => log(line)))  // ids, not secrets
val reload = service.reloaded(load, result => IO(published.publish(result)))  // published first, told afterwards
val plane = new AccountPlane[BlabberAuth](service, AccountPlaneSettings(/* its responses, codes, statuses, audit */
  endSession = _ => IO.unit,  // keyed by the session secret; Blabber's hub is told by credential id above
  /* ... */))
val callers = new ServiceCallers[BlabberAuth, Identified](service, ServiceCallerSettings(_.originPolicy,
  SessionCookies("__Host-blabber", "blabber-dev", CookieValue.Trimmed), SecureAttribute.Last,
  RequestAmbiguity.OneHostAnyCookie, CallerReads.WithAdministrator))
val attach = CallerRoute(CredentialAccept.BearerOrCookie, RouteCredential.Bearer, mutate = true, ActorRule.Required)
val say = CallerRoute(CredentialAccept.BearerOrCookie, RouteCredential.BrowserSession, mutate = true, ActorRule.Required)
val history = CallerRoute(CredentialAccept.BearerOrCookie, RouteCredential.Either, mutate = true, ActorRule.Required)
val whoami = CallerRoute(CredentialAccept.BearerOrCookie, RouteCredential.Either, mutate = false, ActorRule.NotRequired)
```

Declared users load with `DeclaredIdRules.Blabber`. `CallerRefused(ActorMismatch)` is its
`conflict` with reason `actor-mismatch`, `ActorRequired` its `invalid`,
`CredentialKindNotServed` its `forbidden`. Its reload loop publishes a failed reload as
Haystack's does (the supplier then throws the failure, and every decision fails closed);
`reloaded` publishes through the function it is given, before it tells.

What Blabber composes with the accounts is its storage's (`blabber.storage.BlabberStorage`), on each store by this
module's member for that store:

- **`storage.accounts`**, with the identities chat data retains behind `history`: on PostgreSQL a
  `SharedAccountStorage` whose history reads the chat tables on the account transaction's connection; in memory a
  `MemoryAccountStorage` under the lock of the composition (`MemoryMonitor`), whose history reads the chat state
  directly, the account unit holding that lock.
- **`storage.declared(check)`**, the installation with Blabber's rule on declared ids (`DeclaredIds.check`, which asks
  the record of the installing unit and names no store): `SharedAccountStorage.checked` with the table `declared_ids`
  on the installing connection; `MemoryAccountStorage.checked` with a map of the composition that is replaced when
  the installing unit ends.
- **A chat unit's judgement of its caller** (`blabber.auth.Standing`, the decision of `identify` over `AccountReads`
  of the unit that asks): the reads of `SharedAccountStorage.reads(connection)` on the chat transaction's connection;
  in memory `MemoryAccountStorage.held`, read by the chat unit that holds the composition's lock. On ClickHouse the
  same three are `ClickHouseAccountStorage`'s `history` over the unit's view, its `checked`, and
  `ClickHouseAccounts.reading(view, clock)`.

**Sign-in window** (fix 1). One window of password sign-in attempts per client: 10 a
minute (`RequestsPerAddress`, `RequestWindow`; the count is a constructor parameter of
`AttemptLimiter`). The window is a bracket around one attempt,
`AttemptLimiter.signIn(address)(attempt)(established)`: with the window full it answers
the wait and the attempt does not run; otherwise the attempt runs with an admission, a
`LoginAttempt`, and its slot is given back when, and only when, the attempt completed and
`established` holds for its result. A failure or a cancellation keeps the slot, also
after the session was committed; so does every outcome that is not a session (a wrong
password, a malformed request, a second factor or an approval still needed, a full
credential gate). Taking the slot when the attempt starts means concurrent attempts
cannot all pass. Its refusal reads no account. Only the limiter makes a `LoginAttempt`
(its constructor is private to `AttemptLimiter`), the admission cannot give a slot back,
and every service-level sign-in entry takes one and uses it first, once
(`DeclarativeAccountService.login`, `ImperativeAccountApi.login`, which `imperativeLogin`
calls; the fallback from the imperative to the declared path is the same use): a second
use is a violated invariant, raised before anything is verified. The account core's
`login` and the store's `loginReplacing` beneath them take none, and verify nothing:
they use the derivations made before their unit of work (`PasswordDerivations`,
which takes no admission either: no route runs it outside a service-level entry).
The account plane puts the bracket at the route's entry, after the boundary and before
the body, in both modes, around the body read, the gate, the verification, the
replacement of the previous session and the response; it writes `429` with
`Retry-After` itself (whole seconds, rounded up, at least 1), and a session is
established when the dispatcher's reply sets one or the declared sign-in returned one.
`ImperativeAccountApi.admitLogin` is the bracket around `ImperativeAccountApi.login`
alone, settled by the dispatcher's reply, for a service that consults the window where
its sign-in has read the body (Chronicle and Manure until their own adoption), answering
the dispatcher's `429`. `LoginAttempt.use()` is public, so that a service's own verifying
function can consume an admission; it can only make a later verification fail, while
making an admission and giving a slot back stay private to the limiter. The plane marks
its `429` of the window with the response attribute `AccountPlane.WindowRefusal`, so that
a service's own layers (a request log) look no caller up for it. A client is its `ClientBucket`:
an IPv4 address (an IPv4-mapped IPv6 address too) is its own bucket, an IPv6 address
counts by its /64, and every address that is not an IP literal is one bucket; every
per-address window of the limiter uses it, the audit events keep the full address. With
imperative accounts off, the declared login runs in the same `CredentialGate` as the
dispatcher's password work (a full gate is `503` with `Retry-After`
`ImperativeAccountApi.UnavailableRetryAfterSeconds`).

**The gate of signed-in callers** (owner decision Q280). A caller with a session causes password derivations too:

| Operation | Derivations |
|---|---|
| password change (`POST /profile/password`) | the proof of the current password, then the hash of the new one |
| replacement of the second factor's secret (`POST /profile/totp`) | the proof of the current password |
| administrator flag (`POST /admin/users/{username}/admin`), reset (`POST /admin/users/{username}/reset`), indexing override (`POST /admin/indexing`) | a fresh proof of the acting administrator's password |

No other authenticated endpoint derives. Until Q266 such a derivation was made inside the caller's unit of work, so one
account's requests derived one after another under its owner's lock; since Q266 it is made between two units, where no
lock orders it, and N requests of one session derived at once, about 140 ms of a core each, bounded by nothing but the
service's general request limit (the row's failure counter stops none of them: it is counted in the deciding units,
after the derivations). `CredentialGate` therefore has a second bound, `signedIn`, and the dispatcher makes every
derivation of an authenticated endpoint inside it (`ImperativeAccountApi.signedInUnit`,
`PasswordDerivations.derivingWithin`):

- **Its own places.** 2 derivations at once and 16 waiting (`SignedInConcurrency`, `SignedInQueueLength`), the numbers
  of the gate of callers without a session, for a unit that is the same, one derivation. The two bounds share nothing:
  with the sign-in gate full, a signed-in caller's proof is derived and answered at once, and with this gate full a
  sign-in is. Together they let the account requests of a process make four derivations at once. The indexing
  override, which before ran in the sign-in gate as a whole, is a signed-in caller's operation and derives here.
- **What is inside.** One derivation, nothing else. The unit that asked for it has ended (`DerivationRequired` rolled
  it back) and the next begins after the place was given back. So while a request holds a place, or waits for one, it
  has no unit of work open, no connection and no lock of the store; and while a unit waits for the store (a
  connection, a lock) its request holds no place: a slow store cannot keep the derivations of other callers out. The
  sign-in gate differs (the first item under "Recorded, not built"). A password change takes a place twice, once for
  each derivation, with a unit of work between them.
- **A full gate.** A derivation waits its turn, in the order it came, while the queue has room; with nothing but
  derivations inside, the last of a full queue waits for eight derivations before its own. One beyond the queue is not
  made: the operation fails `unavailable`, the plane answers `503` with `Retry-After`
  (`ImperativeAccountApi.UnavailableRetryAfterSeconds`), the reply these endpoints already give when an operation used
  up its derivations or the store failed, and nothing of it is written: every unit so far ended for want of a
  derivation and was rolled back, and a declared administrator's slot of the proof window is given back. A waiting
  request has no deadline of its own and leaves the queue when it is cancelled.
- **Given back on every path.** When the derivation returned, when it threw, and when its request was cancelled: at
  once if it waited, and when the derivation that was being made ended if it derived (a derivation is not
  interrupted, so the place is taken exactly as long as the core is).
- **One gate object.** A service constructs `CredentialGate.resource` once and passes it to `ImperativeAccountApi`
  (`ImperativeRuntime.resource` does both for Haystack and Blabber; Manure's and Chronicle's wiring construct it where
  they did): the second bound comes with it, on the path the first one took, and no service wires it.

**A share for each account** (owner decision Q299). The bound above is the process's, and one account that kept
sending an operation it is entitled to (a second factor replaced with the right password counts no failure) could
take its two places and its queue and have every other caller's proof answered `503`; nothing per caller bounds
these routes otherwise (the dispatcher's paths do not pass `settings.admitted`). Within the gate of signed-in
callers each account therefore has a share: **one derivation at a time and one waiting**
(`SignedInWaitingPerAccount`); a further request of that account is answered the same `503` at once. One account's
derivations run one after another again, as they did inside its unit of work before Q266.

- **The account** is the owner's id of the session that asks (`AccountCredential.userId`: a declared user's id or an
  imperative account's name, the id every credential of that owner carries), so the caller who derives. An
  administrator's flag, reset or indexing override on another account takes the administrator's share and none of
  that account's.
- **Order** (`CredentialGate.signedIn(account)`): the share is entered first, so a request it refuses takes no
  place of the bound and is not counted; then the request is counted among the bound's eighteen, or refused; then
  it waits for its account's turn, holding none of the two places; then for a place, in the order it came to ask.
  An account thus has at most one place and, counted among the waiting, one request more, whatever it sends, and
  the bound's arithmetic is as before for everybody else.
- **Per derivation.** The share is taken for one derivation and given back with the place, when the derivation
  returned, threw or, cancelled, came to its end; a request that leaves while it waits for its turn or for a place
  gives back what it had, and one the bound refuses leaves its share. Neither is held across a unit of work: the
  unit that decides runs with the share free, and another request of the account can derive meanwhile. A password
  change takes the share twice, for its proof and for its hash, and keeps it across neither; its two steps cannot
  meet, the second being asked for when the first has ended, but another request of the account can stand between
  them, and a change whose hash then finds the share full is `503` with nothing written. No layer repeats a unit
  that the store failed (`conflict-with-writer` is answered `503`); a request sent again asks for the share anew.
- **State.** An account has an entry exactly while it has a request in the gate (at most two); the entry leaves
  with the last of them, so the state is bounded by the requests in flight and not by the accounts ever seen.

The share bounds an account, not accounts in aggregate: nine accounts acting together, each with its one derivation
and its one waiter, can still fill the process's bound of 2 places and 16 waiters on these routes (where sign-up
activates an account at once, nine fit inside the sign-up windows), and other callers' proofs are then `503` as
before.

Recorded, not built (fix 1):

- The credential gate is held across the whole sign-in: its two transactions, their
  waits for a database connection included, and the derivation between them, in both
  modes. Per transaction that wait is bounded by the request admission's queue
  (`queueTimeoutMs`; beyond `maxConnections + maxQueued` waiting or running the
  admission refuses at once) and then by the pool's acquisition budget
  (`connectTimeoutMs`, rounded up to whole seconds); the transaction's statements by
  `statementTimeoutMs`, `lockTimeoutMs` and `socketTimeoutMs`
  (`ponygirls.runtime.JdbcLimits`, `Admission`, `JdbcTransactionEngine`). The Nix
  modules' defaults (`nix/lib/jdbc-limits-options.nix`) are 5000, 5000, 30000, 5000 and
  40000 ms. So with a slow database or an exhausted pool, sign-ins hold the gate's two
  places for up to about ten seconds before their transaction starts, the next sixteen
  wait, and the rest answer `503`.
- A window is identified by its start instant, so a slot is given back to another window
  of the same client if, and only if, the clock returns to exactly that instant after
  the first window was purged; the effect is one more attempt for that client.
- The sign-in window's table holds 16,384 client buckets; when it is full, a new client
  is refused for up to a minute. Filling it takes that many distinct IPv4 addresses or
  IPv6 /64 networks within a minute; saturating the gate takes far fewer.

## Account HTTP protocol v1

The account plane is an intentional addition to each service's domain API.
Prefix: `/api/account/v1`. Requests reject query parameters, duplicate JSON keys,
unknown fields, invalid UTF-8 and oversized/deep bodies. `AccountJson.parseUtf8`
provides the shared 16-KiB, depth-eight boundary. Use exact validated service Host
and Origin, cookie-only account authority, HttpOnly host-only SameSite=Strict
cookies (Secure for HTTPS), no-store responses and sanitized failure codes.
Revalidate authority after asynchronous input and before effects/delivery.

| Method/path | Input | Output |
|---|---|---|
| POST `/login` | `{login,password}` | `{user}` plus session cookie |
| POST `/logout` | `{}` | `{ok:true}` and cleared cookie |
| GET prefix | none | `{user,tokens,scopes}` |
| POST `/tokens` | `{name,scopes:[...]}` | `{token,secret}` once |
| POST `/tokens/{id}/revoke` | `{}` | `{ok:true}` |

User metadata: `{id,login,displayName,actor}`. `actor` is a public, opaque owner
binding, not a credential. Every account mutation except login must send exactly
one `X-Account-Actor` header from the preflight account response. Services compare
it to the current session owner inside the mutation transaction; a different
owner returns HTTP 409 without effects. This closes the cross-tab cookie-switch
race between preflight and POST. Token metadata:
`{id,name,source:"configured"|"issued",createdAt:string|null,revoked,scopes}`.
Failures: `{error:{code,message}}`; no submitted secrets or raw exceptions.
Clients may send `X-Account-Scopes: all` (the shared browser client always does):
a service with account scopes that its typed API does not carry names them in the
offered `scopes` and in token metadata only for such a request (Chronicle:
`OperateJobs`, see `chronicle/CONTRACT.md`); a service without them ignores the
header (Haystack and Manure keep offering `["api"]`).
Configured-token revocation returns forbidden; a different owner's token is not
found. Account login accepts login/password, not legacy bearer-token exchanges.

A failed/unknown mint acknowledgement is **not safe to retry automatically**:
reconcile the token list, revoke a newly created token whose secret was lost,
then explicitly issue a replacement. The common browser UI preserves this
uncertainty and never stores secrets in browser storage.

### Imperative accounts (additions to v1)

Accounts created at runtime (self-signup, admin enrollment) add the endpoints
below under the same prefix and rules; the five endpoints above keep their exact
shapes. `ImperativeAccountApi.handle` dispatches every new path and
`ImperativeAccountApi.login` decides `POST /login` while the master switch is
on; the service keeps its boundary, cookie serialization, logging and
transactions. Availability: **M** = `accounts.enable` (master switch), **S** = M
and `signup.enable`, **E** = M and `enrollment.enable`. With the master switch
off every new path answers `404 not-found` and `/login` is unchanged.

Unauthenticated (they ignore `X-Account-Actor`):

| Method/path | Exists | Input | Output | Failures |
|---|---|---|---|---|
| GET `/policy` | M | none | `{signup,approval,enrollment,reset,issuer,username:{pattern},password:{minLength,maxLength},totp:{algorithm,digits,period,secretBytes}}` | — |
| POST `/signup` | S | `{username,email,password,totpSecret,totpCode,requireTotp}` | approval: `202 {status:"pending"}`, cookie untouched; otherwise `{status:"active",user}` plus session cookie | 400 `invalid`/`weak-password`/`totp-mismatch`; 409 `username-unavailable`; 403 `forbidden` (user cap); 429; 503 |
| POST `/enrollments/inspect` | M | `{code}` | `{username,kind:"invite"\|"reset",expiresAt}` | 404 (unknown, expired, revoked, or an invitation while E is off); 429 |
| POST `/enrollments/redeem` | M | `{code,password,totpSecret,totpCode,requireTotp}`, plus `email` exactly for an invitation | `{user}` plus session cookie | 404; 400 as signup; 409 `username-unavailable`; 429; 503 |
| POST `/recover` | M | `{username,totp,password}` | `{user}` plus session cookie; other sessions deleted, tokens kept | 401 `unauthorized` (unknown, pending, disabled, declarative, wrong code, or recovery locked); 400 `weak-password`; 429 (the client's window); 503 |
| POST `/login` | always | `{login,password}`; also `{login,password,totp}` when M | `{user}` plus session cookie | as before, plus 401 `totp-required`, 403 `pending-approval`, 429 (the client's window; the code counter at the second step) |

Authenticated (browser session; every POST needs exactly one `X-Account-Actor`
naming the session owner: missing or malformed `400 invalid`, another owner
`409 conflict`):

| Method/path | Exists | Input | Output | Who |
|---|---|---|---|---|
| GET `/profile` | M | none | `{user,source,admin,email,totp:{required,state:"ok"\|"unavailable"\|"none"},manage:{email,password,totp,users,enrollment,reset}}` | any; declarative: `email:null`, `state:"none"`, `manage.email/password/totp:false` |
| POST `/profile/email` | M | `{email}` | `{ok:true}` | imperative self |
| POST `/profile/password` | M | `{currentPassword,newPassword}` | `{ok:true}` plus a replacement session cookie; other sessions deleted | imperative self |
| POST `/profile/totp` | M | `{currentPassword,totpSecret,totpCode}`, plus `currentTotp` exactly while TOTP is required | `{ok:true}` | imperative self |
| POST `/profile/totp-required` | M | `{required,totp}` | `{ok:true}`; enabling deletes the other sessions | imperative self |
| GET `/admin/users` | M | none | `{users:[{id,login,displayName,type,source,status,admin,email,createdAt,createdVia,createdBy,approvedBy,totpRequired,totpState,locked,pendingEnrollment}]}` | admin |
| POST `/admin/users/{id}/approve` | M | `{}` | `{ok:true}` | admin; pending target; 409 if the name is now claimed |
| POST `/admin/users/{id}/reject` | M | `{}` | `{ok:true}`; the application is deleted | admin; pending target |
| POST `/admin/users/{id}/enabled` | M | `{enabled}` | `{ok:true}` | admin; imperative target other than self |
| POST `/admin/users/{id}/admin` | M | `{admin,currentPassword}` | `{ok:true}` | admin; imperative target other than self; fresh proof |
| POST `/admin/users/{id}/reset` | M | `{currentPassword}` | `{enrollment,code}` | admin; active imperative target other than self; fresh proof |
| GET `/admin/enrollments` | M | none | `{enrollments:[{id,username,kind,createdBy,createdAt,expiresAt}]}` (invitations only while E) | admin |
| POST `/admin/enrollments` | E | `{username}` | `{enrollment,code}`; replaces a pending invitation for the name | admin |
| POST `/admin/enrollments/{id}/revoke` | M | `{}` | `{ok:true}` | admin |

Non-admins get `403 forbidden`, a declarative session on self-service `403
forbidden`, a wrong `currentPassword` or code on these endpoints `403
proof-rejected` (not 401: the session is alive). Path ids are imperative
usernames (`/admin/users/{username}/…`) or `enrollment-<lower-case uuid>`
(`/admin/enrollments/{enrollment}/revoke`); any other segment is `404` before
anything is read or logged. New error codes: `totp-required` (401),
`pending-approval` (403), `proof-rejected` (403), `weak-password` (400),
`totp-mismatch` (400), `username-unavailable` (409). Every 429 and 503 carries
`Retry-After` (seconds). Codes and secrets are returned once and never logged.

Enumeration posture: login answers an unknown, disabled or wrong-password
account with the same `401` after one password verification; a pending
applicant learns `pending-approval` only with the correct password. Recovery
treats pending like unknown. Sign-up's `409 username-unavailable` still tells
that a name is taken where sign-up is on, and an unlocked wrong password still
costs a write of its counter that an unknown name does not.

The lock's answer. While an account's password lock holds (10 failures, then a
minute doubling to 15 minutes from the last failure) and while the store accepts
the write, a sign-in for it has exactly two kinds of answer: what an unlocked
sign-in gives after all its proofs (a session; `pending-approval` for a pending
account), for the right password together with an accepted authenticator code;
or the reply of an unknown name, equal in status, headers and body (`401
unauthorized`, no `Retry-After`). The row is read under its owner's lock, as
every sign-in's. A sign-in without a code makes one derivation (the dummy hash)
and writes nothing, as for an unknown name; one with a code makes exactly one
derivation and exactly one write of the account's row, whatever the factors, the
code counter or the vault, the row written unchanged where nothing is recorded.
Each of them is two units of work: the derivation is made between them, and the
first writes nothing whatever the factors:

| The request | Derivation | Written | Answer |
|---|---|---|---|
| no `totp` | dummy hash | nothing | unknown name's |
| `totp`; the code counter locked, or the secret cannot be opened | dummy hash | the row, unchanged | unknown name's |
| `totp`; right password, accepted code | the account's hash | the password counter cleared and the step | session, or `pending-approval`; `totpRequired` is not consulted |
| `totp`; right password, wrong code | the account's hash | one failure on the sign-in code counter (`account.locked` when it starts that lock) | unknown name's |
| `totp`; wrong password, valid code | the account's hash | the same one failure; the step is not spent | unknown name's |
| `totp`; wrong password, wrong code | the account's hash | the row, unchanged | unknown name's |

The cost does not depend on a lock that starts or ends between the two units.
The derivation is chosen by the row the first unit finds, and the second unit
decides on the row it finds, with that one derivation ("Password derivations
outside units of work"). Where it has to discard a result, the check the attempt
made stands for it: an attempt verified against the account's hash before the
password lock or the code counter's lock started makes no check of the dummy
hash. Where it would judge the factors and the attempt was verified against the
dummy hash (the password lock, or the code counter's, ended in between), the
attempt is refused as it was verified: the unknown name's answer, neither factor
judged, nothing counted, no step spent, the row written unchanged if a code was
sent and not at all otherwise. So of two attempts verified together around the
fifth failure on the code counter, or around the tenth wrong password, the one
decided second costs what the first cost whether or not its password was right,
and an attempt across a lock's end costs what it costs inside the lock.

Nor does the cost depend on whether the service still refuses the password as a
bearer secret (`BearerSecretPasswords.Refused`). The secret of a live token,
sent as a password, is verified as a refused one, a random secret in its place.
When the token is revoked before the deciding unit, that unit finds a password
that is refused no longer, and the check that was made is not one of it. Where
the unit would judge the attempt (the code counter free and the secret open
during the password lock; an unlocked account; a declared login that selects a
user) the attempt is refused as it was verified, as above: no second derivation,
no factor judged, nothing counted, no step spent, the row written unchanged if a
code was sent. So such an attempt costs where it would be judged what it costs
where its result is discarded: one derivation, two units of work and the same
writes of the row.

Why exactly one right factor counts: otherwise a holder of the authenticator
alone could guess passwords during the lock at the client's window, uncounted
(and a holder of the password guess codes); counted, neither single factor gets
more than the code counter allows (5 failures, then 15 minutes doubling to 24
hours), which is stricter than the password lock. Both wrong count nothing, so a
stranger cannot lock the code counter and with it this way in. The code
counter's lock and an unopenable secret are hidden during a password lock, since
either would tell a guesser that the password was right. A code-carrying
attempt costs one derivation and one write of the account's row whatever the
factors; the failure that starts or renews the code lock also has its
`account.locked` audit record written before the reply, as every lock's start
does (`AccountReplies.write`), so a slow or failing audit sink shows on that one
reply, which during a password lock only an attempt with exactly one right factor
can cause.

A failing write: a count is never dropped to keep an answer equal. When the
row's write fails, the attempt answers the service's ordinary `unavailable`
(`503` with `Retry-After`), alike for every code-carrying attempt during the lock
whatever its factors, and nothing of it remains (no count, no spent step, no
cleared lock, no session). Under such a fault a locked account differs from an
unknown name, whose attempt writes nothing, as an unlocked account's wrong
password already does.

Recorded property of the second factor during a lock: a caller who holds a valid
code and not the password moves the sign-in code counter (five such attempts
start the code lock), also on a pending account; and a person's own mistyped
passwords with valid codes during a lock add to that counter, which a successful
sign-in does not clear. The owner accepted this (Q249: a wrong password with a
valid code counts on the code counter).

Recovery while its own lock holds (5 wrong codes, then 15 minutes doubling to 24
hours) answers as for an unknown name: the dummy code check, `401 unauthorized`,
no `Retry-After`, nothing written. Anonymous recovery cannot end its own lock;
what ends it is time, an administrator's reset (redeeming it clears the
counters), or the signed-in replacement of the authenticator
(`ImperativeAccounts.replaceTotp`, `POST /profile/totp`), which clears the code
and recovery counters. Unlocked sign-in is unchanged: the tenth failure answers
as the first, `totp-required`, a wrong code's `unauthorized`, and the code
counter's `429 rate-limited` with `Retry-After` at the second step (the caller
has proved the password there). A signed-in caller's password and code proofs
keep `429 rate-limited` with `Retry-After` during their locks. Configured
accounts have no lock and no second factor at sign-in. The `account.locked` event
and the administrator's `locked` flag are unchanged.

Limits of the lock's answer: password correctness changes neither the number of
derivations nor the number of writes of a locked attempt, and a lock that starts
or ends between an attempt's two units of work changes neither its derivations
nor its units, nor does a token that is revoked between them when its secret was
sent as the password; what remains is that an account's existence and its lock
can show in the cost of a write when a code is sent (an unknown name writes
nothing), as for an unlocked account, and that the reply which starts or renews
the code lock waits for its audit record. An attempt that was verified in a lock
and decided after the lock ended is refused although the lock has ended, the
right password and code included, and so is an attempt whose password ceased or
came to be a refused bearer secret between its two units; the next attempt is
judged. A locked attempt that carries a
code makes the server write a row, bounded by the per-client window and the
credential gate; before this change an attempt during a lock wrote nothing. A
person without the authenticator waits out the lock or asks an administrator for
a reset, and so does every user of a client that cannot send a code: the
Haystack and Chronicle command-line clients and Chronicle's legacy
`POST /api/login`. During a password lock a locked code counter or an
unopenable secret is answered as a wrong password.

Limits, all in memory (`AttemptLimiter`, `CredentialGate`): 10 password sign-in
attempts per minute per client, with the master switch on or off, of which an
attempt that ends signed in gives its slot back ("Sign-in window"); while the master
switch is on, 10 requests per minute per client for each of signup, recovery,
inspection and redemption; 5 successful signups per client and day and 20 per hour
in total; 5 failed admin proofs per quarter hour for a declarative admin (imperative
admins have a persistent counter). A client is its `ClientBucket` (an IPv6 address
by its /64). Sign-ins, signups and declarative proofs take their slot when they
start, so concurrent attempts cannot overrun a window: a sign-in returns it only
when it established a session; a signup returns it unless it succeeded and a proof
unless it failed, also when the request is cancelled. PBKDF2 work of
login (in both modes), signup, redemption and recovery runs through 2 slots with a
queue of 16, beyond which the answer is `503`; a waiting request leaves the queue when it is
cancelled (for example by the server's request timeout). The derivations of callers with a
session (password change, replacement of the second factor's secret, administrator flag,
reset, indexing override) run through 2 slots and a queue of 16 of their own, one
derivation at a time, with the same `503` beyond ("The gate of signed-in callers"). Every map is
bounded; a new key that does not fit is refused. `ClientAddress.resolve` takes
the right-most `X-Forwarded-For` element only from a trusted peer, otherwise the
socket peer.

A reply with a failure status is a normal value: failure counters and consumed
TOTP steps are committed before it is sent. The adapter logs `AccountReply.events`
after commit with the field allowlist `event, actor, target, outcome,
clientAddress`; events never contain secrets, e-mail addresses, codes or bodies.

## Verification

```bash
nix develop .#backend --command bash shared/service-auth/scripts/test-postgres.sh
```

The same behavioral account contracts run against the in-memory implementations of the
main sources and real owned PostgreSQL; the script fails on any failure, error or skip
and on an empty run (`scripts/junit-gate.py`). Service-specific transport, scopes,
live-delivery and content-grant checks remain in their respective full suites.
The same contracts run on owned ClickHouse and MongoDB servers. Their adapters take the suites from this module's
test sources (sbt `test->test`): `shared/service-auth-clickhouse/scripts/test-clickhouse.sh` and
`shared/service-auth-mongodb/scripts/test-mongodb.sh`.

| Contract | Port | In memory | On PostgreSQL | On ClickHouse | On MongoDB |
|---|---|---|---|---|---|
| `AccountContract` | `AccountRepository` under `Accounts` | `MemoryAccounts` | `PostgresAccounts` | `AccountRows` | `AccountRows` |
| `ImperativeAccountContract` | `ImperativeUserRepository` under the imperative core | `MemoryImperativeUsers`, `MemoryAccounts` | `PostgresImperativeUsers`, `PostgresAccounts` | `ImperativeRows`, `AccountRows` | `ImperativeRows`, `AccountRows` |
| `IndexingPreferencesContract` | `IndexingPreferences` | `MemoryIndexingPreferences` | `IndexingPreferenceSql.store` | `PreferenceRows` | `PreferenceRows` |
| `AccountPlaneContract`, `ServiceCallersContract` | `AccountStorage` under the account service, the plane and a service's own routes | `MemoryAccountStorage` | `SharedAccountStorage` | `ClickHouseAccountStorage` | `MongoAccountStorage` |
| `AccountStorageContract` | `AccountStorage` itself: the view of a unit that only reads has no call that writes, and no call of a unit takes a password hasher (the compiler refuses them); such a unit sees what the transactions before it wrote, and of a transaction that runs beside it everything or nothing | `MemoryAccountStorage`; and of its own: each unit is one unit of a composition's lock and lets what the work throws pass through it, `held` answers as a reading unit and refuses a caller without the lock, `checked` runs the rule once, in the lock, before the reconciliation, and a refused one leaves the directory as it was | `SharedAccountStorage`, a connection for each unit of work; and of its own: `reads(connection)` reads what its owner's transaction wrote before it commits, ends nothing, and equals a reading unit afterwards | `ClickHouseAccountStorage`, units side by side | `MongoAccountStorage`, units side by side |

The rows and the rules of a service's tokens are held on the four stores by `AccountRulesContract`, 10 cases that
`AccountContract` mixes in: the rows by every read; each rule under the standard value and under another (scopes, the
form of ids, `Gated` beside `Revoked` with the directory that differs from the installed one and the older
declaration `Gated` does not fence, the form of a bearer's secret), and the library's own rule of the revoked tokens kept (the 100 newest, a managed one
neither counted nor removed); a session's end by the store's clock with the account logic's clock far off in both
directions and the clock's calls counted; a managed row; the limit over both kinds. `AccountStorageContract` holds on
the four stores that a storage built without rules runs under the standard ones and one built under a service's
applies them in every unit and in its `checked` installation, and that an administrator's
disabling of an imperative account revokes its token under the standard rule and keeps and gates it under `Gated`,
through the storage's own sessions for the core. PostgreSQL alone (`PostgresAccountSuite`): the initialiser on tables
as an older binary made them (the two `ALTER TABLE` once, before the index statements, one catalog read, version 2,
the older binary's inserts and reads afterwards), the first start beside a serving unit that is held between its
read and its write (two cases), the two insert texts, the statements of a session's resolution with and without an end, and a
`scopes` that is no list of texts as a fault of the read. In memory alone (`MemoryAccountClockSuite`): the exact end,
with the rows' clock moved. The ClickHouse and MongoDB adapters describe their own cases in their module READMEs.

The second judgement (Q299) is held on the four stores by steps of the observed store inside the unit that issues or
revokes: the switch is published off when the unit calls the store for its write (it has read the configuration and
has yet to take the owner's exclusion: what is published while a unit waits for its owner's lock) and when that call
has returned; in each case the issue and the revocation are `401`, no row of the issue exists and the token of the
revocation is listed as it was and authenticates. A further case pins what stays: published when the transaction has
committed, the switch leaves the row, and the revocation, behind the `401`.

The master switch published off when a unit begins (Q280, A) is held by `AccountPlaneContract` on the four stores, by
a step of the observed store that publishes the configuration when the unit of the given number begins: a token issue
and a revocation whose transaction begins so are `401`, and once the switch is on again the store has no row of the
issue (the account read lists none, none counts against the limit) and the token of the revocation is listed as it was
and authenticates; a third case holds the table's other rows, each at the unit that decides (for a sign-in, a sign-up
and a recovery the one after the derivation) with the writes of imperative user rows counted, and of the sign-out only
that its reply and the session agree.

The gate of signed-in callers (Q280, B) is held by four cases of `AccountPlaneContract` on the four stores, with
derivations held back inside the hasher (`Paced`, which also counts the derivations being made at once) and the gate's
own counts read where a case has to know that a request waits (a state, not a time). While the proofs of two password
changes of one session are held, a third is `503` with `Retry-After` at no derivation, two units of work (the read of
its session, the unit that asked) and no write, and so are the four other operations that derive; before the gate the
case failed on the original three stores, a third proof having been derived beside the two (four at once). With one place and a
queue of two, two changes wait while no unit of work is open, a fourth is `503`, and the freed place goes to the one
that waited longest. With one place in each bound, a held sign-in turns a second sign-in away while a change is
derived and answered, and a held change turns a second change away while a sign-in is served. The place is free after
a derivation that throws, after a waiting request was cancelled, once a cancelled derivation ended, and while the
store holds back the unit that decides, during which another change is derived and decided. `AttemptLimiterSuite`
holds the gate by itself: two bounds without a shared place, each one's queue and refusal, a failed and a cancelled
work, production's numbers. The cases of "derive … with no unit of work open" below hold, through the gate, that each
of these operations still derives as often as its row says and never inside a unit.

The share of an account (Q299, B) is held by four more cases on the four stores: one account's eighteen changes
leave another account's change derived and answered (before the share that change was `503` on the original three stores),
two of the eighteen answered `proof-rejected` and sixteen `503`; an account's second request waits for its turn with a
place of the bound free and its third is `503` at no derivation and without being counted, and a change with the right
password takes the share for each of its two derivations; with an account holding its place and its waiter, three
other accounts' requests fill a bound of one place and three waiters, a fourth is `503`, and the proofs are derived in
the order the requests came to ask for a place; an administrator's reset, flag and override take her share while the
account they are about derives for its own change. `AttemptLimiterSuite` holds the share by itself, with what a failed,
a cancelled and a refused work leave.

The derivations (Q266) are held by `AccountPlaneContract`, on the four stores. PBKDF2 itself is observed
(`Pbkdf2Probe`: a security provider registered in front of the JDK's reports each computation) against a count of the
units of work open on the case's store: every operation that derives makes each derivation with none open, and as many
as its row above says. The orders are forced by holding a derivation back between its computation and its deciding
unit (no unit is open then, so nothing of the store waits): four guesses verified together are all counted; a right
password verified before the lock started is refused in it, without a second derivation; a sign-in verified against a
replaced hash is decided against the new one; one code, one session; standing that ended after the verification; the
bound's `503`. Five more cases hold that what starts or ends between an attempt's two units does not show in its
cost: each states the derivations, the units of work and the writes of imperative user rows of a scenario and of its
control (a fifth and a sixth attempt with a wrong code verified together, against a pair with a wrong password; two
wrong passwords around the tenth failure, against the pair for a name nobody has; an attempt across the end of the
password lock, and one across the end of the code counter's lock, each against the attempt decided inside the lock;
a declared sign-in whose user a reload removed, or brought back, between its units, against a login that selects
nobody). Three more hold it of a password that ceases to be a refused bearer secret, in a world with
`BearerSecretPasswords.Refused`: Alice issues a token, its secret is sent as the password of a sign-in for another
name, and she revokes the token while that sign-in's derivation is held back (as the next check, whatever it is given:
the hasher is given a random secret in the place of a refused password). Each compares the attempt where its result
would be judged with its control, where the result is discarded: during a password lock with a code, the code counter
one failure short of its lock against the code counter locked; an account one failure short of its password lock
against a name nobody has; a declared login that selects a user against one that selects nobody. Every one costs one
derivation and two units of work, writes what its control writes and is answered `401 unauthorized`; nothing is
counted (no lock starts) and no step is spent.
The writes are counted by each leg: by the in-memory rows themselves, by a trigger and a sequence on
PostgreSQL, by the row versions of `control` on ClickHouse and by the server profiler on MongoDB; where a lock has to end, the runtime's clock is one the
case moves; the imperative accounts of these cases are hashed by the test hasher, since their subject is the number
of derivations. `PasswordDerivationsSuite` holds the loop by itself, and the three rules of a sign-in's questions on
`Derived`: among them rule 2 for a refusal that changed either way. On the stores a fourth case holds the other
direction: the derivation of a declared user's own password, which is right, is held back while a reload publishes a
configuration in which that password is the secret of a configured token; the attempt is `401 unauthorized` without a
cookie at one derivation and two units of work, as the same sign-in verified and decided under the refusal, where a
check used although the password is now refused would sign in.
The suites that call the logic inside a unit they hold open
(`AccountContract`, `AccountRaceSuite`, the ClickHouse and MongoDB suites) derive before it (`DerivedBefore`).

What a service adds to the contract's legs. The contract's assertion of an operation that runs alone (so many
derivations, each with no unit of work open) and a guard for every case of a suite are test sources of this module for
the suites of a service (`UnitsOpen`, `DerivationsOutsideUnits`): a fixture counts the units of work of the account
storage its service uses, whatever store and wrappers lie beneath, and a case in which a password is derived on a
thread that is running the work of a unit fails. Haystack's and Blabber's suites run every case under it, and
Haystack runs this contract on the account storage of each of its stores as a server opens it
(`haystack.auth.AccountPlaneLegContract`: in memory, PostgreSQL through the server's pool, ClickHouse in the server's
layout). A fixture whose runtime has a hasher that is not PBKDF2 passes it through `UnitsOpen.hasher`, or the guard
sees none of its derivations (Haystack's `AccountHttpContract` does). Blabber's three legs carry the guard for every
case and one case of their own (a sign-in through Blabber's routes makes its one derivation with no unit of work
open), and not this contract: on them the account storage is this module's own as Blabber's storage composition
builds it (`BlabberStorage.accounts`), `MemoryAccountStorage` under the composition's lock on the
in-memory and the batching leg and `SharedAccountStorage` on PostgreSQL, which the contract's own legs run on, and the
wrappers that make the legs differ (the store that writes later, the store that fails) are around the chat store,
which no sign-in enters. What Blabber composes of its own on PostgreSQL, the pool with a connection for each unit and
its identity history, the contract does not run on.

Existing cases whose assertion or arrangement changed with Q266 (the diff of the change against its base, every test
source of it; every other existing case was adapted in its calls only, by passing the derivations made before its
unit). None loosens what a reply, a cookie or a stored row is asserted to be: each new value is the old one with the
unit of work, or the statements of the unit, that ends for want of a derivation.

| Suite and case | Before | Now | Why |
|---|---|---|---|
| `AccountPlaneContract`, "a sign-in that committed its session and whose replacement of the previous session then fails keeps its slot (imperative accounts on)" | the store fails the second transaction from the request on | the third | arrangement only: the sign-in is two units before the replacement's; the reply (`503 unavailable`, no cookie) and the kept slot are asserted as before |
| `AccountPlaneContract`, "a sign-in cancelled after its session was committed, while it replaces the previous one, keeps its slot" | the request is held before its second transaction | its third | the same |
| `AccountPlaneContract`, the four cases that read the count of verifications ("a refused attempt reads no body, verifies no password …" in both modes, "… the eleventh wrong password is refused, not the sixth", "with the credential gate full …", "an admission is used once …") | counted in the observed store, at each call of `loginReplacing`, which verified | counted at the runtime's hasher for declared sign-ins, which verifies; each of the four also asserts the units of work entered | the store verifies nothing any more, and a call of `loginReplacing` that derives nothing does not move the count; the values asserted are the same (10; unchanged; 0). So the units are asserted beside it: the attempt the window refuses, the one the full gate turns away and the second use of an admission each enter none, and each admitted wrong password of the eleventh-attempt case enters two |
| `ImperativeAccountApiSuite`, "declarative admin proofs: attempts beyond the window are refused before any verification, also concurrently …" | the units of work the admitted proofs entered: `limit` | `2 * limit` | each admitted proof enters two units, the one that asks for its derivation and the one that decides; the reply beyond the window (`429`, `Retry-After`) is asserted as before |
| `ImperativeAccountApiSuite`, "a saturated credential gate answers 503 with Retry-After; a signup cancelled while queued returns both signup slots" | the units of work entered: 1 | 2 | the admitted sign-in's two units; the attempt the gate turned away still enters none, and the replies (`503`, `401`) are asserted as before |
| `AccountStorageContract`, "the view of a unit of work that only reads has none of the calls that write …" | `AccountReads.loginReplacing` refused by the compiler, written with four arguments | with five | the call's arity; the refusal asserted is the same |
| Haystack `LoginAttemptsHttpContract` (three stores), "… a client's ten wrong passwords in a minute each run …" | "one sign-in transaction that rolls back": begun, committed, rolled back `(1, 0, 1)` | "two sign-in transactions that roll back": `(2, 0, 2)` | the transaction that ends for want of the verification; `401` each, and the eleventh's `429` without a call of the store, as before |
| Haystack `HttpAuthenticationCountContract` (three stores), the account decisions of each request | account login: 2 readings of the configuration | 3 | each unit of work reads the configuration: the sign-in's two units, then the log's own lookup; status, route and logged caller are asserted as before |
| Haystack `StoreFailureHttpContract` (three stores), "a sign-in the store fails sets no session …" | the store fails the next account transaction | the one after it | the failure is armed for the unit that decides (and, after its commit, for the one that committed); the replies by failure class, no cookie, and the next sign-in are asserted as before |
| Chronicle `AccountHttpCharacterisationTest`, transactions and statements of each operation | sign-up `(1, 11)`, in-service sign-in `(1, 3)`, wrong password `(1, 3)` | `(2, 11)`, `(2, 5)`, `(2, 5)` | the sign-up's first transaction sends no statement (it asks for the hash first), the sign-in's sends two (the owner's lock, the row); the configured sign-in stays `(1, 3)` |
| Manure `AccountHttpContract`, transactions of each request (both stores) | declared sign-in `(200, 1)`, with imperative accounts on `(200, 1)` | `(200, 2)`, `(200, 2)` | the transaction that ends for want of the verification |
| Manure `AccountHttpContract`, statements of each request (PostgreSQL) | declared sign-in `(200, 7)`, with imperative accounts on `(200, 7)` | `(200, 11)`, `(200, 11)` | the four statements of the transaction that is rolled back (the reset of its connection, the metadata lock, the reads of the fingerprints and of the imperative users) |

Changed with Q304 (slice G3+), one assertion: Manure's `AccountHttpPostgresSuite`, "the statements these account
requests send to the database …", a declared sign-in `(200, 11)` to `(200, 10)`, with imperative accounts on the
same: the transaction that is rolled back no longer reads the fingerprints.

Changed with Q299, by the share of an account: five existing cases had one account derive several times at once, which
an account no longer does (its second waits, its third is `503`). None asserts another value of a reply than before.

| Suite and case | Before | Now |
|---|---|---|
| `AccountPlaneContract`, "the derivations of signed-in callers have a bound of their own: while the proofs of two password changes of one session …" | two changes of one session held in their proofs, the third change of that session `503` | the two places held by two accounts' changes, a third account's change `503`; the other four operations `503` as before; added: no account has an entry at the end |
| `AccountPlaneContract`, "with its places taken, the gate of signed-in callers lets as many derivations wait …" | four changes of one session: one derives, two wait in order, the fourth `503` | the same of four accounts |
| `AccountPlaneContract`, "the gate of signed-in callers gives a place back on every path …" | every request of one session; the gate's places counted | the request that waits and is cancelled is another account's; the accounts with an entry counted beside the places; the proof derived while a deciding unit is held back is of the same account, as before |
| `ImperativeAccountApiSuite`, "declarative admin proofs: attempts beyond the window are refused before any verification, also concurrently …" | the five admitted proofs of one administrator, held together before their first unit, let go together | let go one after another, each when the one before it was answered; the five `proof-rejected`, the sixth's `429` while the five are in flight and the ten units of work are asserted as before |
| `AttemptLimiterSuite`, "the credential gate's two bounds share no place …" | works entered with `signedIn(work)` | with `signedIn(account)(work)`, an account for each; a work that is refused ends the wait for it; the same values asserted |

Changed with Q280, one existing case, by the decision's second part: the indexing override is a signed-in caller's
operation and no longer runs in the gate of callers without a session.

| Suite and case | Before | Now |
|---|---|---|
| `ImperativeAccountApiSuite`, "a saturated credential gate answers 503 with Retry-After; a signup cancelled while queued returns both signup slots", whose name now adds "the indexing override of a signed-in administrator, whose proof passes the gate of signed-in callers, is served meanwhile" | with the gate saturated (a sign-in held, a sign-up waiting) the request beyond its queue was the indexing override: `503 unavailable`, `Retry-After` 5; units of work entered in the case: 2 | the request beyond the queue is a second sign-in, asserted as the override was (`503 unavailable`, `Retry-After` 5); the override is `200` at two units of work; units of work entered in the case: 4 (the override's two and the admitted sign-in's two). The sign-up's two slots given back and the admitted sign-in's `401` are asserted as before |

PostgreSQL only, each for the reason its source states: `AccountRaceSuite` (one connection waits for a lock another
holds; what the waiter then decides; no deadlock), `PostgresSignInExclusionSuite` (what the owner's lock gives a
sign-in whose password was derived between two units: each unit on a connection of its own, one deciding unit held
open with the lock and the other seen to wait for it; two wrong passwords around the tenth failure are both counted and
the second starts the lock; a sign-in racing a password change is verified again against the new hash and refused;
both fail when the row is read before the lock is taken, where the contract's forced-order cases, which run their
PostgreSQL units on one connection, do not), `PostgresDeclaredRefusalSuite` (no write to the session table and no
owner lock for a refused sign-in, observed by a trigger and a second connection) and two cases of
`PostgresIndexingPreferencesSuite` (the SQL forms of eligibility and epoch; a change waiting for a reader's lock). What
ClickHouse does in their place, where nothing waits, is in suites of its own module (`ClickHouseAccountRaceSuite`,
`ClickHouseDeclaredRefusalSuite`, `ClickHouseAccountRowsSuite`, `ClickHouseAccountFaultSuite`). MongoDB likewise
asserts conflict, rollback and lost-commit behavior in its own suites rather than PostgreSQL lock waits. Without
`ACCOUNT_TEST_JDBC` the PostgreSQL legs of the first three contracts and `AccountRaceSuite` skip, and fail under
`ACCOUNT_REQUIRE_POSTGRES` (the runners set it); the other PostgreSQL suites fail outright.

A service's suites take the in-memory implementations from the main sources (an ordinary dependency on `serviceAuth`).
`FastPasswordHasher`, a salted SHA-256 in the `Password` text format, stays in the test sources: it is no production
hasher, and it is used on both stores (Manure's suites, sbt `test->test`).
