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
| `AccountSessions` | The sessions, tokens and owner exclusion of the service the imperative core runs in, in the caller's transaction. One `lockOwners` call per operation, after any directory lock: of two units that name a common owner in it, one takes effect after the other and reads of that owner, after its call, what the earlier one left, or one fails with the store's `conflict-with-writer`. A store that excludes by a lock takes the locks in one order, declared owners sorted, then imperative owners sorted. `establish` creates a session and ends the presented one in the same transaction. `holds(userId)` says whether the store holds a session, a token or an indexing preference of the owner (a session past its end, a managed and a revoked token too; a preference of whatever service that is not the one of an account without any, kept by the account's id itself); its body in the trait answers that it does, so the accounts of sessions that state nothing of it are never found unused, and are disabled and never deleted ("The accounts that nobody can sign in to") |
| `IdentityHistory` | Whether the service still holds an identity under a name, read in the caller's transaction. It keeps a name from being given to a new account, and an account of that name from being deleted: a service answers for every place of its own data that holds an account's id and can outlive the account's row (an author, a creator, an owner, a member), in the form the place keeps the id ("The accounts that nobody can sign in to") |
| `IndexingPreferences` | One preference per service and exact account id. After `lock(owner)` no change that another unit of work makes to that preference takes effect before this unit ends: of two units that lock one owner, one takes effect after the other, or one fails with the store's `conflict-with-writer`. `epoch` never falls and advances exactly when a change turns effective indexing on or off. An id that UTF-8 cannot encode is `invalid` |
| `ImperativeTransactions`, `IndexingAccountTransactions` | One unit of work per call, committed whatever `work` returns (a rejection is a value and may carry a failure counter), rolled back when it throws; the second gives the account core and the indexing preferences the same unit. No call is known to only read before it runs: an operation that answers a read may still exclude the other units of its owner or of the directory and delete expired enrollments, and one that is refused early does neither. A failure of the store itself is as `AccountStorage` states |
| `AccountEffects` | What a service changes beside the account rows, told inside the unit of the change and taking effect with it or not at all: `installing`, `sessionEnded` ("The operations and the hook of a service that keeps its own credential boundary") |
| `AccountRepository`, `ImperativeUserRepository` (`private[auth]`) | The rows beneath the module's own logic (`Accounts`, `ImperativeAccounts`), in the caller's transaction, with the keys that are unique and the refusals that are faults; `lockDirectory` and `lockOwner` exclude as `lockOwners` does, by their effect; a backend implements them inside the package (`ponygirls.auth.clickhouse` does, in a module of its own) |

**The identities of provider sign-in.** An identity is one row under the SHA-256 of its key, which is the provider's
name in configuration, the issuer scope and the subject (`IdentityKey.digest`). The row holds the imperative account
it signs in to (none for an identity that configuration assigns to a declared user, unless the row still names the
account it signed in to before, which was kept, disabled), what the provider reported at the
last check (login, name, address: for display, never compared), the judgement of the last check (outcome and rule),
and two instants: `createdAt`, which for a row with an account is the `createdAt` of that account's row, and
`checkedAt`. `ImperativeUserRepository` has four members for it: `identities`, `identity`, `putIdentity` (insert, or
replace the row of the key), `deleteIdentity`. Each has a body in the trait that refuses
(`AccountReads.unstated`), so a view that wraps a store must pass them on; every store of the library states them.
So has `removeUser(id)`, which removes exactly one row that is not pending (`deleteUser` removes exactly one that
is); without such a row the unit ends `unavailable`.

The stores keep it without a new version of any schema or layout: PostgreSQL in the table
`ponygirls_account_identities`, which `ImperativeAccountSql.initialize` creates (`ponygirls_imperative_schema` stays
1, `ponygirls_account_schema` stays 2; an older binary neither reads nor needs the table); ClickHouse as the kind
`account.identity` of the `control` table (layout 2); MongoDB in the collection `ponygirls_account_identities`
(layout 1), which `prepareCollections` creates at the next start; in memory as a map that `transaction` undoes with
the other rows. `AccountExportSql.current` is false for a database without the table: a store transfer needs one
start of this release on the source first.

What every store refuses of a row, as a fault that is no `AccountFailure` (`RowChecks.identity`): a scope or a
subject that is empty, longer than 255 characters, holds a control character or has no UTF-8 form; an account
outside the username pattern; a login, a name or an address longer than 254 characters; a rule outside the rule-name
pattern; U+0000 in any text. A key is checked so before its digest is computed, for a read and a delete too.

An identity row is read for a decision, written and deleted only under the directory's exclusion
(`lockDirectory`).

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
  for a session that has an end, and never for one that has none. One operation gives a session an end, and none
  moves one: a session that a provider sign-in makes ends `sso.sessionLifetime` after it was made
  (`AccountSessions.establishEnding`); a session made by any other sign-in has none, and its units ask no clock.
  The clock given to the account logic judges nothing here.

  `AccountSessions.establishEnding(user, replaced, lifetime)` is `establish` for a session that is live only before
  `lifetime` has passed since it was made, by the store's clock: `Accounts.establish` asks `AccountRepository.now`
  once, stores `now + lifetime` (to the microsecond) as the session's end, and removes, under the owner's exclusion it
  holds, every session of that owner whose end is not after that instant, telling `AccountEffects.sessionEnded` of
  each. Without a lifetime `establish` is what it was and asks no clock. A lifetime that is not positive is refused
  (`config`). The trait's body refuses; `SharedAccountSessions`, the sessions of `RepositoryAccountStore` and
  `RecordingSessions` state it (their `establishing` takes the lifetime as an option); `AccountSql` has
  `establishEnding` on a connection. A service that wraps the library's sessions passes the call on.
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
`StoredImperativeUser`, `StoredEnrollment`, a preference row and an identity of provider sign-in hold now: a session's end, a token's scopes in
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

`AccountRecord.Kinds` has a seventh kind, `identities`, appended after `preferences` (a kind is named by its index in
stored positions), and `AccountRecord.Identity` holds every value of an identity row. Every export carries it
(`RepositoryAccountExport`, `AccountExportSql.on` by ranges of `key`, the ClickHouse rows, MongoDB's native form and
its read-back); an import stores it after a lookup and refuses a stored key as `Duplicate` and a row the rows refuse
as `Invalid`. The corpus of `AccountTransferSupport` has four identities (an account, an application, a declared
user's, one denied) written through `providerSignIn`, and its answers ask a provider sign-in of each on both stores.
An export of this release is refused by the import of the release before, which does not know the kind.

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

- Browser sessions have independent random secrets. A session made by a password
  sign-in, a sign-up, a redemption or a recovery has **no server-side expiry**; a
  session made by a provider sign-in ends `sso.sessionLifetime` (7 days unless
  configured) after it was made. A session row that carries an end is live only
  before it, by the store's clock.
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

The reconciliation at an installation ("The accounts that nobody can sign in to"). `DeclarativeAccountService`
takes, as its last parameter, the sink of the service's account events (`events`, the function the service gives
its plane as `audit`); without it, which is the construction of before, no installation reconciles, so that nothing
is ended without its event. With it `install(s)`, which a service calls at its start and `reloaded` calls for every
reload, is: the installation of the declared directory; `s` remembered as the configuration last installed; and
then the whole reconciliation under `s`, when `s` differs, in the master switch of imperative accounts or in
`sso.declared`, from the configuration under which a reconciliation last committed in this process. There is none
when the process starts, and none again from the moment a reconciliation begins until its last unit has committed:
after one that failed, the next installation reconciles although its configuration is the one already installed.
The units run under `s`, which they are handed and do not ask the supplier for (a service may publish it only once
`reloaded` has returned). What a unit changed is told as an observed lifecycle is told of any unit: once the unit
committed, never after a rollback, in a region that cannot be cancelled, and also when releasing the connection
failed after the commit (the storage's `afterCommit`). The lifecycle is told first; then the sink is given the
unit's events, with the client `installation`, before the next unit begins. A unit that the store refused for
another writer (`conflict-with-writer`) is run again, 20 times at the most
(`ImperativeAccountApi.ReconciliationRepeats`); any other failure fails the installation, and so does a sink that
fails, whose failure is never taken for the unit's. What the units before the failure changed stays, and the sink
has their events. A reload publishes such an installation as it publishes any that failed, and tells nothing; the
reload after it tells what differs from the configuration of the last installation that ended without a failure,
so that the declared accounts which the failed one changed are told then. With the master switch off no unit is
opened.

The assignments in the unit that decides. Every unit of the core that the service runs (the dispatcher's, and the
deciding unit of a provider sign-in) ends with one more judgement: when the identities that the configuration it
read assigns to declared users are not those of the configuration last installed, it is `unavailable` and nothing
of it is kept (`503` with `Retry-After`; the outcome `unavailable` for a sign-in). An installation is remembered
before its reconciliation begins. So a unit that decided under other assignments either returned before that, and
the reconciliation reads what it left and ends it (on a store that refuses instead of waiting, one of the two fails
`conflict-with-writer` and leaves nothing), or is refused: once the accounts that the earlier assignments left are
ended, no unit of this process decides under those assignments. From the installation until the service has
published the configuration, the units that read the earlier one are refused; a reload that changes no assignment
refuses none; a service that publishes a configuration it never installed has its units refused for good, and one
that has installed nothing has installed no assignment. The policy's other units (a declared password sign-in, the
token routes, the indexing routes) decide nothing about an identity or about an account's status, and are not judged
so.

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
  then `publish`es its result, then tells; a failing notification does not fail it. What
  it tells is what differs from the configuration of the last installation that ended
  without a failure: a reload whose installation failed tells nothing, and the reload
  after it tells the changes of both.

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
val audit: AccountEvent => IO[Unit] = AccountPlanes.audit(log)  // one JSON object of an event's fields on one line
val service = new DeclarativeAccountService[BlabberAuth](storage.accounts, () => published.current, runtime, IndexingService.Blabber,
  indexingPolicy, BearerSecretPasswords.Refused, new DeclaredIds(log).installation(storage.declared),
  AccountLifecycle.Observed(credentialEnded = hub.endSession, accountChanged = hub.accountChanged, log = line => log(line)),  // ids, not secrets
  events = Some(audit))  // the writer of its account events: what a start or a reload ended is written by it
val reload = service.reloaded(load, result => IO(published.publish(result)))  // published first, told afterwards
val plane = new AccountPlane[BlabberAuth](service, AccountPlaneSettings(/* its responses, codes, statuses, */ audit = audit,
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
`reloaded` publishes through the function it is given, before it tells. `audit` is one function with two users: the
plane writes the events of a reply with it, and the service layer those of the accounts that an installation ended
("The accounts that nobody can sign in to"), which no reply carries; without `events` a start reconciles nothing.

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

## Provider sign-in (`ponygirls.auth.sso`)

A person signs in with an external identity provider: `POST /api/account/v1/sso/{provider}/start` answers the
provider's address and sets the flow cookie; the provider sends the browser back to
`GET /api/account/v1/sso/{provider}/callback`; the callback asks the provider who the person is, decides in one unit
of work of the account storage and answers a redirect to a path of the service's own origin, with the outcome in the
fragment and, when the person is signed in, the session cookie. Accounts stay per service. E-mail is unverified and
nothing depends on it: an identity is the provider's name in configuration, the issuer scope and the immutable
subject, and is never matched by a login, a name or an address. No token of a provider is stored. Design:
`docs/drafts/20261226-1330-sso-plan/design.md` (S1 to S25, R1 to R97).

It is off unless a service is given the `sso` block. Without the block, and without an identity row in the store,
every reply of the account protocol is the reply of before, member for member, and none of the three routes exists.

### What a service does

1. **The registry**, once for a command, before the configuration is first loaded:
   `IdentityProviders.resource: Resource[IO, SignInProviders[CheckedIO]]`. It is the only way a production command
   has to one, and its graph has no `dummy` kind.
2. **The settings**, at every load of the configuration: the service loads its imperative settings as before
   (`ImperativeConfig.settings`, or its own construction) and passes them through
   `SignInSettings.load(settings, config, identities, declared, allowedOrigins, keyFiles, secrets, providers)`. The
   service parses its own member names into `SignInConfig` (`ProviderConfig`, `RuleConfig`, `IdentityConfig`) and the
   `identities` of its declared users into `DeclaredIdentityConfig`; the standard values of absent members are in
   the companion of `SignInConfig`. It renders a `SignInConfigFault` in its own words, by `member` and `reason`.
   `SignInSettings.checked(config, identities)` is the part that needs neither a file nor the registry, for a command
   that only checks a configuration.
3. **The runtime**: `ImperativeRuntime.resource(clock, hasher, providers)`. The runtime then holds the sign-in
   dispatcher over the same windows and gate, and `DeclarativeAccountService` and `AccountPlane` serve the three
   routes. A runtime built by a form without the registry has no dispatcher: `start`, `callback` and
   `/admin/sign-in` are `404` there, whatever the settings say.
4. **A service with its own account boundary** (Manure, Chronicle) includes `AccountModule.signIn[CheckedIO]` in the
   graph that holds its `CredentialLimits[CheckedIO]`, its `java.time.Clock` and the registry as a value, takes
   `SignInApi` from it (`start`, `complete`, `methods` as `IO`, beside `ImperativeAccountApi`), states the callback's
   boundary over its own origin rules (below) and writes the answers with `AccountReplies.signInStarted` and
   `AccountReplies.signInAnswer`. `SignInDispatch.served(settings, provider)` says whether the two routes exist for a
   path's provider.

5. **The reconciliation at an installation** ("The accounts that nobody can sign in to"). A service on
   `DeclarativeAccountService` gives it the sink of its account events, the function it gives its plane
   (`events = Some(audit)`). Its installation at start then reconciles, and so does the installation of a reload
   whose configuration differs, in the master switch or in the identities it assigns, from the one last
   reconciled, or that follows a reconciliation that failed; any other reload opens no unit for it. A service that
   installs its configuration itself calls `ImperativeAccountApi.reconcile(settings, transactions, write)` once at
   its start, after its own installation and before it accepts a request; `write` is the writer of its account
   events, which is given each unit's events once that unit committed. A service that does neither is reconciled
   by its requests alone: the users list, the sign-in of an assigned identity, an approval.

`ConfiguredProvider`, `ExternalSignIn` and the rest of `ImperativeSettings.sso` are data: provider instances and
their caches live in the registry, and the dispatcher takes an instance by the name and the fingerprint of the
settings its request runs under (`SignInProviders.held`). A request that holds settings older than a reload that
replaced a provider finds none, and is answered `unavailable`.

### The block, and what the loader refuses

| Member of `SignInConfig` | Meaning |
|---|---|
| `origin` | the canonical origin where `start` and `callback` are accepted, and the base of every redirect address (`<origin>/api/account/v1/sso/<name>/callback`); one of the service's allowed origins; absent: the service's one allowed origin |
| `sessionDays` | 1 to 90 (standard 7): a session of a provider sign-in ends that long after it was made, by the store's clock |
| `otherwise` | `admit`, `review` or `deny` (standard `deny`): the outcome when no rule matches |
| `passwordForm` | `shown` or `folded` (standard `shown`): how the page's sign-in card shows its password form; password sign-in is served whatever it says |
| `providers` | at most 8, in the order of the page's buttons: `name` (a path segment and part of every identity's key: a renamed provider is another provider), `kind`, `enabled`, `label` (1 to 32 printable characters), `settings` (the kind's own) |
| `rules` | at most 64, in the order of judgement: `name`, `provider`, `outcome`, and exactly one of `everyone`, `asserted` (an attribute to 1 to 32 values) and `identity` (`subject`, and `scope` exactly for a provider that has no one scope) |
| `DeclaredIdentityConfig` | an identity of a declared user (at most 8 for a user): `provider`, `subject`, and `scope` exactly for a provider that has no one scope. Such a sign-in is the declared user's, and the rules are not judged for it |

`SignInSettings.load` works in this order, and a fault names the member it concerns (`sso.sessionDays`,
`sso.providers[1].settings.clientId`, `sso.rules[0].asserted.groups`, `users.<id>.identities[0].scope`) with a
`SignInConfigReason`, never a value:

1. `checked`: the ranges of `sessionDays`, `otherwise` and `passwordForm`; a provider's name and kind well formed,
   its name given once, its label; at most 8 providers and 64 rules; a rule's name well formed and given once, its
   provider configured (switched on or not), its outcome, exactly one subject (a rule with none would match everybody
   of its provider without saying so: `Required` at the rule; a second subject is `Forbidden` at `everyone` or
   `identity`), its attributes well formed and given once with 1 to 32 values of 1 to 255 characters; a declared
   identity's provider configured, the identity given to one user once, at most 8 for a user. With no block, a
   declared identity names a provider that is not configured and is refused.
2. What needs no provider: the block with the master switch off (`sso`, `Forbidden`); an origin that is not canonical
   (`Malformed`), not one of the allowed origins (`Unknown`, with the allowed ones) or absent where the service has
   not exactly one (`Required`); a declared identity whose user is not declared (`users.<id>`, `Required`) or is not
   a human with a login and a password (`users.<id>.identities`, `Forbidden`).
3. Every provider is built by the registry, switched on or not, with the reader confined to the paths the service's
   `KeyFilePolicy` admits (`secrets.within(keyFiles)`): a kind the process does not have (`kind`, `Unknown` with the
   kinds it has), what the kind refuses of its settings (`settings.<path>`), a file of a secret, of trust anchors or
   of a client's assertion at a path the policy refuses (`Malformed`), a secret or anchors that cannot be read
   (`Unreadable`).
4. What needs the providers: an attribute or a value that a rule's provider cannot assert (`NotAssertable`); the
   `scope` of an exact identity, of a rule or of a declared user, given for a provider that has one scope
   (`Forbidden`) or missing for one that has none (`Required`).

So a block that steps 1 and 2 refuse builds no provider, and nothing is returned before every provider is built. What
remains: a load that step 3 refuses at a later provider, or that step 4 refuses, has already replaced the registry's
instance of an earlier provider whose settings changed. The settings that stay published still name that provider's
older fingerprint, so it is `unavailable` until a load succeeds. It fails closed.

A rule matches only what the provider sent. A claim that the issuer is not set up to emit asserts nothing, which
cannot be told from a person who has none of its values: a rule that denies or reviews by an attribute, standing
before a broader `admit`, rests on the issuer emitting that claim for everybody.

### The flow

**`start`** (`SignInDispatch.start`; on the shared plane under the boundary of every dispatched `POST`). The request's
`Origin` must be the sign-in origin, or the plane answers `403` before anything is counted: the flow cookie is set
for the host the callback is accepted at, and a page of another origin cannot spend a person's attempts. Then: `404`
unless the provider is configured and switched on (not counted); the client's window, 30 starts a minute (`429`);
the body, exactly `{returnTo}`, a path of the page's own origin (`ReturnPath`: it starts with `/`, its second
character is neither `/` nor `\`, it has no `\`, no `#` and no control character, at most 512 characters; anything
else is `400`); a `Flow` with three fresh secrets (state, nonce, PKCE verifier) that ends in ten minutes; the
provider's authorization address, asked inside the bound of provider operations (`503` when the bound is full, the
provider's metadata cannot be had, or the registry no longer holds the provider). The answer is `200 {location}` and
the flow cookie. `location` is sent only when it is an `https` address or one of the sign-in origin itself (the kind
`dummy`).

**The flow cookie** carries the attempt: `v1.` and the base64url of a 12-byte nonce and the AES-256-GCM ciphertext
of `{p, s, n, v, r, e}` (provider, state, nonce, verifier, return path, expiry), under a key derived from the
accounts key (`HMAC-SHA256(key, "ponygirls-sso-flow-v1")`, so the key of the stored authenticator secrets seals
nothing a stranger can ask for), bound to the service and the provider by the associated data (`FlowSeal`, from
`TotpVault.flows`). Its name is the session cookie's of the request's security class with `-sso`
(`SessionCookies.flow`), so a `__Host-` prefix carries over; its attributes are `Path=/; HttpOnly; SameSite=Lax;
Max-Age=600`, and `Secure` exactly when the session cookie is (`FlowCookie.serialize`). There is no table of flows.

**`callback`** has a boundary of its own: it is a navigation that the provider's site starts, with which a browser
sends neither an `Origin` nor a `SameSite=Strict` cookie, and it carries a query. What stands in for the proof of
same origin is the `state` bound to the sealed flow cookie, which only a browser that made `start` on this origin
holds. In this order, each refusal answered as the service answers a boundary refusal: the method is `GET`; exactly
one `Host` and at most one `Sec-Fetch-Site`; the transport rule (an allowed host; an `Origin`, if there is one,
allowed); the request's authority is that of the sign-in origin and the provider is configured and switched on,
otherwise `404`; no `Authorization`; no body; at most one session cookie of either name and at most one flow cookie
of either name; the raw query has at most 8192 bytes and reads as form-encoded pairs in which each of `code`,
`state`, `error` and `iss` occurs at most once, `code` has at most 4096 characters and `state` the form of
`Secrets.generate` (`400`). No other parameter is read. `OriginPolicy.callbackTransport` and
`OriginPolicy.callbackPresented` are the shared plane's statement of it, `CallbackQuery.parse` the query's; no case
was added to `Refusal`.

Everything after the boundary is a `303` (`SignInDispatch.complete`), with `Cache-Control: no-store` and
`Referrer-Policy: no-referrer` (the callback's address holds the code; the shared plane puts both headers on its
boundary refusals too), the flow cookie cleared, and `Location: <path>#account-sso=<outcome>[&provider=<name>][&user=<username>]`.
`<path>` is the return path that `start` took, percent-encoded where an address needs it, or `/` when no flow was
opened; nothing of the callback's own request and nothing a provider reported is in it.

| Outcome | When | `provider`, `user` |
|---|---|---|
| `ok` | the sign-in gave a session: the session cookie is set (`SameSite=Strict`, as every session cookie) | both |
| `pending` | the account waits for an administrator | both |
| `refused` | a rule or `otherwise` denies; the account is disabled; the cap of rows; no free username. One word for the four | `provider` |
| `cancelled` | the provider answered `error=access_denied` | `provider` |
| `failed` | no flow cookie, one that does not open for this service and provider or has ended, or a `state` that is not the cookie's (compared in constant time): then nothing is named and the path is `/`. Another `error`; no `code`; an `iss` that is not the provider's issuer; the provider refused the code or its answer failed a check | `provider`, when the flow was the browser's own |
| `rate-limited` | the client's window of callbacks (30 a minute, of callbacks whose flow was the browser's own); an application that no rule names while the window of new applications is full | — |
| `unavailable` | the provider was not reached or answered outside its bounds; the bound of provider operations or its deadline; the registry does not hold the provider these settings name; the master switch or the provider gone in the deciding unit; a waiting application whose name was taken; a failure of the store | — |

The order after the boundary: the flow cookie and its `state`; the client's window; `error`; the `iss` parameter against the public
setting `issuer` of the provider's descriptor (no call is made for another issuer); `IdentityProvider.identify`
inside the bound of provider operations; the window of new applications; the deciding unit
(`ImperativeAccounts.providerSignIn` through `transactions.run(Derived.none)`), which gets the presented session
secret as the session it replaces. A browser does not normally send its `Strict` session cookie with the callback;
the session it held then stays until its end, a sign-out or a revocation. The page learns who is signed in from its
ordinary account read, not from the fragment. A flow cookie that is replayed with its `state` before its ten minutes
are over opens again, since no flow is stored: what ends a replay is that every callback clears the cookie in the
browser, that a provider takes a code once, and that an ID token's nonce is the flow's.

No provider is asked while a unit of work of the account storage is open, as no password is derived in one
(`UnitsOpen.providerCalls`, `UnitsOpen.callsOutside` and the guard of a suite hold it for the in-memory transport).

A failure outside every declared refusal (a connection that is lost) is turned into the outcome `unavailable` where
the effect meets Cats (`DeclarativeAccountService.signInReturn`, `SignInApi.complete`); no flow is known there, so
that redirect goes to `/`.

### Limits

`CredentialEndpoint.SsoStart` and `SsoCallback` have a window of their own in `AttemptLimiter`: 30 requests a minute
for a client, each (`SignInRequestsPerAddress`; the other endpoints keep 10): the people of an office behind one
address sign in within the same minutes, and a request here derives nothing. The callback's window is taken after
the flow cookie has opened and its `state` matched, not first as the design's R59 has it: a request that is not the
callback of a start made here is counted in no window, so a page of another site cannot spend a person's callbacks
from that person's own address; such a request reaches neither a provider nor the store, a flow comes only from
`start`, which has its window, and a replayed flow is counted before any provider is asked. `CredentialGate.provider` (through
`CredentialLimits.provider`) is a third bound with places of its own: 4 operations that ask a provider at once and 16
waiting (`ProviderConcurrency`, `ProviderQueueLength`); one beyond is refused, and an operation that has not ended 20
seconds after it got its place is cancelled (`ProviderDeadline`). Password sign-in and the derivations of signed-in
callers keep their gates. The window of new applications is the sign-up's (`CredentialLimits.signup`: 5 a day for a
client, 20 an hour in all), taken by the callback before its unit and kept only by an application that `otherwise`
made; with it full the unit runs all the same, signs in whom the rules admit, makes an application that a rule
names, and answers the one that no rule names `rate-limited` with nothing written. Every creation is bounded by the
cap of rows (`signup.maxUsers`, at most 1000), which counts accounts that provider sign-ins made too.

### Events

`AccountEvent` has a sixth allowlisted field, `provider` (the provider's configured name), absent from every event
that is not of a provider sign-in; its five-argument construction states none. It has a seventh, `declared` (the id
of the declared user that configuration assigns an identity to), in `account.sso.superseded` alone: a deleted
account leaves no other record of the user it was superseded by. The five- and six-argument constructions state
none.

| Kind | When | `target` | `outcome` |
|---|---|---|---|
| `account.sso.signed-in` | a session was given | the account | `created` when the sign-in made it |
| `account.sso.applied` | the account waits for an administrator | the account | `created` when the sign-in made it |
| `account.sso.refused` | a sign-in that reached the rows was refused | the account, when the identity has one | `denied`, `disabled`, `full`, `no-name` |
| `account.sso.failed` | the provider took the code and its answer failed a check | none | the check in lower case (`tokenshape`, `algorithm`, `keyunknown`, `signature`, `issuer`, `audience`, `expiry`, `nonce`, `subject`, `tenant`, `profile`) |
| `account.sso.superseded` | a reconciliation changed an account that nobody can sign in to, once for each account; no `actor`, since nobody acted | the account | `deleted`, `disabled`, or `admin-revoked` (a disabled account lost the administrator flag). `provider` and `declared`: the provider of the identity and the declared user it is assigned to; both absent for an account that no identity signs in to |
| `account.deleted` | an administrator deleted an account; `actor`: the administrator | the account | none |
| `account.approved` | as before | as before | `distinct` when the approval carried the confirmation that the applicant is another person than the declared user of the same name, else none as before |

An account that a reconciliation changed has its event, and a deleted account has no other record. A reply carries
the events of what its unit of work reconciled, before its own and also when it is a refusal: an approval that is
refused, the users list, `GET /admin/sign-in` (whose unit is the list's), and the callback of a declared user's
sign-in, which writes `account.sso.superseded` and then `account.sso.signed-in`. The units of an installation have
no reply. Their events go to the service's own writer of account events, those of each unit once that unit has
committed and before the next begins: to the sink the service gave `DeclarativeAccountService`, or to the function
it gives `ImperativeAccountApi.reconcile`. So a unit that fails ends the reconciliation with the events of the
units before it written, and the next reconciliation writes those of what was left. Their `clientAddress` is the
word `installation` (`AccountEvent.Installation`). A refused enabling and a refused confirmation write no event,
like every refusal without effect.

A change is left without its event only by a failure between its commit and the writer, and then for good, since
the account is at rest and no later reconciliation finds it:

- the process ends there;
- the writer fails. At an installation its failure ends the reconciliation, and is never taken for a failure of
  the unit, which would be run again;
- the store fails after the commit, as a connection that does not close. `DeclarativeAccountService` gives the sink
  the events of an installation's unit also then, where its storage says that the failure came after the commit
  (`afterCommit`). A reply of such a unit is a failure and carries no event, as it carried none of its own
  before, and `ImperativeAccountApi.reconcile` is told nothing of a commit behind a `run` that failed.

What a stranger can cause at will writes no event: `cancelled`, `rate-limited`, a missing or foreign flow, an `iss`
of the query that is not the issuer's, a code the provider does not take, a provider that is not reached,
`unavailable`. No event, fault or reply of the library holds a code, a `state`, a nonce, a verifier, a token, a
client's secret or assertion, the path of a file of one, a claim, or a subject, login, name or address that a
provider reported; `Flow`, `ProviderRequest`, `SignInStart`, `SignInReturn`, `CallbackQuery` and `ProviderConfig`
print without them. The library writes no log line of its own.

### The deciding operation

`ImperativeAccounts.providerSignIn(identity, builtFrom, previous, applications)` is the sign-in of an identity that
a provider vouched for. The caller makes the provider's calls and every check of its answers before the unit of
work; the operation derives nothing and runs with `Derived.none`. One unit decides and writes. With the master
switch off, `settings.sso` empty, the identity's provider absent or switched off, or its fingerprint other than
`builtFrom`: `not-found`, with nothing read or written. Otherwise it takes the directory's exclusion, reads the
identity row, and then takes the owners' exclusion in one call (the declared user or the account or the new
username, and the owner of the presented session).

The owner of an identity is the declared user that `sso.declared` assigns it to; else the imperative account its row
binds; else nobody. A row binds the account it names only if that account has no credentials of its own and was
created at the instant the row carries (`ImperativeAccounts.binds`): a row that a deleted application left behind
binds nobody, also after the name was taken again. For every owner but a declared user the admission rules are
judged on what the provider asserts at this sign-in (`Admission.judge`: the first rule of the list that matches
decides; `otherwise` when none does).

| Owner | Judgement | Answer |
|---|---|---|
| declared user that can hold a session | not judged | `Established`; the account that the row bound, of any status, is reconciled first ("The accounts that nobody can sign in to") |
| declared user that cannot | not judged | `Refused(Disabled)`, nothing written |
| account, disabled | any | `Refused(Disabled)` |
| account | deny | `Refused(Denied)` |
| account, active | admit, or review with an approval stored | `Established` |
| account, active | review, never approved | `Waiting` |
| application | admit | activated and `Established`; `Superseded` (application and identity row deleted) when its name was claimed since |
| application | review | `Waiting` |
| nobody | deny | `Refused(Denied)`, nothing written |
| nobody | admit or review, the cap of rows reached | `Refused(Full)` |
| nobody | admit or review, no candidate name free | `Refused(NoName)` |
| nobody | admit | an active account, `Established(created = true)` |
| nobody | review by a rule, or by `otherwise` with `applications` | an application, `Waiting(created = true)` |
| nobody | review by `otherwise`, `applications` false | `Deferred`, nothing written |

Every session it makes ends `sso.sessionLifetime` after it was made (`establishEnding`). The identity row is written
with the reported values, the judgement and `checkedAt` in every case that leaves the identity with an owner. For a
declared user it is written with `admit` and no rule: with the account and the `createdAt` it had where the
reconciliation kept that account, so that it keeps binding it, and with no account otherwise. No other write leaves
a row without an account. No judgement reads or sets the administrator flag; the three failure counters are not
touched.

The username of a new account is derived, never asked (`ProviderUsername`): from the login, else the address, else
the name the provider reported, fitted to the username pattern, `user` when none is usable; then the base and the
suffixes `-2` to `-20`, the first that no rule of the name space makes unavailable (a reserved name, a declared id
or login, a retained identity, a row of any status, a pending invitation; invitations past their end are deleted
first). It is never derived again.

`ProfileDetails` and `ListedDetails` have `ownCredentials`; for an account without credentials of its own
`totpRequired` is false, `totp` is `TotpState.Absent` (the word `none`) and `locked` is false. `AccountProfile` has
`identities`, and `ListedAccount` has `signIn: Option[ListedSignIn]` (identities and `standing`), which is present
for every account of a list exactly while provider sign-in is configured or the store holds an identity row. The
identities of an imperative account are the rows that bind it; of a declared user, the identities configuration
assigns it, each with its row's values where a row is stored. A `ListedIdentity` carries the key. The `declaration` of the users list (the object that, put into `identities` of a
declared user, assigns the identity to that user) is rendered from the settings alone: it is there for an identity
whose provider is configured, and holds the scope exactly when `ConfiguredProvider.scope`, the provider's one scope as
its descriptor stated it at the load, is empty.

### The accounts that nobody can sign in to

An identity that configuration assigns to a declared user signs in that user and nothing else. What it signed in to
before must not stay able to act beside the declared user. Two kinds of account without credentials of its own are
therefore ended, each a fact of the rows and the configuration that every unit of work derives again and no store
records:

- **superseded by D**: an identity row binds the account, and `sso.declared` assigns that row's key to the declared
  user D;
- **stranded**: no identity row binds it. Nobody can ever sign in to it: it has no password, and no operation gives
  an existing account an identity. (Releases before this one left one whenever a declared user signed in with an
  identity whose row bound an active account.)

Such an account is **at rest** when it is disabled and has no administrator flag. The **reconciliation**
(`ImperativeAccounts`) brings the others to rest, each read again under its owner's exclusion, taken with the
operation's other owners in its one `lockOwners` call:

| The account | Superseded by D | Stranded |
|---|---|---|
| pending (an application) | deleted | deleted |
| active, unused | deleted | disabled; the list says it is `deletable` |
| active, not unused | disabled, without the administrator flag, its sessions ended, its tokens revoked | the same |
| disabled, with the administrator flag | the flag is removed, nothing else | the same |
| disabled, without the flag | nothing; an administrator deletes it when it is unused | the same |

Whether an account is deleted is decided once, when it could still act: a pass after a disabling does not delete
what the first one kept, although ending its sessions is what makes it unused. A stranded account is never deleted
by the library: it is known by a row that is not there, and a store that lost its identity rows has every such
account stranded. A row with credentials of its own is never touched, nor an account whose identity is assigned to
nobody.

**Unused**: the store holds no session, no token and no indexing preference of it (`AccountSessions.holds`: a
revoked token included; a preference that is the account's own choice, an administrator's override or an epoch that
a change left, of whatever service); no imperative row names it as `approvedBy` or `createdBy` and no enrollment as
`createdBy`; and the service retains nothing under its name (`IdentityHistory.retained`). All three, always: that
nobody ever signed in to an account does not make it unused, because what is kept under a name would be the next
holder's however it came there. So the deletion of an unused account loses its row and nothing else, and leaves
nothing under its name. That rests on the service: its `retained` has to answer for every place of its own data
that keeps an account's id beyond the account's row (Haystack, Blabber). A service that cannot ask every such
place deletes no account that was active: it answers `retained` for each of them (Reins, Chronicle), or the
sessions it gives the core leave `holds` unstated (Manure). There the library deletes applications only, a
duplicate is disabled and stays listed, and the list offers no deletion. A disabling writes what `setEnabled(false)` writes and removes the flag; the identity
row is not touched and keeps naming the account, which is what says who superseded it and lets the assignment be
undone. A deletion tells the service that an account that was active stopped standing (`revokeSessions`,
`revokeTokens`, `updated`) before the row goes, and deletes the enrollments of the name and every identity row that
names it; the row goes by `deleteUser` when it is pending and by `removeUser` otherwise. The name of a deleted
account is then free again for a first sign-in; the name of an application is, as after a rejection, exactly where
the service retains nothing under it.

Where it runs, under the configuration of the core that runs it and nothing else:

| Operation | What it reconciles |
|---|---|
| a start, and a reload that changes the master switch or the assignments, of a service that gave `DeclarativeAccountService` the sink of its events; `ImperativeAccountApi.reconcile` of a service that installs its configuration itself | every such account, in units of work of at most 64 accounts (`ImperativeAccounts.reconcileIdentities`), in the order of their names, until a unit leaves none. A store at rest costs a unit two reads, no owner's exclusion and no write |
| `listUsers` (`GET /admin/users`, and `GET /admin/sign-in`, which proves its administrator by it) | one such unit, once the caller is found to be a live administrator. A caller whose own account it ended is `unauthorized`, and the unit commits. What it did not reach is listed with `superseded` and the status it still has |
| `providerSignIn` of an assigned identity | the account that the identity's row binds, of any status, before the declared user's session is made |
| `approve` | the target, when it is superseded or stranded; it is then not approved: `not-found` when that deleted it or it was disabled before, `forbidden` when that disabled it |

`setEnabled` enables no superseded and no stranded account (`forbidden`, nothing written); disabling and `setAdmin`
are as before, and a flag given to a disabled account gives nothing and goes at the next reconciliation.
`delete` removes a disabled account without credentials of its own, other than the caller's, that is unused, whether
it is superseded, stranded or neither; anything else that exists is `forbidden`, a declared user too. The
administrator's password is not asked: the account cannot act and holds nothing. An account that left something
that lasts (a token row, also a revoked one; an indexing preference; what the service retains under its name; an
approval or an invitation it gave) stays a disabled row, which keeps its name from being given to someone else.

**The name that had to avoid a declared user.** The library matches nobody by a name. It knows why a derived name
has a suffix: the *namesake* of an account without credentials of its own is the first declared user, in the order
of the declared directory, for whom the account's name is one of `ProviderUsername.candidates(n)` other than `n`,
where `n` is the user's id or login in ASCII lower case when it has the form of a username. `approve`, of an
application and of an active account that waits for review, takes `distinctFrom`: the namesake's id where the target
has a namesake, absent where it has none; otherwise `invalid`, and nothing is written. When the identity is assigned
later, the account is reconciled as above, whatever was confirmed.

`ListedSignIn` has `superseded` (`ListedSuperseded(by)`: the declared user, none for a stranded account; the
standing is then none), `namesake` (of an account that is not superseded) and `deletable` (of a disabled account
without credentials of its own: whether `delete` removes it). The standing of a declared user is `Admitted` while a
row of one of its identities is stored, whatever account that row names.

What it does not give. Nothing is merged: what a superseded account created, and its tokens, stay under its name.
A process that does not know an assignment (a release before this one, or one that still runs the configuration of
before, beside one that has reconciled) is held back by nothing in the store: it can approve an application of the
assigned identity or, where a rule admits it, make a new account for it, until the next reconciliation of a process
that knows the assignment ends that. A deployment that needs one account for a person from the first instant stops
the earlier processes first.

### An account without credentials of its own

A first provider sign-in makes an ordinary imperative row: `created_via` `signup`, a password hash that no password
matches (`Password.unmatchable()`: random bytes in the place of the derived key, nothing derived), a sealed random
authenticator secret, and `totp_last_step = Long.MaxValue` (`ImperativeAccounts.NoAuthenticator`), so that no code is
ever accepted. `StoredImperativeUser.ownCredentials` (`totpLastStep != NoAuthenticator`) is the library's one test
for such an account, and every operation that takes the account's own password or code judges by it, whatever the
row's hash is: the password sign-in answers it as a name without an account (`401`, one derivation that is
discarded, nothing counted); `redeemReset` answers `not-found` and writes nothing; `changePassword`, `replaceTotp`,
`setTotpRequired` and the proof of an administrator (`setAdmin`, `issueReset`, the indexing override) end
`proof-rejected`; `issueReset` refuses it as a target (`403`). `recover` accepts no code and counts on the recovery
counter. `changeEmail`, `setEnabled`, `setAdmin` by another administrator, `approve` and `reject` work, but for
what "The accounts that nobody can sign in to" says of an account that is superseded or stranded. `approve`
also takes an active account without credentials of its own that no administrator has approved: it stores the
approver and changes nothing else. `reject` deletes every identity row that names the application.

### Providers

A provider of sign-in is an `IdentityProvider`, made from a provider's `settings` by an `IdentityProviderKind`. A process
has the kinds of its graph. `IdentityProviders.production` binds `oidc` and `github`, the real transport and the
registry; `IdentityProviders.module` includes it and adds, in the mock world (`World.Mock`), the kind `dummy` and the
in-memory transport. A production command takes its registry from `IdentityProviders.resource`, which builds
`production` under `World.Real` in a graph of its own: the `dummy` kind is not in that graph, so no configuration and no
activation selects it. A suite builds `IdentityProviders.module ++ new ModuleDef { make[MemoryHosts].fromValue(…) }`
under `World.Mock` with `CatsIOInjector`, and replaces `Clock`, `OidcTiming`, `TransportBounds` or `GithubEndpoints`
with `overriddenBy` where it needs a controlled clock, short bounds or a fixture
(`src/test/…/sso/ProviderWorld.scala` is that construction).

The registry (`SignInProviderRegistry`, bound as `SignInProviders`) keeps one instance for each provider name.
`provider(name, kind, settings, secrets)` builds an instance, which reads the secret files, and answers the instance it
already holds when the fingerprints are equal; otherwise the new one replaces it. So the discovery document and the
key set of an `oidc` provider outlive a reload that changed nothing. A build that is refused leaves the held instance.
A fault of `provider` names its member inside the provider's entry of the configuration: `kind` (with the kinds the
process has) for an unknown kind, `settings` or `settings.<path>` for what the kind refuses (`settings.endpoints.token`,
`settings.organisations[1].id`). A fault never holds a value.

Calls to a provider go through `ProviderTransport`. `JdkProviderTransport` is the JDK's `HttpClient`: HTTP/1.1, `https`
only, no user information in a URL, no redirect followed (a `3xx` is the answer), the proxy of the JDK's default
selector, connect within 5 s, the whole answer with its body within 10 s and 256 KiB (`TransportBounds.Production`).
It keeps one client for each trust it was asked with (the system's anchors, or the certificates of one `caFile`), the
eight used last, and closes them with its `Lifecycle`. `MemoryProviderTransport` answers from `MemoryHosts` (an
authority to a function `ProviderRequest => ProviderResponse`) with the same refusals and the same bound on a body; its
controls are `requests`, `failNext` and `observe`. Neither logs anything, and a `ProviderRequest` prints without its
headers and form.

**The kind `oidc`.** Authorization code flow with PKCE (`S256`) and an ID token signed with RS256, verified on `java.security`. The settings
are the table of the design's section 5.3. An absent member, a `null` and, for `claims`, `asserted` and
`authorizationParameters`, an empty object mean the same. A member of `claims` that is not given keeps its default;
`asserted` is merged into the default map by attribute name: an attribute it names takes the place of the preset's of
that name, and every other attribute of the preset stays, so a rule on a preset's attribute keeps matching when a
deployment adds another. The bound of 16 attributes is on the merged map, which the descriptor shows. Under a preset `claims.subject` and
`claims.scope` are refused: a preset states what identifies a person at its issuer.

The discovery document and the key set are kept 24 hours. A token whose `kid` is not in the kept set makes one more
fetch, at most one in 60 s for a provider. A key is used when it is RSA, for signatures, of at least 2048 bits, and
its id is carried by no other key; a set of more than 32 keys is refused whole. The checks of a token are made in the
order of `ProviderCheck`. The access token is not used. A configured attribute that the token leaves unread (another
type, `null`, more than 256 values, a value over 255 characters, `_claim_names` naming the claim, `hasgroups` for
`groups`) ends the sign-in as `Rejected(Profile)`; an absent claim and an empty list assert nothing.

The client authenticates with `basic`, `post` or `assertion`. The secret is read at load and is part of the
fingerprint. The assertion is read from `clientAssertionFile` at every code exchange and never at load: the file
enters the fingerprint by its path. It is sent only when it is three base64url segments whose payload has an `exp`
ahead of the clock and an `aud` that is, or holds, `clientAssertionAudience`; otherwise the exchange is `Unavailable`
and no request is made.

**The kind `github`.** For an OAuth app of github.com. The identity is (`github.com`, the numeric user id). With `organisations` configured it
asks for the scope `read:org`, refuses a token that was not granted it (`Rejected(Profile)`), and asks
`GET /user/memberships/orgs/{login}` for each: `200` with `state: active` and the configured numeric id asserts
`organisation` with the configured login; `404`, and `200` with `state: pending` and the configured id, assert nothing;
any other answer ends the sign-in as `Unavailable`. `GithubEndpoints` (the two base addresses and the trust) is a value
of the graph, `GithubEndpoints.Public` in production.

**The kind `dummy`.** `people: [{id, scope, subject, login, name, email, asserted}]`. `authorization` answers the redirect address with the
first person's id as `code`; `identify` answers the person whose id is the code. It calls nobody.

**The files of provider sign-in (`DigestReader`).** `clientSecret(path)`: 1 to 512 printable ASCII characters without white space and at most one final line feed.
`trustAnchors(path)`: at most 64 KiB of PEM that holds at least one certificate. `clientAssertion(path)`: three
non-empty base64url segments and at most one final line feed, within 8192 bytes. Each answers none for anything else.
A kind receives only the reader, so `SignInSettings.load` gives the registry `secrets.within(keyFiles)`: the three readers and
`admitsPath` (which opens no file) then refuse a path the policy does not admit. The mock world's reader answers the
three from its synthetic entries (`Synthetic.withCredential`).

**Known limits of the key cache.** Of two sign-ins that arrive together right after an issuer rotated its key, both
find the key unknown and one fetches the new set; the other may be refused, and a second attempt succeeds. An issuer
that sends no `kid` and rotates its only key cannot sign anybody in until the kept key set ends (up to 24 hours);
the three issuers this was built for all send a `kid`. A refusal of that kind is the outcome `failed`, which the page
offers to try again.

### Upgrading and going back

- A store gains the identities without a new version of a schema or layout; an older release neither reads nor needs
  them. A suite or a tool that empties the account tables of a PostgreSQL database by name names
  `ponygirls_account_identities` too.
- An older release lists an account that a provider sign-in made as a sign-up account and cannot sign it in. **Once
  provider sign-in is on, no credential reset is issued from an older release for such an account**: redeemed there,
  it gives the account a password that this release never accepts and a session without an end that this release
  does not end. The remedy is to disable the account, which ends its sessions and tokens.
- Provider sign-in switched off again leaves the accounts as rows without a way in; their sessions run to their end,
  and an administrator disables an account to end them at once. Switched on again, the identities are where they
  were. A provider removed while a rule or a declared identity names it is a configuration fault.
- An older release that is given a configuration with the block either ignores it or refuses to start, by how
  strictly it reads its configuration: going back, the block is removed first.
- The reconciliation adds no table, column, kind, collection or layout version, and writes no row of a new shape:
  the first start of this release on a store is the repair of what the releases before left, and a release before
  starts on a reconciled store and reads every row of it. It finds a deleted account as no row, with no identity row
  that names it, so that the assigned identity is listed under its declared user without values, like one that has
  not signed in; and a superseded account as a disabled row without the administrator flag, with the identity row
  that binds it. A row without an account is written in one place only, a declared user's sign-in, with `admit` and
  no rule, as the releases before write it.
- What a release before does not keep, having none of the guards: an administrator can enable a superseded account
  there (nobody can sign in to it all the same; where tokens are gated and not revoked, its tokens authenticate
  again), an application of an assigned identity can be approved, and a declared user's sign-in writes the identity
  row with no account, which strands the account for good. The next start of this release reconciles what was left.
- The tokens and sessions of a superseded account that is kept stop at the first start of this release, or at the
  reload that brings the assignment; whatever runs with such a token fails until the person issues one as the
  declared user.
- A wrong assignment (another person's subject under a declared user) deletes that person's unused account at the
  next start or reload and disables a used one. The disabling is undone by correcting the configuration and enabling
  the account; a deleted account is made again by the person's next sign-in and needs a new approval.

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

Unauthenticated (they ignore `X-Account-Actor`); **X** = M, provider sign-in configured, the dispatcher present and
the named provider switched on ("Provider sign-in"):

| Method/path | Exists | Input | Output | Failures |
|---|---|---|---|---|
| POST `/sso/{provider}/start` | X | `{returnTo}`, from the sign-in origin | `{location}` plus the flow cookie | 404; 403 `forbidden` (another origin); 429; 400 `invalid` (the body, the return path); 503 |
| GET `/sso/{provider}/callback` | X | query `code` and `state`, or `error` and `state`; optional `iss`; the flow cookie; its own boundary, which takes a navigation from another site | `303` to `<path>#account-sso=<outcome>[&provider=<name>][&user=<username>]`, the flow cookie cleared, the session cookie for `ok` | 400, 401, 403, 404 as JSON only where the boundary refuses or the route does not exist |
| GET `/policy` | M | none | `{signup,approval,enrollment,reset,issuer,username:{pattern},password:{minLength,maxLength},totp:{algorithm,digits,period,secretBytes}}`; while provider sign-in is configured also `providers:[{name,label}]` (those switched on, in configuration order) and `passwordForm:"shown"\|"folded"` | — |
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
| GET `/profile` | M | none | `{user,source,admin,email,totp:{required,state:"ok"\|"unavailable"\|"none"},manage:{email,password,totp,users,enrollment,reset}}`; for an account that has an identity of provider sign-in also `identities:[{provider,label,login,name,checkedAt}]` | any; declarative: `email:null`, `state:"none"`, `manage.email/password/totp:false`; an account without credentials of its own: `state:"none"`, `manage.password/totp/reset:false` |
| POST `/profile/email` | M | `{email}` | `{ok:true}` | imperative self |
| POST `/profile/password` | M | `{currentPassword,newPassword}` | `{ok:true}` plus a replacement session cookie; other sessions deleted | imperative self |
| POST `/profile/totp` | M | `{currentPassword,totpSecret,totpCode}`, plus `currentTotp` exactly while TOTP is required | `{ok:true}` | imperative self |
| POST `/profile/totp-required` | M | `{required,totp}` | `{ok:true}`; enabling deletes the other sessions | imperative self |
| GET `/admin/users` | M | none | `{users:[{id,login,displayName,type,source,status,admin,email,createdAt,createdVia,createdBy,approvedBy,totpRequired,totpState,locked,pendingEnrollment}]}`; while provider sign-in is configured or the store holds an identity row, each user also has `identities:[{provider,scope,subject,login,name,email,checkedAt,outcome,rule,declaration}]` (`declaration`: `{provider,subject}` and `scope` for a provider without one scope; absent for a provider that is not configured), `standing` (`"admitted"`, `"approved"`, `"waiting"`, `"denied"` or `null`) and `credentials` (`"own"`, `"none"`, `null` for a declared user), and may have `superseded`, `namesake`, `deletable` (below). The unit reconciles before it lists | admin |
| GET `/admin/sign-in` | M, in a service that has the sign-in dispatcher | none | `{origin,sessionDays,otherwise,passwordForm,providers:[{name,kind,enabled,label,redirect,settings:[{name,value}],keysFetchedAt}],rules:[{name,provider,everyone,asserted:[{attribute,values}],identity,outcome}],switches:{signup,approval,enrollment,reset}}`: read-only, what a provider's descriptor makes public and no secret or path of one; `identity` is `null` or `{subject}` with `scope` for a provider without one scope; without provider sign-in the first four are `null` and the lists empty | admin: `401`, `403` as `/admin/users` |
| POST `/admin/users/{id}/approve` | M | `{}` or `{distinctFrom}` | `{ok:true}` | admin; pending target; 409 if the name is now claimed; 400 `invalid` when the target has a namesake and `distinctFrom` is not its id, or has none and the member is there; 404 `not-found` or 403 `forbidden` for a superseded or stranded target |
| POST `/admin/users/{id}/reject` | M | `{}` | `{ok:true}`; the application is deleted | admin; pending target |
| POST `/admin/users/{id}/enabled` | M | `{enabled}` | `{ok:true}` | admin; imperative target other than self; 403 `forbidden` when enabling a superseded or stranded account |
| POST `/admin/users/{id}/delete` | M | `{}` | `{ok:true}` | admin; a disabled account without credentials of its own, other than the caller's, that is unused; 403 `forbidden` otherwise, 404 `not-found` for no row |
| POST `/admin/users/{id}/admin` | M | `{admin,currentPassword}` | `{ok:true}` | admin; imperative target other than self; fresh proof |
| POST `/admin/users/{id}/reset` | M | `{currentPassword}` | `{enrollment,code}` | admin; active imperative target other than self; fresh proof |
| GET `/admin/enrollments` | M | none | `{enrollments:[{id,username,kind,createdBy,createdAt,expiresAt}]}` (invitations only while E) | admin |
| POST `/admin/enrollments` | E | `{username}` | `{enrollment,code}`; replaces a pending invitation for the name | admin |
| POST `/admin/enrollments/{id}/revoke` | M | `{}` | `{ok:true}` | admin |

Members of a user of `GET /admin/users` for the accounts that nobody can sign in to ("The accounts that nobody can
sign in to"). Like `identities`, `standing` and `credentials` they exist only while the list has the part of
provider sign-in. Each is absent where it does not apply, and never `null`: the page refuses a list that holds one
as `null`.

| Member | Present for | Value |
|---|---|---|
| `superseded` | an account without credentials of its own that is superseded or stranded | `{"by": "<id of the declared user>"}`; `{"by": null}` for a stranded one. With it `standing` is `null`, and an identity of the account has no `declaration` when configuration assigns it |
| `namesake` | such an account that has a namesake and no `superseded` | the id of the declared user |
| `deletable` | a disabled account without credentials of its own | `true` when it is unused, so that the deletion removes it, else `false` |

A user with `superseded` is disabled once the reconciliation has reached it; the list's unit reconciles at most 64
accounts, and on a store with more the rest are listed with `superseded` and the status they still have. A superseded
account as the list gives it, and an application with a namesake (the members that matter here):

```json
{"id": "alice-2", "login": "alice-2", "displayName": "alice-2", "type": "human", "source": "imperative",
 "status": "disabled", "admin": false, "email": "alice@example.org", "createdAt": "2026-12-29T10:00:00Z",
 "createdVia": "signup", "createdBy": null, "approvedBy": "alice", "totpRequired": false, "totpState": "none",
 "locked": false, "pendingEnrollment": null,
 "identities": [{"provider": "corp", "scope": "tenant-one", "subject": "subject-of-alice", "login": "alice",
   "name": "Alice", "email": "alice@example.org", "checkedAt": "2026-12-30T08:00:00Z", "outcome": "admit", "rule": null}],
 "standing": null, "credentials": "none", "superseded": {"by": "alice"}, "deletable": false}

{"id": "bob-2", "status": "pending", "source": "imperative", "credentials": "none", "standing": "waiting",
 "namesake": "bob", "identities": [{"provider": "corp", "subject": "subject-of-bob", "login": "bob",
   "declaration": {"provider": "corp", "subject": "subject-of-bob"}, "outcome": "review", "rule": null}]}
```

`POST /admin/users/bob-2/approve` with `{"distinctFrom": "bob"}` answers `{"ok": true}`; with `{}` it answers
`400 {"error": {"code": "invalid", "message": "invalid"}}` and writes nothing.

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
inspection and redemption, and 30 for each of the start and the callback of provider sign-in; 5 successful signups per client and day and 20 per hour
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
clientAddress, provider, declared` (`provider`: of a provider sign-in alone; `declared`: of `account.sso.superseded` alone); events never contain secrets, e-mail addresses, codes or bodies.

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

Provider sign-in. The flow and the wire are held by: `FlowSealSuite` (the seal of the flow cookie); `SignInSettingsSuite`
(each refusal of the loader with its member, that a refused block builds no provider, and the key-file policy on the
three files of a provider); `SignInDispatcherSuite` (the dispatcher over a registry of a mock world, with `oidc`
against `TestIssuer` on the in-memory transport and the kind `dummy`: the outcomes and their events, what a callback
that is not the browser's own is answered, the windows, the bound of provider operations and its deadline, a provider
replaced by a reload, and that every provider call is made with no unit of work open); `CallbackQuerySuite` (the
callback's query as a text); and the cases of `AccountPlaneContract` on the four stores (the two routes and their
boundaries, the cookies of both security classes, each outcome's redirect, the additions to `/policy`, `/profile`
and `/admin/users` with the answers of before beside them, `/admin/sign-in`). The accounts that nobody can sign in
to are held by `ProviderSignInContract` and `ImperativeAccountContract` on the four stores (the reconciliation, its
bound, `removeUser`, `holds` with the indexing preference, each thing that keeps an account from being deleted) and,
for a PostgreSQL database without the preferences' table, by `PostgresSessionsWithoutPreferencesSuite`; by `ProviderSignInRaceSuite`, `ClickHouseProviderSignInRaceSuite` and
`PostgresSignInExclusionSuite` (the reconciliation beside a sign-in, a token issue and a password sign-in);
`ImperativeAccountApiSuite` and `SignInDispatcherSuite` hold the route of a deletion, the confirmation of an
approval, the three members of the list and the events of a reply that reconciled, a refusal's too; and
`AccountPlaneContract` on the four stores holds the reconciliation at an installation with and without the sink, a
reload in the two ways a service publishes (in the callback of `reloaded`, and once it has returned), a reload after
a reconciliation that failed, the unit that read other assignments than the installed ones, and
`ImperativeAccountApi.reconcile` with the unit after the first failing: the writer has the first unit's events then.
`ServiceCallersContract` holds what an observed service is told: the account that an installation's unit ended,
before the reload is published; the lifecycle and the sink after a unit that committed and whose connection did not
close; the installation that a failing sink fails; and the declared accounts of a reload whose reconciliation
failed, at the reload after it. That a session of a provider sign-in ends at its end is held through the plane
where the leg moves the store's clock (the in-memory leg), and on the four stores by `AccountRulesContract` and `ProviderSignInContract`. `ProviderTransportContract` runs on the memory transport and on the JDK's client against `TlsHosts` (a loopback
`HttpsServer` with a certificate that `keytool` makes). `OidcProviderSuite` and `GithubProviderSuite` run over the
memory transport under a controlled clock, and their first case also over the JDK's client. `SignInProvidersSuite`
holds the registry and the absence of the `dummy` kind from a production command; `ProviderSettingsSuite` each refusal
of settings with its member; `FileProviderFilesSuite` and `SyntheticProviderFilesSuite` the three readers.

A service's suites take the in-memory implementations from the main sources (an ordinary dependency on `serviceAuth`).
`FastPasswordHasher`, a salted SHA-256 in the `Password` text format, stays in the test sources: it is no production
hasher, and it is used on both stores (Manure's suites, sbt `test->test`).
