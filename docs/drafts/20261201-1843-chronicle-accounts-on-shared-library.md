# Chronicle's credential store on the shared account library: the design

Status: design only, for owner decision Q273 (option 2: "The whole credential store on the shared library, accepting
the schema change in the other three services and either building around or accepting the behaviour differences
listed"). The decision is applied here, not reopened. No code, test or other document was changed; nothing was built,
run or measured, and no service or database was contacted.

## 0. How to read this

- **R** marks a statement read in a file, with `path:line`. Without a prefix a path is of this worktree at `4229b3b1`
  (the integration branch `agent/storage-ports`). **AP:** is the slice in review that moves the password derivations
  out of the units of work (`.worktrees/wt-ponygirls-account-derivations` at `1869f8ca`, branch
  `agent/account-derivations`): the shared port "as it will be". Its paths start at `shared/`.
- **H** marks a statement about Chronicle's tests that a read-only helper read from this checkout at my brief; I
  checked the totals and the line numbers of `AccountHttpCharacterisationTest`, not every line.
- **I** marks an inference: it follows from what was read and was not itself observed.
- **D** marks a decision of this design, **P** a proposal the owner can veto.
- Suites: AHT `AccountHttpTest`, AHC `AccountHttpCharacterisationTest`, AAT `AccountAuthorityTest`, STT
  `StaticTokenTest`, TVT `TokenVisibilityTest`, PBS `PersistentBrowserSessionTest`, RAT `RunAuthorizationTest`, BWS
  `BrowserWebSocketTest`, LAH `LoginAttemptsHttpTest`, JOH `JobOperationsHttpTest`, ORA `OwnerReindexActionsTest`, ALT
  `ArchiveLifecycleTest`, AET `AccessEpochsTest`; all under `chronicle/server/src/test/scala/chronicle/`.
- "The library" is `shared/service-auth` with `shared/service-auth-clickhouse`; "the other three" are Haystack,
  Manure and Blabber.

What the comparison of 2026-12-01 17:10 UTC found (`docs/drafts/20261130-1135-storage-ports-plan.md:652-661`), checked
again:

| Finding | Checked |
|---|---|
| `ch_users` is the target of 12 foreign keys | R `chronicle/migrations/001.sql:3-9,11` (8), `004_collector_progress.sql:2`, `007_owner_profiles.sql:12`, `012_reindex_cohorts.sql:2`, `025_uploads.sql:7`. Two of the 12 are those of `ch_sessions` and `ch_tokens` |
| 12 statements outside the account code read `ch_users` | R `Activity.scala:145`, `IndexProfiles.scala:37,40,50,83`, `ClaimOrder.scala:108`, `RetryFailedJobs.scala:31`, `CollectorProgress.scala:12`, `Database.scala:262,434,449`, `ExpressionHints.scala:171` |
| 34 statements name `ch_sessions` or `ch_tokens`, 17 each, 8 join `ch_users` | R `ch_sessions`: `Auth.scala:69,74,75,79,80,88,89,106,161,208,214,228,232,259,441`, `PostgresLifecycle.scala:93,105`. `ch_tokens`: `Auth.scala:224,237,266,267,269,274,275,276,366`, `StaticTokens.scala:33,35,39,42,45` (two statements),`47,50`. With `ch_users`: `Auth.scala:75,79,80,208,224,366`, `PostgresLifecycle.scala:93,105` |
| `currentBrowser` is re-checked at 13 call sites | R `RunAuthorization.scala:27`, `Auth.scala:239,250,253,260,313,323,336,345,355`, `Application.scala:27,37`, `RawStream.scala:55` |
| about 69 places of raw SQL in nine suites, three lock cases | H 100 lines in 30 test files name one of the two tables: 32 resets (`TRUNCATE`) in 25 files, 38 that set state up, 21 that assert on rows, 6 others (four match the text of a statement), and 3 lock statements (PBS:164, AHT:207, AHT:301) which five test sites use (PBS:177, 196, 243; AHT:170, 294). The 68 lines that are not resets are in 14 files |

## 1. The target

After the move, on every store (R for what exists, D for what changes):

**Rows in the library's stores** (PostgreSQL: the shared tables, created in Chronicle's database as they are in the
other three; R AP:`shared/service-auth/src/main/scala/ponygirls/auth/AccountSql.scala:12-29`):

- every browser session, of declared and of imperative users: `ponygirls_account_sessions` (id, owner, digest, the
  identity of the password it was made with, and, new, an end);
- every token, issued and configuration-managed: `ponygirls_account_tokens` (id, owner, digest, name, creation time,
  revoked, and, new, its scopes and whether configuration manages it);
- the fingerprints of the declared directory: `ponygirls_account_users` (new in Chronicle's database);
- imperative users and enrollments, indexing preferences: as today (R `PostgresLifecycle.scala:74,87`).

**Rows that stay Chronicle's**:

- `ch_users`, unchanged in columns and trigger, as the projection of the directory: one row for each user that was
  ever declared or active, with `enabled`, written in the unit of work of the account change it mirrors. Ten foreign
  keys remain (groups, members, invitations, receipts, sources, ingest receipts, collector progress, owner targets,
  reindex cohorts, uploads); the 12 statements above keep reading it;
- `ch_owner_targets`, `ch_groups`, `ch_members`, `ch_invites`, `ch_mutations` (its `token uuid` column stays a plain
  value; R `chronicle/migrations/030_operate_jobs.sql:1-6`), `ch_ingest_receipts`;
- `ch_security_epoch` with both counters. PostgreSQL advances the security epoch by triggers as today: those of
  `ch_sessions` move to `ponygirls_account_sessions` in Chronicle's database, the others stay
  (R `chronicle/migrations/009_transient_security_epoch.sql:18-57`, `020_persistent_sessions.sql:7-19`).

**Deleted from Chronicle**: `ch_sessions`, `ch_tokens` and their three triggers; the 34 statements; the class
`AccountStore` over `ch_sessions` (R `Auth.scala:65-118`), the configured login's own verification and insert
(`Auth.scala:153-163`), the session and token statements of `Auth` (`:205-293`, `:365-368`, `:441`), the row locks of
`lockBrowser` (`:256-262`) and the table locks (`:266`, `:274`, `StaticTokens.scala:33`), `StaticTokens.reconcile`
(`StaticTokens.scala:31-52`; the reading of the token files, `:11-30`, stays), `PostgresLifecycle.scala:93,104,105`.

**Calls of the library** (each in Chronicle's own unit of work: its `db.transaction` on PostgreSQL, its unit in
memory, a unit of the engine on ClickHouse):

- resolving a session or a token to an identity, and every re-check of one (the 13 sites): the library's reads,
  and beside each Chronicle's own gate that the projection row is enabled (section 3, row 28);
- the sign-in of a configured user: the library's declared sign-in, with its derivation outside the unit (this is
  the Q266 change reaching Chronicle's own login, which the plan's open point left to the owner,
  R `docs/drafts/20261130-1135-storage-ports-plan.md:742-744`); the sign-in of an imperative account: the shared core
  over the library's sessions (today over Chronicle's, R `Auth.scala:188-191`);
- sign-out, token issue, revoke and list, the installation of the declared directory and of the configured tokens
  at a start: the library's operations;
- Chronicle's own writes that belong to an account change (the projection into `ch_users`, the owner target of a
  new account, the security epoch on the stores that have no triggers) through the hook of section 2.8.

Chronicle keeps its HTTP boundary, cookie, statuses, messages, the legacy routes, typed scopes on the wire
(`TokenInfo`, R `chronicle/models/chronicle.baboon:96`), the reading of its token files and the rules of its scopes.
It does not use `DeclarativeAccountService` or `AccountPlane` (the record of stage 5 says why its pipeline stays,
R `docs/drafts/20261127-1800-account-http-deduplication.md:616-630`).

## 2. The library's extensions

Per-service choices are one value, `AccountRules`, given where a service builds its account storage. The entry points
the other three call today keep their signatures and mean `AccountRules.standard`, which is today's behaviour, so no
line of their main sources changes (D; the library's own convention is "no default: each service states its choice",
R AP:`shared/service-auth/README.md:301`, `DeclarativeAccounts.scala:79`; the existing signatures are that statement
for the three). Names of new things are working names.

What the other three see is the same for every extension below unless a row says otherwise: **their rules are the
standard ones, their behaviour does not change, and their tables gain three columns** (section 5).

### 2.1 Token attributes: scopes, opaque to the library (D)

- **Port sentence.** An issued or managed token carries the list of scopes it was given, one to sixteen distinct
  non-empty texts without control characters, kept in order and answered unchanged by `tokens`, `issue` and the read
  of a bearer. The library compares no scope and derives no right from one: which lists a service admits, and what
  each grants, is the service's (`AccountRules.scopes` admits or refuses a requested list before the unit writes).
  `AccountScopes.Api` is the list of a service with one authority.
- **Why opaque and not typed.** (1) The library's token value and the account protocol already carry scopes as texts
  (R AP:`shared/service-auth/src/main/scala/ponygirls/auth/Account.scala` `AccountToken.scopes: Vector[String]`,
  `DeclarativeAccounts.scala:46-47`). (2) Chronicle's job-operation right is on purpose no value of its typed `Scope`:
  it exists only where scopes are texts (R `JobOperations.scala:12-15`, `Auth.scala:244-247`; H JOH:133 "no typed
  value carries it"). One list of texts is the only form in which the three typed scopes and that right already live
  together. (3) A typed form would put a service's enumeration into the shared module and change it whenever a
  service adds a scope.
- **Chronicle.** A token's list is its typed scopes in the order given, then `OperateJobs` when it has the right:
  exactly what the account plane answers today. The rules stay in Chronicle (`JobOperations.scopes`,
  R `JobOperations.scala:19-25`): Raw and OperateJobs require Read, OperateJobs only on the opt-in header.
- **PostgreSQL.** `ponygirls_account_tokens.scopes text[] NOT NULL DEFAULT '{api}'`. **In memory.** A field of the
  token row. **ClickHouse.** A field `scopes` (an array of texts) of the token body; layout 2 (section 9).

### 2.2 The id of a token (D)

- **Port sentence.** A token's id is a text unique among the store's tokens. An issued token's id is made by the rule
  the service states: `TokenIds.Prefixed` (`issued-` and a random UUID, the standard) or `TokenIds.Uuid` (a random
  UUID in its canonical text). The library never reads an id's form.
- R the library makes the id in one place and parses it nowhere in its main sources (AP:`Accounts.scala:210`; the
  only other uses of the prefix are comments and tests).
- **Chronicle** states `Uuid`. So `TokenInfo.id` stays a `uid`, `ch_mutations.token` stays a `uuid`, the CLI's and the
  Nix module's UUID rules hold (H `chronicle/cli/src/account.ts:18`, `nix/nixos/chronicle.nix:93`), and an existing
  token keeps its id through the migration.
- **Stores.** No change: the id is a text key on all three. Sessions keep the library's `session-` ids; Chronicle
  shows a session's id nowhere (today it uses the digest as the id, R `Auth.scala:116`).

### 2.3 The fate of a disabled owner's tokens, a policy (D)

- **Port sentence.** `DisabledOwnerTokens.Revoked` (the standard): an installation revokes the issued tokens of every
  owner of its scope that is not eligible, and so does the core when an administrator disables an imperative
  account; they stay revoked. `DisabledOwnerTokens.Kept`: neither revokes; the tokens stay as they are, a bearer of
  one is refused while its owner is not of standing, and authenticates again once it is.
- R the two places are AP:`Accounts.scala:106` (the installation) and `ImperativeAccounts.scala:583` through
  `AccountSessions.revokeTokens` (AP:`ImperativePorts.scala:66-67`, whose comment already names Chronicle's case).
  The refusal while the owner is not of standing needs nothing new (AP:`Accounts.scala:188-192`).
- **Chronicle** states `Kept` (pinned: H AHT:410, line 450; STT:26, line 52; JOH:234).
- **Stores.** No change of rows.

### 2.4 A session's end (D; P1 in section 10 offers to retire it instead)

- **Port sentence.** A session may carry an end. It is live only before its end by the store's clock; an installation
  that sweeps (2.9) removes the sessions past their end. No operation of the port sets or moves an end: a session
  made by a sign-in has none.
- **Why so little.** No code of Chronicle writes an end (R `Auth.scala:79,161` insert none; no `UPDATE ch_sessions`
  exists in the main sources), the read-only production check of 2026-11-18 found none
  (R `docs/drafts/20261118-1100-legacy-data-retirement.md:49`), and the declared accounts' contract says there is no
  session timeout (R `docs/drafts/20261115-0015-declarative-service-accounts.md:33-38`). But the column's meaning is
  current (R the same retirement plan, `:464`, `:536`), `chronicle/CONTRACT.md:9` states it, and about twenty cases set an
  end by SQL (H PBS:60, 177, 196, 225, 243, 262; RAT:165, 190; BWS:198, 518; ORA:122, 263), several of them only to
  make a session stop mid-operation.
- **The clock.** `AccountRepository.now`, the store's time, asked only when a session that has an end is judged:
  PostgreSQL `SELECT clock_timestamp()` on the unit's connection (as today's `liveSession`, R `Auth.scala:113`), the
  rows' clock in memory, the unit's stamp on ClickHouse. A store whose sessions have no end never asks, so the other
  three run no new statement (I).
- **PostgreSQL.** `ponygirls_account_sessions.expires_at timestamptz` (nullable). The trigger that advances
  Chronicle's epoch when an end is set, moved earlier or changed after it passed is Chronicle's, on that table in its
  own database (section 4.1); only an operator's SQL can fire it. **In memory.** A field. **ClickHouse.** A field
  `expires` (an instant or `null`) of the session body; the module's sentence "nothing here is judged by the engine's
  clock" (R AP:`shared/service-auth-clickhouse/README.md:105-113`) gets this one exception.

### 2.5 Configuration-managed tokens: rows in the library (D)

- **Decision.** Managed tokens are rows of the library's token store, beside issued ones, marked `managed`.
  Chronicle does **not** adopt the library's digest files (`ConfiguredTokens`,
  R AP:`shared/service-auth/src/main/scala/ponygirls/auth/boundary/Declared.scala:53-102`), and the other three keep
  them: their managed-row set is empty.
- **Why rows.** With rows, four pinned rules hold without a second mechanism: one limit over both kinds is the count
  of one owner's rows (2.6); the creation time survives a rotation (H STT:26, line 49); a start by one process takes
  effect for every process on the store, because the store and not the process's memory holds the token; a bearer of
  either kind is one lookup. The digest files answer from the process's configuration: they keep no creation time
  (they list `None`, R AP:`Declared.scala:102`) and a token removed by a start stays valid in every other process
  until it restarts. Building those around digest files needs rows again. The cost of rows in the library is one
  operation, one repository call and two fields (below).
- **Port sentence.** The installation takes the managed tokens with the declared directory (the part is called
  `installManaged` below), under the directory's exclusion and, in the installation's one call of the lock order, the
  exclusion of every owner it changes: each token of the list is added, or written again with its digest, name and
  scopes, its creation time kept, and is active; a managed token that the list no longer has is removed; issued
  tokens stay. Refused `config` before any write: an id or a digest that an issued token holds, two of the list
  with one id or one digest, an owner whose active issued tokens and managed tokens together exceed the limit.
  `revoke` refuses a managed token (`forbidden`). A managed token is never revoked or pruned; while its owner is not
  of standing it is refused as an issued one is.
- R this is `StaticTokens.reconcile` (`StaticTokens.scala:31-52`) said over the library's rows; pinned by H STT:26
  (source, immutability, creation time, the three collisions, the removed mapping), TVT:45, AHT:104-109, ALT:213.
- **What happens to today's secrets: nothing.** The token files keep holding the secrets; Chronicle reads them at a
  start as today and passes digests (R `StaticTokens.scala:11-30`; a file's digest is the library's own function,
  R `Core.scala:28`). No file, no Nix option and no collector changes. A configured secret may be outside the
  library's canonical form (Chronicle admits 43 to 1024 characters of `[A-Za-z0-9_+/.=-]`, R `StaticTokens.scala:19`;
  the library looks up only 43 characters of base64url that decode to 32 bytes, R AP:`Account.scala:48-51`,
  `Accounts.scala:190`). So `AccountRules.bearerForm` says which presented values are looked up at all: `Canonical`
  (the standard) or the service's predicate; Chronicle gives the one of its token files. A lookup is by SHA-256
  digest whatever the form, so the wider form admits nothing that has no row (I).
- **PostgreSQL.** `ponygirls_account_tokens.managed boolean NOT NULL DEFAULT false`; one more repository call
  (`updateToken`). **In memory.** A field. **ClickHouse.** A field `managed` of the token body.

### 2.6 The limit over both kinds

- **Port sentence.** An owner holds at most 100 tokens that are not revoked, issued and managed together: an issue
  beyond it is `invalid`, an installation beyond it is refused `config`.
- R with managed tokens as rows the issue's count already covers both (AP:`Accounts.scala:208`,
  `repository.tokens(owner).count(!_.revoked)`); the two limits are the same number (AP:`Accounts.scala:223`,
  `Core.scala:44`). Pinned: H TVT:39, 45, 52. No rule value is needed.

### 2.7 What a sign-in does to the presented session

- **No extension.** The declared sign-in and the core take the presented secret as an argument and end that session
  only when one is given (R AP:`Accounts.scala:154-170`, `DeclarativeAccounts.scala:187`). Chronicle passes none for
  a configured user (the presented session stays valid: H AHC:339, lines 349-350; R `chronicle/CONTRACT.md:21`) and
  the presented one for an imperative account (R `Auth.scala:77-82,142-152`; no test pins it, H).

### 2.8 A hook inside the unit of work (D)

Two things together are the hook.

**(a) The unit is the service's.** The library's operations run in a unit of work the service opens, beside the
service's own writes: on PostgreSQL on the service's connection (R the building blocks take the caller's
`Connection`, AP:`AccountSql.scala:7-9`, `ImperativeAccountSql.scala:41-46`); on ClickHouse over the view of a unit
the service runs (R AP:`ClickHouseAccounts.scala:8-11,46`: "a service that commits its own rows ... and the accounts'
together"); in memory over rows the service's unit owns, which needs the public facade that slice G3 was to add
(R `docs/drafts/20261130-1135-storage-ports-plan.md:124`). An installation with the service's own rule in the
installing unit exists on all three (R AP:`DeclarativeAccounts.scala:251-255`, `RepositoryAccountStore.scala:75-80`,
AP:`shared/service-auth-clickhouse/README.md:15`).

**(b) `AccountEffects`**, what the library calls back inside that unit, where it decides something the service must
mirror:

```scala
/** What a service keeps beside the account rows and changes with them. Called inside the unit of work, after the
  * account rows of the step changed and before the unit ends; what it throws ends the unit, and then nothing of the
  * unit exists, of the account rows or of the service's. The service builds it over the unit it runs. */
trait AccountEffects {
  def establishing(user: AccountUser): Unit                 // a session is about to be made for this user
  def sessionEnded(owner: String, sessionId: String): Unit  // once for each session a unit removes
  def activated(user: AccountUser): Unit                    // today AccountSessions.activated
  def updated(user: AccountUser): Unit                      // today AccountSessions.updated
  def adminChanged(userId: String): Unit                    // today AccountSessions.adminChanged
}
```

- **Port sentence.** Every effect runs in the unit of the change it follows and takes effect with it or not at all.
  `sessionEnded` is called once for each session a unit removes, whichever operation removes it (a sign-out, a
  replacing sign-in, a revocation, an installation, a sweep).
- R three of the five exist as calls of the core to the service (AP:`ImperativePorts.scala:68-73`), and the library's
  own sessions make them no-ops (AP:`SharedAccountSessions.scala:35-36`, `RepositoryAccountStore.scala:63-65`): the
  extension is that the library's sessions pass them on. R every removal of a session in the library is one of four
  sites that hold the row or its credential under its owner's exclusion (AP:`Accounts.scala:105`, `:168`, `:174-175`,
  `:202`); the new operations of 2.9 add theirs. So `sessionEnded` needs no extra read and no changed statement (I).
- **Chronicle's effects.**

| Effect | PostgreSQL | In memory, ClickHouse |
|---|---|---|
| `establishing` | refuses `unavailable` unless the projection row is enabled: today's insert through `ch_users` (R `Auth.scala:79`; H AHC:356, lines 365, 377) | the same check on the projection |
| `sessionEnded` | nothing: the trigger on `ponygirls_account_sessions` in Chronicle's database advances the epoch in the same transaction, for every writer, an operator's SQL included (the pattern migration 032 already uses on a library table, R `chronicle/migrations/032_indexing_eligibility.sql:8-22`) | advances the security epoch in the unit (the in-memory store advances its epochs explicitly, R `docs/drafts/20261130-1200-chronicle-storage-inventory.md:944`) |
| `activated` | inserts the projection row and the owner target, as today (R `Auth.scala:96-101`) | the same on its rows |
| `updated` | updates the projection row (R `Auth.scala:103-107`, without its session delete: the core has already ended the sessions through the library, AP:`ImperativeAccounts.scala:292-293,440-441,582-585`); the `ch_users` trigger advances the epoch | the same, and the epoch explicitly |

- **The other three** pass `AccountEffects.none` through the standard entry points.

### 2.9 Exclusion, and the operations Chronicle needs for it (D)

- **Today.** Chronicle excludes by four means: the owner's mutation mutex, an advisory lock
  (R `Auth.scala:67-68,280,289,331,353`, `Database.scala:123`); row locks that pin the caller's session and user
  until commit (`Auth.scala:256-262`, `:70-76`, `:214`, `:366`); table locks between a mint or revoke and a start
  (`Auth.scala:266,274`, `StaticTokens.scala:33`); the directory lock of the core. The library excludes by the
  directory's and the owners' exclusion alone (R AP:`AccountSql.scala:56-57`, AP:`ImperativePorts.scala:49-56`).
- **After.** One exclusion: the library's, of the owner. Chronicle's mutation mutex becomes it. A unit of Chronicle
  that depends on its caller's credential first takes the owner's exclusion and then judges the credential:
  - **`hold(users, credential)`** (new). **Port sentence.** Excludes the other units of the credential's owner, as
    `lockOwners` does, and answers whether the credential is live; while the unit lasts no other unit ends that
    session or token or the standing of its owner. For a session and for a token.
    R this is `sessionAuthority` (AP:`Accounts.scala:75-82`) made public and extended to tokens. It holds because
    every operation that ends a session, revokes a token or changes an owner's standing takes the same owner's
    exclusion first (R AP:`Accounts.scala:78,101,160,173,179,201,216`; the core,
    AP:`ImperativeAccounts.scala:72-75`).
  - **`live(users, credential)`** on the reads (new there; R exists as AP:`Accounts.scala:194-198` and
    `AccountSessions.live`). The 13 re-checks are this call, judged by the credential's kind.
  - **`grant`** on the reads, by the secret and by the credential: a bearer's credential with its token's scopes and
    `managed`, from the same row as `bearer` (no further read, I). A token's job mutation reads it again after
    `hold`, for the right it acts by.
  - **`endSession(users, session)`**: a sign-out by the credential, for callers that hold no secret (the WebSocket's
    `Logout`, R `Auth.scala:441`); `logout(users, secret)` exists.
  - **An installation that sweeps**, `AccountRules.installation = Sweeping` (the standard is `Scoped`, today's).
    **Port sentence.** Besides the installation of today, it ends every stored session that is not live under the
    directory being installed (its owner not of standing, a password identity that is not its owner's, an end that
    has passed), whoever owns it, and takes the exclusion of every owner it writes in the one call of the lock
    order. This is the start's rule "the browser sessions of every disabled user and every session past its end are
    deleted" (R `ArchiveLifecycle.scala:92`, `PostgresLifecycle.scala:105`), which the scoped installation does not
    keep for imperative owners (R AP:`Accounts.scala:84-88`: "imperative owners have none and are never touched").
- **The cases that block on locks today, and what they block on after** (H for the tests; the first three are
  the ones a test holds a lock for, the other three are read from the code):

| Case | Today | After |
|---|---|---|
| A cookie's renewal against a sign-out or an end (PBS:177 twice, PBS:243) | `SELECT … FOR UPDATE` on the session row (`Auth.scala:214`) | the renewal is `hold`: it waits for the owner's exclusion and judges after it. The tests hold the owner's advisory lock (`ponygirls-account:<owner>`) where they held the row |
| An account operation whose session is revoked while it waits (AHT:170; the pinned session of `Auth.scala:70-76`) | `FOR SHARE` on the user, `FOR UPDATE` on the session | the core's one `lockOwners` call, then `live` (R AP:`ImperativeAccounts.scala:380-386`). The special pinning goes: every sign-out now takes the owner's exclusion, where the legacy one took none (R `Auth.scala:71`) |
| The account read behind a blocked token listing (AHT:294, three variants) | `LOCK TABLE ch_tokens` held by the test | the same statement on `ponygirls_account_tokens`; the read judges the session again after the listing, as today (`Auth.scala:249-255`) |
| A mint or a revoke against a start's token reconciliation | table locks | the owner's exclusion on both sides: `installManaged` takes it for each owner it changes |
| A token's job mutation against its revocation or its owner's disabling | `FOR SHARE OF t,u` after the mutex (`Auth.scala:365-368`) | `hold` of the token's credential |
| A mutation against the disabling of its owner by a start | `FOR SHARE` on the user row against the start's `UPDATE ch_users` | a start that changes the owner takes the owner's exclusion (R the changed path, AP:`Accounts.scala:96-101`); one that changes nothing for it takes none and need not |

- **Stores.** PostgreSQL: advisory locks, which wait up to the pool's lock timeout and then fail the unit. In
  memory: one unit at a time. ClickHouse: nothing waits; the unit that commits second fails `conflict-with-writer`
  (R AP:`shared/service-auth-clickhouse/README.md:55,136-138`).
- **The lock order** (R design D22, `docs/drafts/20261117-2040-self-signup-admin-enrollment-design.md:760-772`) is
  kept: a start takes the directory, then its whole owner set in one call (the owners whose fingerprints change,
  whose sessions the sweep ends and whose managed tokens change). Chronicle's units name one owner.
- **The order against Chronicle's own rows** (D). A unit takes its owners' exclusion before it writes a row of
  `ch_users`. So the start writes the projection after the library's installation has returned, not in the rule
  that runs before it. Otherwise a mutation that holds its owner's exclusion and waits for a `ch_users` row the
  start has written, and the start waiting for that owner's exclusion, would wait for each other. Today the order
  is the other way round and also one order: user rows first (R `Auth.scala:83`). What the move does not change: a
  start beside a serving process holds tables its migrations altered until its first phase ends, and a mutation
  that waits for one of them while it holds what the start needs ends at a lock timeout, on either side, as today
  (R `PostgresLifecycle.scala:17-18`).

### 2.10 Summary

| Extension | Port | PostgreSQL | Memory | ClickHouse | The other three |
|---|---|---|---|---|---|
| scopes | `issue(…, scopes)`, `grant`, `AccountRules.scopes` | column `scopes` | field | field, layout 2 | column; `api` in every row |
| token id | `AccountRules.tokenIds` | - | - | - | nothing |
| disabled owner's tokens | `AccountRules.disabledOwnerTokens` | - | - | - | nothing |
| a session's end | liveness, `AccountRepository.now` | column `expires_at` | field | field, layout 2 | column; always null |
| managed tokens | the installation's managed part, `AccountRules.bearerForm` | column `managed`, `updateToken` | field | field, layout 2 | column; always false |
| limit over both | follows from the rows | - | - | - | nothing |
| presented session | none (an argument) | - | - | - | nothing |
| hook | `AccountEffects`; the service's unit | the service's connection | G3's facade | the caller's view | nothing |
| exclusion | `hold`, `live`, `endSession`, a sweeping installation | advisory locks | one unit at a time | `conflict-with-writer` | nothing |

## 3. Every behaviour difference, decided

"Built around" means Chronicle behaves as today; the column says by what. "Accepted" is a proposal (P) the owner can
veto; the cost of building it around is given. Rows 1 to 9 are the comparison's list, 10 to 28 are those it did not
list.

| # | Today, and the test that pins it | After the move | Decision |
|---|---|---|---|
| 1 | Tokens carry typed scopes and the job-operation right (H AHT:101, 122-123; JOH:133, 186, 224) | the same lists, kept as texts on the library's row | **Built around** (2.1) |
| 2 | Token ids are UUIDs (R `chronicle/models/chronicle.baboon:96`; H AHT:105, JOH:53, 142; the CLI refuses another form) | the same ids, existing ones included | **Built around** (2.2) |
| 3 | A disabled owner's tokens are kept, refused, and work again (H AHT:410 line 450, STT:26 line 52, JOH:234; R `chronicle/CONTRACT.md:30,37`) | the same | **Built around** (2.3, `Kept`) |
| 4 | Configured tokens are rows: listed as configured, immutable, rotated with their creation time kept, refused on a collision of id or secret, removed with their mapping (H STT:26 lines 43-64, AHT:104-109, TVT:34, ALT:213) | the same, as managed rows of the library | **Built around** (2.5) |
| 5 | One limit of 100 covers issued and configured tokens, at a mint and at a start (H TVT:39, 45, 52) | the same | **Built around** (2.6) |
| 6 | A configured user's sign-in leaves the presented session valid (H AHC:339 lines 349-350; R `chronicle/CONTRACT.md:21`); an imperative account's ends it (R `Auth.scala:80`; no test, H) | the same | **Built around** (2.7) |
| 7 | A session may carry an end; past it the session is refused and a start deletes it (H PBS:60, 262; BWS:198; RAT:190) | the same; no code sets an end, as today | **Built around** (2.4). P1 offers to retire it |
| 8 | The caller's session and user are pinned by row locks until commit: a sign-out or a disabling waits, and the waiting operation judges again (H PBS:177, 243; AHT:170, 294) | the same guarantee by the owner's exclusion; the wait is for an advisory lock | **Built around** (2.9). What changes is what a test holds |
| 9 | A deleted session, or an end set or moved earlier, advances the security epoch in the same transaction, by a trigger (H RAT:165, PBS:196, 225; R `chronicle/CONTRACT.md:9`) | the same trigger on the library's table in Chronicle's database; `sessionEnded` on the other stores | **Built around** (2.8) |
| 10 | With the master switch off, a start deletes the sessions of imperative accounts: "sign-in is required again" (R `chronicle/CONTRACT.md:30`, `PostgresLifecycle.scala:105`). The library keeps such sessions and lets them work again (R `docs/drafts/20261117-2040-self-signup-admin-enrollment-design.md:37`) | the start deletes them | **Built around** (2.9, the sweeping installation) |
| 11 | A start deletes the sessions of every disabled user and those past their end (R `ArchiveLifecycle.scala:92`; H PBS:60 lines 76, 80) | the same | **Built around** (the same) |
| 12 | An imperative sign-in whose projection row is disabled is `503 unavailable` with `Retry-After: 5` (H AHC:356 lines 365, 377) | the same | **Built around** (2.8, `establishing`) |
| 13 | The legacy sign-out takes row locks and no owner mutex (R `Auth.scala:71,228`) | every sign-out takes the owner's exclusion | **Built around**; nothing to notice |
| 14 | The token list: active first, then configured, then by id, at most 100 (R `Auth.scala:237`; H TVT:27 lines 36-37) | the same: Chronicle orders and cuts the library's list | **Built around** in Chronicle |
| 15 | Messages of refusals, for example "session expired or revoked" (H BWS:227) | the same: Chronicle maps the library's refusals to its own codes and texts, and checks its own rule first where the library's code alone would not tell two of its messages apart | **Built around** in Chronicle |
| 16 | A changed password hash ends a user's sessions for good, also after the old hash returns (R `chronicle/CONTRACT.md:9`; H PBS:262 line 286, AAT:93) | the same, and each session is also bound to the identity of its password (R AP:`Accounts.scala:66-68`) | **Built around**; stronger |
| 17 | A sign-in that races a start which disables or changes its user does not leave a session (H AAT:93, six cases) | the same, by the fingerprint judged under the owner's exclusion (R AP:`Accounts.scala:160-161`) | **Built around**; the test's pause point moves |
| 18 | A configured user's password is verified inside the sign-in's transaction: 1 transaction, 3 statements (H AHC:527) | outside it: 2 transactions (R AP:`shared/service-auth/README.md:119`) | **Accepted**: it is decision Q266 reaching Chronicle's own login. Nobody notices; pinned counts change (section 7) |
| 19 | An unknown login costs two derivations (a hash of a fixed word, then its verification: R `Auth.scala:157-158`), a known one costs one | every sign-in costs one (R AP:`shared/service-auth/README.md:74-92`) | **Accepted**: the cost no longer tells an unknown login from a known one. Building it around would mean keeping the difference |
| 20 | Resolving a session or a token is one statement, a join with `ch_users` (R `Auth.scala:208,224`) | four: the directory, the credential, its owner's fingerprint (not for an imperative owner; R AP:`Accounts.scala:183-192`, `ImperativeAccountSql.scala:48-52`), and Chronicle's projection row (row 28) | **Accepted**: it is the library's rule deciding. An operator sees more statements; the slice measures them. Building it around would be Chronicle's own SQL over the library's tables, which is the code the decision removes |
| 21 | Every process follows `ch_users` as the last start wrote it | a process serves a declared user only while its own declaration of that user equals the stored fingerprint (R AP:`Accounts.scala:62-65`) | **Accepted**. While two processes with different declarations of a user overlap (a start with a changed password hash beside a serving process), the process with the older declaration refuses that user's sessions and tokens until it stops. Today it refuses the sessions (deleted) and still serves the tokens. Fail closed; not built around, because the fingerprint is how the library keeps a stale process from restoring authority |
| 22 | Revoked tokens are kept for ever (no statement deletes one) | the library keeps the 100 newest revoked ones of an owner (R AP:`Accounts.scala:72-74,224`) | **Accepted** (P): the list already shows at most 100 entries, active first, so no entry that a user could count on leaves it (H TVT:27 needs 98 of 100; none needs more). Receipts keep naming a token by its id (H JOH:290). Building around: one rule value and a contract case |
| 23 | A token's name is any text of 1 to 128 characters (R `Core.scala:19`, `Auth.scala:265`) | a name with a control character is `invalid` (R AP:`Accounts.scala:206`) | **Accepted** (P): a tightening; existing names are carried over as they are. Building around: one rule value |
| 24 | A configuration may declare any distinct ids and logins (R `Core.scala:120`) | an id over 128 characters or with U+0000, a login over 128 characters or with a control character, refuses the start, `config` (R AP:`Accounts.scala:46-56`) | **Accepted** (P): `check-config` says so before a start; the production query of 4.6 shows whether any exists. Building around is not possible without a second directory rule in the library |
| 25 | A token's creation time is the text the server wrote, up to nine decimals (R `Auth.scala:268`) | a migrated token's is cut to the microsecond; new ones are written so (R AP:`Accounts.scala:210-211`) | **Accepted**; not visible in practice |
| 26 | A presented value of any form is looked up by its hash | a value outside the admitted form is refused before the lookup, with the same answer | No difference for a session or an issued token; managed secrets by `bearerForm` (2.5) |
| 27 | An old-release server may run beside a starting one | the first application is an offline step | **Accepted** (section 4.3) |
| 28 | A user row disabled in `ch_users` by any writer, an operator's or a test's SQL included, refuses that user's sessions and tokens at once (the join with `u.enabled`, R `Auth.scala:113,224`; H JOH:234 line 243, AHT:241 line 255, `RawStreamTest`:139 line 151) | the same | **Built around** in Chronicle: its resolution and every re-check of a credential is the library's answer **and** an enabled projection row, one more statement on Chronicle's own table. So the stricter of the two always decides, and the library's rows and the projection cannot disagree in the permissive direction |

Not differences, checked: the secrets and digests are the same functions on both sides (R `Core.scala:28,30`,
AP:`Account.scala:43-52`); both refuse a session's secret as a bearer and a bearer's as a session; the limit, the
`not-found` of another owner's token and the `forbidden` of a managed one are the same codes; a cookie's renewal
writes nothing on either side.

## 4. PostgreSQL, Chronicle's database

The two tables move in two slices, sessions first (section 8): `034` moves the sessions, `035` the tokens. Each is
built as described here; where the two differ it is said.

### 4.1 The schema migration

In the first phase of a start, which is one transaction under the start lock (R `PostgresLifecycle.scala:14-19,56-107`),
in this order (D):

1. Migrations `001` to `033` as today, but for the statements that name the moving table, which run at every start
   (R `PostgresLifecycle.scala:61-76`) and would create it again:
   - `001.sql:3` (`ch_sessions`) and `:4` (`ch_tokens`) are removed: a new database never has the tables;
   - the triggers on `ch_sessions` (`009_transient_security_epoch.sql:26-32` and its name in the list of `:55`,
     `014_renewable_sessions.sql:3-12`, `020_persistent_sessions.sql:1,7-19`) are removed; the files keep their
     ledger rows;
   - `005_static_tokens.sql:1` and `030_operate_jobs.sql:5` become `ALTER TABLE IF EXISTS ch_tokens …`, so that a
     database of an older release still gets the columns the move reads.
   Editing these files is how this layout works (the start-up list has already lost four numbers,
   R `PostgresLifecycle.scala:61`).
2. `AccountSql.initialize` (new for Chronicle: the three shared tables with the columns of section 2 and the account
   schema's row), then `ImperativeAccountSql.initialize` (as today, `:87`).
3. Migration `034`: Chronicle's triggers on `ponygirls_account_sessions`, which exist in Chronicle's database only:

   ```sql
   CREATE TRIGGER ch_security_sessions AFTER DELETE ON ponygirls_account_sessions
     FOR EACH ROW EXECUTE FUNCTION ch_advance_security_epoch();
   CREATE TRIGGER ch_security_session_update AFTER UPDATE ON ponygirls_account_sessions FOR EACH ROW WHEN (
     OLD IS DISTINCT FROM NEW AND (
       OLD.digest IS DISTINCT FROM NEW.digest OR OLD.owner IS DISTINCT FROM NEW.owner OR
       OLD.password_identity IS DISTINCT FROM NEW.password_identity OR
       (OLD.expires_at IS NULL AND NEW.expires_at IS NOT NULL) OR
       (OLD.expires_at IS NOT NULL AND (OLD.expires_at<=clock_timestamp() OR
         (NEW.expires_at IS NOT NULL AND NEW.expires_at<OLD.expires_at)))))
     EXECUTE FUNCTION ch_advance_security_epoch();
   CREATE TRIGGER ch_security_truncate AFTER TRUNCATE ON ponygirls_account_sessions
     FOR EACH STATEMENT EXECUTE FUNCTION ch_advance_security_epoch();
   ```

   (each after its `DROP TRIGGER IF EXISTS`). This is the condition of `020_persistent_sessions.sql:8-19` with the
   columns renamed and the password identity added. `035` adds no trigger: no change of a token advances an epoch
   today (R `009_transient_security_epoch.sql:18-57` names no token table).
4. The data migration of 4.2, then `DROP TABLE` of the moved table, then the ledger row.
5. The installation (in place of `:90-105`), in this order: the library's sweeping installation of the declared
   directory (2.9), which takes the directory's exclusion and makes the shared check as today (`:90`), takes its
   owners' exclusion, writes the fingerprints and ends the sessions that `:93` and `:105` ended, and from `035` on
   installs the managed tokens in place of `StaticTokens.reconcile` (`:104`); then the projection of the declared
   users into `ch_users` with today's two statements (`:91`, `:94`) and of the active imperative accounts
   (`:99-103`); then the owner targets (`:106`). The projection comes after the owners' exclusion (2.9); the shared
   check still precedes the upsert, which is what `:88-89` asks.

### 4.2 The data migration

Inside the same transaction, skipped when the table does not exist (I: every statement can run again; a second
start finds nothing to do).

1. `LOCK TABLE ch_sessions IN ACCESS EXCLUSIVE MODE` (`035`: `ch_tokens`): it waits for a transaction of another
   process that uses the table, and nothing is written to the table afterwards.
2. A check that refuses the start, `migration-required`, with the count and the remedy, before any write: for `035`
   a token whose `info` holds no name, no list of scopes or no creation time in the form the server writes. None can
   exist through the server (R `Auth.scala:268-269`, `StaticTokens.scala:47-50`); the query of 4.6 counts them
   beforehand.
3. Sessions (`034`):

   ```sql
   INSERT INTO ponygirls_account_sessions(id, owner, digest, password_identity, expires_at)
   SELECT 'session-' || gen_random_uuid(), s.owner, s.hash,
          encode(sha256(convert_to(u.credential, 'UTF8')), 'hex'), s.expires
   FROM ch_sessions s JOIN ch_users u ON u.id = s.owner
   WHERE u.enabled AND s.hash ~ '^[0-9a-f]{64}$' AND (s.expires IS NULL OR s.expires > clock_timestamp())
   ON CONFLICT (digest) DO NOTHING;
   ```

   - **The digest carries over as it is.** `ch_sessions.hash` is the library's digest of the cookie's secret, and the
     secret is of the library's canonical form (R `Core.scala:28,30`, `Auth.scala:78,160`, AP:`Account.scala:43-52`). So
     a cookie that is valid before the start is valid after it.
   - **The identity** is the digest of the credential the session is valid under. Today a session exists only under
     its owner's current credential, because every change of a credential deletes the owner's sessions in the same
     transaction (R `PostgresLifecycle.scala:93-94`, `Auth.scala:103-107`), so `ch_users.credential` at the move is
     that credential (I). For a user whose hash file changed since the last start it is the old one, and this
     start's installation then removes the session, as `:93` does today. `encode(sha256(convert_to(t,'UTF8')),'hex')`
     equals `Secrets.digest(t)` (I; a slice's test compares the two on the pinned PostgreSQL).
   - **The id** is new: a session had none.
   - **Not copied:** a session past its end and one of a disabled owner (today's start deletes both, `:105`); a row
     whose hash is not 64 hexadecimal digits (no presented secret can match it).
4. Tokens (`035`):

   ```sql
   INSERT INTO ponygirls_account_tokens(id, owner, digest, name, created_at, revoked, scopes, managed)
   SELECT t.id::text, t.owner, t.hash, t.info->>'name',
          regexp_replace(t.info->>'createdAt', '(\.\d{6})\d+', '\1')::timestamptz, t.revoked,
          ARRAY(SELECT jsonb_array_elements_text(t.info->'scopes'))
            || CASE WHEN t.operate_jobs THEN ARRAY['OperateJobs'] ELSE ARRAY[]::text[] END,
          t.static_config
   FROM ch_tokens t WHERE t.hash ~ '^[0-9a-f]{64}$'
   ON CONFLICT DO NOTHING;
   ```

   Id (the UUID's canonical text, which is what the server prints), digest, name, scopes, the job-operation right,
   the creation time and `revoked` carry over, for issued and for configured tokens (R the shape of `info`:
   `chronicle/generated/scala/chronicle/api/TokenInfo.scala:42-45`). `ch_mutations.token` keeps pointing at the same
   ids.
5. `DROP TABLE` of the moved table.

**Who is affected.**

| Credential | After the start |
|---|---|
| a live session without an end | valid, same cookie |
| a session with an end in the future | valid until its end (under P1: not copied, its holder signs in again) |
| a session past its end, or of a disabled user | gone, as after any start today |
| a session of a declared user whose password hash changed since the last start | gone, as today |
| an issued token, active or revoked | as it was: same secret, id, name, scopes, right, revoked |
| a configured token | as it was, its creation time kept; then written from the declaration as at every start |
| a token of a disabled owner | kept and refused, as today |

So nobody signs in again and no token is issued again because of the move. What cannot be carried in the other
direction is in 4.4.

### 4.3 A server of the old release beside a migrating one

- **While the first phase runs**, the old server's statements on the moving table wait for the lock of step 1 and
  fail at its lock timeout (R `PostgresLifecycle.scala:17-18`); the phase itself fails if it cannot take the lock
  in its own bound, and then left nothing. Token lookups already wait behind every start today, which alters
  `ch_tokens` in its first phase (R `chronicle/migrations/030_operate_jobs.sql:5`; the same effect is recorded for
  `ch_jobs`, `033_claim_order.sql:2-3`).
- **After the phase committed**, every statement of the old server that names the dropped table fails (undefined
  table). It is classified a fault (R `PostgresFailures.scala:49`) and answered `503` or `500` `unavailable`
  (R `Http.scala:75,371,464`): the old server accepts no credential and calls none invalid. Its workers go on (they
  read `ch_users`, which is unchanged). After `034` alone its bearer requests still work and its browser requests
  fail; after `035` both fail (I).
- **An old release started afterwards without the down script** creates a moved table again, empty, by its own `001`
  (R `chronicle/migrations/001.sql:3-4`) and serves. After both moves: its configured tokens work (it writes them
  from the files), every earlier session and issued token is unknown to it, new sign-ins work. Nothing that was revoked is revived in
  either direction: the old release cannot see the library's rows, and the next start of this release moves what
  the old one wrote and judges every session by its password identity and its owner's standing (I). A token issued
  before stays what it was, although the old release did not list it.
- **Therefore** the first application is an offline step: stop the old server, start the new one. That is the rule
  migration 033 already has (R `chronicle/docs/operations.md:382`). An online path (both stores written for a
  release, read from one) is possible and not designed here: it doubles every credential statement for one release
  and its own failure cases need a design of their own (P4 in section 10).

### 4.4 The way back

`chronicle/scripts/down-034-shared-sessions.sql` and `down-035-shared-tokens.sql`, in the form of the existing down
scripts (preflight, dry run, apply, one transaction, `DOWN034.<key>|<value>` lines that carry counts and never a row;
R `chronicle/scripts/down-033-claim-order.sql:1-12`), run by the operator with the server stopped, each tested by a
suite as the others are (R `chronicle/server/src/test/scala/chronicle/ClaimOrderMigrationTest.scala:209`).
`down-035` is run before `down-034`.

- `down-034` creates `ch_sessions` in the previous release's shape; copies back every session whose owner is enabled
  and whose password identity is the digest of the owner's `ch_users.credential`, with its end; deletes every session
  from the library's table; drops the three triggers and the ledger row. A session that the library holds dead (an
  identity that is not its owner's, a disabled owner) is **not** copied back: the previous release would take it for
  valid, since it judges by the row alone.
- `down-035` creates `ch_tokens`; copies every token back (`id::uuid`, `info` built from the columns, `operate_jobs`
  from the scope, `static_config` from `managed`, `revoked` as it is); deletes them from the library's table. It
  refuses, before any change, an id that is no UUID (none can exist under Chronicle's id rule) and an owner without
  a `ch_users` row.
- The shared tables, their fingerprints and the three new columns stay: the previous release does not read them.
- After it the previous release starts as on any database of its own; a later start of this release moves again.
  Sessions and tokens made in between survive both ways.

### 4.5 The restart-robustness rules and the start's phases

- **The first phase stays one atomic unit** that takes effect whole or leaves nothing, exclusive with the first
  phase of another process's start (R `ArchiveLifecycle.scala:54-68`): the schema steps, the move and the
  installation are inside its one transaction, behind the start lock. A refusal of the move is a refusal of the
  phase. Every step can run again, so a start that failed is completed by starting again (the same passage).
- **A repeated start changes nothing a port answers, but for the security epoch**: the move copies and drops, which
  fires no row trigger; the sessions it does not carry are those today's start deletes.
- **The wait for the database** is before the first use of it, unchanged
  (R `docs/drafts/20261123-0055-restart-robustness-spec.md:90-118`).
- **One bounded pool for a process** (the same spec, section 5): the library opens no connection; it runs on the
  connection of Chronicle's transaction (R AP:`AccountSql.scala:7-9`). A sign-in is two transactions of that pool,
  one after the other, never one inside the other (R AP:`shared/service-auth/README.md:16-17,58-60`); the credential
  gate still bounds the derivations between them.
- **Bounds**: the lock of step 1 and both copies run under the pool's lock and statement timeouts; one that runs out
  fails the phase, which leaves nothing (R `PostgresLifecycle.scala:17-19`). The tables are small; 4.6 gives their
  sizes beforehand.
- **`migrate` and `serve-standby`** run the same start and so the same move (R `PostgresLifecycle.scala:122-133`).

### 4.6 Read-only queries for production

One read-only transaction; every line is a count. Run before the slices are built.

```sql
BEGIN READ ONLY; SET LOCAL statement_timeout = '30s'; SET LOCAL lock_timeout = '2s';
SELECT k, v FROM (VALUES
 ('sessions.total',               (SELECT count(*) FROM ch_sessions)),
 ('sessions.with_an_end',         (SELECT count(*) FROM ch_sessions WHERE expires IS NOT NULL)),
 ('sessions.past_their_end',      (SELECT count(*) FROM ch_sessions WHERE expires <= clock_timestamp())),
 ('sessions.of_disabled_owners',  (SELECT count(*) FROM ch_sessions s JOIN ch_users u ON u.id=s.owner WHERE NOT u.enabled)),
 ('sessions.hash_not_sha256',     (SELECT count(*) FROM ch_sessions WHERE hash !~ '^[0-9a-f]{64}$')),
 ('sessions.owners',              (SELECT count(DISTINCT owner) FROM ch_sessions)),
 ('tokens.total',                 (SELECT count(*) FROM ch_tokens)),
 ('tokens.issued_active',         (SELECT count(*) FROM ch_tokens WHERE NOT static_config AND NOT revoked)),
 ('tokens.issued_revoked',        (SELECT count(*) FROM ch_tokens WHERE NOT static_config AND revoked)),
 ('tokens.configured',            (SELECT count(*) FROM ch_tokens WHERE static_config)),
 ('tokens.with_job_operations',   (SELECT count(*) FROM ch_tokens WHERE operate_jobs)),
 ('tokens.of_disabled_owners',    (SELECT count(*) FROM ch_tokens t JOIN ch_users u ON u.id=t.owner WHERE NOT u.enabled)),
 ('tokens.hash_not_sha256',       (SELECT count(*) FROM ch_tokens WHERE hash !~ '^[0-9a-f]{64}$')),
 ('tokens.info_not_carriable',    (SELECT count(*) FROM ch_tokens WHERE NOT coalesce(
     info ? 'name' AND jsonb_typeof(info->'scopes') = 'array'
     AND info->>'createdAt' ~ '^\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d(\.\d{1,9})?Z$', false))),
 ('tokens.info_id_differs',       (SELECT count(*) FROM ch_tokens WHERE info->>'id' IS DISTINCT FROM id::text)),
 ('tokens.name_control_char',     (SELECT count(*) FROM ch_tokens WHERE info->>'name' ~ '[[:cntrl:]]')),
 ('tokens.most_active_of_one_owner',  (SELECT coalesce(max(n),0) FROM (SELECT count(*) n FROM ch_tokens WHERE NOT revoked GROUP BY owner) x)),
 ('tokens.most_revoked_of_one_owner', (SELECT coalesce(max(n),0) FROM (SELECT count(*) n FROM ch_tokens WHERE revoked GROUP BY owner) x)),
 ('receipts.naming_a_token',      (SELECT count(*) FROM ch_mutations WHERE token IS NOT NULL)),
 ('users.total',                  (SELECT count(*) FROM ch_users)),
 ('users.enabled',                (SELECT count(*) FROM ch_users WHERE enabled)),
 ('users.outside_library_rule',   (SELECT count(*) FROM ch_users WHERE enabled AND
     (length(id) > 128 OR length(login) > 128 OR login ~ '[[:cntrl:]]'))),
 ('users.credential_not_pbkdf2',  (SELECT count(*) FROM ch_users WHERE enabled AND credential !~ '^pbkdf2-sha256\$\d+\$[A-Za-z0-9+/=]+\$[A-Za-z0-9+/=]+$')),
 ('shared_account_tables_present',(SELECT count(*) FROM (VALUES ('ponygirls_account_users'),('ponygirls_account_sessions'),
     ('ponygirls_account_tokens')) t(n) WHERE to_regclass(n) IS NOT NULL))
) q(k, v);
SELECT 'scope.' || s AS k, count(*) AS v
FROM (SELECT info FROM ch_tokens WHERE jsonb_typeof(info->'scopes') = 'array') t, jsonb_array_elements_text(t.info->'scopes') s
GROUP BY 1 ORDER BY 1;
ROLLBACK;
```

What each answers: `sessions.with_an_end` decides P1 (the check of 2026-11-18 found 0); `tokens.info_not_carriable`
and the two `hash_not_sha256` must be 0 for a move without a refusal or a dropped row; `tokens.most_revoked_of_one_owner`
over 100 means row 22 of section 3 removes rows; `users.outside_library_rule` over 0 means row 24 refuses the start;
the totals bound the move's duration; `shared_account_tables_present` should be 0 (R Chronicle never initialises
them: `PostgresLifecycle.scala:5,74,87` name the imperative and the preference initialisers only).

**How many configured tokens have a secret outside the library's canonical form cannot be learned from the
database**: it holds SHA-256 digests only (R `StaticTokens.scala:20`). It is read from the token files, on the host,
as the service's user, by a command that prints one number and no secret (for each `staticTokens[].tokenFile` of the
server's configuration):

```sh
n=0; for f in "$@"; do tr -d '\r\n\t ' < "$f" | grep -qE '^[A-Za-z0-9_-]{42}[AEIMQUYcgkosw048]$' || n=$((n+1)); done; echo "configured secrets outside the canonical form: $n"
```

(43 characters of base64url whose last one leaves the two unused bits zero: what `Secrets.canonical` accepts,
R AP:`Account.scala:48-51`; I for the character class.) With the design of 2.5 such secrets keep working; the number
only tells whether `bearerForm` is needed at all.

## 5. PostgreSQL, the other three services

### 5.1 The migration of the shared tables

`AccountSql.initialize` runs in each service's own migration (R AP:`haystack/server/src/main/scala/haystack/storage/postgres/Migrations.scala:45`,
AP:`manure/backend/src/main/scala/manure/Auth.scala:154` and `PostgresRootBinding.scala:29`,
AP:`blabber/server/src/main/scala/blabber/storage/Migrations.scala:23`), under its advisory lock
(R AP:`AccountSql.scala:13`). Slice L1 adds to it, after the three `CREATE TABLE IF NOT EXISTS`:

```sql
-- each only when pg_attribute does not have the column (one catalog read first)
ALTER TABLE ponygirls_account_tokens ADD COLUMN scopes text[] NOT NULL DEFAULT '{api}',
                                     ADD COLUMN managed boolean NOT NULL DEFAULT false;
ALTER TABLE ponygirls_account_sessions ADD COLUMN expires_at timestamptz;
```

- Both are changes of the catalog without a rewrite of the table (constant defaults; I, not run). Each takes its
  table exclusively until the migration's transaction ends, once, at the first start of the new release; a start
  that finds the columns reads the catalog and takes no lock on the tables (D: this is why the `ALTER` is guarded
  by a read and not by `IF NOT EXISTS`, which takes the lock before it looks; I).
- **The account schema's version stays 2** (D, P3). The rule is design D15's for additive changes: "the account
  schema is not bumped ..., so older binaries keep starting"
  (R `docs/drafts/20261117-2040-self-signup-admin-enrollment-design.md:87`, AP:`ImperativeAccountSql.scala:15`). It
  applies: an older binary reads the tables by column name and names its columns in every insert
  (R AP:`AccountSql.scala:53-73`), so it ignores the new columns, and the defaults give the rows it writes the
  standard meaning; and these three services never write another value. A way back for them needs no script. With
  a version 3 an older binary would refuse to start, `config` (R AP:`AccountSql.scala:16`), until an operator sets
  the row back: worth its cost only where an older binary could misread a row, which it cannot here.
- No trigger, no index, no new table. Chronicle's triggers are in Chronicle's database only (4.1).

### 5.2 What their statement traces will show

Against a trace of the same suites before L1 (the method of slice S2-A, which showed 13,364 statements of four
account contract suites equal before and after, R `docs/drafts/20261130-1135-storage-ports-plan.md:128`):

- at a start, inside `AccountSql.initialize`: one read of the catalog and, the first time, the two `ALTER TABLE`;
- two texts name more columns, with the values null, `{api}` and false:
  `INSERT INTO ponygirls_account_sessions(id,owner,digest,password_identity,expires_at)` and
  `INSERT INTO ponygirls_account_tokens(id,owner,digest,name,created_at,revoked,scopes,managed)`;
- **nothing else**: the same statements in the same order and number for every operation, in the same
  transactions. I, for these reasons: the reads are `SELECT *` and stay so (R AP:`AccountSql.scala:59-70`); the
  store's clock is asked only for a session that has an end, and none of theirs has; `AccountEffects.none` runs no
  statement; the standard rules take today's branches.

L2 adds operations these services do not call: their traces after L2 equal those after L1.

### 5.3 Nothing else changes for them

- No line of their main sources changes: the entry points they call keep their signatures (section 2). The diff of
  L1 and L2 shows it.
- Their pinned counts stay: Haystack's `HttpAuthenticationCountTest` and `HttpAccountReadsTest`, Manure's
  `AccountHttpCharacterisationSuite`, which counts transactions and statements per request
  (R `docs/drafts/20261127-1800-account-http-deduplication.md:473-477`). They are the reason Manure's own move onto
  shared operations was cut back (three cases failed and five counts rose,
  R the same record `:505-518`); L1 and L2 must leave them as they are, by the stop rule of that work
  (R the same record `:65-67`): if one of them needs an edit, the slice stops.
- A reader could doubt three points; each is the standard value of a new field: `issue` now stores `api`, which
  `tokens` answered as a constant (R AP:`Accounts.scala:71`); a session is live "before its end", which is always for
  a session without one; a bearer's row is read with two more columns.
- On ClickHouse their stores change layout (section 9).

## 6. Security review of the design

### 6.1 A session's validity bound to the password it was made with

- **Today** by deletion alone: every change of a credential deletes the owner's sessions in the same transaction
  (R `PostgresLifecycle.scala:93-94`, `Auth.scala:103-107`; the core's `revokeSessions` before `updated`,
  AP:`ImperativeAccounts.scala:292-293,440-441`). A row that survives is valid whatever its history.
- **After** by the same deletions (the installation removes a session whose identity is not its owner's,
  R AP:`Accounts.scala:105`; the core's calls are unchanged) and, in addition, by the identity each row carries,
  judged at every use (R AP:`Accounts.scala:66-68`). A session that a deletion missed is still refused. Not weaker.
- **The move** writes as identity the digest of the credential the row is valid under (4.2). The one way to weaken
  it would be to compute the identity from this start's declaration: a session made under an old password would
  get the identity of the new one. The design reads the stored `ch_users.credential`, before the installation
  writes the projection. C2a's suite holds it: a hash file changed before the migrating start, the session is gone
  after it; the old hash restored, still gone (what H PBS:262 line 286 pins today).
- Open: none.

### 6.2 Revocation at once, on every path

- Each of the 13 re-checks becomes the library's `live` and Chronicle's projection gate, in the unit of the
  operation it guards: on the same connection, and at the same snapshot where that unit is repeatable read, which
  the raw file's window and the captured run are (R `RawStream.scala:53-58`, `RunAuthorization.scala:25-29`). The
  sites keep their places; only what they call changes.
- A sign-out, a revocation and a disabling each remove the session's row in their unit, under the owner's
  exclusion; a unit that acts for the session (`hold`) is serialised with them (2.9).
- **The check is several statements where it was one.** Under read committed they read at different instants; the
  library's port says so (R AP:`DeclarativeAccounts.scala:140`). No order of them accepts a session that was revoked
  before the check began: every revocation removes the session's row, changes the fingerprint, or disables the
  projection row, and a check that begins after the revocation committed reads all of them after it. A check that
  began before may answer for the state it began in, as today's one statement does for a revocation that commits
  after it. For a token of an owner being disabled the same holds through the directory, the fingerprint and the
  projection (the token's own row does not change, by `Kept`). (I.)
- Across processes: a start that changes a declared user rewrites the fingerprint, which every process reads at
  every check (row 21 of section 3); the projection row is read at every check too.
- Open: the cost of four statements in every window of a raw read (measured in C2a; P9).

### 6.3 The security epoch in the same unit as every change it counts

- **Users.** Every change of a user's login, enabled state or credential is written to `ch_users` in the unit of the
  change: by the start for declared users (statements unchanged) and by `updated` for imperative ones. The trigger on
  `ch_users` is untouched (R `chronicle/migrations/009_transient_security_epoch.sql:22-24`). R the core calls
  `updated` at every such change of an imperative account (recovery, a redeemed reset, a password change, enabling,
  disabling: AP:`ImperativeAccounts.scala:293,374,441,578,585`) and `activated` at the three activations
  (`:174,359,562`); the library's sessions must pass both on, which is extension 2.8.
- **Sessions.** PostgreSQL: the triggers on the table count every removal and every change of a row by any writer,
  the library's code included, whatever it becomes later. The other stores: `sessionEnded` at every site that removes
  a session; the contract has a case for each way a session ends (7.3), and L2's in-memory rows count removals and
  effects so that a removal without its effect fails a case (D).
- **What does not advance it** stays so: a sign-in (an insert), a renewal (no write), a mint and a revoke (no token
  trigger exists).
- Open: on ClickHouse the indexing epoch needs an effect too (section 9); nothing on PostgreSQL.

### 6.4 No credential usable after its owner is disabled

- **Sessions** are removed in the disabling unit (the core, R AP:`ImperativeAccounts.scala:582`; a start, by the
  sweeping installation) and are refused by the directory besides.
- **Tokens** are kept and refused: for an imperative owner by its status in the directory, for a declared one by
  the declaration's `enabled` and the fingerprint (R AP:`Accounts.scala:188-192`), for an owner in neither (removed
  from the configuration) by its absence. Today one condition does it, `u.enabled` in the join (R `Auth.scala:224`).
- **Chronicle's projection gate** (row 28) keeps that one condition as well: a disabled `ch_users` row refuses every
  credential of the user, whoever disabled it. So the two sources of "disabled" cannot disagree in the permissive
  direction.
- **The data gates** (the 12 statements) read the projection, written in the same unit as the library's rows.
- **The move** copies no session of a disabled owner and copies its tokens as they are, refused.
- Open: none.

### 6.5 Token secrets and digests never logged

- The library's values that hold a secret or a hash print redacted (R AP:`Account.scala:20,25,28,32`).
  `AccountCredential` holds a digest and has no `toString` of its own (R AP:`Account.scala:22`), as Chronicle's
  `Identity` holds one today (R `Core.scala:308`). Rule for the slices (D): no log line, failure text or `toString`
  reachable from one carries either; `RunAuthority` stays redacted (H RAT:25 line 31).
- The move's statements carry no secret: digests move inside the database. Its refusals, its log line and the down
  scripts carry counts.
- PostgreSQL writes the key of a violated unique constraint into its own log (I). The copies use
  `ON CONFLICT DO NOTHING`; the library's inserts are of fresh random secrets, as Chronicle's are today.
- The statement traces kept as evidence record texts and transaction boundaries, no parameter (D).
- Open: none.

### 6.6 The lockout and the dummy derivation

- Imperative accounts: the shared core, which this move does not change.
- Configured users have no lockout today and none after: the counters are of imperative accounts
  (R `docs/drafts/20261117-2040-self-signup-admin-enrollment-design.md:626`).
- The per-client window and the credential gate bracket the whole sign-in on both routes as today
  (R AP:`chronicle/server/src/main/scala/chronicle/Http.scala:114-118,122-139,143-163`;
  AP:`shared/service-auth/README.md:110-112`).
- The dummy derivation becomes equal: one derivation whether the login selects a user or not (row 19;
  R AP:`Accounts.scala:131-143`).
- Chronicle refuses no password for being a bearer's secret, today and after (the library's `Accepted`; it gives
  the derivations no refusal rule; I).
- Open: with imperative accounts on, a configured login passes the dispatcher and then the declared sign-in; C2a's
  trace must show one derivation for it, not two.

### 6.7 What a half-finished migration exposes

- The move of a table is one transaction with its drop: at every instant a credential is in exactly one store.
  There is no state with two live copies, where a revocation in one would not reach the other, and none with
  neither.
- A crash rolls the transaction back; the next start repeats the phase.
- Between C2a and C2b sessions are the library's and tokens Chronicle's: each kind whole in one place, both gated by
  the projection.
- An old server beside fails closed; an old release started without the way back knows nothing of the moved
  credentials (4.3). The way back copies only what the library holds live (4.4). A backup from before the move,
  restored under the new release, is moved by its first start.
- The other three: additive columns in the one transaction of their migration.
- Open: whether more than one Chronicle process ever runs against production's database during a deployment (the
  offline step needs the old one stopped first).

## 7. Tests

### 7.1 Chronicle's suites that change, and why

H: 100 lines of 30 test files name `ch_sessions` or `ch_tokens`.

| What | Where | Change |
|---|---|---|
| Resets (32 lines, 25 files; 16 files hold nothing else) | the fixtures' `TRUNCATE` lists, the shared one at `PostgresAdapter.scala:31` | the library's two tables in place of Chronicle's |
| State set up by SQL (38 lines) | PBS 12, RAT 7, BWS 5, ORA 4, AHT 3, TVT 2, LegacyFreeCheckTest 2, HttpTest, ClaimOrderColumnsTest, AAT 1 each | table and column names (`hash` to `digest`, `expires` to `expires_at`, `operate_jobs` to the scope, `info` to columns). A session reassigned to another user (AAT:32, BWS:130, RAT:175, AHT:312) is refused after the move as before: `live` compares the row's owner with the credential's (R AP:`Accounts.scala:196`) |
| Rows asserted on (21 lines) | PBS 9, AHT 5, JOH 3, LAH 2, STT, BWS 1 each | the same names |
| SQL text matched by a recorder or an injected fault (4 lines) | ORA:208, LAH:70, BWS:249, AHC:359 | the prefix of the library's session statement |
| Locks (3 lines, 5 test sites, 8 cases) | PBS:164 for PBS:177 twice, 196, 243; AHT:207 for AHT:170; AHT:301 for AHT:294 three times | PBS:177, 243 and AHT:170 hold the owner's advisory lock where they held the session's row (2.9); AHT:294 locks the library's token table; PBS:196 holds a row of the library's table against its own `UPDATE` and is otherwise unchanged |
| A pause inside the sign-in (AAT:93, six cases) | after the `ch_users` lookup, which no longer exists | between the sign-in's two units |
| The move of 020 (PBS:60, lines 66-71) | a session of the layout before 020 | becomes a case of `034`'s suite: such a row is carried with its end |
| `check-legacy-free.sql:21,61` and LegacyFreeCheckTest | expects `ch_sessions`, counts sessions with an end | expects the library's table; with P1 retired the counter goes |
| Users disabled by SQL on `ch_users` (JOH:234, AHT:241, `RawStreamTest`:139) | | unchanged (row 28) |

New suites: one for each move (carried rows; a refused `info`; a repeated start; an old-layout database; the way
back and forward again; the identity of 6.1), in the form of `ClaimOrderMigrationTest`.

### 7.2 What stays as characterisation, and which of its values change by the decision

`AccountHttpCharacterisationTest` stays whole as the characterisation of the HTTP side (H 15 test sites, 18 cases):
the cookies, the headers, every status and body, the refusals of the boundary, the security lines and their place
after the commit, the body rules, the cookie's name. The design changes no reply, so none of those values may
change; one that does stops the slice.

Values that change by the decision:

- AHC:527 and 552, transactions and statements per dispatched request: every number (7.4). Slice S2-AP changes the
  sign-ins' first.
- AHC:359, LAH:70, ORA:208, BWS:249: the statement text they key on.
- AHC:356: the `503` for a disabled projection row stays (2.8); what makes it changes from an insert that finds no
  row to `establishing`.
- LAH:401 line 425 and LAH:523 lines 580-581 count session rows: of the library's table.

Outside Chronicle, unchanged and to stay green without an edit: the three services' pinned counts (5.3).

### 7.3 Contract cases the library gains, on memory, PostgreSQL and ClickHouse

Slice L1, in `AccountContract` and `AccountStorageContract` (R `shared/service-auth/src/test/scala/ponygirls/auth/`):

1. a token issued with a list of scopes is listed and authenticated with that list, in order; a list the rule
   refuses writes nothing; under the standard rules the list is `api`;
2. `TokenIds.Uuid` makes a canonical UUID, `Prefixed` what it makes today;
3. `Kept`: an installation that finds the owner not eligible leaves its tokens, a bearer is refused, and after an
   installation with the owner eligible the same secret authenticates; `Revoked`: today's cases, unchanged;
4. a session with an end is live before it and not after, by the store's clock, which the fixture moves; a session
   without one never asks the clock (the PostgreSQL leg counts statements);
5. a managed row is not revoked, not pruned, and counts toward the limit;
6. a managed token's secret outside the canonical form authenticates under the service's form and is not looked up
   under `Canonical`;
7. what the rows refuse of the new fields (`RowChecks`); on ClickHouse the bodies of layout 2 and the refusal of
   layout 1.

Slice L2:

8. `installManaged`: adds, rotates with the creation time kept, removes, makes a revoked one active; the three
   collisions and the limit refuse before any write; issued tokens are untouched;
9. `hold`: answers whether the credential is live; a unit that ends the credential takes effect after the holding
   unit (PostgreSQL waits, in the race suite; ClickHouse refuses the second, in its race suite; memory by order);
10. `live`, `grant`, `endSession`;
11. the sweeping installation ends the sessions of an imperative owner outside the directory, those past their end
    and those of an owner outside the scope, with one owner set;
12. `AccountEffects`: each effect once, inside the unit; one that throws leaves nothing of the unit, the account rows
    included; `sessionEnded` once for each session removed, for each way one ends (sign-out by secret and by
    credential, a replacing sign-in, a revocation, an installation, a sweep);
13. under the standard rules the existing cases, unchanged (R 114 a store on ClickHouse today,
    `docs/drafts/20261130-1135-storage-ports-plan.md:128`).

Chronicle's contracts on both of its stores (slice C3): in `AccessEpochsContract`, each way a session ends advances
the security epoch in its unit, and a sign-in, a renewal, a mint and a revoke do not (H no case isolates a deletion
today); in `ArchiveLifecycleContract`, the user, session and token cases its header lists as waiting (H ALT:15-17).

### 7.4 How a slice shows that PostgreSQL behaves as designed

A recording JDBC driver in front of PostgreSQL's (AHC already has one, H AHC:390) records statement texts and
transaction boundaries, no parameters, of a fixed scenario before and after the slice; the difference is kept as
evidence. For L1 and L2 the expected difference is 5.2. For C2a and C2b it is this table and nothing else (I: the
numbers are read off AP's code and are replaced by the measured ones):

| Operation | Today: transactions, statements | Designed |
|---|---|---|
| resolving a session or a token | 1, 1 (R `Auth.scala:208,224`) | 1, 4: the directory, the credential's row, its owner's fingerprint (not for an imperative owner), the projection row |
| a re-check inside a unit | 1 more statement | 4 more |
| a configured user's sign-in | 1, 3 (H AHC:527, at `4229b3b1`) | 2 transactions: the first reads the directory and ends for want of the derivation; the second reads the directory, takes the owner's exclusion, reads the fingerprint and the projection, inserts. About 6 statements |
| a sign-out | the route resolves, then 1 transaction: two row locks, the re-check, the delete (R `Auth.scala:228,256-262`) | the route resolves, then 1 transaction: the directory, the session and its fingerprint, the exclusion, both again, the delete |
| a mint | the mutex, two row locks, the re-check, a table lock, the count, the insert (R `Auth.scala:263-271,279-287`) | the exclusion, `hold`'s reads, the owner's tokens, the insert |
| a start that changes nothing | `PostgresLifecycle.scala:90-106` | the same projection statements; the fingerprints and the sessions read once each; the directory's exclusion as today; no owner's exclusion and no write of the library |

The scenario for C2a: both sign-in routes in both modes, an authenticated read, a raw window, a renewal, both
sign-outs, an administrator's disabling, a password change, a start with an unchanged and with a changed
declaration, a start with the master switch off. For C2b: a bearer's request, a mint and a revoke on both planes, a
token's job operation, the list, a start with configured tokens added, rotated and removed.

## 8. The slice plan

Sizes: S about a day of an agent with its review, M two to three, L more. Every slice ends with the verify target
of what it touches (`scripts/verify all` for `shared/`, R `AGENTS.md:5-9`).

| Slice | What | Needs | Size | Shown by |
|---|---|---|---|---|
| S2-AP | (in review) derivations outside the units | - | - | its own gate |
| **L1** | Library, the rows and the rules: scopes, `managed`, a session's end, `AccountRules` (ids, kept tokens, the admitted form, the scopes' rule), the three columns by `AccountSql.initialize`, the in-memory rows, the ClickHouse bodies and layout 2. Standard rules everywhere: no service changes behaviour | S2-AP merged; decisions P1, P2, P3, P6 | M | the account contracts on three stores with new cases (section 7); the statement trace of the three services' suites and of the four account contract suites on PostgreSQL: equal but for the two `INSERT` texts and the initialiser (section 5); no line of the three services' main sources in the diff |
| **L2** | Library, the operations and the hook: `AccountEffects`, `hold`, `live` and `grant` on the reads, `endSession`, `installManaged`, the sweeping installation; the facade for in-memory rows in a caller's unit (the open slice G3 needs the same) | L1 | M | contract cases on three stores; the traces of L1 again, now equal without exception |
| **C1** | Chronicle, characterisation and schema: the cases that pin what is pinned nowhere today (a session's deletion alone advances the epoch; an imperative sign-in ends the presented session; a configured owner's token works again; the master switch off deletes sessions; a revoked configured token is active after a start; a non-UUID token id is `not-found`; a mint counts only tokens that are not revoked), written against today's code; `AccountSql.initialize` in the start (empty shared tables) | - (beside L1, L2) | S to M | the new cases pass on today's code; Chronicle's trace equal but for the initialiser's statements at a start |
| **C2a** | Chronicle, sessions on the library: migration `034` with its down script and its suite; the installation of the declared directory; sign-in, sign-out, renewal, the 13 re-checks, the core over the library's sessions with Chronicle's effects; the owner's exclusion in place of the mutex and the row locks. Tokens stay in `ch_tokens`, authorised through `hold` | L2, C1; decisions P4, P5 | L | section 7's retargeted suites; a statement trace of a fixed scenario before and after whose difference is the table of 7.4 and nothing else; the move's suite (copy, refusal, repeat, down, forward again); `scripts/verify chronicle`, the restart acceptance |
| **C2b** | Chronicle, tokens on the library: migration `035` with its down script and suite; bearer resolution, mint, revoke, list, the job operations' check, `installManaged`; `StaticTokens.reconcile` and the table locks go | C2a | M | as C2a, for the token statements |
| **C3** | Chronicle, what remains of F5 (below) | C2b, L2's facade, F8 merged if it touches the same adapters | L | its contracts on both stores |

**Order and parallelism.** L1 and C1 run beside each other; L2 after L1; C2a after L2 and C1; C2b after C2a; C3 last.
S2-M (Haystack's migration tool, which carries sessions and tokens, R the plan `:717-719`) and the ClickHouse work of
the other services should start from L1's layout, or carry it later (section 9). G2 (the PostgreSQL building blocks
in a package of their own, the plan `:122`) touches the same files as L1 and L2: before or after them, not beside.

**Every landing leaves `main` deployable.** L1 and L2 add columns that older binaries ignore (section 5). C1 adds
empty tables. C2a and C2b are each a complete move of one table with its way back; each is an offline step for a
Chronicle deployment and none for the other three. Between C2a and C2b Chronicle runs with sessions on the library
and tokens on its own table, which is a state the design keeps whole: a token's owner is still judged by `ch_users`,
which the same units write.

**What remains of F5** (R `docs/drafts/20261130-1200-chronicle-storage-inventory.md:981`), as slice C3:

- `Credentials` shrinks to Chronicle's mapping between its `Identity` and the library's credential, over
  `AccountStorage` (resolve, re-check, renewal, the account view): no store of its own.
- `OwnerMutations` as planned (`mutate(owner)(view => A)`: receipts, groups and invitations, purge, retries, reindex,
  the profile switch; inventory `:942`), with one change: its view exposes the library's `AccountStore` of the same
  unit, and its exclusion is the library's owner exclusion, so "the caller's credential, once checked in the unit,
  stays valid until it ends" is `hold`.
- The in-memory side: Chronicle's in-memory store gets sessions and tokens by holding the library's in-memory rows in
  its unit (today it has users and an epoch and neither sessions nor tokens, H `StoreAdapter.scala:192-197`,
  `ArchiveContract.scala:23,380-392,745-755`), with Chronicle's effects advancing its epoch.
- `RunAuthorization` in memory on that store, in place of the test's own state (H RAT:87); `Application` loses
  `Database` (R `Application.scala:27,37`).
- The contracts that waited for the sessions (R inventory `:992-997`, `:1016`): the session cases of
  `AccessEpochsContract`, the user, session and token cases of `ArchiveLifecycleContract`.

**Decisions each slice waits for** (section 10): L1 for P1 (a session's end), P2 (managed tokens as rows), P3 (the
account schema's version) and P6 (the two tightenings and the pruning); C2a for P4 (offline application, the tables
dropped) and P5 (the split in two moves); none of C1.

## 9. ClickHouse

### 9.1 What Chronicle takes from `shared/service-auth-clickhouse`

- **The whole account store in Chronicle's own unit**: `ClickHouseAccounts.writing(view, clock, history)(work)` and
  `reading(view, clock)(work)` over the view of a unit that Chronicle's storage runs, and `initialize(view)` for the
  layout's row (R AP:`shared/service-auth-clickhouse/src/main/scala/ponygirls/auth/clickhouse/ClickHouseAccounts.scala:33-58`).
  Haystack's storage composes its items with the accounts this way
  (R AP:`haystack/server/src/main/scala/haystack/storage/clickhouse/ClickHouseStorage.scala:57,70`). The account
  rows are the kinds `account.*` of Chronicle's `control` table, beside the kinds of Chronicle's own prefix
  (R AP:`shared/service-auth-clickhouse/README.md:73-93`).
- **`IndexingPreferenceLayout`**, for Chronicle's indexed reads of the owners' choices at the unit's snapshot
  (R the same README `:114-127`), in the place of `IndexingPreferenceSql`'s SQL forms.
- **Not needed any more**: the "public entry in the ClickHouse account module for the imperative core over a
  caller's own sessions" that the comparison named for the narrower option
  (R `docs/drafts/20261130-1135-storage-ports-plan.md:659-661`). With the sessions in the library the core runs over
  the library's own.

### 9.2 What the module must expose

- `AccountRules` and `AccountEffects` on `writing`, on `ClickHouseAccountStorage` and on its `checked` installation;
  the sweeping installation and `installManaged` come with `RepositoryAccountStore`, which the module is over
  (R AP:`ClickHouseAccounts.scala:39-40`).
- The bodies of layout 2: `scopes` and `managed` on a token, `expires` on a session.
- The store's clock for a session's end: the stamp of the unit (`ReadView.stamp`); the README's sentence that nothing
  is judged by it gets its exception (2.4).
- **An effect for a change of an indexing preference.** On PostgreSQL a trigger on the library's preference table
  advances Chronicle's two epochs (R `chronicle/migrations/032_indexing_eligibility.sql:8-22`). On ClickHouse nothing
  does. The need exists without this move, since Chronicle's preferences are the library's already; it is named
  here so that `AccountEffects` is shaped to take it (one more member, called by the preference rows when a
  preference's epoch changes). It belongs to the design of Chronicle on the engine (S2-CD).
- Exclusion needs nothing new: `hold` takes nothing and reads the unit's one state; of two units that write, the one
  that commits second is refused (R the README `:55`).
- **Cost** (I, from Haystack's measurement, R the README `:179-180`): resolving a credential is a unit that only
  reads, four statements and about 24 ms there; Chronicle's projection row is a fifth. A raw file's window and each
  of the other re-checks would pay that. A read cache inside a unit is recorded as not built (R the README `:217`).
  To be measured by S2-CD before Chronicle's ports are cut for the engine.

### 9.3 What the layout change means for a Haystack store written before it

- The account layout goes from 1 to 2 (R AP:`ClickHouseAccounts.scala:25`). Bodies are read strictly: a field that is
  absent is a fault, never a default (R the README `:95`, AP:`AccountCodecs.scala:10-15`), and `initialize` refuses
  a store of another layout, `config` (R AP:`ClickHouseAccounts.scala:33-37`). So code of layout 2 refuses a store
  of layout 1.
- R no such store holds production data: no service is wired to the module on `main`
  (the README `:6`); Haystack's selection of its store is merged on the integration branch and waits for S2-AP
  (R `docs/drafts/20261130-1135-storage-ports-plan.md:31-34`); PostgreSQL is the only production backend until step
  3 (the plan `:15-16`).
- **D, P7.** L1 changes the layout before a store of layout 1 can hold data that matters, and builds no upgrade: a
  development store is made again. If the owner wants the stores of today's integration branch to survive, L1 gets
  an upgrade inside `initialize`: one unit that writes every session's and every token's rows again with the
  standard values of the new fields and then records 2. It is bounded by the unit's size: three row versions for a
  session or a token, at most 1,048,448 a unit (R the README `:155-157`), so about 350,000 sessions and tokens (I).
- Haystack's migration tool from PostgreSQL (S2-M) writes layout 2 if it is built after L1, and carries the three
  new columns, which hold standard values in every row of the three services.

## 10. Open questions for the owner, and what is not verified

Each with its options, their cost and a recommendation. P6 is three vetoes.

| # | Question | Options and cost | Recommendation |
|---|---|---|---|
| P1 | A session's end | **Keep** (2.4): a nullable column in four databases, a clock rule on three stores, about three contract cases a store; nothing changes for anyone. **Retire**: sessions have no end; the move copies no session that has one (its holder signs in again; production had none on 2026-11-18, 4.6 asks again); the sentences on ends go from `chronicle/CONTRACT.md:9`, `AccessEpochs.scala:18-19` and `ArchiveLifecycle.scala:92`; about twenty cases are deleted or end a session another way | Keep in this move. If it is to be retired, as its own earlier slice in Chronicle, so that a removal of behaviour is reviewed as one and not as a side effect of a storage move; L1 then drops 2.4 |
| P2 | Configuration-managed tokens | **Rows in the library** (2.5): every pinned rule holds; the library then has both forms, rows for Chronicle and digest files for the other three. **The library's digest lookup in the process**: no rows; a configured token's creation time is no longer kept (the account JSON allows `null`, R `chronicle/CONTRACT.md:23`; the WebSocket's `TokenInfo.createdAt` is a required text, R `chronicle/models/chronicle.baboon:96`); a token removed by a start stays valid in another running process until it restarts; the limit over both kinds and the collisions need the configured set passed into the store's operations. Chronicle's files would hold secrets in both | Rows |
| P3 | The account schema's version in the other three | **2** (5.1): older binaries keep starting, no way back to script. **3**: an older binary refuses to start until an operator sets the row back; protects against a misreading that cannot happen with these columns | 2 |
| P4 | How the move is applied | **Offline, tables dropped, a tested way back** (4.3, 4.4). **Tables kept empty for a release**: an old server beside then answers `401` to valid sessions and tokens where the dropped table makes it answer `5xx`; a collector may take a `401` for a revoked token (I). **Online** (both stores written for a release): large, its failure cases undesigned | Offline, dropped |
| P5 | One move or two | **Two** (sessions in C2a, tokens in C2b): two smaller reviews, each move whole; two migrations and two ways back; a deployment may still take both in one start. **One**: one migration, one larger slice | Two |
| P6 | Three differences proposed for acceptance (section 3) | Row 22, revoked tokens beyond the 100 newest of an owner are removed: veto costs one rule value and a case. Row 23, a token's name may hold no control character: the same. Row 24, a declared id or login outside the library's directory rule refuses the start: a veto needs a second directory rule in the library | Accept all three. Rows 22 and 23 are cheap to build around; I propose them all the same because each would be a permanent rule of the shared library for a behaviour that no test and no sentence of the contract asks for. 4.6 shows whether row 22 or 24 touches production |
| P7 | A ClickHouse store of account layout 1 | **Refused, made again** (9.3). **Upgraded by `initialize`**: small, in L1 | Refused, while none holds data that matters |
| P8 | A configured user's sign-in and the presented session | **Kept valid**, as today and as designed (2.7). **Ended**, as the library does for the other three: a copy of the earlier cookie stops working at the next sign-in; AHC:339 and `chronicle/CONTRACT.md:21` change | Keep; it is no part of this move |
| P9 | A bound on the cost | Resolving a credential is four statements where it was one (7.4). **Measure and report** in C2a. **A gate**: a figure the owner names for an authenticated read and for a raw window, below which C2a may land | Measure and report |

Decided here without a question, each open to a veto: scopes opaque (2.1); the library's ids for sessions and UUIDs
for Chronicle's tokens (2.2); the security epoch by trigger on PostgreSQL and by effect elsewhere (2.8); one
exclusion, the library's (2.9); Chronicle's projection gate beside every check (row 28); the identity of a moved
session from the stored credential (4.2); the way back copies only live sessions (4.4).

**Not verified.**

- Nothing was run: no build, no test, no statement, no measurement. Every "after" count of statements and
  transactions is read off AP's code.
- PostgreSQL facts taken from knowledge and not run on the pinned build: an `ADD COLUMN` with a constant default
  does not rewrite and takes the table exclusively; `ADD COLUMN IF NOT EXISTS` takes that lock before it looks;
  `sha256(bytea)` and `gen_random_uuid()` are in the core; the cast of an ISO text with more than six decimals;
  `DROP TABLE` fires no row trigger; the server logs the key of a unique violation.
- Production: the counts of 4.6 (the only figure is the report of 2026-11-18, no session with an end); the form of
  the configured secrets; whether more than one Chronicle process runs against one database during a deployment;
  which release will be the old one at the move.
- AP is in review at `1869f8ca`: its ports can still change, and so can its line numbers.
- Chronicle's tests were read by a helper, not by me line by line; that a case "pins" a behaviour is a judgement
  from reading. My count of test lines agrees with its (100).
- Not read: the Settings page that renders the token list, the CLI and the collector beyond the helper's hits
  (inferred unaffected, since no reply changes); Manure's owner-key mapping and its grants keyed by a session
  (inferred unaffected, since no entry point they use changes); Blabber's use of the lifecycle record.
- The cost on ClickHouse for Chronicle; whether the slices running now (F8, S2-CD, S2-PB2) change `Auth`,
  `PostgresLifecycle` or the start's list before these begin.
- The old release's answers in 4.3 are read from this base's code, not from the release that will be deployed
  before the move.
