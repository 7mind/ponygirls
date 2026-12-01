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
| about 69 places of raw SQL in nine suites, three lock cases | H 100 lines in 30 test files name one of the two tables: 32 resets (`TRUNCATE`) in 23 files, 38 that set state up, 21 that assert on rows, 6 that match SQL text or DDL, and 3 lock statements (PBS:164, AHT:207, AHT:301) which five test sites use (PBS:177, 196, 243; AHT:170, 294). The 68 lines that are not resets are in 14 files |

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

- resolving a session or a token to an identity, and every re-check of one (the 13 sites): the library's reads;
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
for the three). Working names
throughout.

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
- **Port sentence.** `installManaged(tokens)`, in the unit of an installation, under the directory's exclusion and the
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
  - **`grant(users, secret)`** on the reads: the bearer's credential with its token's scopes and `managed`, from the
    same row as `bearer` (one read, I).
  - **`endSession(users, session)`**: a sign-out by the credential, for callers that hold no secret (the WebSocket's
    `Logout`, R `Auth.scala:441`); `logout(users, secret)` exists.
  - **An installation that sweeps**, `AccountRules.installation = Sweeping` (the standard is `Scoped`, today's).
    **Port sentence.** Besides the installation of today, it ends every stored session that is not live under the
    directory being installed (its owner not of standing, a password identity that is not its owner's, an end that
    has passed), whoever owns it, and takes the exclusion of every owner it writes in the one call of the lock
    order. This is the start's rule "the browser sessions of every disabled user and every session past its end are
    deleted" (R `ArchiveLifecycle.scala:92`, `PostgresLifecycle.scala:105`), which the scoped installation does not
    keep for imperative owners (R AP:`Accounts.scala:84-88`: "imperative owners have none and are never touched").
- **The cases that block on locks today, and what they block on after** (H for the tests):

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
  kept: a start takes the directory, then its whole owner set in one call. Chronicle's units name one owner.

### 2.10 Summary

| Extension | Port | PostgreSQL | Memory | ClickHouse | The other three |
|---|---|---|---|---|---|
| scopes | `issue(…, scopes)`, `grant`, `AccountRules.scopes` | column `scopes` | field | field, layout 2 | column; `api` in every row |
| token id | `AccountRules.tokenIds` | - | - | - | nothing |
| disabled owner's tokens | `AccountRules.disabledOwnerTokens` | - | - | - | nothing |
| a session's end | liveness, `AccountRepository.now` | column `expires_at` | field | field, layout 2 | column; always null |
| managed tokens | `installManaged`, `AccountRules.bearerForm` | column `managed`, `updateToken` | field | field, layout 2 | column; always false |
| limit over both | follows from the rows | - | - | - | nothing |
| presented session | none (an argument) | - | - | - | nothing |
| hook | `AccountEffects`; the service's unit | the service's connection | G3's facade | the caller's view | nothing |
| exclusion | `hold`, `live`, `endSession`, a sweeping installation | advisory locks | one unit at a time | `conflict-with-writer` | nothing |

## 3. Every behaviour difference, decided

"Built around" means Chronicle behaves as today; the column says by what. "Accepted" is a proposal (P) the owner can
veto; the cost of building it around is given. Rows 1 to 9 are the comparison's list, 10 to 27 are those it did not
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
| 18 | A configured user's password is verified inside the sign-in's transaction: 1 transaction, 3 statements (H AHC:527) | outside it: 2 transactions (R AP:`shared/service-auth/README.md:137`) | **Accepted**: it is decision Q266 reaching Chronicle's own login. Nobody notices; pinned counts change (section 7) |
| 19 | An unknown login costs two derivations (a hash of a fixed word, then its verification: R `Auth.scala:157-158`), a known one costs one | every sign-in costs one (R AP:`shared/service-auth/README.md:83-99`) | **Accepted**: the cost no longer tells an unknown login from a known one. Building it around would mean keeping the difference |
| 20 | Resolving a session or a token is one statement, a join with `ch_users` (R `Auth.scala:208,224`) | three: the directory, the credential, its owner's fingerprint (two for an imperative owner; R AP:`Accounts.scala:183-192`, `ImperativeAccountSql.scala:48-52`) | **Accepted**: it is the library's rule deciding. An operator sees more statements; the slice measures them. Building it around would be Chronicle's own SQL over the library's tables, which is the code the decision removes |
| 21 | Every process follows `ch_users` as the last start wrote it | a process serves a declared user only while its own declaration of that user equals the stored fingerprint (R AP:`Accounts.scala:62-65`) | **Accepted**. While two processes with different declarations of a user overlap (a start with a changed password hash beside a serving process), the process with the older declaration refuses that user's sessions and tokens until it stops. Today it refuses the sessions (deleted) and still serves the tokens. Fail closed; not built around, because the fingerprint is how the library keeps a stale process from restoring authority |
| 22 | Revoked tokens are kept for ever (no statement deletes one) | the library keeps the 100 newest revoked ones of an owner (R AP:`Accounts.scala:72-74,224`) | **Accepted** (P): the list already shows at most 100 entries, active first, so no entry that a user could count on leaves it (H TVT:27 needs 98 of 100; none needs more). Receipts keep naming a token by its id (H JOH:290). Building around: one rule value and a contract case |
| 23 | A token's name is any text of 1 to 128 characters (R `Core.scala:19`, `Auth.scala:265`) | a name with a control character is `invalid` (R AP:`Accounts.scala:206`) | **Accepted** (P): a tightening; existing names are carried over as they are. Building around: one rule value |
| 24 | A configuration may declare any distinct ids and logins (R `Core.scala:119`) | an id over 128 characters or with U+0000, a login over 128 characters or with a control character, refuses the start, `config` (R AP:`Accounts.scala:44-56`) | **Accepted** (P): `check-config` says so before a start; the production query of 4.5 shows whether any exists. Building around is not possible without a second directory rule in the library |
| 25 | A token's creation time is the text the server wrote, up to nine decimals (R `Auth.scala:268`) | a migrated token's is cut to the microsecond; new ones are written so (R AP:`Accounts.scala:210-211`) | **Accepted**; not visible in practice |
| 26 | A presented value of any form is looked up by its hash | a value outside the admitted form is refused before the lookup, with the same answer | No difference for a session or an issued token; managed secrets by `bearerForm` (2.5) |
| 27 | An old-release server may run beside a starting one | the first application is an offline step | **Accepted** (section 4.3) |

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
5. The installation (in place of `:90-105`): the directory's exclusion and the shared check as today (`:90`); the
   projection of the declared users into `ch_users` with today's two statements (`:91`, `:94`), and of the active
   imperative accounts (`:99-103`); the library's sweeping installation of the declared directory (2.9), which ends
   what `:93` and `:105` ended; from `035` on `installManaged` in place of `StaticTokens.reconcile` (`:104`); the
   owner targets (`:106`).

### 4.2 The data migration

Inside the same transaction, skipped when the table does not exist (I: every statement can run again; a second
start finds nothing to do).

1. `LOCK TABLE ch_sessions IN ACCESS EXCLUSIVE MODE` (`035`: `ch_tokens`): it waits for a transaction of another
   process that uses the table, and nothing is written to the table afterwards.
2. A check that refuses the start, `migration-required`, with the count and the remedy, before any write: for `035`
   a token whose `info` holds no name, no list of scopes or no creation time in the form the server writes. None can
   exist through the server (R `Auth.scala:268-269`, `StaticTokens.scala:47-50`); the query of 4.5 counts them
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
  table). It is classified a fault (R `PostgresFailures.scala:48`) and answered `503` or `500` `unavailable`
  (R `Http.scala:75,371,464`): the old server accepts no credential and calls none invalid. Its workers go on (they
  read `ch_users`, which is unchanged). After `034` alone its bearer requests still work and its browser requests
  fail; after `035` both fail (I).
- **An old release started afterwards without the down script** creates the tables again, empty, by its own `001`
  (R `chronicle/migrations/001.sql:3-4`) and serves: its configured tokens work (it writes them from the files),
  every earlier session and issued token is unknown to it, new sign-ins work. Nothing that was revoked is revived in
  either direction: the old release cannot see the library's rows, and the next start of this release moves what
  the old one wrote and judges every session by its password identity and its owner's standing (I). A token issued
  before stays what it was, although the old release did not list it.
- **Therefore** the first application is an offline step: stop the old server, start the new one. That is the rule
  migration 033 already has (R `chronicle/docs/operations.md:374`). An online path (both stores written for a
  release, read from one) is possible and not designed here: it doubles every credential statement for one release
  and its own failure cases need a design of their own (P4 in section 10).

### 4.4 The way back

`chronicle/scripts/down-034-shared-sessions.sql` and `down-035-shared-tokens.sql`, in the form of the existing down
scripts (preflight, dry run, apply, one transaction, `DOWN034.<key>|<value>` lines that carry counts and never a row;
R `chronicle/scripts/down-033-claim-order.sql:1-12`), run by the operator with the server stopped, each tested by a
suite as the others are (R `ClaimOrderMigrationTest.scala:209`). `down-035` is run before `down-034`.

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
  one after the other, never one inside the other (R AP:`shared/service-auth/README.md:12-13,56-60`); the credential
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
SELECT 'scope.' || s AS k, count(*) AS v FROM ch_tokens, jsonb_array_elements_text(info->'scopes') s GROUP BY 1 ORDER BY 1;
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

## 8. The slice plan

Sections 5 to 7 and 9 follow; the plan is here because sections 2 to 4 decide it. Sizes: S about a day of an agent
with its review, M two to three, L more. Every slice ends with the verify target of what it touches
(`scripts/verify all` for `shared/`, `AGENTS.md:5-9`).

| Slice | What | Needs | Size | Shown by |
|---|---|---|---|---|
| S2-AP | (in review) derivations outside the units | - | - | its own gate |
| **L1** | Library, the rows and the rules: scopes, `managed`, a session's end, `AccountRules` (ids, kept tokens, the admitted form, the scopes' rule), the three columns by `AccountSql.initialize`, the in-memory rows, the ClickHouse bodies and layout 2. Standard rules everywhere: no service changes behaviour | S2-AP merged; decisions P1, P2, P3, P6 | M | the account contracts on three stores with new cases (section 7); the statement trace of the three services' suites and of the four account contract suites on PostgreSQL: equal but for the two `INSERT` texts and the initialiser (section 5); no line of the three services' main sources in the diff |
| **L2** | Library, the operations and the hook: `AccountEffects`, `hold`, `live` and `grant` on the reads, `endSession`, `installManaged`, the sweeping installation; the facade for in-memory rows in a caller's unit (the open slice G3 needs the same) | L1 | M | contract cases on three stores; the traces of L1 again, now equal without exception |
| **C1** | Chronicle, characterisation and schema: the cases that pin what is pinned nowhere today (a session's deletion alone advances the epoch; an imperative sign-in ends the presented session; a configured owner's token works again; the master switch off deletes sessions; a revoked configured token is active after a start; a non-UUID token id is `not-found`; a mint counts only tokens that are not revoked), written against today's code; `AccountSql.initialize` in the start (empty shared tables) | - (beside L1, L2) | S to M | the new cases pass on today's code; Chronicle's trace equal but for the initialiser's statements at a start |
| **C2a** | Chronicle, sessions on the library: migration `034` with its down script and its suite; the installation of the declared directory; sign-in, sign-out, renewal, the 13 re-checks, the core over the library's sessions with Chronicle's effects; the owner's exclusion in place of the mutex and the row locks. Tokens stay in `ch_tokens`, authorised through `hold` | L2, C1; decisions P4, P5 | L | section 7's retargeted suites; a statement trace of a fixed scenario before and after whose difference is the table of 5.3 and nothing else; the move's suite (copy, refusal, repeat, down, forward again); `scripts/verify chronicle`, the restart acceptance |
| **C2b** | Chronicle, tokens on the library: migration `035` with its down script and suite; bearer resolution, mint, revoke, list, the job operations' check, `installManaged`; `StaticTokens.reconcile` and the table locks go | C2a | M | as C2a, for the token statements |
| **C3** | Chronicle, what remains of F5 (below) | C2b, L2's facade, F8 merged if it touches the same adapters | L | its contracts on both stores |

**Order and parallelism.** L1 and C1 run beside each other; L2 after L1; C2a after L2 and C1; C2b after C2a; C3 last.
S2-M (Haystack's migration tool, which carries sessions and tokens, R the plan `:716-718`) and the ClickHouse work of
the other services should start from L1's layout, or carry it later (section 9). G2 (the PostgreSQL building blocks
in a package of their own, the plan `:123`) touches the same files as L1 and L2: before or after them, not beside.

**Every landing leaves `main` deployable.** L1 and L2 add columns that older binaries ignore (section 5). C1 adds
empty tables. C2a and C2b are each a complete move of one table with its way back; each is an offline step for a
Chronicle deployment and none for the other three. Between C2a and C2b Chronicle runs with sessions on the library
and tokens on its own table, which is a state the design keeps whole: a token's owner is still judged by `ch_users`,
which the same units write.

**What remains of F5** (R `docs/drafts/20261130-1200-chronicle-storage-inventory.md:981`), as slice C3:

- `Credentials` shrinks to Chronicle's mapping between its `Identity` and the library's credential, over
  `AccountStorage` (resolve, re-check, renewal, the account view): no store of its own.
- `OwnerMutations` as planned (`mutate(owner)(view => A)`: receipts, groups and invitations, purge, retries, reindex,
  the profile switch; inventory `:941`), with one change: its view exposes the library's `AccountStore` of the same
  unit, and its exclusion is the library's owner exclusion, so "the caller's credential, once checked in the unit,
  stays valid until it ends" is `hold`.
- The in-memory side: Chronicle's in-memory store gets sessions and tokens by holding the library's in-memory rows in
  its unit (today it has users and an epoch and neither sessions nor tokens, H `StoreAdapter.scala:192-197`,
  `ArchiveContract.scala:23,380-392,745-755`), with Chronicle's effects advancing its epoch.
- `RunAuthorization` in memory on that store, in place of the test's own state (H RAT:87); `Application` loses
  `Database` (R `Application.scala:27,37`).
- The contracts that waited for the sessions (R inventory `:991-997`, `:1016`): the session cases of
  `AccessEpochsContract`, the user, session and token cases of `ArchiveLifecycleContract`.

**Decisions each slice waits for** (section 10): L1 for P1 (a session's end), P2 (managed tokens as rows), P3 (the
account schema's version) and P6 (the two tightenings and the pruning); C2a for P4 (offline application, the tables
dropped) and P5 (the split in two moves); none of C1.
