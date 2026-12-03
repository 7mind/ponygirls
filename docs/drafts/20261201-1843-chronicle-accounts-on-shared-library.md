# Chronicle's credential store on the shared account library: the design

Status: design only, for owner decision Q273 (option 2: "The whole credential store on the shared library, accepting
the schema change in the other three services and either building around or accepting the behaviour differences
listed"). The decision is applied here, not reopened. No code, test or other document was changed; nothing was built,
run or measured, and no service or database was contacted.

Revision 3, after two reviews. Revision 2 changed: an older release cannot start on a moved database until the down
script has run, and a table found there again ends the library's sessions (4.1 to 4.4; the first version said,
wrongly, that such a start revived nothing); Chronicle's mutation mutex stays and a credential is pinned by its own
row, so a sign-out and a renewal wait for no long mutation (2.9); the managed installation refuses what today's
reconciliation refuses (2.5); a token is judged by its owner's enabled state and not by the fingerprint (2.3); a
configured sign-in with a disabled projection row stays `401` (2.8). Revision 3 changes: the library's rule for a
declared user is stated whole, with the empty owner id as a veto of its own and the three cases that pin today's
behaviour (section 3, rows 24, 30, 31; 4.6; 7.1; P6); Chronicle's part in the core's operations is its own sessions
over the library's, not callbacks (2.8, 9.1); what a token's gate does not cover in an older process (2.3, row 21);
a token row that cannot be carried refuses the start (4.2); the form of stored cookies is read from the history
(4.2); the slices' decisions (section 8).

## 0. How to read this

- **R** marks a statement read in a file, with `path:line`. Without a prefix a path is of this worktree at `4229b3b1`
  (the integration branch `agent/storage-ports`). **AP:** is the slice in review that moves the password derivations
  out of the units of work (`.worktrees/wt-ponygirls-account-derivations` at `1869f8ca`, branch
  `agent/account-derivations`): the shared port "as it will be". Its paths start at `shared/`. That branch has moved
  since: on 2026-12-01 21:08 UTC its worktree was at `4a89e500`, five commits later, which change the rules of the
  derivations and their Scaladoc and no line of `ImperativePorts.scala`, `AccountSql.scala`,
  `SharedAccountSessions.scala`, `RepositoryAccountStore.scala` or the ClickHouse module (R
  `git diff 1869f8ca..4a89e500`). Line numbers here stay those of `1869f8ca`.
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
| about 69 places of raw SQL in nine suites, three lock cases | H 100 lines in 30 test files name one of the two tables: 32 resets (`TRUNCATE`) in 25 files, 38 that set state up, 21 that assert on rows, 6 others (four match the text of a statement), and 3 lock statements (PBS:164, AHT:207, AHT:301) which five test sites use (PBS:177, 196, 243; AHT:170, 294). The 68 lines that are not resets are in 14 files. Two more test sites hold a lock that this search does not find, the owner's mutex by its key (AHT:237, ORA:268; section 7.1) |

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

**Deleted from Chronicle**: `ch_sessions`, `ch_tokens` and their three triggers; the 34 statements; the session
statements of the class `AccountStore` (R `Auth.scala:65-108`), the configured login's own verification and insert
(`Auth.scala:153-163`), the session and token statements of `Auth` (`:205-293`, `:365-368`, `:441`), the table locks
(`:266`, `:274`, `StaticTokens.scala:33`), `StaticTokens.reconcile` (`StaticTokens.scala:31-52`; the reading of the
token files, `:11-30`, stays), `PostgresLifecycle.scala:93,104,105`.

**Kept in Chronicle, on purpose** (2.8, 2.9): its mutation mutex for an owner; the share lock on a user's row, now
the projection's; the lock on a credential's row, now on the library's row through `pin`; its sessions for the
core, now over the library's (the rest of `Auth.scala:65-108`); and its identity history over `ch_users`
(R `Auth.scala:109-110`).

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

### 2.3 The owner's state and its tokens, a policy (D)

- **Port sentence.** `OwnerTokens.Revoked` (the standard): an installation revokes the issued tokens of every owner
  of its scope that is not eligible, and so does the core when an administrator disables an imperative account; they
  stay revoked; and a bearer authenticates only while its owner's entry is the one last installed (the fingerprint).
  `OwnerTokens.Gated`: nothing revokes a token for its owner's state; a bearer is refused exactly while its owner is
  not enabled in the directory, and authenticates again once it is; the fingerprint is not asked for a token (it
  still binds every session).
- R the two places that revoke are AP:`Accounts.scala:106` (the installation) and `ImperativeAccounts.scala:583`
  through `AccountSessions.revokeTokens` (AP:`ImperativePorts.scala:66-67`, whose comment already names Chronicle's
  case); the fingerprint is asked for a token at AP:`Accounts.scala:191,197`.
- **Chronicle** states `Gated`: today a token is judged by `NOT t.revoked AND u.enabled` and by nothing else
  (R `Auth.scala:224`; pinned: H AHT:410 line 450, STT:26 line 52, JOH:234).
- **Why the fingerprint is not asked for a token.** With it, a process whose declaration of a user differs from the
  one last installed would refuse that user's tokens with `401` (section 3, row 21), and a collector stops an entry
  at a `401` at once, until someone retries it by hand (R `chronicle/collector/src/uploads.ts:53`, `ingest.ts:82`,
  `collector.ts:492`, `spool.ts:347,350-354`). Today a token survives a change of its owner's password or login in
  every process. What the fingerprint protects there, that a process with an older declaration does not restore a
  disabled owner's authority, Chronicle's gate on the projection row keeps (section 3, row 28): the start that
  disables an owner disables the row that every process reads at every check.
- **What the gate does not carry across processes.** It is judged by the directory of the process that checks. A
  process in whose declaration the owner is absent or disabled answers `401` to the owner's tokens whatever the
  projection says: for a user that a newer start added or enabled again, and for an imperative owner while that
  process has the master switch off. Today such a process accepts the token as soon as the newer start has
  committed, because it reads `ch_users` (R `Auth.scala:224`). Before the newer start it answered `401` to the same
  token in both worlds, but for a user the newer start added. Row 21 of section 3 carries this as accepted.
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
  exclusion of every owner it changes. Refused `config`, each judged on the rows as the unit finds them and before
  any write: (1) a listed id that a row of another owner holds, managed or issued; (2) a listed id that an issued
  token holds; (3) a listed digest that a row of another id holds, issued or managed, a row that the same
  installation would remove or write again included; (4) two of the list with one id or one digest; (5) an owner
  whose active issued tokens and listed tokens together exceed the limit. Then each token of the list is added, or
  its row is written again with its digest, name and scopes, its creation time kept, and is active; a managed token
  that the list no longer has is removed; issued tokens stay. **An installation never changes a row's owner.** A
  name is kept as the declaration gives it: the rule for an issued token's name (section 3, row 23) is not applied,
  so no start is refused for a name that its configuration admits (R `Core.scala:132`). `revoke` refuses a managed
  token (`forbidden`). A managed token is never revoked or pruned; while its owner is not enabled it is refused as
  an issued one is.
- R this is `StaticTokens.reconcile` said over the library's rows: the limit (`StaticTokens.scala:34-37`); the id's
  rule (`:39-41`: a row under a listed id must be the same owner's and managed); the digest's rule (`:42`: no row of
  another id may hold it, asked before the removals of `:45`); the removal (`:45`); the rewrite, which names no
  owner (`:47-50`). Pinned by H STT:26: another owner's configured id (lines 54-55), an issued token's id (60-61), an
  issued token's secret (63-64); the list's own duplicate secret (34-35), which the reading of the configuration
  refuses before the store is asked (`StaticTokens.scala:28`); the source (43), the immutability (44), the creation
  time (49), the removed mapping (56). Also TVT:45, AHT:104-109, ALT:213.
- **A digest that another managed row holds** (a secret moved from one configured id to another, or two swapped) is
  refused, as today (D). So no installation writes a digest that a stored row holds, and the unique digest needs no
  care on any store. An operator notices what they notice today: moving a secret between two configured ids takes
  two starts. Permitting it would need one installation's removals and rewrites ordered so that no two rows hold one
  digest at any statement, on three stores; not built.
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

Three things together are the hook.

**(a) The unit is the service's.** The library's operations run in a unit of work the service opens, beside the
service's own writes: on PostgreSQL on the service's connection (R the building blocks take the caller's
`Connection`, AP:`AccountSql.scala:7-9`, `ImperativeAccountSql.scala:41-46`); on ClickHouse over the view of a unit
the service runs (R AP:`ClickHouseAccounts.scala:8-11,46`: "a service that commits its own rows ... and the accounts'
together"); in memory over rows the service's unit owns, which needs the public facade that slice G3 was to add
(R `docs/drafts/20261130-1135-storage-ports-plan.md:124`). An installation with the service's own rule in the
installing unit exists on all three (R AP:`DeclarativeAccounts.scala:251-255`, `RepositoryAccountStore.scala:75-80`,
AP:`shared/service-auth-clickhouse/README.md:15`).

**(b) The service's sessions for the core.** The core takes a service's `AccountSessions`, "service-owned sessions,
tokens, owner locks and projections, in the caller's transaction" (R AP:`ImperativePorts.scala:45-74`), and Chronicle
gives it one today (R `Auth.scala:65-108`). After the move Chronicle still gives it one: its own class over the
library's sessions, which passes each call on and adds Chronicle's part. None of this is a callback of the library.

| Call of the core | Chronicle's sessions do | R today |
|---|---|---|
| `lockOwners` | first Chronicle's mutation mutex of each owner, then the library's | `Auth.scala:67-68` |
| `live` | where today's pins (the indexing transactions): the projection row shared and enabled, then the store's `pin` (2.9); elsewhere the projection row read and the library's `live` | `Auth.scala:70-76` |
| `establish` | first refuses `unavailable` unless the projection row is enabled, which is today's insert through `ch_users`; then the library's | `Auth.scala:79`; H AHC:356 lines 365, 377 |
| `revokeSessions` | first the projection row for writing, then the library's | `Auth.scala:84-92` |
| `revokeTokens` | nothing | `Auth.scala:94` |
| `activated` | inserts the projection row and the owner target | `Auth.scala:96-101` |
| `updated` | updates the projection row, without today's session delete: the core has ended the sessions through `revokeSessions` (R AP:`ImperativeAccounts.scala:292-293,440-441,582-585`). The `ch_users` trigger advances the epoch; in memory and on ClickHouse Chronicle's sessions advance it | `Auth.scala:103-107` |

What the library must offer for this on each store: its own sessions as a public object to pass calls on to, and
the core over a caller's sessions. PostgreSQL has both (R AP:`SharedAccountSessions.scala:11`,
`ImperativeAccountSql.scala:44-46`). In memory the core over a caller's sessions exists
(R AP:`MemoryImperativeUsers.scala:43`) and the library's sessions over its rows are private
(R AP:`RepositoryAccountStore.scala:51`): the facade of (a) makes them public. On ClickHouse neither is public (9.2).
Chronicle does not build the core through `AccountStore.imperative` (R AP:`DeclarativeAccounts.scala:194-195`): that
gives the core the library's own sessions, and an operation of the core would then take no mutex of Chronicle's and
could overlap a long mutation of the same owner.

**(c) `AccountEffects`**, for what the library's own operations do outside the core, where no sessions of the
service stand between:

```scala
/** What a service keeps beside the account rows and changes with them. Called inside the unit of work; what it
  * throws ends the unit, and then nothing of the unit exists, of the account rows or of the service's. The service
  * builds it over the unit it runs. */
trait AccountEffects {
  def installing(): Unit                                    // an installation holds its owners and has written no session or token yet
  def sessionEnded(owner: String, sessionId: String): Unit  // once for each session a unit removes
}
```

- **Port sentence.** Every effect runs in the unit of the change it belongs to and takes effect with it or not at
  all. `installing` is called once in an installation, after the exclusion of its owners is taken and before it
  writes a row of a session or of a token. `sessionEnded` is called once for each session a unit removes, whichever
  operation removes it (a sign-out, a replacing sign-in, a revocation, an installation, a sweep), the removals that
  the core asks of the library's sessions included.
- R every removal of a session in the library is one of four sites that hold the row or its credential
  (AP:`Accounts.scala:105`, `:168`, `:174-175`, `:202`); the new operations of 2.9 add theirs. So `sessionEnded`
  needs no extra read and no changed statement (I).
- **Chronicle's effects.**

| Effect | PostgreSQL | In memory, ClickHouse |
|---|---|---|
| `installing` | writes the projection of the declared users and of the active imperative accounts with today's statements (R `PostgresLifecycle.scala:91,94,99-103`): after the owners' exclusion and before any session's row, which is today's order, user rows first (R `Auth.scala:83`) | the same on its rows |
| `sessionEnded` | nothing: the trigger on `ponygirls_account_sessions` in Chronicle's database advances the epoch in the same transaction, for every writer, an operator's SQL included (the pattern migration 032 already uses on a library table, R `chronicle/migrations/032_indexing_eligibility.sql:8-22`) | advances the security epoch in the unit (the in-memory store advances its epochs explicitly, R `docs/drafts/20261130-1200-chronicle-storage-inventory.md:944`) |

- **A configured user's sign-in and a disabled projection row.** Today such a sign-in is `401` whatever the
  password: the statement selects enabled rows only, and a login that selects none is verified against a dummy
  (R `Auth.scala:156-159`). A check after the password was judged would answer `503` to a right password and leave
  `401` for a wrong one, which would tell them apart. So in each unit of a configured sign-in Chronicle reads the
  projection row of the user the login selects, and gives the library a directory in which a declared user whose
  row is not enabled is disabled. The library then answers as for a login that selects nobody: `401` after the same
  one derivation (R AP:`Accounts.scala:131-143`). For an imperative account today's answer is the `503` (H AHC:356),
  after the password was judged, and it stays so, by `establish` in the table of (b).
- **Chronicle's identity history stays Chronicle's.** Every `ch_users` row, by id or by login, is a name that no new
  account may take (R `Auth.scala:109-110`): users declared and removed long ago, and every former login, are there
  and have no fingerprint row. Chronicle gives this history to the library beside the library's own, where a service
  gives its history today (R AP:`DeclarativeAccounts.scala:242`, `ImperativeAccountSql.scala:44-46`,
  AP:`ClickHouseAccounts.scala:46`). Without it such a name would pass the checks of a sign-up, an invitation and an
  approval and fail only at the insert of `activated`.
- **The other three** pass `AccountEffects.none` through the standard entry points; their sessions for the core
  are the library's, as today.

### 2.9 Exclusion, and the operations Chronicle needs for it (D)

- **Today**, three layers, always taken in this order (R `Auth.scala:83`):
  1. *The owner's mutation mutex*, an advisory lock under Chronicle's own key (R `Auth.scala:67-68,280,289,331,353`,
     `Database.scala:123`): every owner mutation, the account routes' issue and revoke, the profile switch and the
     core's `lockOwners`. It is held for the unit's length, the long units included (the apply of a rebuild or of
     retry-failed, a purge). A configured user's sign-in, the two HTTP sign-outs, the renewal and a start do not take
     it (R `Auth.scala:153-163,211-216,228-234`).
  2. *The user's row*: shared by a unit that acts for a credential (R `Auth.scala:258,366`, `:73`), taken for
     writing by whoever changes the user (`Auth.scala:84`, `PostgresLifecycle.scala:91`).
  3. *The credential's row*: the session's for writing (R `Auth.scala:214,259`, `:74`), the token's shared (`:366`);
     and table locks between a mint or a revoke and a start's reconciliation (`:266,274`, `StaticTokens.scala:33`).
- **The library** excludes by the directory's and the owners' exclusion alone (R AP:`AccountSql.scala:56-57`,
  AP:`ImperativePorts.scala:49-56`), taken inside its operations.
- **After: the same three layers, with the library's exclusion between the first and the second.** The order in
  every unit: Chronicle's mutex and the library's directory (only an operation of the core takes both, the directory
  first, as today, R AP:`ImperativeAccounts.scala:67-75`), then the library's owners, the projection row, the
  credential's row.
  1. *The mutation mutex stays Chronicle's*, its key and its holders unchanged. Chronicle's sessions for the core add
     it to the library's `lockOwners`, so that an operation of the core and a mutation of one owner still never
     overlap. Nothing of the library waits for it, so a sign-in, a sign-out and a renewal are answered while a long
     mutation of the same owner runs, as today.
  2. *The library's owner exclusion* is taken by the library's own operations (a sign-in, `issue`, `revoke`,
     `revokeSessions`, the core's `lockOwners`, an installation for the owners it writes) and by no long unit of
     Chronicle. A unit that will call one of them after it has taken a row takes the exclusion first, by
     `lockOwners`, which the store exposes (new on `AccountStore`; R it exists as AP:`AccountSql.scala:41`).
  3. *The user's row is the projection row*, shared by the units that share it today. This is the gate of section
     3, row 28: read with the lock in a unit that acts, without it in a plain check. Its writers are `installing`
     and Chronicle's sessions for the core (2.8), which take it before a revocation of sessions and in `updated`,
     as today (R `Auth.scala:84-86,103-107`).
  4. *The credential's row is* **`pin(users, credential)`** (new). **Port sentence.** Takes the credential's own
     exclusion and answers whether the credential is live; while the unit lasts no other unit ends that credential:
     of two units that pin or end one credential, one takes effect after the other, or one fails with the store's
     `conflict-with-writer`. It excludes no other credential and no other unit of the owner. PostgreSQL: a lock on
     the credential's row in the library's table, for writing on a session and shared on a token, as today's;
     every removal of a session and every revocation of a token writes that row and so waits for it. In memory:
     one unit at a time. ClickHouse: nothing to take; of two units that write, the one that commits second is
     refused (R AP:`shared/service-auth-clickhouse/README.md:55,136-138`).
- **The other operations Chronicle needs.**
  - **`endSession(users, session)`**: a sign-out under the session's pin alone: it pins, judges and removes. For
    the HTTP sign-outs and the WebSocket's `Logout`, whose caller holds no secret (R `Auth.scala:441`). The library's
    `logout(users, secret)`, under the owner's exclusion, stays what the other three call.
  - **`live(users, credential)`** on the reads (new there; R it exists as AP:`Accounts.scala:194-198` and
    `AccountSessions.live`). The 13 re-checks are this call, judged by the credential's kind.
  - **`grant`** on the reads, by the secret and by the credential: a bearer's credential with its token's scopes and
    `managed`, from the same row as `bearer` (no further read, I). A token's job mutation reads it again after its
    `pin`, for the right it acts by.
  - **An installation that sweeps**, `AccountRules.installation = Sweeping` (the standard is `Scoped`, today's). It
    is given, with the declaration, whether the imperative accounts are on, as the reads of the directory are
    (R AP:`DeclarativeAccounts.scala:144`). **Port sentence.** Besides the installation of today, it ends every
    stored session that is not live under the merged directory as it stands when the unit ends: the declared users
    being installed and, while the imperative accounts are on, the active imperative accounts
    (R AP:`ImperativeAccounts.scala:56-60`). That is a session whose owner is not of standing in that directory,
    whose password identity is not its owner's, or whose end has passed. With the accounts off no imperative
    account is in the directory, and their sessions end (section 3, row 10); with them on, the session of an active
    imperative account stays. It takes the exclusion of every owner it writes in the installation's one call. This
    is the start's rule "the browser sessions of every disabled user and every session past its end are deleted"
    (R `ArchiveLifecycle.scala:92`, `PostgresLifecycle.scala:105`), which the scoped installation does not keep for
    imperative owners (R AP:`Accounts.scala:84-88`: "imperative owners have none and are never touched").
- **What each unit of Chronicle takes**, left to right:

| Unit | Mutex | The library's owners | Projection row | Credential's row |
|---|---|---|---|---|
| a configured user's sign-in | - | inside the sign-in | read, no lock | an insert |
| an operation of the core (an imperative sign-in among them) | yes, added by Chronicle's sessions | `lockOwners` | shared where today's `live` pins (R `Auth.scala:70-76`); written by `updated` and before a revocation of sessions | the actor's session pinned in the same places; removals |
| the two HTTP sign-outs | - | - | shared | `endSession` |
| the renewal | - | - | - | `pin` |
| the WebSocket's `Logout` | yes | - | shared | `endSession` |
| a mint, a revoke, on both planes | yes | `lockOwners`, then inside `issue` or `revoke` | shared | `pin` of the session |
| the profile switch | yes | - | shared | `pin` of the session |
| the other mutations of a browser | yes | - | - | `live` where `currentBrowser` is today (R `Auth.scala:355`) |
| a token's job mutation | yes | - | shared | `pin` of the token |
| a start | - | the installation's one call | written in `installing` | removals and rewrites |

- **No two units wait for each other**: each takes what it takes in the one order above, and within a level in a
  fixed order (owners sorted, R design D22,
  `docs/drafts/20261117-2040-self-signup-admin-enrollment-design.md:760-772`; a start's user rows in one statement).
  It is today's argument with one level added. The security epoch's row is last in every unit, as today. What the
  move does not remove: a start beside a serving process holds the tables its migrations altered or locked until
  its first phase ends, and a unit that waits for one of them while it holds what the start needs ends at a lock
  timeout, on either side (R `PostgresLifecycle.scala:17-18`). Today a mutation can be such a unit; after the move
  the sign-in of a user whom that start changes can be one too (it holds its owner's exclusion while it waits for
  the session table).
- **The cases for which a test holds a lock** (H), all with the same lock after as before:

| Test | Holds today | After |
|---|---|---|
| PBS:177 (twice), PBS:243: a renewal against a sign-out or an end | the session's row, for writing (PBS:164) | the session's row in the library's table; the renewal is `pin` |
| AHT:170: an account operation whose session is revoked while it waits | the same (AHT:207) | the same row; Chronicle's `live` for the core pins as today |
| AHT:294 (three variants): the account read behind a blocked token listing | `LOCK TABLE ch_tokens` (AHT:301) | the same statement on the library's token table; the read judges the session again after the listing (R `Auth.scala:249-255`) |
| AHT:241 (four cases): an issue or a revoke behind the owner's mutex while the session is signed out or the user disabled | the mutex by its key, `mutation:a` (AHT:234-239); `Auth.logout` completes while it is held (AHT:254) | unchanged: the mutex and its key stay, and a sign-out takes neither it nor the library's owner exclusion |
| ORA:263: an apply behind the owner's mutex while its session's end passes | the mutex by its key (ORA:268) | unchanged |

- **What waits where it did not** is one thing (section 3, row 29): a configured user's sign-in now takes the
  library's owner exclusion, and so do a mint and a revoke through `issue` and `revoke`.

### 2.10 Summary

| Extension | Port | PostgreSQL | Memory | ClickHouse | The other three |
|---|---|---|---|---|---|
| scopes | `issue(…, scopes)`, `grant`, `AccountRules.scopes` | column `scopes` | field | field, layout 2 | column; `api` in every row |
| token id | `AccountRules.tokenIds` | - | - | - | nothing |
| the owner's state and its tokens | `AccountRules.ownerTokens` | - | - | - | nothing |
| a session's end | liveness, `AccountRepository.now` | column `expires_at` | field | field, layout 2 | column; always null |
| managed tokens | the installation's managed part, `AccountRules.bearerForm` | column `managed`, `updateToken` | field | field, layout 2 | column; always false |
| limit over both | follows from the rows | - | - | - | nothing |
| presented session | none (an argument) | - | - | - | nothing |
| hook | the service's unit; the service's sessions for the core; `AccountEffects`; the service's identity history | the service's connection | G3's facade | the caller's view | nothing |
| exclusion | `lockOwners` on the store, `pin`, `endSession`, `live`, `grant`, a sweeping installation | advisory locks; a row lock for `pin` | one unit at a time | `conflict-with-writer` | nothing |

## 3. Every behaviour difference, decided

"Built around" means Chronicle behaves as today; the column says by what. "Accepted" is a proposal (P) the owner can
veto; the cost of building it around is given. Rows 1 to 9 are the comparison's list, 10 to 31 are those it did not
list.

| # | Today, and the test that pins it | After the move | Decision |
|---|---|---|---|
| 1 | Tokens carry typed scopes and the job-operation right (H AHT:101, 122-123; JOH:133, 186, 224) | the same lists, kept as texts on the library's row | **Built around** (2.1) |
| 2 | Token ids are UUIDs (R `chronicle/models/chronicle.baboon:96`; H AHT:105, JOH:53, 142; the CLI refuses another form) | the same ids, existing ones included | **Built around** (2.2) |
| 3 | A disabled owner's tokens are kept, refused, and work again (H AHT:410 line 450, STT:26 line 52, JOH:234; R `chronicle/CONTRACT.md:30,37`) | the same | **Built around** (2.3, `Gated`) |
| 4 | Configured tokens are rows: listed as configured, immutable, rotated with their creation time kept, refused on a collision of id or secret, removed with their mapping (H STT:26 lines 43-64, AHT:104-109, TVT:34, ALT:213) | the same, as managed rows of the library | **Built around** (2.5) |
| 5 | One limit of 100 covers issued and configured tokens, at a mint and at a start (H TVT:39, 45, 52) | the same | **Built around** (2.6) |
| 6 | A configured user's sign-in leaves the presented session valid (H AHC:339 lines 349-350; R `chronicle/CONTRACT.md:21`); an imperative account's ends it (R `Auth.scala:80`; no test, H) | the same | **Built around** (2.7) |
| 7 | A session may carry an end; past it the session is refused and a start deletes it (H PBS:60, 262; BWS:198; RAT:190) | the same; no code sets an end, as today | **Built around** (2.4). P1 offers to retire it |
| 8 | The caller's session and user are pinned by row locks until commit: a sign-out or a disabling waits, and the waiting operation judges again (H PBS:177, 243; AHT:170, 294) | the same locks: the session's row in the library's table (`pin`), the user's row on the projection | **Built around** (2.9). A test holds the same row under its new name |
| 9 | A deleted session, or an end set or moved earlier, advances the security epoch in the same transaction, by a trigger (H RAT:165, PBS:196, 225; R `chronicle/CONTRACT.md:9`) | the same trigger on the library's table in Chronicle's database; `sessionEnded` on the other stores | **Built around** (2.8) |
| 10 | With the master switch off, a start deletes the sessions of imperative accounts: "sign-in is required again" (R `chronicle/CONTRACT.md:30`, `PostgresLifecycle.scala:105`). The library keeps such sessions and lets them work again (R `docs/drafts/20261117-2040-self-signup-admin-enrollment-design.md:37`) | the start deletes them | **Built around** (2.9, the sweeping installation) |
| 11 | A start deletes the sessions of every disabled user and those past their end (R `ArchiveLifecycle.scala:92`; H PBS:60 lines 76, 80) | the same | **Built around** (the same) |
| 12 | A sign-in whose projection row is disabled: an imperative account's is `503 unavailable` with `Retry-After: 5`, after its password was judged (H AHC:356 lines 365, 377); a configured user's is `401` whatever the password (R `Auth.scala:156-159`) | the same, both | **Built around** (2.8): Chronicle's sessions for the core for the first, a directory gated by the projection for the second |
| 13 | The two HTTP sign-outs and the renewal take the session's and the user's rows and no owner mutex, so they are answered while a long mutation of the same owner runs (R `Auth.scala:211-216,228-234,256-262`; H AHT:241, line 254, signs out while the mutex is held) | the same: `endSession` and `pin` take the session's row, and neither the mutex nor the library's owner exclusion | **Built around** (2.9) |
| 14 | The token list: active first, then configured, then by id, at most 100 (R `Auth.scala:237`; H TVT:27 lines 36-37) | the same: Chronicle orders and cuts the library's list | **Built around** in Chronicle |
| 15 | Messages of refusals, for example "session expired or revoked" (H BWS:227) | the same: Chronicle maps the library's refusals to its own codes and texts, and checks its own rule first where the library's code alone would not tell two of its messages apart | **Built around** in Chronicle |
| 16 | A changed password hash ends a user's sessions for good, also after the old hash returns (R `chronicle/CONTRACT.md:9`; H PBS:262 line 286, AAT:93) | the same, and each session is also bound to the identity of its password (R AP:`Accounts.scala:66-68`) | **Built around**; stronger |
| 17 | A sign-in that races a start which disables or changes its user does not leave a session (H AAT:93, six cases) | the same, by the fingerprint judged under the owner's exclusion (R AP:`Accounts.scala:160-161`) | **Built around**; the test's pause point moves |
| 18 | A configured user's password is verified inside the sign-in's transaction: 1 transaction, 3 statements (H AHC:527) | outside it: 2 transactions (R AP:`shared/service-auth/README.md:119`) | **Accepted**: it is decision Q266 reaching Chronicle's own login. Nobody notices; pinned counts change (section 7) |
| 19 | An unknown login costs two derivations (a hash of a fixed word, then its verification: R `Auth.scala:157-158`), a known one costs one | every sign-in costs one (R AP:`shared/service-auth/README.md:74-92`) | **Accepted**: the cost no longer tells an unknown login from a known one. Building it around would mean keeping the difference |
| 20 | Resolving a session or a token is one statement, a join with `ch_users` (R `Auth.scala:208,224`) | four for a session: the directory, the session, its owner's fingerprint (not for an imperative owner; R AP:`Accounts.scala:183-192`, `ImperativeAccountSql.scala:48-52`), and Chronicle's projection row (row 28); three for a token, whose owner's fingerprint is not asked (2.3) | **Accepted**: it is the library's rule deciding. An operator sees more statements; the slice measures them. Building it around would be Chronicle's own SQL over the library's tables, which is the code the decision removes |
| 21 | Every process follows `ch_users` as the last start wrote it | for a **session**, a process serves a declared user only while its own declaration of that user equals the stored fingerprint (R AP:`Accounts.scala:62-68`); for a **token**, while its own directory has the owner enabled, the fingerprint not being asked (2.3) | **Accepted**, for what an older process does while a newer start has changed a user and both run. *Sessions*: the older process answers `401` to that user's browser sessions, and refuses the user's sign-in, until it stops. For a changed hash that is today's result (the start deletes the sessions); for a changed login alone it is new, and the same cookie works again on the newer process. Not built around, because the fingerprint is how the library keeps a stale process from restoring a session. *Tokens*: built around for a changed hash or login (a token keeps working in both processes, as today); not for an owner whom the older process's declaration does not have enabled (a user the newer start added or enabled again; an imperative owner while the older process has the master switch off): there the older process answers `401` until it stops, where today it accepts the token once the newer start has committed. A collector stops an entry at a `401` until a manual retry (R `chronicle/collector/src/uploads.ts:53`, `spool.ts:347`); before the newer start the same process answered `401` to the same token in both worlds, but for a user that start added. Building this around means taking the directory from the projection in every unit and not from the process's configuration, which gives up the fence for sessions as well; not designed |
| 22 | Revoked tokens are kept for ever (no statement deletes one) | the library keeps the 100 newest revoked ones of an owner (R AP:`Accounts.scala:72-74,224`) | **Accepted** (P): the list already shows at most 100 entries, active first, so no entry that a user could count on leaves it (H TVT:27 needs 98 of 100; none needs more). Receipts keep naming a token by its id (H JOH:290). Building around: one rule value and a contract case |
| 23 | An issued token's name is any text of 1 to 128 characters (R `Core.scala:19`, `Auth.scala:265`) | an issued name with a control character is `invalid` (R AP:`Accounts.scala:206`); a configured token's name stays as its configuration admits it (2.5) | **Accepted** (P) for issued names: a tightening; existing names are carried over as they are. Building around: one rule value |
| 24 | A configuration may declare any distinct ids and logins: `Config.validate` checks only that they are distinct (R `Core.scala:120,174-179`). A login may be empty, though nobody can then sign in with it (R `Auth.scala:154`) | the library's rule for the directory it is given (R AP:`Accounts.scala:46-56`), whole: ids distinct and logins distinct; an id non-empty, at most 128 characters and without U+0000; a login non-empty, at most 128 characters and without control characters; a valid password hash. It is asked at the top of the installation, before anything is written (`:90`), and again at every use of the directory, for every declared user, enabled or not. Of these, Chronicle's configuration already keeps the distinct ids and logins and the valid hash (R `Core.scala:120`, `Auth.scala:47`). This row is the lengths, the characters and the empty login; row 30 is the empty id; row 31 is two users with one login at the port | **Accepted** (P6c). `check-config` of the release says so before a start. An operator with such a login gives the user another one in the configuration: the next start writes it (R `PostgresLifecycle.scala:94`), and the user's sessions and tokens stay. For an id there is no remedy by configuration (row 30). Building around: a second directory rule in the library |
| 25 | A token's creation time is the text the server wrote, up to nine decimals (R `Auth.scala:268`) | a migrated token's is cut to the microsecond; new ones are written so (R AP:`Accounts.scala:210-211`) | **Accepted**; not visible in practice |
| 26 | A presented value of any form is looked up by its hash | a value outside the admitted form is refused before the lookup, with the same answer | No difference for a session or an issued token that a server minted: the generator has made the canonical form since Chronicle's first commit (4.2). Managed secrets by `bearerForm` (2.5) |
| 27 | The previous release starts on a migrated database without a script (the rule of 029, 031 and 033, R `chronicle/docs/operations.md:294,365,401`), and an old server may run beside a starting one | the first application is an offline step, and the previous release cannot start on a moved database until the down script has run (the rule of 028, R the same file `:209-211`) | **Accepted** (4.3). An operator who goes back runs the script first; without it the old release's start fails and nothing has changed. Letting it start would bring signed-out sessions back and answer `401` to every issued token |
| 28 | A user row disabled in `ch_users` by any writer, an operator's or a test's SQL included, refuses that user's sessions and tokens at once (the join with `u.enabled`, R `Auth.scala:113,224`; H JOH:234 line 243, AHT:241 line 255, `RawStreamTest`:139 line 151) | the same | **Built around** in Chronicle: its resolution and every re-check of a credential is the library's answer **and** an enabled projection row, one more statement on Chronicle's own table. So the stricter of the two always decides, and the library's rows and the projection cannot disagree in the permissive direction |
| 29 | A configured user's sign-in takes no lock that another unit of its owner holds (R `Auth.scala:153-163`) | it takes the library's owner exclusion (R AP:`Accounts.scala:160`), and so do a mint and a revoke: each waits for another of them, for an operation of the core that names the owner, and for an installation that writes the owner | **Accepted**: all are short units but a start beside a serving process, behind whose first phase a sign-in already waits today (the start's trigger statements take the session table, R `chronicle/migrations/009_transient_security_epoch.sql:26-32`; I). This exclusion is how the library fences a sign-in against an installation (R AP:`shared/service-auth/README.md:13-15`); building it around would remove the fence |
| 30 | An empty user id is admitted, and exact everywhere: the archive, a claim, a rebuild and the reads treat the owner `""` as any other (H `SessionReadsTest.scala:600-617`, on both stores; `McpSourceBoundaryTest.scala:236-248`; R `Core.scala:120,174`; the id is plain text, `chronicle/migrations/001.sql:2`) | a declared user with an empty id refuses the start, `config` (R AP:`Accounts.scala:51`). On ClickHouse the account rows could not hold it in any case: a key is not empty (R AP:`shared/service-auth-clickhouse/README.md:153-154`) | **Accepted** (P6d, a veto of its own), on the condition that 4.6 finds no such row. **There is no remedy by configuration**: the id is the key of ten foreign keys, none of which follows an update (section 0), so an operator with such a user cannot take C2a. `check-config` of that release refuses the configuration (the units run it before a start, R `docs/drafts/20261115-0015-declarative-service-accounts.md:107-108`), and a start that came that far fails in its first phase and leaves nothing, so the previous release keeps serving. The way on is the veto, or a migration that gives the user another id, which this design does not contain. Building around: a second directory rule in the library that admits it, and on ClickHouse another key for the fingerprint row (the owner's key, as a session and a token have) in layout 2 |
| 31 | A declaration in which two users have one login is refused by the store itself, a `StorageFailure` of class `Fault`, after it wrote users (H ALT:245-264, the variant "declared with it"; R the port's sentence, `ArchiveLifecycle.scala:83-87`). No configuration can say it: a loaded configuration is validated first (R `Core.scala:120,299`) | it is refused `config`, at the top of the installation and before anything is written (R AP:`Accounts.scala:48-49,90`). A login held by a user that is no longer declared is refused by the store as today, `Fault` | **Accepted**: nobody notices but the port's contract, whose sentence and whose case change in C2a (4.5, 7.1). Building around would need an installation without the library's check of logins |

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
   - `005_static_tokens.sql:1` and `030_operate_jobs.sql:5` run only while `ch_tokens` is a table (a guard on
     `pg_class.relkind`; `IF EXISTS` would not do, since the view of step 4 exists under the name): a database of
     an older release still gets the columns the move reads, and the view is left alone.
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

   Each is created only when `pg_trigger` does not have it, so that a later start takes no lock on the table for
   them (today's `009`, `014` and `020` drop and create theirs at every start, R `009_transient_security_epoch.sql:26-32`).
   The condition is that of `020_persistent_sessions.sql:8-19` with the columns renamed and the password identity
   added. `035` adds no trigger: no change of a token advances an epoch
   today (R `009_transient_security_epoch.sql:18-57` names no token table).
4. The data migration of 4.2. Then the moved table is dropped and a view is left under its name, on every database
   on which the migration runs, a new one included:

   ```sql
   CREATE VIEW ch_sessions AS SELECT 'moved to ponygirls_account_sessions by migration 034; before an older '
     || 'release starts, run chronicle/scripts/down-034-shared-sessions.sql'::text AS moved;
   ```

   (`035`: `ch_tokens`, `down-035-shared-tokens.sql`.) The view has none of the table's columns and can carry no
   row trigger; 4.3 says what that is for. Then the ledger row.
5. The installation (in place of `:90-105`): the library's sweeping installation of the declared directory (2.9).
   In its unit, in this order: the directory's exclusion and the shared check, as today (`:90`); its owners'
   exclusion; `installing`, in which Chronicle writes the projection of the declared users (`:91`, `:94`) and of the
   active imperative accounts (`:99-103`) with today's statements; the fingerprints; the removal of the sessions that
   `:93` and `:105` ended; from `035` on the managed tokens, in place of `StaticTokens.reconcile` (`:104`). Then the
   owner targets (`:106`). The shared check still precedes the upsert, which is what `:88-89` asks, and the user
   rows are written before any session's row, which is today's order (2.9).

### 4.2 The data migration

Inside the same transaction. **What the move finds under the moved table's name decides what it does** (D):

- *nothing* (a new database): it leaves the view;
- *the view*: the move has run; nothing to do;
- *a table and no ledger row* (`34` for sessions, `35` for tokens): the move below;
- *a table although the ledger row is there*: an older release has served on this database after the move, which
  4.3 forbids and only a view removed by hand allows. `034` then first ends every session the library holds (each
  through its trigger, so the security epoch advances), because no revocation of that release reached them, and
  then moves the table's rows as below: a session made in between is carried, every cookie from before is refused.
  `035` ends nothing in that state: under Chronicle's rules no change of an owner's state ends a token (2.3), and
  that release could not list, and so could not revoke, a token the library holds. The table's rows are moved; a
  configured token that the release wrote again keeps the library's row, which the installation then writes from
  the declaration.

Every step can run again (I).

1. `LOCK TABLE ch_sessions IN ACCESS EXCLUSIVE MODE` (`035`: `ch_tokens`): it waits for a transaction of another
   process that uses the table, and nothing is written to the table afterwards.
2. A check that refuses the start, `migration-required`, before any write: for `035`, a token that cannot be
   carried, that is one whose `info` holds no name, no list of scopes or no creation time in the form the server
   writes, or whose hash is not a SHA-256 digest. None can exist through the server (R `Auth.scala:268-269`,
   `StaticTokens.scala:47-50`); the check script of 4.6 counts and lists them beforehand. Nothing is dropped
   silently: a token's row is listed to its owner and named by receipts. The refusal's text names the count and the
   remedy and no hash: "ch_tokens holds N tokens that cannot be moved to the shared account tables; list them with
   chronicle/scripts/check-shared-credentials.sql (mode=list), remove them by id with the server stopped, then
   start again". A removed row leaves its id in the receipts that name it, as a removed configured token does today
   (R `chronicle/migrations/030_operate_jobs.sql:1-4`). `034` refuses nothing: a session whose hash is no digest is
   not carried, because no cookie can match it and nothing lists it.
3. Sessions (`034`):

   ```sql
   INSERT INTO ponygirls_account_sessions(id, owner, digest, password_identity, expires_at)
   SELECT 'session-' || gen_random_uuid(), s.owner, s.hash,
          encode(sha256(convert_to(u.credential, 'UTF8')), 'hex'), s.expires
   FROM ch_sessions s JOIN ch_users u ON u.id = s.owner
   WHERE u.enabled AND s.hash ~ '^[0-9a-f]{64}$' AND (s.expires IS NULL OR s.expires > clock_timestamp())
   ON CONFLICT (digest) DO NOTHING;
   ```

   - **The digest carries over as it is.** `ch_sessions.hash` is the library's digest of the cookie's secret
     (R `Core.scala:28`, AP:`Account.scala:52`). The library looks a cookie up only when it has the canonical form
     (R AP:`Accounts.scala:185`), so it matters which form the stored sessions' cookies have, and their digests
     cannot show it. R the history can: the generator has made that form since Chronicle's first commit (32 random
     bytes in base64url without padding, `git show afe87354:chronicle/server/src/main/scala/chronicle/Core.scala`,
     line 38) and was changed once, into a call of the library's generator, which computes the same (`d81b43d7`;
     R AP:`Account.scala:43-47`). So a cookie that is valid before the start is valid after it, for every session a
     server of this repository minted. A row that no server minted (an insert by hand) could have another form; it
     would be carried and never found.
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
          ARRAY(SELECT e.scope FROM jsonb_array_elements_text(t.info->'scopes') WITH ORDINALITY AS e(scope, n)
                ORDER BY e.n)
            || CASE WHEN t.operate_jobs THEN ARRAY['OperateJobs'] ELSE ARRAY[]::text[] END,
          t.static_config
   FROM ch_tokens t
   ON CONFLICT DO NOTHING;
   ```

   Id (the UUID's canonical text, which is what the server prints), digest, name, scopes, the job-operation right,
   the creation time and `revoked` carry over, for issued and for configured tokens (R the shape of `info`:
   `chronicle/generated/scala/chronicle/api/TokenInfo.scala:42-45`). `ch_mutations.token` keeps pointing at the same
   ids.
5. The moved table is dropped and the view is left under its name (4.1).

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
| a token row that cannot be carried (step 2; none can come from the server) | the start is refused until an operator has removed the row; nothing is dropped silently |
| a session row whose hash is no SHA-256 digest (none can come from the server) | not carried: no cookie can match it |

So nobody signs in again and no token is issued again because of the move. What cannot be carried in the other
direction is in 4.4.

### 4.3 A server of the old release, beside a migrating one and after it

- **While the first phase runs**, the old server's statements on the moving table wait for the lock of step 1 and
  fail at its lock timeout (R `PostgresLifecycle.scala:17-18`); the phase itself fails if it cannot take the lock
  in its own bound, and then left nothing. Token lookups already wait behind every start today, which alters
  `ch_tokens` in its first phase (R `chronicle/migrations/030_operate_jobs.sql:5`; the same effect is recorded for
  `ch_jobs`, `033_claim_order.sql:2-3`).
- **After the phase committed**, every statement of the old server that names the moved table fails: the view left
  under the name (4.1) has none of the table's columns. It is classified a fault (R `PostgresFailures.scala:49`)
  and answered `503` or `500` `unavailable` (R `Http.scala:75,371,464`): the old server accepts no credential and
  calls none invalid, and a collector retries a `5xx` (R `chronicle/collector/src/uploads.ts:60`, `ingest.ts:84`).
  Its workers go on (they read `ch_users`, which is unchanged). After `034` alone its bearer requests still work and
  its browser requests fail; after `035` both fail (I).
- **The previous release cannot start on a moved database until the down script has run** (D). Its start fails in
  its first phase, which leaves nothing: its `001` skips a table whose name exists (R `chronicle/migrations/001.sql:3-4`,
  `IF NOT EXISTS`), then its `009` cannot create a row trigger on a view (R `009_transient_security_epoch.sql:27-28`),
  and for `ch_tokens` its `005` cannot add a column to one (R `005_static_tokens.sql:1`). (I: these are PostgreSQL's
  rules for views and were not run; the move's suite runs those statements against a moved database, and the
  rehearsal starts the previous server, 7.1.) The start ends with its failure line and a `jdbc-` code
  (R `docs/drafts/20261123-0055-restart-robustness-spec.md:58-65`). This is the rule that migration 028 has, whose
  previous release "otherwise refuses to start" (R `chronicle/docs/operations.md:209-211`). It is not the rule of
  029, 031 and 033, whose previous releases start without a script (R the same file `:294`, `:365`, `:401`), and it
  is not what the rollback rehearsal does today (R `chronicle/scripts/test-jobs-compat.sh:2-13`).
- **Why it must not start.** The first version of this section said that nothing revoked would be revived if it
  did; the review showed from the code that this is wrong. An old release that started here would create the table
  again, empty (R `001.sql:3-4`; no start reads the ledger for a version it does not know), and serve. Then:
  1. *Its revocations would not reach the library's sessions.* An imperative account disabled and enabled again
     (R AP:`ImperativeAccounts.scala:582`), a second factor made mandatory (`:470`), the master switch off and on
     (R `chronicle/CONTRACT.md:30`), a declared user disabled or removed and restored, a password hash changed and
     restored (H PBS:262, lines 283-287, pins "still denied"): each leaves the owner's standing and hash as they
     were, so at the next start of this release the library's sessions from before would be live again.
  2. *It would answer `401` to every issued token* (no row: R `Auth.scala:224-226`), and a collector takes a `401`
     as final: the failure is not retryable and the entry stops at once, until someone retries it by hand
     (R `chronicle/collector/src/uploads.ts:53`, `ingest.ts:82`, `collector.ts:492`, `spool.ts:347,350-354`).
- **If the table is there again all the same** (the view was removed by hand), the move ends every session the
  library holds before it moves anything (4.2).
- **Therefore** the first application is an offline step, as migration 033's is
  (R `chronicle/docs/operations.md:382`): stop the old server, start the new one. And the way back is the down
  script, always (4.4). An online path (both stores written for a release, read from one) is possible and not
  designed here: it doubles every credential statement for one release and its failure cases need a design of
  their own (P4 in section 10).

### 4.4 The way back

`chronicle/scripts/down-034-shared-sessions.sql` and `down-035-shared-tokens.sql`, in the form of the existing down
scripts (preflight, dry run, apply, one transaction, `DOWN034.<key>|<value>` lines that carry counts and never a row;
R `chronicle/scripts/down-033-claim-order.sql:1-12`), run by the operator with the server stopped, each tested by a
suite as the others are (R `chronicle/server/src/test/scala/chronicle/ClaimOrderMigrationTest.scala:209`).
`down-035` is run before `down-034`.

- `down-034` drops the view and creates `ch_sessions` in the previous release's shape; copies back every session
  whose owner is enabled and whose password identity is the digest of the owner's `ch_users.credential`, with its
  end; deletes every session from the library's table; drops the three triggers and the ledger row. A session that
  the library holds dead (an identity that is not its owner's, a disabled owner) is **not** copied back: the
  previous release would take it for valid, since it judges by the row alone. Because the library's table is left
  empty and the ledger row is gone, nothing waits there to come back at the next move.
- `down-035` drops the view and creates `ch_tokens`; copies every token back (`id::uuid`; `info` built from the
  columns, with the creation time in the text the server prints, so that a token is listed with the same time
  before and after; `operate_jobs` from the scope; `static_config` from `managed`; `revoked` as it is); deletes them
  from the library's table. It refuses, before any change, an id that is no UUID (none can exist under Chronicle's
  id rule) and an owner without a `ch_users` row.
- The shared tables, their fingerprints and the three new columns stay: the previous release does not read them.
- After it the previous release starts as on any database of its own; a later start of this release moves again.
  Sessions and tokens made in between survive both ways. The rehearsal of 7.1 runs this: this release, the down
  scripts, the previous server, this release again.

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
- **One sentence of the port changes** (R `ArchiveLifecycle.scala:83-87`, on logins; section 3, rows 24, 30, 31). It
  becomes: a declaration is refused, `config`, before anything is written, when a user's id or login is empty or
  outside the directory's bounds, or when two of its users have one login; a declaration that gives a user the
  login of a user that is no longer declared is refused by the store itself, a `StorageFailure` of the class
  `Fault`; either way the phase leaves nothing. With P6d vetoed, "an id is empty" goes from it.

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
 ('users.id_empty',               (SELECT count(*) FROM ch_users WHERE id = '')),
 ('users.login_empty',            (SELECT count(*) FROM ch_users WHERE login = '')),
 ('users.outside_library_rule',   (SELECT count(*) FROM ch_users WHERE
     length(id) > 128 OR length(login) > 128 OR login ~ '[[:cntrl:]]')),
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
and `tokens.hash_not_sha256` must be 0, or the move refuses the start (4.2); `sessions.hash_not_sha256` counts rows
that are not carried; `tokens.most_revoked_of_one_owner` over 100 means row 22 of section 3 removes rows;
`users.id_empty` above 0 is the case of row 30 and P6d; `users.login_empty` and `users.outside_library_rule` above 0
are the case of row 24; the totals bound the move's duration; `shared_account_tables_present` should be 0
(R Chronicle never initialises them: `PostgresLifecycle.scala:5,74,87` name the imperative and the preference
initialisers only).

The three counts of users are over all rows, on purpose. The rule applies to every declared user, enabled or not,
and to no user that is no longer declared; the table cannot tell a user declared disabled from a retired one, since
both are rows with `enabled` false. A count above 0 is to be compared with the configuration. Two declared users
with one login cannot be in the table: its logins are unique (R `chronicle/migrations/001.sql:2`).

Slice C1 ships this query as `chronicle/scripts/check-shared-credentials.sql`, read-only like
`check-legacy-free.sql`, with a mode that lists the ids (never a hash) of the token rows that cannot be carried, so
that an operator can run it before C2a and C2b and the move's refusal can name it.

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
- A sign-out, a revocation and a disabling each remove the session's row in their unit. A unit that has pinned
  the session is serialised with them, and a unit that shares the user's row with a disabling (2.9).
- **The check is several statements where it was one.** Under read committed they read at different instants; the
  library's port says so (R AP:`DeclarativeAccounts.scala:140`). No order of them accepts a session that was revoked
  before the check began: every revocation removes the session's row, changes the fingerprint, or disables the
  projection row, and a check that begins after the revocation committed reads all of them after it. A check that
  began before may answer for the state it began in, as today's one statement does for a revocation that commits
  after it. For a token of an owner being disabled the same holds through the directory, the fingerprint and the
  projection (the token's own row does not change, by `Gated`). (I.)
- Across processes: a start that changes a declared user rewrites the fingerprint, which every process reads at
  every check (row 21 of section 3); the projection row is read at every check too.
- Open: the cost of four statements in every window of a raw read (measured in C2a; P9).

### 6.3 The security epoch in the same unit as every change it counts

- **Users.** Every change of a user's login, enabled state or credential is written to `ch_users` in the unit of the
  change: by the start for declared users (statements unchanged) and by `updated` for imperative ones. The trigger on
  `ch_users` is untouched (R `chronicle/migrations/009_transient_security_epoch.sql:22-24`). R the core calls
  `updated` at every such change of an imperative account (recovery, a redeemed reset, a password change, enabling,
  disabling: AP:`ImperativeAccounts.scala:293,374,441,578,585`) and `activated` at the three activations
  (`:174,359,562`); Chronicle's sessions for the core write the projection at both, as today's do (2.8).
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
  the declaration's `enabled` (R AP:`Accounts.scala:188-192`; the fingerprint is not asked for a token, 2.3), for an
  owner in neither (removed from the configuration) by its absence, and in every process by the projection row.
  Today one condition does it, `u.enabled` in the join (R `Auth.scala:224`). A process with an older declaration, in
  which a user disabled since is still enabled, refuses that user's tokens by the projection row and its sessions
  by the fingerprint as well. The other way round is not symmetric: a process whose declaration does not have an
  owner enabled refuses the owner's tokens although a newer start has enabled the owner (2.3; section 3, row 21).
  That errs to refusal.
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
- An old server beside fails closed. The previous release cannot start on a moved database until the down script
  has run; were its table there again all the same, the move ends every session the library holds before it
  carries anything (4.2, 4.3). Without these two rules an old release that served in between would bring back
  sessions it had revoked, and would answer `401` to every issued token; the first version of this section missed
  both. The way back copies only what the library holds live (4.4). A backup from before the move, restored under
  the new release, is moved by its first start.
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
| Locks on the two tables (3 lines, 5 test sites, 8 cases) | PBS:164 for PBS:177 twice, 196, 243; AHT:207 for AHT:170; AHT:301 for AHT:294 three times | the same locks under the library's names: the session's row for PBS:177, 243 and AHT:170 (the server waits at `pin`), the library's token table for AHT:294; PBS:196 holds a row of the library's table against its own `UPDATE` |
| The owner's mutex held by its key (2 test sites, 5 cases), which a search for the two tables' names does not find | AHT:234-239 for AHT:241 (four cases: an issue and a revoke, each against a sign-out and against a disabled user); ORA:268 for ORA:263 | unchanged: the key and its holders stay, and `Auth.logout` at AHT:254 still completes while the test holds the mutex (2.9). AHT:263-264, which read the token's rows, change names with C2b |
| The on-demand rehearsals that start a base server after the tree's on one database, with no script between | `chronicle/scripts/test-jobs-compat.sh` (tree, base `dca197e2`, tree; it asserts that the base server keeps a configured token's id and creation time, `:212`, and that a token it revoked stays revoked under the tree, `:241`); `test-raw-compat.sh` (tree at `:156`, base at `:202`), which `test-upload-bounds.sh` runs as its part E (`:43`) | after `034` their base server refuses to start on the tree's database (4.3). Each gains the down scripts before its base server; the two assertions of the first then hold through the scripts and the move (the creation time by the text form of 4.4). `test-claim-order-compat.sh` starts its base server first (`:290`, then the tree at `:325`) and is not affected |
| The declaration's rule (section 3, rows 24, 30, 31) | `SessionReadsTest.scala:600-617`, a contract case on both stores, starts the store with a user of id `""` (`:603`); `McpSourceBoundaryTest.scala:236-248`, PostgreSQL, does the same (`:237-238`); ALT:245-264, a contract case on both stores, expects a `StorageFailure` of class `Fault` for two declared users with one login (`:254`, `:258-259`) and for a login kept by a user no longer declared (`:256`) | all in **C2a**, for both stores at once, because a contract case runs on both: the rule becomes one function of Chronicle's that `Config.validate`, the PostgreSQL start and the in-memory store's start (H `ArchiveContract.scala:745-749`) apply, and **C3** puts the library's check behind it in memory. With P6d accepted the first two cases cannot be set up any more and go with the admission they pin; with P6d vetoed they stay as they are. ALT:245: its first variant expects `config`, its second stays `Fault`; the port's sentence changes with it (4.5) |
| A pause inside the sign-in (AAT:93, six cases) | after the `ch_users` lookup, which no longer exists | between the sign-in's two units |
| The move of 020 (PBS:60, lines 66-71) | a session of the layout before 020 | becomes a case of `034`'s suite: such a row is carried with its end |
| `check-legacy-free.sql:21,61` and LegacyFreeCheckTest | expects `ch_sessions`, counts sessions with an end | expects the library's table; with P1 retired the counter goes |
| Users disabled by SQL on `ch_users` (JOH:234, AHT:241, `RawStreamTest`:139) | | unchanged (row 28) |

New suites: one for each move, in the form of `ClaimOrderMigrationTest`. Their cases: carried rows; a refused
`info`; a repeated start; an old-layout database; the way back and forward again; the identity of 6.1; **the
previous release's statements on a moved database** (its `009` trigger statement and its `005` column statement
raise, and its session lookup raises and does not answer an empty result); and **the table there again with its
ledger row** (the view replaced by the previous release's table, a session made in it, the user meanwhile disabled
and enabled again or its hash changed and restored: after the next start every cookie from before is refused and
the session made in between is valid). On demand, the rehearsal with the previous server: this release; the
previous server, refused; the down scripts; the previous server serves, and a session and an issued token from
before work on it; this release again.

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
  row to a check in Chronicle's sessions for the core, before the library's insert.
- LAH:401 line 425 and LAH:523 lines 580-581 count session rows: of the library's table.

Outside Chronicle, unchanged and to stay green without an edit: the three services' pinned counts (5.3).

### 7.3 Contract cases the library gains, on memory, PostgreSQL and ClickHouse

Slice L1, in `AccountContract` and `AccountStorageContract` (R `shared/service-auth/src/test/scala/ponygirls/auth/`):

1. a token issued with a list of scopes is listed and authenticated with that list, in order; a list the rule
   refuses writes nothing; under the standard rules the list is `api`;
2. `TokenIds.Uuid` makes a canonical UUID, `Prefixed` what it makes today;
3. `Gated`: an installation that finds the owner not eligible leaves its tokens, a bearer is refused, and after an
   installation with the owner eligible the same secret authenticates; a bearer whose owner's fingerprint is not
   the installed one authenticates while the owner is enabled, and a session of that owner does not; `Revoked`:
   today's cases, unchanged;
4. a session with an end is live before it and not after, by the store's clock, which the fixture moves; a session
   without one never asks the clock (the PostgreSQL leg counts statements);
5. a managed row is not revoked, not pruned, and counts toward the limit;
6. a managed token's secret outside the canonical form authenticates under the service's form and is not looked up
   under `Canonical`;
7. what the rows refuse of the new fields (`RowChecks`); on ClickHouse the bodies of layout 2 and the refusal of
   layout 1.

Slice L2:

8. the managed part of an installation: it adds, rotates with the creation time kept, removes, makes a revoked one
   active, keeps a name as given and never changes a row's owner; refused before any write: a listed id under
   another owner, managed or issued (the case STT pins at line 55), a listed id of an issued token (line 61), a
   listed digest that a row of another id holds, issued (line 64) or managed (a moved or a swapped secret), the
   list's own duplicates, the limit over both kinds; issued tokens are untouched;
9. `pin`: answers whether the credential is live; a unit that ends the credential takes effect after the unit that
   pinned it (PostgreSQL waits, in the race suite; ClickHouse refuses the second, in its race suite; memory by
   order); a unit of the same owner that pins or ends another credential is not held up; `endSession` neither takes
   the owner's exclusion nor waits for a unit that holds it;
10. `lockOwners` on the store, `live`, `grant`;
11. the sweeping installation, with one owner set: it ends the sessions past their end, those of an owner outside
    the merged directory, and those of every imperative account while the accounts are off; it keeps the session of
    an active imperative account while they are on, and a declared user's live session;
12. `AccountEffects`: each effect once, inside the unit; `installing` after the owners' exclusion and before the
    first row of a session or a token; one that throws leaves nothing of the unit, the account rows included;
    `sessionEnded` once for each session removed, for each way one ends (sign-out by secret and by credential, a
    replacing sign-in, a revocation, an installation, a sweep), also when the core asks the removal of sessions
    that a service has put in front of the library's;
13. the library's sessions as a public object: the imperative contract run once more with sessions of the test's
    that pass every call on to them, with the same answers on each store;
14. under the standard rules the existing cases, unchanged (R 114 a store on ClickHouse today,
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
| resolving a session or a token | 1, 1 (R `Auth.scala:208,224`) | a session 1, 4: the directory, the session's row, its owner's fingerprint (not for an imperative owner), the projection row; a token 1, 3: no fingerprint (2.3) |
| a re-check inside a unit | 1 more statement | 4 more for a session, 3 for a token |
| a configured user's sign-in | 1, 3 (H AHC:527, at `4229b3b1`) | 2 transactions: the first reads the directory and the projection row of the user the login selects, and ends for want of the derivation; the second reads both again, takes the owner's exclusion, reads the fingerprint, inserts. About 7 statements |
| a sign-out | the route resolves, then 1 transaction: two row locks, the re-check, the delete (R `Auth.scala:228,256-262`) | the route resolves, then 1 transaction: the projection row shared, the pin, the directory and the fingerprint, the delete |
| a mint | the mutex, two row locks, the re-check, a table lock, the count, the insert (R `Auth.scala:263-271,279-287`) | the mutex, the library's owner exclusion, the projection row shared, the pin, `issue`'s reads (the directory, the session and its fingerprint, the owner's tokens), the insert |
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
| **L1** | Library, the rows and the rules: scopes, `managed`, a session's end, `AccountRules` (ids, kept tokens, the admitted form, the scopes' rule), the three columns by `AccountSql.initialize`, the in-memory rows, the ClickHouse bodies and layout 2. Standard rules everywhere: no service changes behaviour | S2-AP merged; decisions P1, P2, P3, P6, P7 | M | the account contracts on three stores with new cases (section 7); the statement trace of the three services' suites and of the four account contract suites on PostgreSQL: equal but for the two `INSERT` texts and the initialiser (section 5); no line of the three services' main sources in the diff |
| **L2** | Library, the operations and the hook: `AccountEffects`, `lockOwners` on the store, `pin`, `endSession`, `live` and `grant` on the reads, the installation's managed part and its sweep; the library's sessions as a public object and the core over a caller's sessions on each store (2.8; ClickHouse: 9.2); the facade for in-memory rows in a caller's unit (the open slice G3 needs the same) | L1 | M | contract cases on three stores; the traces of L1 again, now equal without exception |
| **C1** | Chronicle, characterisation and schema: the cases that pin what is pinned nowhere today (a session's deletion alone advances the epoch; an imperative sign-in ends the presented session; a configured owner's token works again; the master switch off deletes sessions; a revoked configured token is active after a start; a non-UUID token id is `not-found`; a mint counts only tokens that are not revoked), written against today's code; `AccountSql.initialize` in the start (empty shared tables); the read-only check script of 4.6 | - (beside L1, L2) | S to M | the new cases pass on today's code; Chronicle's trace equal but for the initialiser's statements at a start |
| **C2a** | Chronicle, sessions on the library: migration `034` with its down script and its suite; the installation of the declared directory; sign-in, sign-out, renewal, the 13 re-checks, the core over Chronicle's sessions, which pass on to the library's (2.8); the declaration's rule (7.1); the pin and the projection's share lock in place of the row locks on `ch_sessions`, the mutex unchanged. Tokens stay in `ch_tokens` with today's statements: a mint and a revoke are authorised by the session's pin and the projection row, a token's job mutation by today's check | L2, C1; decisions P4, P5, P8, P9, and P6c and P6d for the declaration's rule | L | section 7's retargeted suites; a statement trace of a fixed scenario before and after whose difference is the table of 7.4 and nothing else; the move's suite and, on demand, the rehearsal with the previous server (7.1); `scripts/verify chronicle`, the restart acceptance |
| **C2b** | Chronicle, tokens on the library: migration `035` with its down script and suite; bearer resolution, mint, revoke, list, the job operations' check, `installManaged`; `StaticTokens.reconcile` and the table locks go | C2a | M | as C2a, for the token statements |
| **C3** | Chronicle, what remains of F5 (below) | C2b, L2's facade, F8 merged if it touches the same adapters | L | its contracts on both stores |

C2a and C2b each write their section of `chronicle/docs/operations.md` in the form of the others (the offline step;
that the previous release refuses to start on a moved database, with its failure line; the way back), and correct
the sentences of `chronicle/CONTRACT.md` that name the two tables.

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
  unit. Its exclusion stays the owner's mutex, and "the caller's credential, once checked in the unit, stays valid
  until it ends" is `pin` with the share of the projection row.
- The in-memory side: Chronicle's in-memory store gets sessions and tokens by holding the library's in-memory rows in
  its unit (today it has users and an epoch and neither sessions nor tokens, H `StoreAdapter.scala:192-197`,
  `ArchiveContract.scala:23,380-392,745-755`), with Chronicle's effects advancing its epoch.
- `RunAuthorization` in memory on that store, in place of the test's own state (H RAT:87); `Application` loses
  `Database` (R `Application.scala:27,37`).
- The contracts that waited for the sessions (R inventory `:992-997`, `:1016`): the session cases of
  `AccessEpochsContract`, the user, session and token cases of `ArchiveLifecycleContract`.

**Decisions each slice waits for** (section 10): L1 for P1 (a session's end), P2 (managed tokens as rows), P3 (the
account schema's version), P6 (the four proposed differences) and P7 (the ClickHouse layout); C2a for P4 (offline application, the previous
release kept from starting), P5 (the split in two moves), P8 (the presented session at a configured sign-in, which it
builds), P9 (whether a gate on the cost applies before it lands) and, with L1, P6c and P6d (the declaration's rule,
which Chronicle's validation and three cases follow); none of C1.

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
- **Needed after all**: the "public entry in the ClickHouse account module for the imperative core over a caller's
  own sessions" that the comparison named (R `docs/drafts/20261130-1135-storage-ports-plan.md:659-661`). Chronicle's
  sessions stand between the core and the library's (2.8), so the module must offer the core over a caller's
  sessions and its own sessions over a unit's rows as an object to pass calls on to. Revision 2 said the opposite
  and was wrong.

### 9.2 What the module must expose

- `AccountRules` and `AccountEffects` on `writing`, on `ClickHouseAccountStorage` and on its `checked` installation;
  the sweeping installation and `installManaged` come with `RepositoryAccountStore`, which the module is over
  (R AP:`ClickHouseAccounts.scala:39-40`).
- The core over a caller's sessions, and the module's own sessions as a public object (9.1): today the core is
  reached only through `AccountStore.imperative`, with sessions that are private to `RepositoryAccountStore`
  (R AP:`RepositoryAccountStore.scala:51,86-90`).
- With P6d vetoed: a key for the fingerprint row that an empty id can have (the owner's key in place of the id,
  R the README `:83,94`).
- The bodies of layout 2: `scopes` and `managed` on a token, `expires` on a session.
- The store's clock for a session's end: the stamp of the unit (`ReadView.stamp`); the README's sentence that nothing
  is judged by it gets its exception (2.4).
- **An effect for a change of an indexing preference.** On PostgreSQL a trigger on the library's preference table
  advances Chronicle's two epochs (R `chronicle/migrations/032_indexing_eligibility.sql:8-22`). On ClickHouse nothing
  does. The need exists without this move, since Chronicle's preferences are the library's already; it is named
  here so that `AccountEffects` is shaped to take it (one more member, called by the preference rows when a
  preference's epoch changes). It belongs to the design of Chronicle on the engine (S2-CD).
- Exclusion needs nothing new: `lockOwners` and `pin` take nothing and read the unit's one state; of two units
  that write, the one that commits second is refused (R the README `:55`). On this store a sign-out does queue
  behind a long mutation's unit, as every unit that writes queues behind the one before it (R the README `:139`):
  that is the engine's, and the same for every service on it.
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
| P4 | How the move is applied, and the way back | **Offline; the table dropped and a view left under its name; the previous release cannot start until the tested down script has run** (4.1 to 4.4). **The table dropped and nothing left, or kept empty**: the previous release then starts without a script, as it does for 029, 031 and 033. Read from the code: it answers `401` to every earlier session and to every issued token (R `Auth.scala:209,224-226`), a collector stops an entry at a `401` until a manual retry (R `chronicle/collector/src/uploads.ts:53`, `collector.ts:492`, `spool.ts:347`), and none of its revocations reaches the library's sessions, so the returning move must end them all (the rule 4.2 keeps for a view removed by hand). **Online** (both stores written for a release): large, its failure cases undesigned | The first. It costs an operator's habit: for this move, as for 028, going back needs the script |
| P5 | One move or two | **Two** (sessions in C2a, tokens in C2b): two smaller reviews, each move whole; two migrations and two ways back; a deployment may still take both in one start. **One**: one migration, one larger slice | Two |
| P6 | Four differences proposed for acceptance (section 3), each its own veto | **a**, row 22: revoked tokens beyond the 100 newest of an owner are removed; a veto costs one rule value and a case. **b**, row 23: an issued token's name may hold no control character; the same cost. **c**, row 24: a declared login must be non-empty, at most 128 characters and without control characters, and an id at most 128 characters; an operator changes a login in the configuration; a veto costs a second directory rule in the library. **d**, row 30: **an empty owner id is no longer admitted**. Today it is, on purpose, and two cases pin it (`SessionReadsTest.scala:600`, `McpSourceBoundaryTest.scala:236`). An operator with such a user has no remedy by configuration and cannot take C2a. A veto costs the second directory rule of c with an empty id admitted, and on ClickHouse another key for the fingerprint row in layout 2 (9.2) | Accept a, b and c. Accept d only if 4.6 counts no user with an empty id (`users.id_empty`); if it counts one, veto d. a and b are cheap to build around; I propose them all the same, because each would be a permanent rule of the shared library for a behaviour that no test and no sentence of the contract asks for |
| P7 | A ClickHouse store of account layout 1 | **Refused, made again** (9.3). **Upgraded by `initialize`**: small, in L1 | Refused, while none holds data that matters |
| P8 | A configured user's sign-in and the presented session | **Kept valid**, as today and as designed (2.7). **Ended**, as the library does for the other three: a copy of the earlier cookie stops working at the next sign-in; AHC:339 and `chronicle/CONTRACT.md:21` change | Keep; it is no part of this move |
| P9 | A bound on the cost | Resolving a credential is three or four statements where it was one (7.4). **Measure and report** in C2a. **A gate**: a figure the owner names for an authenticated read and for a raw window, below which C2a may land | Measure and report |

Decided here without a question, each open to a veto: scopes opaque (2.1); the library's ids for sessions and UUIDs
for Chronicle's tokens (2.2); a token judged by its owner's enabled state and not by the fingerprint (2.3); the
managed installation's refusals as today's, a moved or swapped secret included (2.5); the security epoch by trigger
on PostgreSQL and by effect elsewhere (2.8); a configured sign-in gated by the projection (2.8); Chronicle's mutex
kept, the library's exclusion inside its own operations, a pin on a credential's own row (2.9); Chronicle's
projection gate beside every check (row 28); the identity of a moved session from the stored credential (4.2); the
previous release kept from starting on a moved database (4.3); the way back copies only live sessions (4.4).

**Not verified.**

- Nothing was run: no build, no test, no statement, no measurement. Every "after" count of statements and
  transactions is read off AP's code.
- PostgreSQL facts taken from knowledge and not run on the pinned build: an `ADD COLUMN` with a constant default
  does not rewrite and takes the table exclusively; `ADD COLUMN IF NOT EXISTS` takes that lock before it looks;
  `sha256(bytea)` and `gen_random_uuid()` are in the core; the cast of an ISO text with more than six decimals;
  `DROP TABLE` fires no row trigger; the server logs the key of a unique violation; `CREATE TABLE IF NOT EXISTS`
  skips when a view has the name, and a view takes neither a row trigger nor an added column (4.3 rests on these
  three; the move's suite and the rehearsal are where they are first run).
- Production: the counts of 4.6 (the only figure is the report of 2026-11-18, no session with an end); the form of
  the configured secrets; whether more than one Chronicle process runs against one database during a deployment;
  which release will be the old one at the move.
- AP is in review. It was read at `1869f8ca` and has moved to `4a89e500` since (section 0); its ports can still
  change, and so can its line numbers.
- Chronicle's tests were read by a helper, not by me line by line; that a case "pins" a behaviour is a judgement
  from reading. My count of test lines agrees with its (100).
- The canonical form of every stored cookie is read from this repository's history of the generator (4.2), not
  from production's rows, whose digests cannot show it; a deployment that held sessions from before `afe87354`, if
  one exists, is not covered.
- Not read: the Settings page that renders the token list, the CLI and the collector beyond the helper's hits
  (inferred unaffected, since no reply changes); Manure's owner-key mapping and its grants keyed by a session
  (inferred unaffected, since no entry point they use changes); Blabber's use of the lifecycle record.
- The cost on ClickHouse for Chronicle; whether the slices running now (F8, S2-CD, S2-PB2) change `Auth`,
  `PostgresLifecycle` or the start's list before these begin.
- The old release's answers in 4.3, and that its start fails on a moved database, are read from this base's code
  and its migration files, not from the release that will be deployed before the move; no old server was started.

## 11. Amendments from the review of revision 3 (binding; the body above is not edited for them)

The third review approved this document with seven advisories. They were added here by the integrator on 2026-12-01
and bind every slice that implements the design; where the body says otherwise, this section holds.

- **A1 (rows 24 and 30 of section 3, P6c and P6d, C2a's operations).** A deployment whose declaration the library's
  directory rule refuses and that takes C2a is refused by the new release's `migrate` unit (at `Config.load` if the
  rule is in `Config.validate`, otherwise in the start's first phase); Chronicle's units have no `check-config`
  step, so nothing warns before the switch, the server unit then does not start, and the service is down until the
  configuration is corrected or the previous generation is started (which needs no script, since nothing was
  written). The stated cost of P6c and P6d is that, not "an operator changes a login". P6c is recommended only if
  the production counts `users.login_empty` and `users.outside_library_rule` are 0; ids over 128 characters are
  counted separately, since such an id has no remedy by configuration either. C2a's operations section tells the
  operator to run the check script and compare it with the configuration before the upgrade; or a `check-config`
  for Chronicle and its units is added as a named part of a slice. The same unit files answer part of 6.7's open
  point: the server unit requires the migrate unit, and `serve-standby` is a second process.
- **A2 (row 21, sessions).** The accepted difference also covers sessions: a session of a user that a newer start
  added or enabled again, or of an imperative account while the older process has the master switch off, is
  answered 401 by the older process, where today it is accepted once the newer start has committed. It fails
  closed and ends when the older process stops; a user notices it.
- **A3 (4.2 step 2, the 4.6 count `tokens.info_not_carriable`, the check script).** One predicate for all three: the
  complement of what the `INSERT` and the library's row rules accept, that is a name that is a non-empty string,
  scopes that are an array of 1 to 16 distinct non-empty strings, the creation time's form and the hash's form.
  (`info ? 'name'` is true for a null name; a row that passes the check and then fails the copy makes PostgreSQL
  write the row, digest included, to its log.)
- **A4 (2.3, `OwnerTokens.Gated`; 7.3 case 3; 7.4; slices C2b and C3).** The port sentence states that `Gated` does
  not fence a process whose declaration is older, and that a service choosing it must gate every check by state
  the installing unit writes. A case per store in C2b and C3: after a start with another declaration disabled the
  owner, the process that still declares the owner enabled refuses the owner's token, at resolution and at a job
  mutation.
- **A5 (2.8 (b)).** `sessionOwner` (`Auth.scala:69`) is the eighth member of `AccountSessions`: the call passes on
  to the library's, whose narrower answer (only for a canonical secret whose owner is in the directory) is accepted;
  it changes which owner of a dead presented session enters `lockOwners`.
- **A6 (2.8 (c), `installing`; 7.3 case 12).** `installing` is called once in every installation, including one
  that finds every fingerprint current and takes no exclusion and writes nothing of its own. Chronicle needs it at
  every start: switching the master switch off changes the projection and no fingerprint.
- **A7 (2.5, `AccountRules.bearerForm` for Chronicle).** Chronicle's form is the canonical form or the token file's
  characters and lengths, without the count of distinct characters, so that it covers every stored row.


## 12. What slice C1 found and left for the later slices (added by the integrator, 2026-12-02; binding)

C1 and its follow-up (merged on the integration branch at `fa281591` and `d0d46aa0`) built the characterisation,
the shared tables at a start and `chronicle/scripts/check-shared-credentials.sql`. Their reports and reviews leave
these for the slices named; where the body above says otherwise, this section holds.

- **C2a, the check script against the real migration.** Migration `034` does not exist yet, so the state "sessions
  moved, tokens not" is planted in `SharedCredentialsCheckTest` from 4.1 and 4.2 (a view under `ch_sessions` with a
  text column `moved`; the script then prints `sessions.moved|1` in place of its seven session lines). C2a re-runs
  that case against its real migration and keeps the view's `moved` column, or changes the script and the case
  together. C2a also adds the refusal in the moved state that the review of C1-2 found unpinned: `ch_sessions` as
  the design's view and `ch_tokens` not resolving (the view `035` leaves under the name, or an `id` of another
  type) end with exit 3, `CSC.missing|public.ch_tokens` (or `public.ch_tokens.id`) and
  `CSC.result|refused-missing-objects` in both modes; a script that skipped the whole resolution once the sessions
  have moved must fail it.
- **C2a, the initialiser's lock.** The library's initialiser takes a SHARE lock on the session and token tables at
  every start. In Chronicle's database the tables are empty and unused until C2a; from then on a start waits for,
  and holds back, the writers of those tables for the initialiser's statements. C2a measures it at a start beside
  a serving stand-by and says whether the start's phase needs anything.
- **C2b, the text `OperateJobs` in a stored token's scopes.** A row whose `info.scopes` holds the text is no right
  today (the typed decode in `Auth.bearer` rejects it and `currentToken` requires the column `operate_jobs`); the
  copy of 4.2 step 4 would carry the text into the library's `scopes`, where 2.1 reads it as the job-operation
  right. The script counts such a row as not carriable (`tokens.not_carriable.operate_jobs_text`), with the right
  or without. C2b's copy refuses such a row whatever the column says, by the script's predicate, or the design is
  amended to say that the row gains the right; the second needs the owner.
- **C2b, the id at revocation.** The revoke route compares UUIDs, not texts: an upper-case id revokes today
  (pinned by C1 in `AccountHttpCharacterisationTest`). C2b passes the parsed id's canonical text to the library,
  so that the route keeps answering as today; accepting canonical text only would be a change of a reply and the
  owner's.
- **4.6's keys as shipped.** The script prints 35 counts and, with `-v mode=list`, the ids of the rows
  `tokens.not_carriable` counts: `sessions.*` (7) or `sessions.moved`; `tokens.*` (20, `tokens.not_carriable` in
  parts); `receipts.naming_a_token`; `users.*` (7, `users.id_over_128` apart); `shared.*` (4); `list.token`;
  `result`. Its predicate for "not carriable" is stricter than amendment A3 in three places (a real time, at most
  15 scopes beside the job right, no control character in a scope), so that no row passes the check and fails the
  copy: C2b's refusal uses the script's predicate.

## 13. What slice C2a built, found and left for the later slices (added by the integrator, 2026-12-03; binding)

C2a (Chronicle's browser sessions on the library: migration `034`, `down-034`, the declaration's rule, the sweeping
installation, sign-in, sign-out, renewal and the re-checks) is merged on the integration branch at `7b15de69`
(candidate `a213ca61`; three candidates, both review families approving the third). Its index is
`verification.txt` of its evidence. Where the body above says otherwise, this section holds.

**Where the design and the code differed (C2a's ten items), as built:**

- **4.1 step 5, where the installation's settings come from.** The design did not say. The library's installation
  takes whether imperative accounts are on (slice L2-3: `install(c, imperativeAccountsOn, declared, users,
  managed)`), and a start passes `ArchiveDeclaration.accountsEnabled`; `migrate` reads no key file. The alternative,
  reading the accounts key in `migrate` and in the first phase, was refused: it would have moved the report of a
  missing key to another stage.
- **7.1, the declaration's rule reaches nine cases, not three.** Beyond 7.1's three: four on PostgreSQL and in
  memory and one in the ClickHouse package (owner decisions Q332 and Q333: ids at the bound of 128 replace the ids
  the rule refuses, every assertion stays), and the ClickHouse start's own copy of the login case. 4.5's sentence
  holds of every store's start: `ClickHouseStorage.firstPhase` applies `DeclaredDirectoryRule` before it writes.
- **7.1, the pause between the sign-in's two units.** The six cases of `AccountAuthorityTest` now observe that the
  sign-in is refused; it no longer returns a session that the start then deletes.
- **7.1 and 7.2, the statement texts keyed on.** Two more than the four listed: `LoginAttemptsHttpTest`'s faults
  at the configured lookup key on the directory's read.
- **7.4 gains a row.** A start that changes its declaration reads the library's token table once for each owner of
  the scope (the pruning), whatever the rule of tokens.
- **Section 12's lock item, measured: the move removes a cost.** Beside 13 starts no call of a serving stand-by
  failed (longest wait 34 ms); on the base 40 session reads beside such starts ended in a deadlock (`40P01`).
- **2.8, `live`.** Built with the library's `live` by the credential's kind (one read of the session's row), not
  the sessions object's four-argument form, which also reads the token table for a session that is not found.
- **P9, measured (medians, with the host's load in the evidence).** Resolving a session 0.48 ms before and 0.81 ms
  after (1 statement to 4); an unknown login 272 ms before and 142 ms after (row 19); a configured user's sign-in
  1 transaction with 2 statements (the legacy route) or 3 (the account route) to 2 transactions with 7 on both; a
  sign-out 5 statements to 9. **The directory's read grows with the imperative accounts stored** (3.8 ms a resolution
  at the ceiling of 1 000), which the count of four statements does not show, **and it returns every imperative
  account's whole row, the sealed second-factor secret among them, for each check of a session**: the library's,
  for a library slice of its own, not for C2b.
- **How an earlier release's state gets into a suite.** No earlier release can be run in a suite, so
  `SharedAccountTablesTest` and the scripts' suites plant the state "as the earlier release leaves it"; the
  earlier release itself runs in the on-demand rehearsal on the JVM.
- **4.4, how the way back knows the moved state (two review rounds).** `down-034` accepts under the name
  `ch_sessions` only the view of `034`, **known from the catalog alone**: the one text column `moved`, and
  `pg_get_viewdef` of the view under the name equal to that of a temporary view the script makes in its own
  session with the definition `034` writes. It selects from no view under the name, known or not (a view whose
  query advances a sequence had advanced it in a preflight, before this). Checked before a plan is offered and
  again after the lock, in the apply and in the dry run. It copies back by 4.4's two conditions, a session past
  its end included, with its exact end. **It keeps the form of the eight existing down scripts**
  (`SET statement_timeout = 0; SET lock_timeout = '5s'`, one transaction) **and addresses the schema `public`**,
  as every down and check script does: neither new timeouts nor a schema variable were built, by ruling.
  **`down-035` takes the same form in each of these points.**

**Also built, by review:** the renewal reads its user's projection row before it pins its session, as every other
pinning unit does and as 2.9 orders them.

**Binding on C2b:**

- **A first phase that fails after the move.** No case of `034`'s suite fails the phase after `034` has run within
  it (the lock-timeout case fails before). `035`'s suite has one: a later step of the phase fails, and the moved
  tables with their rows, the library's rows and triggers and the ledger are all as before the start; it covers
  `034` in the same phase on a database of the release before C2a. Such a case would catch a transaction boundary
  put between a move and the end of the phase.
- **The copy's rows that conflict.** `035`'s suite has a case for a digest or an id that the library's table
  already holds (the copy's `ON CONFLICT DO NOTHING`), which `034`'s suite left out, and asserts the ledger rows
  of the earlier migration files it edits.
- **Token rows and deadline-bound transactions.** `GuardedConnection` refuses the array calls a token row needs
  (`getArray`, `createArrayOf`). Chronicle's only deadline-bound transactions are `holdProvider` and
  `holdTransient`, which name no token: no unit of C2b reads or writes a token row in one.
- **A new suite moves others.** The suites of a group's database are dealt by the sorted suite names, so a new
  suite moves every later one to another group and can expose an order dependence anywhere
  (`StagedGenerationTest` was one, corrected by C2a). A failure that appears so is diagnosed, not run again.

**Found by C2a and not changed:**

- Migration `034` takes any view under the name `ch_sessions` for the moved state; only the way back identifies
  the view. A view put there by hand keeps a start from moving anything. `035` is to behave the same, and
  `operations.md` says so.
- The migrations name their relations without a schema and move in `current_schema()`; the down and check
  scripts name `public`. A matter of the whole family of scripts, recorded for the owner.
- `operations.md`'s paragraph "A process and its declaration" states row 21 for sessions with two instances the
  row spells out for tokens only (a user a newer start added or enabled again; the imperative accounts while the
  stand-by has the master switch off). They follow from the directory being the process's own and amendment A2
  names both; no case holds them (a case needs two server processes with two declarations on one database).
- The deadlocks a start beside a serving process can still end in are the classes that stood before the move, and
  one that row 29's owner exclusion adds (an operation of the imperative core on an account whose sessions that
  start ends). Stated in `operations.md`; no case provokes one.

**The open point** (which of the library's answers follow a removal) is with the owner as Q337, with C2a's facts:
no reply of Chronicle depends on it, and nothing waits for the answer.
