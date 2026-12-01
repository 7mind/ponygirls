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
