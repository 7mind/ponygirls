# Blabber on the ClickHouse engine: design, the remaining port work, migration and a slice plan

Slice S2-BD of `docs/drafts/20261130-1135-storage-ports-plan.md`. Branch `agent/blabber-clickhouse-design`, base
`291d7e19` (the integration branch `agent/storage-ports-2`). Documents and one experiment only; no product or test
code is changed. Started 2026-12-02 00:55 UTC.

**How statements are marked.**

- `[R path:line]`: read in code or in a document at that place. Short forms: `BS/` is
  `blabber/server/src/main/scala/blabber/`, `BT/` is `blabber/server/src/test/scala/blabber/`; `[E n]` is line `n`
  of `shared/clickhouse-runtime/README.md`; `[D n]` is section `n` of the engine's design
  (`docs/drafts/20261130-1730-clickhouse-storage-design.md`); `[P 9.n]` is that section of the record of ports
  (`docs/drafts/20261130-2100-ports-for-second-store.md`); `[CD n]` is section `n` of the Chronicle design
  (`docs/drafts/20261201-1717-chronicle-clickhouse-design.md`); `[Plan n]` is line `n` of the plan.
- `[O 01 A]` … `[O 01 D]`: observed in this design's experiment 01, parts A to D (section 11; raw output
  `20261202-0055-blabber-clickhouse-design/results/01_reads_and_ack_batches.txt`).
- `[I]`: inferred from what was read or observed; not run.

A figure that another design measured is given with that design's mark and was not measured again.

## 0. Summary

**Verdict.**

1. Blabber fits the engine as its ports now stand: every sentence of `ChatStore`, `ChatReads`, `ChatTransaction`
   and `ChatStore.pull` can be kept by one-block units, snapshot reads and the batched acknowledgements that
   `PullRule.atSnapshot` and `Decided.written` were written for (2.5). No sentence has to be weakened, on one
   condition that the first version of this design missed: a store that lets an answer stand although the room's
   head moved must write the acknowledgement as the answer's state decided it, the smaller of the cursor and the
   answer's head, and not the cursor (2.6 (a)). Two sentences need the wording the last review asked for and one
   test its arrangement (2.6), one sentence about retained identities is the owner's to weaken or not (Q-B3), and
   one primitive is to be added so that a start does not cost a statement for each message (`indexSources`, 2.8).
2. First: **B2** (1.2). Three pieces of Blabber still take a `java.sql.Connection`: the binding of declared ids, the
   identities chat data retains, and the caller's standing inside a chat unit. Each gets a port, an in-memory side
   and a contract. `SearchIndex.scala` and `Migrations.scala` name JDBC types too and move behind one composition,
   `BlabberStorage`, as Haystack has `HaystackStorage`; `Main` builds it, and `Config.scala` changes with the
   selector (6). `Http.scala` names none.
3. Then the port slice S2-PB3 (2.6, 2.8), then the storage (S2-B1 to S2-B4), the configuration, the native lanes
   and the module (S2-B5, S2-B6), and the migration tool (S2-BM); beside them two slices of the shared retrieval
   adapter (R1, R2): section 8. **The existing suites do not run on a ClickHouse leg within their bounds**: one
   case of 1 001 posts is 75 to 95 s under 60, and the wire contract's lane exceeds three of its bounds (6.6). The
   cases and their assertions can stay; what the bounds become is the owner's (Q-B7).
4. **What Blabber adds to the engine's load that Haystack did not have.** Every read of a pull writes a row version
   (its sight). A session that only waits makes two such reads for each `pullMaxWaitMs`, 6 912 a day at the
   default. Every read that takes several participants at once reads all their versions: a room of 64 participants
   costs 9 ms to read with one version each, 65 ms after a day of idle polling and 132 ms after three, with the
   acknowledged state kept in rows of its own without a body; with the whole participant in one row it is 306 ms
   after one day `[O 01 A]`. So the layout splits what an acknowledgement writes from the rest (2.2), and
   **collection (X1, Q278) is a condition of production use, with a pass every hour and not every day** (4.4,
   Q-B2).
5. **What was not sized by any existing adapter: search at one source for each message** (5). The retrieval
   adapter's statements read every source row of the namespace for each query and for each poll of the embedding
   worker `[R shared/retrieval-clickhouse/README.md:197-206]`; Haystack holds thousands of sources, a chat holds
   one for each message. Lexical search at Blabber's size needs the scope restricted by the sources' id prefix
   (the engine design's P16, which names Blabber), and semantic search needs the worker's claim reworked. Both are
   slices of the shared adapter (R1, R2, section 8); how urgent they are follows from the production store's size,
   which was not read (Q-B5), and R2 also decides whether the wire contract's lane runs all of its cases (Q-B4).

**The numbers** (this host, 128 cores, 1-minute load 50 to 63, one merged part, the nixpkgs server 26.10.4.207;
section 11):

- A pull's reading unit (the opening read, its three rows in one statement, the messages above its cursor): 39 ms
  at the median, outside the writer queue `[O 01 B]`. With production's bound of 8 reading units at once
  `[R shared/clickhouse-runtime/src/main/scala/ponygirls/clickhouse/ClickHouseEngine.scala:36-37]` that is about
  200 pull reads a second before any acknowledgement is written: Blabber needs a readers' admission of its own
  (3.3).
- The unit that writes N acknowledgements: 49 ms for one, 73 ms for 64 of one room, 136 ms for 256 of four rooms;
  165 ms for 64 of 64 different rooms `[O 01 C]`. So one queue carries 20 acknowledgements a second one by one
  (the engine design measured 26 to 45 `[D 5.9]`), and 880 to 1 900 a second in batches of 64 to 256 where the
  participants are neighbours, 390 to 490 where each is of another room (4.2).
- A post is 8 to 13 statements, about 95 ms by this run's statement costs (the engine design: 53 to 107 ms
  `[D 5.9]`): one process stores about ten posts a second with nothing else in the queue. A dashboard tab that
  shows a room puts a unit into the writer queue at every ping, written or not: 0.55 % of the queue a tab as the
  service stands. Posts and reports, not acknowledgements, are what bounds a busy deployment (4.3).

**Decisions asked of the owner** (section 9): one serving process for each database (Q-B1); an hourly collection
pass (Q-B2); whether a store may retain an identity longer than its chat data (Q-B3); whether the embedding
worker's claim is reworked before the native lanes (Q-B4); a read-only count of the production store (Q-B5); the
period of the accounts' reload on this store (Q-B6); the suites' bounds on a ClickHouse leg (Q-B7).

**Changed after the first review** (commit `783e908f` was reviewed). The acknowledgement that a step writes is the
reach decided in the answer's state, with its held case, its mutation and the store each runs on (2.5, 2.6 (a),
2.8). The suites' bounds on a ClickHouse leg are counted and put to the owner, and the wire lane is reconciled
with the worker's claim (6.5, 6.6, 8, Q-B4, Q-B7; the slice R2 is new). The migration verifies every derived kind
(7). And from the advisories: admissions for writers and what `background` is (3.3); a tab's reports and the live
sockets' reads (4.3; 2.8, item 7); reads that are not a fixed number of statements, and the bucket's size as a
value of the layout (2.1, 2.3, 2.4); one lock for the in-memory composition (1.2); what Q-B3 costs an
installation (9); why going back is not a switch (7).

## 1. The inventory

### 1.1 What the tables hold, and which port carries each

The schema is `blabber/migrations/0001-initial.sql`, applied through the shared runtime's ledger, followed by the
shared account tables and the retrieval library's tables `[R BS/storage/Migrations.scala:12-27]`,
`[R BS/retrieval/SearchIndex.scala:33-35]`.

| Table | Holds | Port | What callers and clients rely on | Contract, and its legs |
|---|---|---|---|---|
| `rooms` `[R blabber/migrations/0001-initial.sql:3]` | id, topic, retention days, the head `last_seq`, creator and creation time, the archive (when, by whom) | `ChatReads.room`, `roomIds`, `rooms`, `readable`, `readableRooms`, `memberRooms`; `ChatTransaction.lockRoom`, `lockOrCreateRoom`, `setTopic`, `setArchived`, `appendMessage` | the head is the sequence of the newest message and sequence order is commit order; writes of one room are serial; a room is never deleted `[R blabber/README.md:626-631, 672-677]` | `ChatContract` (attach, post, archive, room list…), `ChatStoreContract`: memory, PostgreSQL, batching; `PostgresSemanticsSuite` (row locks, commit order): PostgreSQL only |
| `participants` `[R …/0001-initial.sql:18-71]` | an agent session or the person of an account in a room: id (identity column), owner, nick, kind, display name, the agent's self-description, session key, about, state, accept; **acknowledged sequence** (a person's read mark), **last sight**, **activity**, a person's **report**; active since, left at | `participants`, `participantBySession`, `person`, `roster`; `insertParticipant`, `reattach`, `rejoin`, `leave`, `absent`, `expire`; the acknowledgements `seen`, `markRead`, `touch`, `withdraw`; `ChatStore.pull` | one participant for a room, owner and session key; one person for a room and owner; one active holder of a handle; an acknowledgement is visible when its unit or its pull has ended (roster, a returning session's cursor, the room list's counts, the outlooks of a post, the absence sweep) `[P 9.3]` | the same; `ChatPullContract` (8 cases a store), `BatchingPullSuite` (11, batching only) |
| `messages`, `message_recipients` `[R …/0001-initial.sql:73, 117]` | a Chat or System message: sequence, actor, sender (participant id, handle, kind, agent description then), body, reply target, request id, the outlooks reported to the sender, creation time; the addressees of a direct message with owner and handle then | `message`, `postByRequest`, `pending`, `history`, `visibleMessage`, `chatMessages`, `chatMessagesOf`; `appendMessage`, `expire` | a request id of a sender is stored once and replayed with its first result; a pull returns what is deliverable above its cursor and not above its head; history is by visibility; retention deletes by creation time, and a kept message keeps the owner, handle and agent of a deleted participant | `ChatContract`, `ChatStoreContract`, `StoreFailureContract` (10), `StoreFailureHttpContract` (4): three legs |
| `declared_ids` `[R …/0001-initial.sql:130]` | every declared account id ever installed, when first, and when it left the configuration | **none**: `blabber.auth.DeclaredIds` on a `Connection` `[R BS/auth/DeclaredIds.scala:36-75]` | an id names one principal for the life of the instance: a removed id, or a new one that owns chat data, returns only through `auth.reinstatedIds` | `PostgresDeclaredIdsSuite` (3 cases): PostgreSQL only `[R BT/http/PostgresDeclaredIdsSuite.scala:15]` |
| the shared account tables (`ponygirls_account_*`, `ponygirls_imperative_*`, `ponygirls_indexing_preferences`) | sessions, issued tokens, fingerprints of the declared directory, imperative accounts and enrollments, indexing preferences | `ponygirls.auth.AccountStorage` (shared), with two additions of Blabber that are not behind it: the retained chat identities and the standing on the chat connection (1.2) | a credential that ended is refused by the unit that would act for it; a session and a token stay valid until ended | `AccountsContract` (the route table, 16 cases on batching): three legs; `PostgresAccountRacesSuite`: PostgreSQL only |
| the retrieval library's tables (`pony_retrieval_*`), namespace `blabber` | one source for each Chat message, its chunks, jobs, vectors, publications | `ChatReads.searchIndex`, `deliverable`; `ChatTransaction.indexSource`, `purgeSource`; the worker over `RetrievalStore` | a message is searchable from the commit that stores it; visibility is decided inside the index's statement; an owner's indexing preference is read by every query, claim, acceptance and publication `[R BS/retrieval/MessageIndexer.scala:6-17]` | `SearchContract` (lexical): memory and PostgreSQL; `PostgresSearchSuite`, `PostgresIndexingPreferenceSuite` (semantic, hybrid, the worker, the preference): PostgreSQL only |

In the process, and not in any store `[R blabber/README.md:660-666]`: the post limiter's windows, the room signals,
the live hub's sockets and reports, the commit listener's batch. They start empty at a start.

### 1.2 PostgreSQL outside `ChatStore`: the specification of slice B2

Found by reading every file under `BS/` for `java.sql`, `Jdbc`, `Postgres` and `Connection`:

| Where | What it is | JDBC type it names |
|---|---|---|
| `auth/DeclaredIds.scala` `[R :13-75]` | `ChatData.owns`, `ChatIdentityHistory`, `DeclaredIds.check` and `installation` | `Connection`; SQL over `rooms`, `participants`, `messages`, `message_recipients`, `declared_ids` |
| `auth/Accounts.scala` `[R :161-177, 224]` | `SqlStanding`, `AccountLayer.sqlStanding` | `Connection`; `AccountSql`, `ImperativeAccountSql` |
| `storage/PostgresChatStore.scala` `[R :48-50]` | the trait `ConnectionStanding`, declared beside the PostgreSQL adapter and implemented in `blabber.auth` | `Connection` |
| `retrieval/SearchIndex.scala` `[R :29-43]` | `create` returns `PostgresRetrieval`; `initialize` and `worker` take `JdbcDatabase` | `Connection`, `JdbcDatabase`, `PostgresRetrieval`, `RetrievalTransactions`, `SemanticScan` |
| `storage/Migrations.scala` `[R :12-27]` | the schema through the ledger and the account initialisers | `JdbcDatabase` |
| `Main.scala` `[R :34-38, 93-116]` | the database wait, the pool, `SharedAccountStorage(ConnectionTransactions.jdbc(database), …)`, both `PostgresChatStore`s, the worker on `database.background` | `JdbcDatabase`, `JdbcPoolSizing`, `PostgresRetrieval` |
| `Config.scala` `[R :31-33, 168-177]` | `database: JdbcConfig`, the pool's sizing, the start wait | `JdbcConfig`, `JdbcLimits`, `JdbcPoolSizing` |
| `http/Http.scala` | **nothing**: its one `Connection` is the HTTP header's name `[R BS/http/Http.scala:64]`; a failure is classified through `StoreFailures` only `[R :43-53]` | none |

`Main` and `Config` are wiring, which rule R6 lets name an adapter `[Plan 149]`; they change in step 3 (6). The first
five rows are B2. The plan's row names three pieces `[Plan 185]`; the index's construction and the schema are a
fourth and fifth of the same kind, and one composition carries all of them.

**The composition.** `blabber.storage.BlabberStorage` (new; the name is a proposal), built by `Main` for the selected
store, as `haystack.storage.HaystackStorage` is
`[R haystack/server/src/main/scala/haystack/storage/clickhouse/ClickHouseStorage.scala:56-80]`:

```scala
trait BlabberStorage {
  def chat: ChatStore                      // requests
  def background: ChatStore                // retention, the live hints' reads, the projection at start
  def accounts: AccountStorage             // the shared account storage, with the chat data's retained identities
  def declared(rule: DeclaredIds): DeclaredInstallation[BlabberAuth]   // an installation with the binding of declared ids
  def index: Option[RetrievalStore]        // for the embedding worker; none where the store has no profile
  def migrate: IO[Unit]                    // the layout of the chat data, the accounts and the index
}
```

The chat stores judge a caller through the rule of piece 3, which each backend runs over its unit's account reads.
`BlabberStorage` states no guarantee of its own beyond its members' and one sentence: *what must change together is
one unit of work of the store* (an installation with its declared-id records; a chat unit with its judgement of the
caller; an account unit with its reading of the chat data's identities).

**Piece 1: the binding of declared ids.**

- *Today.* `DeclaredIds.check(c, s)` runs inside `SharedAccountStorage.checked`: in the installation's transaction,
  after the shared check against imperative accounts and before the reconciliation
  `[R shared/service-auth/src/main/scala/ponygirls/auth/DeclarativeAccounts.scala:253-257]`. It reads every row of
  `declared_ids` `FOR UPDATE`, asks `ChatData.owns` for each declared id the table does not hold, refuses the
  installation when an id returns that `auth.reinstatedIds` does not list, and writes: a row for a new id, the
  removal undone for a reinstated one, `removed_at = now()` for an id that left `[R BS/auth/DeclaredIds.scala:47-66]`.
  The times are the database's clock and nothing reads them.
- *The port.* The rule stays in `DeclaredIds` and loses its SQL. It asks a row store of the installing unit:

  ```scala
  /** The record of declared ids in the unit of work of one installation of the declared directory. */
  trait DeclaredIdRecords {
    /** Every id ever installed, with whether it is recorded as removed: one state, the unit's. */
    def recorded: Map[String, Boolean]
    def install(id: String): Unit      // an id new to the record
    def reinstate(id: String): Unit    // a removed id that returns
    def remove(id: String): Unit       // an id that left the configuration
    /** Whether chat data names the id (piece 2). */
    def ownsChatData(id: String): Boolean
  }
  ```
- *Guarantee.* The rule's reads, its refusal and its writes are one unit of work with the shared check and the
  reconciliation: a refused installation writes nothing, of the record or of the directory. Of two installations
  one takes effect after the other and reads the record the earlier left, or one fails `conflict-with-writer`
  (the sentence of `AccountStore.installDeclared`
  `[R shared/service-auth/src/main/scala/ponygirls/auth/DeclarativeAccounts.scala:173-177]`). PostgreSQL keeps it
  by the directory lock and `FOR UPDATE`, as now.
- *In memory.* `MemoryAccountStorage` gets `checked(check: S => Unit)`, over `RepositoryAccountStore.installChecked`,
  which the ClickHouse storage already uses
  `[R shared/service-auth/src/main/scala/ponygirls/auth/RepositoryAccountStore.scala:75]`,
  `[R shared/service-auth-clickhouse/src/main/scala/ponygirls/auth/clickhouse/ClickHouseAccountStorage.scala:53-58]`;
  the records are a map inside the in-memory `BlabberStorage`, replaced only when the installing unit ends. This is
  the one edit of `shared/` in B2, so B2 is verified with `scripts/verify all`.
- *Contract.* `DeclaredIdsContract` on memory and PostgreSQL: the three cases of `PostgresDeclaredIdsSuite`
  `[R BT/http/PostgresDeclaredIdsSuite.scala:33-92]` with the record read through `recorded` in a unit that only
  reads, and the chat data of an id the record does not hold made by the adapter's own seeding (the PostgreSQL
  suite inserts a room by SQL `[R :77]`). New cases: a refused installation leaves the record and the directory as
  they were; two installations at once.

**Piece 2: the identities chat data retains.**

- *Today.* `ChatIdentityHistory(c, fingerprints).retained(username)` is the account library's fingerprint history or
  `ChatData.owns(c, username)`: one statement of five `EXISTS` over `rooms.created_by`, `rooms.archived_by`,
  `participants.owner`, `messages.sender_owner`, `message_recipients.owner`, on the connection of the account
  transaction that asks `[R BS/auth/DeclaredIds.scala:13-27]`. It is asked when an imperative account takes a name
  `[R shared/service-auth/src/main/scala/ponygirls/auth/ImperativeAccounts.scala:144-145]` and by piece 1.
- *The port.* No new trait: the hook exists in each account storage (`SharedAccountStorage(…, history: (Connection,
  IdentityHistory) => IdentityHistory)`, `MemoryAccountStorage(clock, history)`,
  `ClickHouseAccountStorage(engine, clock, history: (ReadView, IdentityHistory) => IdentityHistory)`). What is new is
  that the function behind it is the backend's, not `blabber.auth`'s: `BlabberStorage.accounts` is built with it.
- *Guarantee, as PostgreSQL gives it.* True exactly while a room, a participant, a message or a recipient row names
  the id, read in the unit that asks. Retention deletes messages and participants, so an id that never created or
  archived a room stops being retained by chat data once its last row is gone. **Whether a store may go on
  answering true is Q-B3** (2.2, the kind `blabber.identity`): the purpose, design 4.3, is that an id names one
  principal for the life of the instance. The answer reaches piece 1 too, which asks the same question for a
  declared id new to its record.
- *In memory.* The in-memory chat state answers it from its rooms, participants and messages, under the one lock
  of the in-memory composition (below).
- *Contract.* `ChatIdentitiesContract` on memory and PostgreSQL: each of the five places retains the id; a sign-up
  under such a name is `username-unavailable` through the account plane; what retention removed (the answer Q-B3
  decides) and that a room's creator stays.

**Piece 3: the caller's standing inside a chat unit.**

- *Today.* `ChatReads.standing` is the port `[R BS/storage/ChatStore.scala:231-239]`. Behind it PostgreSQL has
  `ConnectionStanding.standing(connection, captured)`, implemented by `SqlStanding`: a configured token is decided
  from the published configuration; otherwise `ImperativeAccountSql.directory`, `AccountSql.browser` or `bearer`,
  and for a browser session `ImperativeAccountSql.administrator`, on the chat transaction's connection
  `[R BS/auth/Accounts.scala:161-177]`. The in-memory legs use a test class that runs the account service's own
  unit inside the chat unit (`MemoryStanding`, `[R BT/http/HttpFixture.scala:115-120]`).
- *The port.* The decision is written once over the account library's reads of one unit, which all three account
  storages have (`AccountReads`: `directory`, `browser`, `bearer`, `administrator`
  `[R shared/service-auth/src/main/scala/ponygirls/auth/DeclarativeAccounts.scala:142-153]`):

  ```scala
  /** The caller's standing as a unit of work of the chat store reads it: `reads` are the account reads of that unit. */
  final class Standing(current: () => BlabberAuth) { def in(reads: AccountReads): CallerStanding }
  ```

  A chat store is built with `Standing` and supplies `reads` from its own unit: PostgreSQL the reads on the
  transaction's connection (an accessor `SharedAccountStorage.reads(connection)` beside its private class
  `[R …/DeclarativeAccounts.scala:258-268]`: the same three calls, so the same statements), ClickHouse
  `ClickHouseAccounts.reading(view, clock)` `[R shared/service-auth-clickhouse/README.md:19]`, memory the in-memory
  storage's reads taken synchronously inside the chat unit. `ConnectionStanding` and `SqlStanding` go.
- *Guarantee.* The port's sentence as it stands: judged in the state the unit reads when the judgement is asked; a
  store may read the parts at different states; in a unit that may write it follows every exclusion taken
  `[R BS/storage/ChatStore.scala:231-239]`.
- *Contract.* `StandingContract` on memory and PostgreSQL: a configured token, an issued token, a browser session,
  each ended, a disabled account, the administrator's role on a browser session only, another authority under the
  same secret, a reload between two judgements. The cases of `AccountsContract` on callers "that stood at the
  route's last check and are refused by the store's transaction" `[R blabber/README.md:881-884]` then run on the
  product's rule on every leg. PostgreSQL's statements are to be shown unchanged by the trace S2-PB used
  `[P 9.5]`.

**The in-memory composition has one lock.** `MemoryChatStore` and `MemoryAccountStorage` each run a unit under a
monitor of their own, and the account storage refuses a unit inside a unit
`[R BS/storage/MemoryChatStore.scala:25-34]`,
`[R shared/service-auth/src/main/scala/ponygirls/auth/MemoryAccountStorage.scala:51-63]`. With pieces 2 and 3 in
main code a chat unit reads account rows (the standing) and an account unit reads chat state (the identities): two
monitors taken in both orders, so a sign-up beside a chat request could wait for each other for ever. The test
class of today takes them in one order only, because the in-memory legs have no identities from chat data.
`MemoryBlabberStorage` therefore owns the one monitor: every unit of its chat store and of its account storage runs
under it, one at a time, as on the engine's one queue. Inside a chat unit the standing reads the account rows
directly, and inside an account unit the identities read the chat state directly; neither opens a unit of the
other. For that `MemoryAccountStorage` gets, beside `checked`, a constructor that takes the monitor and a read of
its rows for a caller that holds it; its refusal of a unit inside a unit of its own stays. A case of
`StandingContract` runs a sign-up and a chat request at once, many times, on the in-memory leg.

**Pieces 4 and 5.** `SearchIndex` keeps `Namespace`, `clients` and a `worker(store: RetrievalStore, …)`
(`IndexingWorker` takes a `RetrievalStore` already `[R BS/retrieval/SearchIndex.scala:41-43]`); `create`,
`initialize` and `Migrations` move into the PostgreSQL side of `BlabberStorage` (`migrate`). In memory `index` is
empty (the in-memory store's index is lexical only `[R BS/storage/MemorySearchIndex.scala:6-13]`) and `migrate`
does nothing.

**What B2 leaves.** `blabber.auth`, `blabber.retrieval` and `blabber.application` name no `java.sql` type; the
PostgreSQL classes are `PostgresChatStore` and one `PostgresBlabberStorage`; `MemoryBlabberStorage` is main code.
No configuration key and no statement of PostgreSQL changes.

### 1.3 The suites, and what each leg is

`blabber/scripts/test-postgres.sh` runs 38 suites and 970 cases `[Plan 1163]`; `blabber-contract-native` runs the
wire contract's 140 real-server cases against the native executable `[R blabber/README.md:921-927]`.

| Suite (abstract class) | Legs today | A ClickHouse leg shows |
|---|---|---|
| `ChatContract` (the service's behaviour: attach, post, pull, history, detach, room list, visibility, outlooks, refusals, archive, limits, people, retention, search by words) `[R BT/application/ContractBase.scala:40-48]` | memory, PostgreSQL, batching | every rule of the service over the adapter |
| `ChatStoreContract`, `ChatPullContract` `[R BT/storage/ChatStoreContract.scala:251-253]`, `[R BT/storage/ChatPullContract.scala:264-266]` | the same three | the port's sentences |
| `StoreFailureContract`, `StoreFailureHttpContract` `[R BT/application/StoreFailureContract.scala:285-287]` | the same three (a failing store under the batching one) | the callers' handling of the four classes |
| `LiveContract`, `AccountsContract` `[R BT/http/LiveContract.scala:559-561]`, `[R BT/http/AccountsContract.scala:782-784]` | the same three | the live hints' reads, the standing in the unit |
| `HttpContract` `[R BT/http/HttpSuite.scala:480-482]` | memory, batching | the routes |
| `BatchingPullSuite`, `BatchingRoutesSuite` | the test store only | on the adapter: the same cases with its steps held (2.6) |
| `PostgresSemanticsSuite`, `PostgresSearchSuite`, `PostgresIndexingPreferenceSuite`, `PostgresAccountRacesSuite`, `PostgresDeclaredIdsSuite` | PostgreSQL only | their counterparts are ClickHouse-only suites: two engines over one database, a unit held after its opening read, the server killed (as `ClickHouseAccountRaceSuite` stands for `AccountRaceSuite` `[R shared/service-auth-clickhouse/README.md:257]`) |
| `LiveSuite`, `EmberSuite`, `WebRootSuite`, `ConfigSuite`, `AuthSuite`, `OutlookRuleSuite`, `PostLimiterSuite`, `ProjectionSuite` | one store or none | nothing of a store; `ConfigSuite` gets the selector's cases (6) |

"Batching" is `BatchingPullStore` over the in-memory store: it reads a pull's answer in one state and writes the
acknowledgements that wait in one later unit `[R BT/support/BatchingPullStore.scala:9-22]`. It is the stand-in for
the adapter of this design, and stays as the leg that needs no server.

## 2. The mapping onto the engine: the specification of S2-B

### 2.1 Rules

- **B1. One engine, three adapters.** `blabber.storage.clickhouse` is a package of the server, as Haystack's is
  `[R haystack/server/README.md:243-247]`. One `ClickHouseEngine` for the process and the database; the chat rows
  (kinds `blabber.*`), the shared account adapter (`account.*`) and the shared retrieval adapter (`retrieval.*`)
  share its `control` table and the index's staged tables. Blabber has no staged table of its own: a message is one
  row, at most `limits.bodyBytes` (1 MiB at the most `[R BS/Config.scala:198]`) against a block of 256 MiB `[E 84]`.
- **B2. A unit of work is a unit of the engine.** `ChatStore.transaction` is `engine.write`, `ChatStore.read` is
  `engine.read`, and `ChatStore.pull` is one `engine.read` and a share of one `engine.write` (2.3). No unit opens
  another: the caller's standing and the index are read and written through the same view.
- **B3. A unit remembers what it read.** Every read of a unit is of one state `[E 46-49]`, so the adapter answers a
  second read of a row from the first, and by-id calls (`seen(id, …)`, `leave(id, …)`) from the participant the
  unit read before by its session or its room. This is what makes an operation a handful of statements where the
  service makes a dozen calls.
- **B4. A call that excludes is the occasion to read.** `lockRoom`, `lockOrCreateRoom` and `lockParticipants` take
  nothing: every two writing units are ordered, by the queue in the process and by the slot between processes
  `[D 6.5, the row P2, P17]`. `lockRoom` and `lockOrCreateRoom` read, in one statement, the room and its
  participants, which every caller asks for next (`getAll`: two keys and two ranges).
- **B5. Uniqueness is a read at the head** `[CD 2.1, M5]`: each unique key of the schema is a row keyed by the
  unique value (the session, the person, the request id), and a handle's one active holder is decided over the
  room's participants, which the unit has.
- **B6. What is rewritten often has no body and a kind of its own.** A read of several keys or of a range reads
  every version of them that nothing collected `[O 01 A]`. The acknowledged state of a participant and the head of
  a room are rewritten by every pull read and every post, so each is a row of typed columns only, apart from the
  description it belongs to (2.2; the cost with and without the split is in 4.4).
- **B7. What a statement selects by is in the key** `[CD 2.1, M8]`: messages by room and sequence, with a bucket of
  1 024 sequences so that a statement over typed columns can name the buckets it needs; what retention selects by
  (the creation time) and what the room list selects by (the account) are index rows. The bucket's size is a value
  of the store's layout, written with it and read at every start: 1 024 in production, 16 in the suites' fixture.
  No case of today stores 1 024 messages in a room (the largest store 1 001 and 1 007, 6.6), so with the
  production size nothing in the suites would cross a boundary and every line that names a bucket would ship
  unexercised; with 16 nearly every case crosses one. One case of the ClickHouse-only suite holds the production
  value and reads across a boundary of it (1 030 messages appended in one unit through the port).
- **B8. Ids are a counter row.** A participant's id is a `Long` that messages keep (`sender_id`, the recipients);
  it never reaches the wire (`Wire.scala` writes handles, not ids). The identity column becomes the row
  `blabber.counter`, read and written by the unit that inserts a participant.
- **B9. A page is bounded by weight.** A range of messages is read in pages of at most 256 rows and at most the
  engine's answer bound divided by six times `limits.bodyBytes` (JSON can write a byte as six `[E 208]`), at
  least one: at the default 256 rows, at a body limit of 1 MiB ten.
- **B10. The service's times are kept as given**; no rule of the chat data reads the store's clock (`view.stamp`).
  The two times of a declared id's record, which nothing reads, are the stamp of the installing unit.

Keys. A room id, an account id and a session key hold no `/` `[R BS/domain/Model.scala:270-288]`, so `/` separates
the parts of a key; a request id may hold one and comes last. A session key always holds a colon, so the word
`human` in its place names the person of an account. Numbers in keys are written in a fixed number of digits (a
sequence 10, a bucket 7, an id 19, a time in milliseconds 13), so keys order as the numbers do.

### 2.2 Row kinds

| Kind | Key | Body | Typed columns | Written by | PostgreSQL |
|---|---|---|---|---|---|
| `blabber.layout` | `version` | the layout's number (`1`; `1/importing` during a migration, 7) and the bucket's size (B7) | | `migrate` | the ledger `blabber` |
| `blabber.room` | `<room>` | topic, retention days, creator, creation time, the archive | | `lockOrCreateRoom`, `setTopic`, `setArchived` | `rooms` but `last_seq` |
| `blabber.head` | `<room>` | none | `n1` the head | `lockOrCreateRoom` (0), `appendMessage` | `rooms.last_seq` |
| `blabber.counter` | `participant` | none | `n1` the next id | `insertParticipant` | the identity column |
| `blabber.participant` | `<room>/<owner>/<session key, or human>` | id, nick, kind, display name, the agent's description, about, state, accept, active since, left at | `n1` the id; `n2` the count of writes that are no acknowledgement (2.6); `s1` the nick; `s2` `active` or `left` | `insertParticipant`, `reattach`, `rejoin`, `leave`, `absent`; deleted by `expire` | `participants` but four columns; its two `UNIQUE`s |
| `blabber.seen` | the same key | none | `n1` the acknowledged sequence; `t1` the last sight and `a1` whether there is one; `s1` the activity; `n2` the report's time in ms, −1 for none | `insertParticipant`, `reattach`, `seen`, `markRead`, `touch`, `withdraw`; deleted with the participant | `acked_seq`, `last_seen_at`, `activity`, `reported_at` |
| `blabber.participant-id` | `<id>` | the participant's key | | `insertParticipant`; deleted with it | the primary key |
| `blabber.member` | `<owner>/<room>` | none | `n1` how many participants of the owner the room has, active or left | `insertParticipant`; `expire` (deleted at 0) | the `EXISTS` of `Readable` `[R BS/storage/PostgresChatStore.scala:146-147]` |
| `blabber.message` | `<room>/<sequence div 1024>/<sequence>` | the message with its recipients, its request id and the outlooks | `s1` the actor; `s2` `chat`, or the event of a System message; `n1` the sender's id, 0 for none; `n2` the body's UTF-8 bytes; `t1` the creation time; `a1` the recipients' ids; `a2` their owners | `appendMessage`; deleted by `expire` | `messages`, `message_recipients` |
| `blabber.request` | `<sender id>/<request id>` | the room and the sequence | | `appendMessage`; deleted by `expire` | `UNIQUE (sender_id, request_id)` |
| `blabber.due` | `<room>/<creation time, ms>/<sequence>` | none | `n1` the sender's id; `s1` the request id | `appendMessage`; deleted by `expire` | `WHERE created_at < ?` |
| `blabber.identity` | the SHA-256 of the account id, as the account adapter keys an owner `[R shared/service-auth-clickhouse/README.md:94]` | none | | the first unit that names the account as creator, archiver, owner or actor | `ChatData.owns` (Q-B3) |
| `blabber.declared-id` | `<id>` | when first installed, when removed | `n1` 1 while removed | the installation (1.2) | `declared_ids` |
| `blabber.import` | `state` | where a migration's records come from, its content and progress (7) | | `migrate-store` | none |

What the schema refuses, the adapter refuses, by the rules the in-memory store already has
(`MemoryChatStore.shaped` and its neighbours `[R BS/storage/MemoryChatStore.scala:54-60]`), moved to one object
that both use, as the account library's `RowChecks` is shared `[R shared/service-auth-clickhouse/README.md:36-39]`.

Why two kinds for a participant and two for a room is B6, measured in 4.4. Why the session is in the key:
`participantBySession` and `person` are then one point read, and a pull reads the participant's two rows and its
room's two rows in one statement. Why `blabber.due`: retention selects by creation time, which the service's clock
gives and which need not rise with the sequence; a range over this kind from its beginning returns what is due
first whatever the clock did, and reads only what it returns (a range with a limit read 1 633 rows of a prefix of
100 000 `[O 01 D]`). Why a bucket in a message's key: a statement of the adapter over a declared table reads every
row under its prefix whatever it filters (`[E 165]`; 252 ms for a count above a mark over a room of 100 000
messages, 27 ms over its two newest buckets `[O 01 D]`), and the room list counts unread messages for every room
of its reader. Ranges are not affected by the bucket: the keys order by sequence across buckets.

### 2.3 One unit of work for each operation

Statements are counted with B3 and B4. "+3" is the caller's standing when its credential is in the account rows
(an issued token, a browser session): the merged directory and two point reads
`[R shared/service-auth-clickhouse/README.md:181]`; a configured token is decided without a read
`[R BS/auth/Accounts.scala:166-169]`. Every writing unit ends with its block and the read-back; a unit that puts
nothing sends neither and takes no slot `[R shared/service-auth-clickhouse/README.md:59-61]`.

| Operation `[R BS/application/ChatService.scala]` | Unit | Statements | Rows put |
|---|---|---|---|
| Attach, with the room's creation and a topic change (`:88`) | one writing unit: `lockOrCreateRoom` reads the room, its head, the counter and the room's participants in one statement; the standing; the participant is inserted (counter, `participant`, `seen`, `participant-id`, `member`) or written again (`participant` with its count raised, `seen`); a topic is the room's row, the head, a message and its `due` row | 4, +3 | 3 to 9 |
| Join (`:139`) | the same with the person's rows | 7 | 3 to 9 |
| Detach, leave (`:187`, `:221`) | one writing unit: the room and its participants; the standing; `leave` writes the participant | 4, +3 | 1 |
| Post, say (`:240`) | one writing unit: the room and its participants; the standing; the request row by a point read (`:260`); the reply's target by one more; `appendMessage` puts the head, the message, its request and `due` rows and an identity not yet recorded; `indexSource` is the index's `put` in the same unit: the source's row, the owners' preferences, one staged `INSERT` of the chunks, the job's row `[R shared/retrieval-clickhouse/README.md:103-105]` | 8 to 10, +3 | 4 to 6, and the index's 1 or 2 |
| Pull (`:320`; `ChatStore.pull`) | **a unit that only reads**: the participant's two rows and the room's two in one statement; the standing; the messages above the cursor (none when the cursor is the head; one range when less than a page lies above it; more otherwise: below). Then **its share of one writing unit** with the pulls that wait (below) | 2 or 3 near the head, +3; and a share of 4 | 1 (`seen`) |
| A pull without an active participant, or refused by the judgement | the reading unit alone | 2, +3 | 0 |
| Read mark (`:360`) | one writing unit: the person's two rows and the room's head; the standing; `markRead` puts `seen` | 7 | 1 |
| A person's report (`:432`) | one writing unit: the same reads; `touch` puts `seen` unless a recent report stands, and then the unit puts nothing | 7, or 5 without a block | 1 or 0 |
| Its end (`:452`) | one writing unit: the same reads without the standing; `withdraw` puts `seen` if a report stood | 4, or 2 | 1 or 0 |
| Archive, reopen (`:463`) | one writing unit: the room and its participants; the standing; the room's row, the head, a System message with its `due` row, and for an archive every active participant ended (at most `participantsPerRoom`, 1 024 at the most `[R BS/Config.scala:198]`) | 7 | 4, and 1 for each participant ended |
| Retention (`:502-530`) | a reading unit for the room ids (a range of `blabber.room`, 1 000 a statement); for each room one writing unit a part: the room and its participants; `absent` puts the participants it marks; `expire` reads `blabber.due` from its beginning (a range with a limit one above the part's size), deletes each due message's three rows and purges its source in the index, and deletes the participants that left before the cutoff with their rows; `more` while a due row or such a participant is left | 5 and the index's purges (2.8, 5) | a tombstone for each row deleted |
| The projection after a post | inside the post's unit | | |
| The projection at start (`SearchService.reproject` `[R BS/application/SearchService.scala:144-158]`) | a reading unit for the messages too large to project (one statement over `n2` of every message); a reading unit for the room ids; for each room and batch of 256 messages one writing unit: the room, a range of its messages, and the index asked which of the batch's projections it does not hold (`outstanding`: two ranges) before `putAll` of those alone (2.8). A batch that changed nothing puts nothing and takes no slot | 5 a batch that changed nothing; one staged `INSERT` more for each message projected | none, or the index's |
| The reload of the accounts (every `authReloadMs`, `[R BS/Main.scala:80-91]`) | one writing unit: the shared check, the declared-id records (a range of `blabber.declared-id`), the reconciliation. Unchanged, it puts nothing | 4 or 5 | 0 |

**A pull's messages.** `pending` answers the newest `limit` deliverable messages above the cursor and not above
the head, and how many deliverable ones the limit left out (`omitted`), so it has to count everything deliverable
above the cursor, as PostgreSQL's statement does (`count(*) OVER ()`, `[R BS/storage/PostgresChatStore.scala:219-229]`).

- The cursor is the head: no statement. This is a waiting pull's first read.
- Less than a page (256, B9) lies above the cursor: one range forwards above it; the rule's predicate
  (`Message.deliverableTo`) is evaluated in the process over what it returned.
- More: ranges backwards from the head until `limit` deliverable messages are in hand, and one statement of the
  adapter over the typed columns of the window's buckets for the count (128 prefixes a statement, so 131 072
  messages each; 2.5 µs a message `[O 01 D]`). Linear in what lies above the cursor, as on PostgreSQL; it is a
  session that returns far behind.

**The pull, step by step.**

1. *The answer.* `engine.read(view => PullRule.atSnapshot(reads(view), pull, judge))`
   `[R BS/storage/PullRule.scala:148-161]`: the participant, the judgement, the room's head and the messages are
   one state, the snapshot's. The adapter keeps with the `Decided` the count `n2` of the participant's description
   row as that state has it (2.6).
2. *The queue.* The `Decided` waits in the adapter, which admits as many as the service has connections. The pull
   is not cancelable from here to its step's end `[P 9.9, ADV-2]`.
3. *A step.* One at a time; a step takes what waits when it starts, in the order of arrival, at most 256. It is one
   `engine.write`: one `getAll` for the description and the `seen` row of every pull it took and the two rows of
   each of their rooms (at most 1 024 keys, which is the call's bound `[E 204]`; part C of the experiment read
   three rows a pull, the room as one); then for each pull, inside a scope of the unit,
   `decided.written(unit, judge, since)` (2.6), which puts the `seen` row with the reach that was decided in the
   answer's state, or decides the pull again; then the block and its read-back. Pulls of one participant in one
   step are applied one after another over the unit's own puts, and the block holds the last version. A pull that
   is decided again reads its messages inside the queue; where more than a page lies above its cursor the step
   does not do that but fails that pull `conflict-with-writer`, which the port allows in place of deciding again
   `[R BS/storage/ChatStore.scala:72-75]`: the route answers `503`, `Retry-After: 1`, and the next request reads
   outside the queue. So no pull adds more than two statements to a step.

When group commit exists (X3, Q277 `[Plan 1238]`), a step is one member of a group with its reads declared, and
shares its block with the posts and read marks that wait `[CD 4.5]`; nothing of the adapter changes.

### 2.4 Which reads are snapshots

Every unit the service makes through `ChatStore.read`: history, the roster, the room list, the members and readable
rooms of the live hints, the room ids of a retention pass, the first read and each page of a search, the two reads
before the projection at start `[P 9.2, "Moved to read"]`; and the read of every pull. Each is one `engine.read`:
one state, outside the queue, beside the units that write and beside each other up to the readers' admission.

| Read | Statements after the opening read |
|---|---|
| `history` | the room, its head and the reader's `member` row in one; then a range: from the top or below a sequence backwards, above a sequence forwards, repeated while fewer than `limit` of a page are visible and more is left (10 to 13 ms a range of a room of 100 000 messages `[O 01 D]`) |
| `roster` | one: the room, the `member` row and two ranges (the descriptions and the `seen` rows of the room) |
| `rooms` (the room list) | the reader's rooms (a range of `blabber.member` under its account, or of `blabber.room` for an administrator); one statement of the adapter over the participants of those rooms (a declared table of several prefixes, `[E 167-170]`) for the four counts and the reader's own mark; then the messages, 128 prefixes a statement. `unread` stops at 1 000 messages that count, so it needs the two buckets above the mark, and further ones only while what they hold does not count. `unreadDirect` stops at 1 000 *direct* messages, so it reads every bucket from the mark to the head unless it finds them: linear in what lies above the mark (2.5 µs a message `[O 01 D]`), as PostgreSQL's count scans to its `LIMIT` `[R BS/storage/PostgresChatStore.scala:179-181]`. `lastVisibleAt` reads the newest bucket, and lower ones while it holds nothing the reader may see. **Two statements for the messages where every mark is within a bucket or two of its head; more otherwise** |
| `readableRooms`, `memberRooms` | a range of `blabber.member`, then the rooms' heads or rows in one |
| `members(rooms)` | one statement over the keys of the participants of those rooms |
| `visibleMessage`, `message`, `postByRequest` | one point read (the message's key follows from the room and the sequence; a request row names them) |
| `chatMessages` | ranges forward, pages by B9 |
| `chatMessagesOf(bytes)` | one statement over `n2` of the kind (2.5 µs a message by `[O 01 D]`: 100 000 messages 0.25 s) |
| a search page (`SearchService.attempt`) | the scope; the index's query; then one `getAll` for the hits' messages and their `member` rows, made by `searchIndex` itself so that the `visibleMessage` of each hit that follows is answered from it (B3); `deliverable` of a hit of the page the same unit read with the same query is true without a statement, because the unit is one state `[D 6.5, the row P3]`; the second read of the scope likewise |

### 2.5 The ports' sentences, one by one

Against `[P 9.1]`, `[P 9.2]`, `[P 9.8]` and `[P 9.9]`. "Kept" means by the mechanism named; none is weaker than the
sentence.

| Sentence | How the adapter keeps it |
|---|---|
| P1. A unit is atomic and isolated; `work` runs once; after `conflict-with-writer`, `unit-too-long`, `unit-too-large` nothing exists; any other failure leaves the whole unit or nothing; `outcome-unknown` is a store that knows it could not tell `[R BS/storage/ChatStore.scala:8-26]` | one block or none `[E 44-45]`; the engine's four classes pass through; `store-unavailable`, `store-fault` and the queue's failures carry no class, which the callers take for an unknown outcome `[E 95-108]`. A post sent again after an unknown outcome finds its request row |
| P2, P17. `lockRoom`, `lockOrCreateRoom`, `lockParticipants`: of two units one takes effect after the other and reads what the earlier left, or one fails `conflict-with-writer`; an absent room excludes nothing; of two creators one creates | every two writing units are ordered: the queue, the slot `[E 46-51]`. Coarser than the sentence, never weaker |
| `standing`: judged in the state the unit reads; follows every exclusion | the account adapter's reads over the unit's view: one state, the unit's |
| P3. `read`: sees what ended units wrote; each call one state; waits for no writer where the store can | `engine.read`; every call the same state |
| Acknowledgements: each writes its participant alone, as it is when written, against a head the room had no later; the sequence only grows; every later unit reads it `[R BS/storage/ChatStore.scala:302-317]` | the participant and the head are of the unit's one state, so the head is the room's when the participant is written, also for `withdraw`, whose unit names nobody: on this store the head it announces is never older than one announced before (`[P 9.6]` found the opposite on PostgreSQL). `Acknowledgement.sequence` is evaluated by the adapter as the in-memory store evaluates it |
| `seen`: from this call to the unit's end no other unit's change of the participant takes effect | no other writing unit runs or commits beside this one |
| `absent`: a sight that an acknowledgement records in a unit that ends first counts | the queue's order; a pull whose answer was read before the sweep and whose step comes after it is decided again there and comes out empty `[P 9.8, the table of callers]` |
| P19. A store may bound a unit's duration | 60 s from the opening read. No unit of a request does more than the table of 2.3; the longest are a batch of the projection (4.5) and a retention part, whose size the adapter chooses |
| P20. A store may bound what a unit changes; `expire` may delete a part and answers `more`, having deleted something | a part is a number of due messages and left participants the adapter is constructed with; `more` is true only when the range returned a row beyond the part or a participant is left, so a call that answers `more` has deleted |
| `expire`: a remaining message keeps the owner, handle and agent of a deleted sender or recipient | they are in the message's body |
| Pull: the participant, the judgement, the head and the messages `[R BS/storage/ChatStore.scala:43-58]` | the snapshot of the reading unit: one state for all four, where the port asks one for the first two and the same or a later one for the others |
| Pull: the answer's state holds what every unit and every pull that ended before the call began wrote | the reading unit opens after the call began, and a snapshot holds every block acknowledged before its opening read `[D 2.3]`; on one node |
| Pull: the acknowledgement is decided in the answer's state and from nothing later: the larger of what the participant has when it is written and the smaller of `after` and the answer's head `[R BS/storage/ChatStore.scala:59-62]` | `atSnapshot` decides; the step gives `seen` that smaller value, the reach decided in the answer's state, and never the cursor as it was asked, so that a head that moved since cannot enter (2.6 (a)); `seen` takes the larger against the row as the step reads it |
| Pull: one step for its participant `[R BS/storage/ChatStore.scala:65-85]` | `Decided.written` in the step: 2.6 |
| Pull: empty without an active participant; nothing of an empty pull exists | no `Decided`, or `seen` answers empty in the step and nothing is put for that pull |
| Pull: when the call returns, the acknowledgement is recorded as durably as a unit's writes | the pull is answered after the read-back of its step's block |
| Pull: pulls of one participant at once all take effect in the store's order; the sight is that of the one written last, the activity the one given last | the order in which steps take them and, inside a step, the order of arrival over the unit's own puts |
| Pull: failures are a unit's; a pull may be made again | a step's failure is each of its pulls' |
| Pull: a cancelled pull leaves its whole acknowledgement or nothing and never an answer without it | not cancelable from the read to the step's end |
| `ChatTransaction`: a store refuses a write that breaks an invariant `[R BS/storage/ChatStore.scala:290-295]` | B5 and the shared row checks; a refusal is thrown inside `work`, so nothing of the unit exists |
| `searchIndex`, `deliverable` | the retrieval adapter over the unit's view; ranking and the query language are this store's (Q254; 5) |

**Sentences that cannot be kept: none.** Two things a caller can observe on this store and not on PostgreSQL are
permitted by the sentences as they stand: a unit refused `conflict-with-writer` (only while a second process
writes, 3.2) and the two bounds. One thing is stronger: a unit that only reads sees one state.

### 2.6 The three items the review of S2-PB2's follow-up left `[Plan 1289-1293]`

**(a) A unit that names the participant and changes nothing a pull reads.** `Decided.written` lets the answer stand
where the participant is as the answer's state had it in everything but what acknowledgements write
(`Acknowledgement.alone`) and the room's head is the answer's `[R BS/storage/PullRule.scala:133-145]`. The head is
asked because a session that attaches again as it is changes no value of its participant `[P 9.9, "Found"]`. The
cost: every post between a pull's answer and its step makes that pull be decided again inside the writer queue, the
standing and the messages read once more. In a room where posts follow each other closer than a step, a step of 64
pulls then adds 64 ranges, about 0.7 s by `[O 01 D]`, to the queue. `[I]`

*Proposal: the store's own mark.*

- The row `blabber.participant` carries a count (`n2`) that every put of that row raises: `insertParticipant`,
  `reattach` (also when it changes no value), `rejoin`, `leave`, `absent`. Acknowledgements put `blabber.seen` and
  leave it.
- `PullRule` gets what a store that writes later knows of the participant between the two states:

  ```scala
  enum Since { case Unknown, OnlyAcknowledgements, Written }
  def written(unit: ChatTransaction, judgement: CallerStanding => Unit, since: Since): Either[Throwable, Option[Pending]]
  ```

  `Unknown` is today's form: the participant compared by `alone`, and the head. `Written`: the pull is decided
  again. `OnlyAcknowledgements`: the store vouches that no unit wrote the participant otherwise than by an
  acknowledgement since the answer's state; the answer stands whatever the head has become, and the
  acknowledgement is written **as it was decided in the answer's state**. The adapter's mark is the participant's
  id with that count: it says `OnlyAcknowledgements` when the step reads the mark the snapshot had, and `Written`
  otherwise, also when the row is gone or is another participant's under the same session.
- **What is written is the reach, not the cursor.** `written` hands `seen` the cursor as the pull asked it
  (`acknowledgement.after`, `[R BS/storage/PullRule.scala:135-136]`), and `seen` clamps it to the head of the unit
  that writes. Today that head is the answer's, because `written` first requires the two to be equal. Without that
  condition a cursor beyond the answer's head would be clamped to a later head. A room's head is H; a pull with
  `after` = H + k reads its answer, no message and `next` = H; a post commits H + 1 before the pull's step; the
  count is unchanged; `seen` records the smaller of H + k and H + 1. The pull has then answered `next` = H and is
  recorded at H + 1, for a message it neither returned nor passed; the roster shows it, and an attach of the
  session is given H + 1 as its cursor, so a client that resumes from it never receives that message. The port
  forbids it ("the smaller of `after` and the answer's head", "decided in the answer's state and from nothing
  later", `[R BS/storage/ChatStore.scala:59-62]`), and the wire contract holds it for a cursor beyond the head ("a
  cursor beyond the head delivers nothing and next, the head, is below it"; "the acknowledgement of the state that
  produced the answer", `[R blabber/contract-suite/src/suite/cursors.ts:28, 107-121]`). **So `written` gives `seen`
  `Acknowledgement.reach(after, answer.head)`** `[R BS/storage/PullRule.scala:43]`, the smaller of the cursor and
  the answer's head, **in every form**. Under `Unknown` that is the value `seen` computes now, the heads being
  equal. Under `OnlyAcknowledgements` it is what keeps the sentence: a head only grows, so the reach is never
  above the head of the unit that writes, `seen` records the larger of what the participant has and the reach,
  and nothing later than the answer's state enters.
- The port's sentence "One step for its participant" then speaks of *a unit of work that writes its participant
  otherwise than by an acknowledgement (an attach of its session, also one that changes no value of it; a detach,
  an archive, the absence sweep, retention's deletion)*, and of naming only where it says what a store that waits
  does. `reattach` says that it counts as such a write whatever it changes.
- *Why that is enough, and the one condition it puts on callers.* A unit that names a participant and writes
  nothing of it can be told from a pull only through what it answers of that participant's acknowledged state or
  of the head. Read in `ChatService`: the units that call `lockParticipants` for an agent session and can end
  without writing it are a refused attach or detach (the refusal names neither) and an archive that finds the room
  as requested (it answers the room, and no acknowledgement)
  `[R BS/application/ChatService.scala:104-112, 204-212, 470-474]`; the one unit that answers a participant's
  acknowledged sequence, an attach of its session, writes it (`:120-128`). The port gets the sentence: *a unit of
  work that answers from a participant's acknowledged state and is to be ordered with that participant's pulls
  writes the participant.* `[I]`
- *Where the form is exercised.* **In S2-PB3, on the test store.** `BatchingPullStore` gets a second mode in which
  it keeps a count of its own for each participant, raised by every call of a unit it forwards that writes the
  participant otherwise than by an acknowledgement (`insertParticipant`, `reattach`, `rejoin`, `leave`, and what an
  `absent` or an `expire` changed, found by reading the room's participants before and after, as
  `RowByRowExpiryStore` reads around `expire` `[R BT/support/FailingChatStore.scala:76-92]`). The counts of a
  unit are applied as the last thing its work does, under the in-memory store's lock, so that no step runs
  between a unit's end and its count; and the test store takes a pull's mark *before* it reads the pull's answer,
  so that a write that falls between the two can only make the pull be decided again. Neither order has a case
  (a held case places nothing inside a unit's end); both are argued here and are to be said in the test store's
  Scaladoc. `BatchingPullSuite` runs its held cases in both modes; the legs
  named `Batching…` stay on `Unknown`. **In S2-B2, on the adapter**, the same held cases through its gate (2.3,
  step 5), where the mark is the row's own.
- *The held cases of the new form.*
  1. A message stored between a pull's answer and its step: the answer stands, the message is neither returned
     nor passed, the judgement is asked once.
  2. **A pull whose cursor is beyond the answer's head, and a message stored between its answer and its step:
     the acknowledged sequence that the roster shows afterwards, and the cursor that an attach of the session is
     then given, are the answer's `next`.** A cursor at or below the head would not tell the cursor from the
     reach; this case does.
  3. An attach of the session as it is, with and without a message before it: the pull is decided again and
     judged twice.
  4. The three cases that place a detach, an archive and the end of a credential there `[P 9.9, ADV-1]`, unchanged.
- *Mutations* for S2-PB3, beside those of S2-PB2's follow-up that still apply `[P 9.9]`: `written` gives `seen` the
  cursor as asked (it must fail case 2 in the new mode; in the old mode no case can fail it, the heads being
  equal, which is to be said with the result); the store says `OnlyAcknowledgements` whatever its mark (it must
  fail case 3); `written` lets the answer stand under `Written` (cases 3 and 4).

**(b) The precondition of `Decided.written`, and a block made again.** To be said in its Scaladoc:

- `unit` is a unit of work whose reads of the participant and of the room and whose write of the acknowledgement
  take effect as of one state, or that fails `conflict-with-writer`. The engine's writing unit is that (it commits
  in the slot after the head it read, or not at all). A unit of PostgreSQL is that only after `lockParticipants`
  for the participant, which `written` does not call: `written` is for a store that orders its units where it
  writes.
- A store that makes the writing unit again after a refusal runs `written` again for every pull in the new unit;
  what an earlier run returned is void, and `judge` may be asked once for each run. The port's "once more where a
  store decides the pull again" `[R BS/storage/ChatStore.scala:45-47]` becomes "each time a store decides the pull
  again".

**(c) The batching leg of the failure contract for retention in parts.** The case builds its store that deletes
row by row over the leg's store, `new RowByRowExpiryStore(f.store)` `[R BT/application/StoreFailureContract.scala:177]`,
so on the batching leg the store that writes later is no longer on top. It is to take the store through
`adapter.around(new RowByRowExpiryStore(_))`, as the failing store is taken since ADV-3
`[R BT/support/BatchingPullStore.scala:70-73]`, `[R BT/application/StoreFailureContract.scala:20]`; the case of
`ChatStoreContract` likewise `[R BT/storage/ChatStoreContract.scala:198]`. On the ClickHouse leg the adapter itself
deletes in parts: its fixture constructs it with a part of one row, and the case's count of units (one for the room
ids, one a part) holds without the test store.

### 2.7 Where the scope and the several reads are used

- **`view.attempt`** `[E 58-65]`: around each pull's `written` in a step. What a pull's work throws after it put
  something (a row the checks refuse, a fault of decoding) is that pull's answer alone, and the step commits the
  others. A read that fails inside a scope fails the step `[E 65]`, and then every pull of it. Nowhere else: a
  message that the index refuses at start ends the start, as on PostgreSQL.
- **`view.getAll`** `[E 183-230]`: `lockRoom` and `lockOrCreateRoom` (keys and two ranges); a pull's read; a
  step's read of all its pulls; the person's rows of a read mark and a report; the roster; history's first
  statement; a search page's hits; a retention part.
- **A declared table of several prefixes** `[E 167-170]`: the room list's two statements; `members(rooms)`.
- **Ranges with a limit** for every page of messages and for `blabber.due`. Observed, and not what `[E 193]` says of
  a range inside `getAll`: the canned range statement read 1 633 to 9 889 rows of a prefix of 100 000, forwards
  above a bound and backwards with and without one `[O 01 D]`; one merged part, so to be seen again on a table of
  several parts (10).

### 2.8 Port changes this design proposes (slice S2-PB3, and R1 for the shared index)

PostgreSQL's statements are unchanged by each; a trace shows it, as for S2-PB `[P 9.5]`.

1. `PullRule.Since` and the third parameter of `Decided.written`; `written` gives `seen` the reach decided in the
   answer's state, in every form; the wording of 2.6 (a), (b); the test store's second mode and the held cases and
   mutations of 2.6 (a).
2. **`ChatTransaction.indexSources(sources: Vector[SourceProjection]): Unit`**: `indexSource` of each in order, as
   one call; a store may ask its index which of them it holds as projected and write the others.
   `SearchService.reproject` calls it once a batch in place of `indexSource` for each message
   `[R BS/application/SearchService.scala:152-153]`. PostgreSQL: `sources.foreach(index.put(c, _))`, the statements
   it runs now. Without it the projection at start is a point read for each retained message at every start (5).
3. The arrangement of 2.6 (c).
4. The row checks of the in-memory store as one object for two stores.
5. If Q-B3 is answered so: the sentence of the retained identities.
6. **R1, the shared retrieval port** (`shared/retrieval-core`, three stores): `purgeAll(ids)`, as `putAll` is to
   `put` `[R shared/retrieval-core/src/main/scala/ponygirls/retrieval/RetrievalUnit.scala:157-161]`: a purge on
   ClickHouse is three point reads and a range for each source
   `[R shared/retrieval-clickhouse/src/main/scala/ponygirls/retrieval/clickhouse/RetrievalViews.scala:437-442]`,
   so a retention part of 256 messages would hold the queue for about a thousand statements; with it a part is a
   few ranges, because a room's sources are neighbours in the index's key order (`SearchSource`
   `[R BS/storage/ChatStore.scala:186-193]`). Until it exists a part is 8 messages (about 0.25 s of the queue).
   And the scope hint of section 5.
7. **A person's report as an operation of the port**, if S2-B2's measurement confirms the count of 4.3: every ping
   of a tab that shows a room is a unit of the writer queue today, also when it writes nothing. As for the pull
   (Q271): `ChatStore.report(room, owner, at, unlessAfter, judge)`, its rule written once (the person, the
   judgement, `touch`), PostgreSQL running it as the unit it runs now. A store that knows the operation decides at
   a snapshot whether anything is to be written (no active person, a caller who no longer stands, a report that
   stands after `unlessAfter`: nothing, and no writing unit), and otherwise writes by `touch` in the step that
   writes the pulls' acknowledgements, where the condition is evaluated again. The hub makes its reports one at a
   time `[R BS/http/LiveHub.scala:105-113]`, so a report read at a snapshot is read after every earlier report and
   withdrawal of the process has ended.

## 3. The waiting pull and the live hints

### 3.1 What wakes them today, and what that assumes

- *A waiting pull* arms a signal of its room, reads, and when the read is empty waits for the signal or for its
  deadline, then reads again; at the deadline it reads once more
  `[R BS/application/ChatService.scala:338-353]`. The signal is `RoomSignals`, a map in the process: "a client that
  misses one (another replica, a restart) catches up from the store by its cursor"
  `[R BS/application/RoomSignals.scala:6-8]`. It is published after the commit of a unit that stored a message or
  ended a participant, by the process that made the commit (`committed`, `:78`).
- *The live hints.* After every commit that changed a room the same process tells its `CommitListener` the room and
  a head `[R BS/application/CommitListener.scala:5-14]`; `LiveCommits` keeps the rooms told, the hub's dispatcher
  reads their members and offers the batch to the sockets of this process, each of which authorises a hint by a
  read of its own when it writes it `[R BS/http/LiveHub.scala:24-48, 52-57, 119-129]`.
- *The assumption* is one serving process, and the product says so: "process-local, one replica"
  `[R blabber/README.md:660-664]`, "The live sockets of this process (design 7.2; one replica)"
  `[R BS/http/LiveHub.scala:52]`. A commit that another process made is signalled to nobody here: a pull that waits
  learns of it at its deadline (`limits.pullMaxWaitMs`, 25 s in the example, 50 s at the most
  `[R blabber/README.md:262-263]`), as it already does for a post whose commit answer was lost (`:708`), and a
  dashboard learns of it with its next hint or request. The post limiter's counts are per process too (`:665-671`).
  This is so on PostgreSQL now.

### 3.2 What holds on the engine

Nothing of 3.1 changes: the signals and the listener are above the port, and the adapter adds no wake of its own.
A pull answers when its step's block is committed (2.3), so a wake costs the woken pull its reading unit and its
share of a step: 39 ms and 50 to 140 ms here `[O 01 B, C]`, where PostgreSQL's whole pull is one transaction of
four statements `[P 9.8]`.

What the engine adds is the price of a second writer: nothing waits between processes, and of two units that read
the same head one is refused `[E 46-49]`; two writers that both committed as fast as they could lost half their
units to each other `[D 5.4]`. A serving process of Blabber writes almost without a pause once a few sessions wait
(4.2), so a second serving process would refuse about every second unit of the first: posts answered `503` with
`Retry-After: 1`, steps made again. `[I]`

**What a deployment may run.**

| Beside one `serve` on a database | On the engine |
|---|---|
| `check-config` | at any time: it reaches no store |
| `migrate` | allowed: a few layout statements and one unit. A unit of the server that was open when it committed is refused once: a request is answered `503`, `Retry-After: 1`; a step, a report, a retention part are made again `[P 9.4]` |
| `migrate-store` | only with the server stopped (7) |
| a second `serve` (a stand-by that serves, a second replica behind the proxy) | not supported: its commits wake no pull and no socket of the first (3.1), its limits are its own, and each refuses the other's units |

The Home Manager module runs one `…-blabber` unit `[R blabber/README.md:106-113]`, so the module's deployment is
within this. Nothing in the store refuses a second `serve`; "one engine per process and database, enforced at
wiring" is on the plan's list for production use of ClickHouse `[Plan 1180-1181]`. **Q-B1 asks the owner whether a
second serving process must be supported** (Q279 answered it for Chronicle alone `[Plan 1242]`); what that would
take is in the question.

### 3.3 The admissions

A commit of a room wakes every waiting pull of that room, and each reads once; on PostgreSQL the pool's queue is
sized for it (`database.limits.maxQueued` "must hold a room's waiters" `[R blabber/README.md:267-271]`). The
engine's production bounds are 8 reading units at once, 64 waiting, 30 s, and one writing unit at a time, 64
waiting, 30 s `[R shared/clickhouse-runtime/src/main/scala/ponygirls/clickhouse/ClickHouseEngine.scala:36-37]`, and
Haystack's configuration takes them as they are `[R haystack/server/README.md:277-279]`. They do not hold
Blabber's shape.

**The readers.** A room may have 1 024 participants, every attached session and every socket holds a connection
(`maxConnections`, `[R blabber/README.md:198-199]`), and beyond 64 waiting a read fails `admission-full`, which
carries no class and is answered as an outage `[E 88]`. So Blabber builds its engine with a readers' admission of
its own: as many waiting as `maxConnections`, and more than 8 at once. How many at once is S2-B2's to measure: 8
carry about 200 reads of a pull a second at 39 ms a read `[O 01 B]`, 32 would carry 800 if the server answers 32
small statements at once as fast as one, which was not measured (10). The pulls are not the only readers: 4.3
counts the live sockets' checks and reads, which at a busy installation take as many places as the pulls.

**The writers.** Pulls do not wait in the writers' admission: they wait in the adapter's own queue (2.3), and a
step is one unit whatever it holds. But every attach, detach, post, read mark and report is a unit of its own, one
for each connection at the most. More than 64 of them waiting at once are refused `admission-full`: a request is
answered `503` with `Retry-After: 5`, a report closes its socket with 1013 `[P 9.4]`, and a step that is refused
fails every pull it took. Such a burst is the sessions of an installation attaching again after a restart, and
under the module every restart of the ClickHouse unit restarts Blabber (6.4). PostgreSQL's queue is a member of
the configuration for this. So the writers' waiting bound is derived from `maxConnections` as the readers' is,
with room for the background's few units. What remains is time: a unit that waits longer than 30 s fails
`admission-timeout`, and a thousand attaches are 50 to 70 s of the queue (4.1) where PostgreSQL takes them beside
each other, so after such a burst the later requests are answered `503` and come again, for a minute or two `[I]`.
Group commit (X3) is what shortens that. Whether the 30 s becomes a member of the `clickhouse` section, as
`database.limits.queueTimeoutMs` is one, is S2-B5's to propose with a measurement.

**`background`.** On PostgreSQL retention, the worker and the live hints' reads have an admission of their own, so
that requests never wait behind them `[R BS/Main.scala:106-116]`, `[R blabber/README.md:267-271]`. The engine has
one queue of writing units and one readers' admission. On this store `background` is therefore the same store as
`chat`, as Haystack's `background` is its `index`
`[R haystack/server/src/main/scala/haystack/storage/clickhouse/ClickHouseStorage.scala:39-41]`: a request waits
behind at most the one unit that each background activity has in the queue (a retention part, a unit of the
worker, the reload), each sized to a fraction of a second (2.8, 5), and never behind a whole pass. The adapter
bounds how many reading units the background has at once, so that the live hints' reads cannot take every reader's
place from the pulls. `ChatService` says that `background` is "the same store through the admission reserved for
work no request waits for" `[R BS/application/ChatService.scala:44-45]`; it is to say "where the store has one",
as `HaystackStorage.background` was reworded `[D 6, the row P4]`.

## 4. Write load and size

### 4.1 What a statement costs here

One connection, one statement after another, the host's 1-minute load 50 to 63, `control` of 6.6 million rows
merged into one part, warm `[O 01]`. The engine design's figures are of its two runs `[D 5.9]`.

| Statement | Here, median | `[D 5.9]` |
|---|---|---|
| the opening read | 4.3 to 6.6 ms | 5.2 / 7.3 ms |
| a point read (the same at 1 and at 20 000 versions of the key: two granules read) | 6.5 to 11.4 ms `[O 01 A]` | 4.7 / 7.1 ms |
| three rows in one statement | 18.0 ms `[O 01 B]` | not measured there; `[E 221]`: 2 keys in one statement, 16 ms a reading unit |
| a range of messages with a limit | 10 to 13 ms; 21 ms for a page of 256 `[O 01 D]` | a set read of 20 keys 4.6 / 7.3 ms |
| the block (1 to 256 rows without a body) | 14.7 to 21.8 ms `[O 01 C]` | 8.6 to 18.8 ms |
| the read-back | 4.1 to 5.1 ms | 3.8 to 6.6 ms |
| a staged `INSERT`, synced | not measured here: 16 to 18 ms `[R shared/retrieval-clickhouse/README.md:100-101]` | 3.1 to 5.2 ms, before staged tables were synced |

By these, and the table of 2.3 `[I]`: an attach 50 to 70 ms; a post 95 ms (5.5 the opening read, 25 the room and
its participants, 7 the request row, 7 + 7 + 17 + 7 the index's `put`, 16 the block, 4.5 the read-back) and 115 ms
for a caller whose credential is in the account rows; a read mark or a report 65 ms; a report's end 45 ms. The
engine design measured a post of ten statements at 53 to 107 ms and assumed its reads `[D 5.9]`; this count, made
from `ChatService.write`, has 8 to 13.

### 4.2 The pull rate with batched acknowledgements

Measured, the unit that writes N acknowledgements (2.3, step 3) `[O 01 C]`:

| N | Participants of one room after another (neighbours in the key order) | Each of another room |
|---|---|---|
| 1 | 49 ms: 20 a second | |
| 8 | 52 ms: 153 a second | 73 ms: 109 a second |
| 32 | 58 ms: 556 a second | 130 ms: 246 a second |
| 64 | 73 ms: 883 a second | 165 ms: 389 a second |
| 128 | 99 ms: 1 294 a second | 261 ms: 490 a second |
| 256 | 136 ms: 1 887 a second | |

The opening read, the block and the read-back are 25 to 31 ms whatever N; the rest is the one statement that reads
the participants: 22 ms for one, 0.3 ms more for each neighbour and 1.5 ms more for each participant of another
room, which costs a granule of its own (8 192 rows read for each).

**The formula.** A step lasts `T(N) = a + b·N`. Here `a` = 50 ms and `b` = 0.33 ms for neighbours, `a` = 61 ms and
`b` = 1.57 ms for participants of different rooms. Let the adapter start a step `δ` after the one before ended
(`δ` = 0: at once, which is what the test store does and what this design proposes), take at most `B` pulls, and
have the share `s` of the queue that other units leave it.

- With pulls arriving at the rate `λ`, a step holds `N = λ·(δ + a) / (s − λ·b)` of them.
- The rate one process carries: `λ_max = s·B / (δ + a + b·B)`, and never more than `s / b`.
- A pull waits for its acknowledgement between `T(N)` and `δ + 2·T(N)`.

| | `B` = 64 | `B` = 256 | no cap (`s / b`) |
|---|---|---|---|
| neighbours, `δ` = 0, `s` = 1 | 900 a second | 1 900 | 3 000 |
| different rooms, `δ` = 0, `s` = 1 | 400 | 550 | 640 |
| neighbours, `δ` = 50 ms (the queue is free 41 % of the time at `B` = 64) | 530 | 1 380 | |

One by one, as the engine runs a pull without the port's operation, it is 20 a second here and 26 to 45 in the
engine design's runs `[D 5.9]`.

**Before the acknowledgement, the read.** Each of those pulls first reads: 39 ms of one of the readers' places
(3.3), and for a caller whose credential is in the account rows the route's admission and its check after the body
are two reading units of the account storage more, 24 ms each `[R shared/service-auth-clickhouse/README.md:181]`,
`[R BS/http/Http.scala:88-93]`. With 8 readers at once the reads bound the service at 80 to 200 pulls a second,
below every figure of the table, and the live sockets' reads (4.3) come out of the same 8. `[I]`

### 4.3 What a deployment asks of the queue

*Acknowledgements.* A long poll reads when it arrives and at its deadline, and once for each commit of its room
that wakes it `[R BS/application/ChatService.scala:345-353]`. With `S` sessions waiting, `w` the wait
(`pullMaxWaitMs`), `p` waking commits a second and `W` pulls woken by one: `λ ≤ 2·S/w + 2·p·W` (a pull that gets
the message answers and its next request reads at once; one that gets nothing reads once).

*A person's tab.* The dashboard pings every 10 s `[R blabber/web/src/live.ts:43-44]`. A ping that names the room
a visible tab shows is reported: the hub calls `ChatService.shows`, a `store.transaction`
`[R BS/http/LiveHub.scala:301-306, 105-113]`, `[R BS/application/ChatService.scala:432-446]`. So the unit is in the
writer queue **at every ping**, not only when it writes: five statements and no block when a recent report stands
(about 45 ms), seven with its block when it writes (65 ms), which is at most once for each third of the presence
window, 20 s `[R BS/application/ChatService.scala:437, 535]`. At a ping every 10 s that is 110 ms in 20 s: **0.55 %
of the queue for each tab that shows a room**, 55 % for a hundred `[I]`. The hub makes its reports one at a time
and a ping is not rate-limited `[R blabber/README.md:711-712]`, so one signed-in browser that pings without a pause
keeps the one writer busy. The remedy is 2.8, item 7: a report that would write nothing is decided at a snapshot
and never enters the queue, and one that writes shares the acknowledgements' step.

*The rest of the queue.* A post 95 to 115 ms (4.1); a read mark 65 ms at a person's pace; the reload of the
accounts 4 or 5 statements every `authReloadMs`, about 30 ms: 3 % of the queue at the example's 1 s and 30 % at
the least value the configuration admits, 100 ms `[R blabber/README.md:233-234]`, `[I]`.

| | `S` | `p`, `W` | Tabs | `λ` | Posts' share of the queue | Reports' share | Acknowledgements |
|---|---|---|---|---|---|---|---|
| A stack's own use | 30 | 0.2 a second, 10 | 3 | 6 a second | 2 % | 2 % | one by one: 30 % of the queue |
| A busy installation | 300 | 2 a second, 20 | 30 | 104 a second | 19 % | 17 % | steps of about 9, back to back |
| The configuration's bound of connections | 1 000 | 5 a second, 30 | 100 | 380 a second | 48 % | 55 % | none is left: posts and reports alone are more than the queue |

So what bounds a busy deployment is not the acknowledgements. Posts fill the queue alone at about ten a second,
and the reports of a hundred tabs take half of it as the service is written today. With the report as an
operation of the port the third row has 0.5 of the queue for acknowledgements: within 0.5 × 1 900 for neighbours,
above 0.5 × 550 for participants of different rooms, at the limit. Group commit (X3) lets posts, marks and steps
share a block and its read-back; each post keeps its staged `INSERT` of 16 to 18 ms. Chronicle's units went from
30 to 577 a second with it `[CD 0]`; what Blabber's gain is was not measured.

*The readers' places.* Beside a pull's read (39 ms, and 48 ms more for a credential in the account rows, 4.2), a
live socket asks the account storage whether its session stands, a reading unit of 25 ms
`[R shared/service-auth-clickhouse/README.md:182]`, `[R BS/http/Http.scala:211-214]`: for every frame it receives
and before every control frame it writes, so twice a ping, and at every heartbeat (30 s)
`[R BS/http/LiveHub.scala:237-240, 310-317]`. For every hint it writes it checks, reads the rooms its account may
read (a reading unit of the chat store with the standing in it) and checks again (`:245-250`): about 90 ms of a
place for each hint and socket. The dispatcher reads the members of the rooms of each batch of commits
(`:119-129`). In places busy at once `[I]`: `λ` × 0.039 for the pulls; 0.006 for each tab; and 0.09 × the commits a
second that are told to the listener × the sockets a commit concerns, where the commits are the posts and every
report that is written (a tab's every 20 s). For the second row, with ten sockets concerned by a commit, that is
4, 0.2 and (3.5 × 10 × 0.09) 3.2: seven of the eight places on average, so more than eight at a burst. For the
third, with thirty, 15, 0.6 and (10 × 30 × 0.09) 27: more than forty places. The live hints read as much as the
pulls do. This is what the readers' admission of 3.3 has to hold, and what S2-B2 has to measure beside the pulls.

### 4.4 What grows with what, and collection

| Row versions | One for each | What is garbage after it |
|---|---|---|
| `blabber.seen` | read of a pull that answers (in a step: one for each participant), read mark, report written and report's end | every version but the newest |
| `blabber.head` | message | the same |
| `blabber.message`, `blabber.request`, `blabber.due` | message; a tombstone each at its expiry | the version and its tombstone, once expired |
| `blabber.participant` and its three index rows | attach, detach, join, leave, absence; tombstones at expiry | superseded versions; all, once expired |
| the index's `retrieval.source` and job rows; its staged chunks and vectors | Chat message; a purge at its expiry; with an endpoint every claim, acceptance and publication | superseded versions; the staged rows of a purged source |
| headers | writing unit that puts something: a step, a post, a mark | those below the collector's floor `[CD 3.2]` |

**The acknowledged state is the term that matters.** A session that only waits writes 2 × 86 400 / 25 = 6 912
versions a day at the example's wait; 100 sessions 0.7 million a day, 1 000 sessions 6.9 million. A point read does
not feel them; every read of several participants does `[O 01 A]`:

| Versions of each of a room's 64 participants | 1 | 1 000 | 7 000 (a day idle) | 20 000 |
|---|---|---|---|---|
| The room's range, `blabber.seen` (no body) | 9 ms | 17 ms | 65 ms | 132 ms |
| The same with the whole participant in one row of 450 bytes | 9 ms | 65 ms | 306 ms | not run |
| 64 keys in one statement (a step's read), `blabber.seen` | 20 ms | 37 ms | 167 ms | 486 ms |
| The same, whole rows | 18 ms | 80 ms | 462 ms | not run |

The room's range is what an attach, a post, a roster and the room list read; the 64 keys are a step that
acknowledges a room's woken pulls. So:

- the split of 2.2 is worth a factor of 4 to 5 and is not enough by itself;
- with a pass a day (the period Q278 decided for purged bytes `[Plan 1240-1241]`) a post in a room of 64 sessions
  costs 55 ms more by the evening than after the pass, and a step for that room 150 ms more; with a pass an hour
  (about 290 versions) both stay within a few milliseconds of the collected state, which is the state parts B and
  C of the experiment ran in (300 versions a participant). **Blabber asks for an hourly pass: Q-B2.**
- Without collection at all the service slows by these amounts every day. S2-B can be built and verified without
  X1 (the suites' stores are small); **production use cannot.**

*What a pass costs.* Not measured here. The Chronicle design: a delete rewrites the parts that hold what it
removes, 4 to 5 s a GiB `[CD 8, Q-C4]`. Blabber's messages are in the same table as the versions a pass removes,
so a pass rewrites them too: half a gibibyte for a million messages of 300 bytes, a few seconds an hour. `[I]`

*Retention against collection.* `expire` puts tombstones: from that unit on no read returns the message, its
request id is free and its source is out of the index. The bytes of the body, in `control` and in the index's
staged chunks, leave with the next pass, so up to the pass's period and its horizon (10 minutes proposed
`[CD 3.2]`) after the expiry. PostgreSQL's files keep a deleted row until a vacuum too, but the module makes no
backup of Blabber for this reason ("a dump would keep messages past their retention"
`[R blabber/README.md:114-115]`): on this store a cold copy of the server's data directory taken between an expiry
and the next pass keeps the text. It is part of Q-B2.

### 4.5 The bounds

The record left to S2-B "to measure that no route's unit nears a bound" `[Plan 1279-1281]`. By the table of 2.3
`[I]`: the largest unit of a request is an archive of a room of 1 024 participants, about 1 030 rows against
1 048 448; the heaviest is a post of one body of at most 1 MiB against 256 MiB; the longest a post or a step, 0.1
to 0.3 s against 60 s. A batch of the projection at start is 256 messages (`SearchService.ProjectionBatch`):
unchanged, five statements; with every message projected again, 256 staged `INSERT`s, 4.4 s by the retrieval
adapter's figure and 5.6 to 7.7 s by Haystack's 22 to 30 ms an item
`[R haystack/server/README.md:550-552]`. That is an eighth of the bound, so the constant can stay; S2-B3 measures
a batch under load. A retention part is as large as the adapter is constructed with (2.8).

## 5. Search

**What `SearchIndex.scala` needs of the adapter** `[R BS/retrieval/SearchIndex.scala:21-43]`, and has:

| Needed | `shared/retrieval-clickhouse` |
|---|---|
| one index of the namespace `blabber`, with the profile of the configured embedding space and the projection policy, or without one | `new ClickHouseRetrieval(namespace, profile, candidatesPerLeg, preferences)` `[R shared/retrieval-clickhouse/README.md:12]` |
| account control by Blabber's key: a source's owner is its sender's account, whose preference every query, claim, acceptance and publication reads | `PreferenceRows(IndexingPreferenceLayout.Kind, IndexingPreferenceLayout.prefix(IndexingService.Blabber), …, indexing.defaultEnabled)`, as Haystack passes its own `[R haystack/server/src/main/scala/haystack/storage/clickhouse/ClickHouseStorage.scala:85-88]`; the rows are the account adapter's in the same `control` |
| the semantic leg exact (`SemanticScan.Exact`) | exact by construction: no approximate index `[R shared/retrieval-clickhouse/README.md:128-131]` |
| `put` and `purge` in the chat unit, `search` and `visible` in the reading unit | `index.on(view)`, `index.reads(view)` (`:14-15`) |
| the worker's units | `index.units(engine)` (`:16`) |
| the tables | `engine.createTables(index.tables)` in `migrate`, and again at start for a storage opened with another profile, as Haystack does `[R …/ClickHouseStorage.scala:72-76]` |

**What changes for a caller (Q254: ranking and the lexical query language are the backend's).** The lexical rule
is `words-v1`: a word is a run of letters and digits, folded; every word of the query must be in a chunk; no
stemming, no stop words, no syntax; the score is a count `[R shared/retrieval-clickhouse/README.md:116-126]`.
PostgreSQL's is English stemming and the `websearch` syntax. It is the rule of Blabber's in-memory index already
`[R BS/storage/MemorySearchIndex.scala:9-12]`, and `SearchContract` asserts which messages are found and never
their order (`:12-13`), so it runs on a ClickHouse leg as it is. Blabber's search has no cursor (a page is an
offset and a limit `[R BS/application/SearchService.scala:10-11]`), so no cursor has to name the rule. Semantic
and hybrid search answer by the exact scan on both stores.

**The projection at start.** `reproject` visits every retained Chat message at every start
`[R BS/application/SearchService.scala:144-158]`; on PostgreSQL it rewrites each, about ten statements a message
`[R blabber/README.md:715-716]`. Through the port as it stands it would be the index's `put` for each message on
this store: a point read for a message that changed nothing, so 100 000 messages 12 minutes at every start `[I]`.
Haystack's start cost a statement for each item until S2-H4, which made it "cost what changed": the index is asked
which of a page's projections it does not hold (`outstanding`: two ranges of keys for sources that are neighbours)
and only those are written (`putAll`) `[R haystack/server/README.md:477-500]`. For Blabber:

- the port's `indexSources` (2.8) gives the adapter the batch;
- the adapter calls `outstanding` and then `putAll` for what it names. A room's sources are one run of the index's
  keys, because `SearchSource` writes the room and then the sequence in digits whose base64url form orders as they
  do `[R BS/storage/ChatStore.scala:186-193]`: two ranges a batch, where Haystack's items needed up to 45 for 25
  pages `[R shared/retrieval-clickhouse/README.md:90-92]`;
- a batch that changed nothing is five statements and no block: 100 000 messages in about 400 batches, 16 s `[I]`.
  Haystack's pages grow to 1 000 items where nothing changes; Blabber's batch is the service's constant 256. Making
  it the store's to give `[P 9.6]` would cut that to 5 s and is not needed first.
- **A start that must project every message** (the first start after a migration, another `maxChunkBytes`, another
  embedding space) costs a staged `INSERT`, synced, for each: 20 to 30 ms a message by Haystack's figures
  `[R haystack/server/README.md:550-552]`, so 100 000 messages 35 to 50 minutes before the server binds `[I]`.
  The lever is one staged `INSERT` for a batch's sources, which the engine's staging does not offer (a stage is of
  one source `[E 21]`). Whether it is needed depends on the production store's size: Q-B5.

**What no existing adapter was sized for.** Haystack's index holds a source for each item, thousands. Blabber's
holds one for each Chat message. Two statements of the retrieval adapter read every source row of the namespace:

- *A query.* The scope is evaluated "over the sources' rows at the unit's head": a table of the namespace's 1 030
  sources cost 9 ms each time it was declared, 15 ms for the scope and 27 ms with the publications
  `[R shared/retrieval-clickhouse/README.md:236-241]`. At 100 000 messages that is of the order of a second for
  each query, at a million ten `[I]`. A query of Blabber names rooms, and a room's sources share a key prefix
  (above). The engine design's P16 proposed exactly this hint and named Blabber; it is open `[D 6, the row P16]`.
  **R1** adds it to the retrieval port: a query may give id prefixes that hold every source it may see; the
  ClickHouse index declares its tables under them (128 prefixes a table `[E 170]`; a search covers at most 512
  rooms `[R BS/application/SearchService.scala:162-164]`), the other two stores ignore it. Then a query costs what
  its rooms hold, which for a member of large rooms is still a scan of their source rows: to be measured at
  100 000 sources before S2-B3 is cut.
- *The worker's poll.* With an embedding endpoint the worker claims every `pollIntervalMs` (500 ms in the
  example); a claim is a writing unit whose statement reads every job and every source of the namespace, 26 ms at
  1 030 sources `[R shared/retrieval-clickhouse/README.md:204-206]`: seconds of the writer queue at 100 000
  sources, every half second `[I]`. Semantic search on this store at Blabber's size needs the claim to read a
  queue of due jobs and not the namespace (`[CD 2.1, M8]` did this for Chronicle's own jobs). Without an endpoint
  there is no worker and no poll (`embedding: null` is the example's and the module's default
  `[R BS/Main.scala:112-116]`). **Q-B4.**

## 6. Configuration and deployment

By Haystack's example throughout (`haystack/server/README.md`, "Selecting it", "From the Nix modules").

### 6.1 The configuration

```json
"storage": "clickhouse",
"clickhouse": {"url": "http://127.0.0.1:8123", "database": "blabber", "user": "blabber",
               "passwordFile": "/var/lib/blabber/credentials/clickhouse-password", "startWaitMs": 120000}
```

- The members and their rules are Haystack's `[R haystack/server/README.md:262-284]`: `url` an `http` or `https`
  authority and nothing else; `database` and `user` as `Endpoint.validate` admits them; `passwordFile` optional and
  absolute, read for every statement; `startWaitMs` optional; no other member, so that a misspelt one is refused.
- `storage` is optional and means `"postgresql"` when absent, so every configuration of today stays valid.
  Blabber's rule that every member of the example is required and no other accepted
  `[R blabber/README.md:193-195]` gets two optional members, and `database` becomes optional once ClickHouse is
  selected. A section that is present is validated whichever store is selected (the migration tool reads both).
- `database.limits.*` is the PostgreSQL pool's and means nothing on ClickHouse. The engine's bounds are its
  production values, with the readers' admission of 3.3 derived from `maxConnections`. No member for it is
  proposed; S2-B2's measurement decides whether a deployment has to set it.
- `check-config` reaches no store; a `clickhouse` section with a fault is `code=config`.

### 6.2 `Main` and a start

One binary, four commands: `serve`, `migrate`, `check-config`, and `migrate-store` (7). `Main` builds the
`BlabberStorage` of the selected store (1.2) and nothing else of it names a backend. The stages keep their names
`[R BS/Main.scala:31-38, 120-142]` and mean on ClickHouse what Haystack's table says
`[R haystack/server/README.md:333-342]`:

| Stage | On ClickHouse |
|---|---|
| `config`, `web-root` | as now |
| `database-wait` | `ClickHouseWait.await(endpoint, startWaitMs, …)` `[E 122-148]` |
| `database` | the process's one engine, with Blabber's readers' admission |
| `migrate` | `engine.createTables(index.tables)`, then one unit: the layouts of the chat kinds, of the account kinds and of the index. A store in the middle of a migration is refused (7) |
| `accounts` | the installation with the declared-id records (1.2) |
| `projection` | `reproject` (5) |
| `wiring`, `bind` | as now |
| `serve` | raced with `engine.faulted`: `blabber failure stage=serve code=store-fault`, exit 1, and the supervisor starts it again `[E 87, 106-107]` |

`StartFailure.Known` takes the engine's names from `ClickHouseStart.known` `[E 141-145]`, so a start's line reads
as PostgreSQL's does with this store's codes.

### 6.3 The native executable

The same `Main`, so one image serves either store. Blabber's server build gains the three modules
(`clickhouse-runtime`, `service-auth-clickhouse`, `retrieval-clickhouse`). Read, not built: the engine's client is
the JDK's `HttpClient`, which Manure and Rites ship in their images without metadata `[E 414-420]`; Haystack's
native executable passes its 42 transport cases on ClickHouse `[Plan 191]`; Blabber's own metadata is for the two
proxies of its listener and does not concern the store `[R blabber/README.md:683-685]`. Open there and inherited:
no bound on the executable's heap, and HTTPS to ClickHouse needs a trust store passed to the static image
`[Plan 1282-1287]`.

### 6.4 The module

Blabber is deployed by the Home Manager module alone, as a child of the stack; it has no NixOS module and no OCI
image `[R blabber/README.md:34-36]`.

- Options `storage` and `clickhouse.*` from `nix/lib/service-clickhouse-options.nix`, which was written for both
  module families and gives a service `options`, `assertions`, `readiness`, `backupWarning` and `optional = true`
  `[Plan 812-814]`; its `render` writes camelCase members, which are Blabber's (`passwordFile`, `startWaitMs`).
- `database` optional once ClickHouse is selected; the connection is a key of the managed provider,
  `config.ponygirls.serviceClickhouse.connections.blabber` (`nix/clickhouse/README.md`), or a server the host does
  not provision.
- `…-blabber-migrate` (which runs `check-config`, then `migrate` `[R blabber/README.md:106-110]`) requires and
  follows `clickhouse.readinessUnit` in place of the PostgreSQL readiness unit, as Haystack's set-up unit does
  `[R haystack/server/README.md:296-300]`. By that chain a restart of the ClickHouse unit restarts Blabber, and
  every start repeats the projection (5).
- No backup unit exists for Blabber on either store (4.4), so `backupWarning` has nothing to say; the note on
  retention's bytes belongs in the README instead.
- The provider's restricted user: its grants were found by a sandbox check that runs the engine and Haystack's
  storage as that user `[Plan 190]`. Blabber's storage sends the engine's statements, the retrieval adapter's and
  its own `SELECT`s under `readonly = 2`; the check has to run it too. Collection adds `ALTER DELETE` and `SELECT ON
  system.mutations` (Q278).

### 6.5 The checks

| Check today | What it runs | For ClickHouse |
|---|---|---|
| `blabber-jvm` | the runner on an owned PostgreSQL: 38 suites, 970 cases | unchanged. **New `blabber-clickhouse-jvm`**: the ClickHouse legs as a configuration of the server's build, a runner `blabber/scripts/test-clickhouse.sh` under `nix/tests/with-owned-clickhouse.py`, as `haystack-clickhouse-jvm` is `[R nix/tests/jvm-suites.nix:58]`. A member of `verify-blabber` and `verify-all`, with the checks of the three modules it builds on `[E 549-551]`. Its bound for a case is the leg's (6.6): about half an hour in all |
| `blabber-native` | `server/tests-native` against the static executable on an owned PostgreSQL | **new `blabber-clickhouse-native`**: the same file with a ClickHouse lane of its fixture, as `haystack-clickhouse-native` is `haystack-native.nix` with another lane `[R flake.nix:1395]` |
| `blabber-contract-native` | the wire contract's 140 real-server cases against the native executable | **new `blabber-clickhouse-contract-native`**: the same cases on an owned ClickHouse. `run-real.sh` makes its instance with `pilot-server.sh` on PostgreSQL `[R blabber/README.md:921-925]`; it needs a lane that writes the `clickhouse` section. This check is the drop-in claim's evidence: the contract's cases with their assertions as they are, on the other store. Not unchanged in everything: the lane has bounds of its own (6.6, Q-B7), and its six cases that need an embedding endpoint run only once the worker's claim is reworked (R2, Q-B4) |
| `blabber-hm-server` | the child's rendering, units and refusals; the native `check-config` accepts each rendered configuration | the renderings for either store and for both sections, a table of admitted and refused values of each member to the options and to the native `check-config` (as `haystack-module-config`), the migrate unit's relation to the readiness unit |
| `blabber-hm-eval`, and Blabber's cases in `service-accounts`, `agentic-services-hm-eval`, `hm-service-unit-graph-vm` | the options and the unit graph | the same with `storage = "clickhouse"`; the provider's unit-graph check has a key named `blabber` already `[R nix/tests/clickhouse-unit-graph-vm.nix:65]` |
| `blabber-browser` | the dashboard's Chromium cases against the contract suite's in-memory service `[R blabber/README.md:830-832]` | nothing: no store |
| `blabber-proxy` | nginx in front of a stub backend `[R blabber/README.md:131-138]` | nothing: no store |
| with the migration | | `blabber-both-stores-jvm`, `blabber-migrate-store-native`, as Haystack's two |

The VM and Chromium checks need a quiet host and are built first, one at a time `[Plan 70-78]`.

### 6.6 The suites' bounds on this store

Every unit costs more here, and the suites' bounds were set with PostgreSQL in hand. Counted, not run `[I]`: a
post at 75 to 95 ms (4.1; 75 is the least, the synced staged `INSERT` and the synced block counted), an attach at
50 to 70 ms, the worker's claim, acceptance and publication of one message at 57, 64 and 48 ms
`[R shared/retrieval-clickhouse/README.md:221-224]`.

| Case | Where it runs | Its units | On ClickHouse | The bound today |
|---|---|---|---|---|
| "unread counts stop at 1000" `[R BT/application/RoomListContract.scala:79-88]` | `ChatContract`, every leg | a join, an attach, 1 001 posts one after another, two room lists, a read mark | 75 to 95 s | 60 s for every case of every suite (`ChatSuite.RunBound`, `[R BT/support/ChatSuite.scala:13-20]`) |
| "a search covers at most 512 rooms" `[R BT/application/SearchContract.scala:104-114]` | `ChatContract`, every leg | 513 attaches that each create a room, an archive, four searches | 26 to 36 s | the same 60 s: within, by less than a factor of two at this host's load |
| "unread and unreadDirect stop counting at 1000" `[R blabber/contract-suite/src/suite/rooms.ts:80-98]` | the wire contract's real-server world | a join, 51 attaches, 1 001 posts through the routes | 80 to 100 s | 60 s a case (`--test-timeout=60000`, `[R blabber/contract-suite/tests/run-real.sh:309]`) |
| "the candidate window" `[R blabber/contract-suite/src/suite/meaning.ts:233-264]` | the same | 51 attaches, 1 007 posts, and for each message the worker's three units in the same writer queue: 3 021 more | 96 s of posts and 170 s of the worker: about 4.5 minutes | its own 120 s, stated with its cost: 22 to 42 s on PostgreSQL (`:36-43`) |
| the whole real-server run, 140 cases | the same | | the two cases above are 6 minutes | 300 s once the server is ready (`run_deadline_s`, `[R blabber/contract-suite/tests/run-real.sh:107-110]`) |

Group commit does not shorten them: the posts of a case follow one another. The Scala leg as a whole is of the
order of half an hour, by the units counted on PostgreSQL (about 43 000 units a run of its suites `[P 9.8]`), and
every case makes a database and its tables first. With the suites' bucket of 16 (B7) the first case's count reads
63 buckets, one statement.

So "every suite on a ClickHouse leg, unchanged" cannot be said of the bounds: the arrangement and the assertions
of the cases can stay as they are, three bounds cannot. That is not this design's to settle. The repository forbids
lengthening a test's timeout to obtain a pass `[R AGENTS.md:47-49]`; a change of a test's arrangement goes to the
owner first (Q255, Q256 `[Plan 1193-1195]`); and for the retrieval contracts on this store the same matter was the
owner's decision (Q265: a declared bound of 5 minutes for a case of hundreds of units, and a tmpfs only if `fsync`
is most of the time `[Plan 1208-1212]`). **Q-B7** puts it for Blabber, with the options. Recommended there: bounds
that the leg and the lane declare, each with its cost beside it, as the window case's own limit is declared
`[R blabber/contract-suite/src/suite/world.ts:184-190]`. `ChatSuite`'s bound becomes a value of the leg: 60 s on
the three legs of today, and five minutes on the ClickHouse leg, Q265's value. In the wire lane the limit of a
case, the window case's limit and the run's deadline become values of the lane: PostgreSQL's as they are,
ClickHouse's from S2-B6's measurement (by the count above of the order of 3 minutes a case, 10 for the window
case, 30 for the run). No case is added, dropped or changed.

**The endpoint in the wire lane.** `run-real.sh` always writes `retrieval.embedding`, the scripted endpoint
`[R blabber/contract-suite/tests/run-real.sh:329-339]`, and six of the 140 cases need it (the scenarios of
`meaning.ts`, which require the capability `embedding`). A server that refused an endpoint on ClickHouse could not
start in that lane. So the lane and Q-B4 are one decision. With the worker's claim reworked before the lanes (R2,
section 8) nothing is refused and all 140 cases run, the window case with the worker's units counted above.
Without it the ClickHouse lane does not offer the capability `embedding`, its six cases are not registered there,
and what the lane shows is the contract without semantic search: 134 cases, a declared exclusion that the README
and the check's name have to carry.

## 7. The migration tool

`blabber-server migrate-store CONFIG.json`, by Haystack's model
(`refs/rebase-20261201/haystack-migrate-store:haystack/server/README.md`, "Migrating a PostgreSQL store to
ClickHouse", read at `7b497eb6`; called `[HM]` below; owner decision Q269 `[Plan 1216-1218]`). Offline; PostgreSQL
is read in one transaction that only reads and is not modified; the target must hold nothing; export and import are
operations of the storage code and of the account library; a marker in the target; verification by counts, digests
and answers; the server's one binary. Nothing of this section was run.

**What is carried, rebuilt and left.**

| | |
|---|---|
| **Carried exactly** | Rooms: id, topic, retention days, the head, creator and creation time, the archive. Participants: every column, the id included (messages name it), with the **acknowledged sequence** (a session's cursor, a person's read mark), the last sight, the activity and a person's standing report; and the position of the identity sequence, so that no id of a participant that retention deleted is given again while a kept message names it `[R blabber/migrations/0001-initial.sql:81-84]`. Messages: every column, the recipients in their order, the request id, the outlooks stored for a replay, the creation time, which is the whole of a message's **retention state**. The record of declared ids with its two times. The account rows through the library's snapshot, as Haystack carries them `[HM]`: fingerprints with their tombstones, browser sessions, issued tokens (revoked ones too), imperative accounts with hashes, sealed second-factor secrets and counters, enrollments, and the indexing preferences of Blabber's key |
| **Rebuilt, not copied** | What a commit derives on this store, written by the import with the record it follows from, and checked kind by kind (the second pass of the verification): the `participant-id`, `member`, `request`, `due` and `identity` rows. (`blabber.head` and `blabber.seen` are not derived: they hold a room's carried head and a participant's four carried columns.) **The search index**: the first start projects every Chat message (5), and with an endpoint the worker embeds again; until a message is published a semantic or hybrid search counts it as `pending` |
| **Not carried** | The index's jobs, leases, vectors and publications; what lives in the process (the post limiter's windows, signals, sockets, sign-in gates); other services' preferences in the shared table |

**Export and import.**

- `PostgresBlabberStorage.export`: opens `REPEATABLE READ, READ ONLY`, checks that the ledger `blabber` and the
  account tables are at this binary's versions (`source-not-current` otherwise: run `migrate` first), reads
  everything once and counts and digests it by kind, then gives pieces of at most 256 records and 8 MiB by ranges
  of primary keys: rooms by id in byte order, participants by id, messages by room and sequence with their
  recipients. Rooms in byte order and messages by sequence are the target's key order, which is the fast path of
  the copy (3 200 records a second where a key follows the keys before it, 190 where each is looked up `[HM]`).
- `ClickHouseBlabberStorage.restore(piece)`: one unit a piece with the progress in it; it writes the primary rows
  and the derived ones, and refuses what its own checks refuse, a piece out of turn and a record a second time.
- The in-memory storage has both, so that the transfer contract runs on pairs of stores as Haystack's does `[HM]`.
- The account rows by the library's export and import, which S2-M adds (`[Plan 197]`); nothing of Blabber's.

**The marker and the refusals** are Haystack's `[HM]`: from the first unit to the last `blabber.layout` holds
`1/importing` and `blabber.import` the source (its cluster, database and first migration) and the content, so
`migrate` and `serve` refuse the store; the last unit, after the verification, writes the layout's number.
`target-not-empty`, `target-other-source`, `target-complete`, `source-not-current`, `source-inconsistent` (a
message whose room or sequence breaks the head's rule, a recipient without its message), `verification-failed`,
`source-changed`, `interrupted`; a run that failed is run again and goes on after the last piece the target holds.

**Verification.** Three passes over the target, each printed with its counts and digests by kind; a pass that
fails ends the run `verification-failed` and leaves the marker.

1. *Content.* Counts and digests by kind against the target's own export, as Haystack's `[HM]`. The position of
   the participants' counter is a record of the export and of its digest, as the rooms, participants, messages
   and declared ids are: a target whose counter is behind would give a deleted participant's id again.
2. *Derived rows.* What the import writes "with the record it follows from" is read by no answer of `ChatReads`,
   and each kind decides something by itself: `expire` reads `blabber.due` alone (2.2), so a message whose row is
   missing never expires and one under another time expires at another; a wrong `member` row changes what an
   account may read; a missing `identity` row lets a later sign-up or declared id take a name that owns chat
   data; a wrong `participant-id` row sends a write by id to another participant. So this pass reads the target's
   primary rows (the rooms with their heads, the participants with their acknowledged state, the messages) and
   computes from them every row of each derived kind: `blabber.due` (one for each message, under its creation
   time, with its sender and request id), `blabber.request` (one for each message that has a request id),
   `blabber.participant-id`, `blabber.member` (the count for each owner and room), `blabber.identity` (every
   creator, archiver, owner, actor and recipient's owner). It then reads each derived kind whole, by ranges, and
   compares key by key and column by column in both directions: a row that is missing, a row without its primary
   row, a row under another time or with another count. With it the invariants of the carried rows: no message
   above its room's head, no participant's id at or above the counter, each participant's acknowledged sequence
   at most its room's head. (A room's head and the counter are carried values and not derived ones: the first
   pass compares them with the source and the third reads the head through `room`; this pass holds them against
   the rows around them.) A count and a digest for each derived kind are printed.
3. *Answers* through `ChatReads` on both stores: for every room the room, its participants, its history read to
   the end as a reader of everything, in pages (Haystack's verification read two ranges an item and was the
   longest step of its run `[HM]`; a page of messages is one range); `postByRequest` for every stored request id;
   **`memberRooms` and `readableRooms` for every account that owns a participant**, active or left, agent session
   or person, since a reader of everything passes the `member` rows by; the room list of every account that has a
   person, for the unread counts; whether each account that chat data names is retained (1.2, piece 2); the
   account port's answers by the library's contract.

Then the source once more, outside the snapshot (`source-changed`).

The rule that derives a row is one function for the import, for a serving store's units and for the second pass,
so that pass shows that nothing was left out or misplaced, not that the rule is right. That is the transfer
contract's, on pairs of stores `[HM]`: after a migration a retention pass at the same cutoffs deletes the same
messages and participants on both stores and leaves the same histories; an account with only agent sessions reads
the same rooms and gets the same live hints' rooms; a sign-up under each name the chat data holds is refused on
both; an acknowledgement by id reaches the same participant; a post sent again under a stored request id is
replayed; a participant attached after the migration gets an id no kept message names.

**What clients observe across the cut-over.**

| | |
|---|---|
| A returning session's cursor (`AttachResult.cursor`) | the stored acknowledged sequence, carried: the same. A session's own journal cursor is not the server's `[P 9.3]` |
| Sequences, heads, a post sent again under its request id | the same: the sequence is in the key, the request row is rebuilt, the replay answers the stored outlooks |
| Unread counts and read marks | the same: marks are carried, counts are computed from the messages |
| Sessions and tokens | valid; second-factor secrets open with the same key file `[HM]` |
| Presence | agents are `Away` until their next pull if the cut-over lasted longer than the presence window, as after any stop of that length; a person's report that stood at a crash ages out with the window |
| Retention | goes on by the same creation times; what PostgreSQL had expired is not in the snapshot |
| Search | lexical answers from the first start, by another rule (5): a query finds whole words, without stemming and without the `websearch` syntax; semantic answers return as the worker embeds again |
| Limits | the post limiter's windows start empty, as at any start |
| Latency | every request costs more (4.1): a pull's answer waits for its step, a credential in the account rows costs 24 ms a check |
| The start after the run | projects every message before it binds: 35 to 50 minutes for 100 000 messages as things are (5) |

**Going back is not a switch.** The command changes nothing on PostgreSQL, so `storage` can be set back, and for
Haystack that is the way back `[HM]`. For Blabber it is safe only while the ClickHouse store has taken no write.
After that, what was written there is not on PostgreSQL, and more than messages is lost:

- A session keeps its own cursor `[P 9.3]`. After the return it lies above PostgreSQL's head of the room, and the
  messages stored from then on take sequence numbers the session has already passed, with other content. A pull
  delivers only what lies above `after`, so the session never receives them, and nothing tells it or the sender.
- A participant attached on ClickHouse is unknown: its pulls are refused until it attaches again. A post sent
  again under a request id that ClickHouse stored is stored a second time.

A return after a write therefore needs, before PostgreSQL serves again, every room's `last_seq` raised to the
head the room reached on ClickHouse, and the participants' sequence likewise: gaps in the sequences, as retention
leaves them, and the messages in between lost. The tool has no such step and this design does not specify one;
the README has to say that the switch alone is a way back only before the first write.

## 8. A slice plan

Sizes as in the Chronicle design `[CD 7]`: S up to two days, M about a week, L more; estimates without a spike.
Every slice ends with `scripts/verify` of what it touches and a review. "Legs" are the stores a contract suite runs
on.

| # | Slice | Builds | Verified by | Size | After |
|---|---|---|---|---|---|
| **B2** | Step 1 completed for Blabber (1.2) | `BlabberStorage` with its PostgreSQL and in-memory sides; `Standing` over `AccountReads`; `DeclaredIdRecords`; the retained identities as the backend's; `SearchIndex` and `Migrations` behind `migrate` and `index`; in `shared/service-auth` an in-memory `checked` and a PostgreSQL accessor for a connection's reads | `StandingContract`, `DeclaredIdsContract`, `ChatIdentitiesContract` on memory and PostgreSQL; the account, route and live suites on their three legs over the product's rule; PostgreSQL's statement trace unchanged; `scripts/verify all` (it edits `shared/`) | M | S2-AP2 (merged) |
| **R1** | The shared retrieval port for a chat's sources | `purgeAll`; a query's id prefixes (P16), used by the ClickHouse index and ignored by the others; a measurement of a lexical query at 100 000 sources | the retrieval contracts on three stores; `scripts/verify all` | M | nothing; beside B2 |
| **R2** | The embedding worker's claim at a chat's size (5) | in `shared/retrieval-clickhouse`, no port changed: the due jobs as rows of their own, keyed by when a job is due `[CD 2.1, M8]`, so that a claim reads the head of that queue and not every job and source of the namespace; a measurement of a poll and of the worker's three units at 100 000 sources | the retrieval contracts on three stores and the index's ClickHouse-only suites; `scripts/verify all` | M to L | nothing; beside B2 and R1 |
| **S2-PB3** | Blabber's ports for the adapter (2.6, 2.8) | `PullRule.Since`, with `written` giving `seen` the reach in every form; the wording of the one-step sentence, of `written` and of `judge`; the test store's second mode; `indexSources` and its use in `reproject`; the failure contract's arrangement; the row checks as one object; the identities' sentence if Q-B3 says so | `BatchingPullSuite` in the test store's two modes with the held cases and the mutations of 2.6 (a), the cursor beyond the head among them; a case that counts the units of a start; the trace unchanged; `scripts/verify blabber` | S to M | B2 |
| **S2-B1** | The storage, correct and not yet fast | `blabber.storage.clickhouse`: the kinds of 2.2, every primitive of `ChatReads` and `ChatTransaction`, the composition with the account and retrieval adapters (standing, declared ids, identities), `migrate`; **`pull` as one writing unit** (`PullRule.asUnit`), which the port allows; the three-store fixture with its bucket of 16 (B7) and the check `blabber-clickhouse-jvm` | every contract suite of 1.3 on a ClickHouse leg, its cases and assertions as they are, **under the bound the leg declares** (6.6: one case is 75 to 95 s where the suites' bound is 60 s); a ClickHouse-only suite for what stands for PostgreSQL's waits (two engines on one database, a unit held after its opening read, an unknown outcome, the server killed) and for the production bucket | L | S2-PB3; Q-B7 answered |
| **S2-B2** | The pull as the port lets a store run it (2.3) | the reading unit, the queue, the steps with a scope for each pull, the mark of 2.6, the gate; the readers' and the writers' admission (3.3); the measurements of 4.2 and 4.3 through the adapter, beside posts and reports | `ChatPullContract`, the failure contracts and the batching-only suites on the adapter with its steps held, with the held cases of 2.6 (a) that S2-PB3 first ran on the test store; the mutations of 2.6 (a) and those of S2-PB2's follow-up that apply `[P 9.9]` | M to L | S2-B1 |
| **S2-B3** | Search at a chat's size (5) | `indexSources` over `outstanding` and `putAll`; the scope hint in `SearchService`'s queries; a retention part over `purgeAll`; a ClickHouse suite for semantic and hybrid search with a scripted endpoint; the measurements: a batch of the projection against the unit's bound, a start with nothing changed and with everything, a query at 100 000 messages | `SearchContract` on three legs; the new suite; the measurements in the README | M | S2-B1, R1; beside S2-B2 |
| **S2-B4** | The reads in few statements, the report, and the bounds | the room list and `members` as statements of the adapter (2.4); a person's report as an operation of the port, if S2-B2's measurement confirms 4.3 (2.8, item 7), PostgreSQL's trace unchanged; the measurement that no route's unit nears a bound (4.5) | `ChatContract` (room list), `LiveContract`, `AccountsContract` on the ClickHouse leg; a suite that counts statements a read; a contract of the report on every leg | M | S2-B2 |
| **S2-B5** | Selection (6.1, 6.2) | `storage` and `clickhouse` in `Config`; `Main` on either store, the start's stages and codes, `engine.faulted`; `check-config`, `migrate`; the README | `ConfigSuite`'s cases for the selector; a suite that starts `Main` on an owned ClickHouse, as Haystack's `ClickHouseMainTest`; PostgreSQL's start lines unchanged | M | S2-B1; beside S2-B2 to S2-B4 |
| **S2-B6** | The native lanes and the module (6.3 to 6.6) | `blabber-clickhouse-native`, `blabber-clickhouse-contract-native` with the lane's own bounds; the Home Manager options and their checks; the provider's sandbox check with Blabber's storage | those checks; the wire lane's 140 cases with R2, or 134 as a declared exclusion without it (6.6); `scripts/verify all` | M | S2-B5, S2-B2; Q-B7 answered; R2, unless Q-B4 is answered (b) |
| **S2-BM** | The migration tool (7) | export, restore, the marker, `migrate-store`, the transfer contract on pairs of stores, `blabber-both-stores-jvm`, `blabber-migrate-store-native` | those; mutations as S2-M's | L | S2-B5; S2-M merged (the account library's export and import) |

**Engine slices that are coming, and what waits for them.**

| | Blabber needs it | Without it |
|---|---|---|
| X1, collection (Q278) | before production use, with a pass an hour (4.4, Q-B2) | every slice above can be built and verified; the service slows every day it runs |
| X3, group commit (Q277) | no | posts, marks and steps each take the queue in turn (4.3); the adapter's steps are what Q271 asked for and stay as they are |
| One staged `INSERT` for several sources | only if the production store is large (Q-B5) | a start that projects everything is 20 to 30 ms a message (5) |
| R2, the claim over a queue of due jobs (above) | for an embedding endpoint at a chat's size, and for the six cases of the wire lane that need one (Q-B4) | lexical search only, and the lane without those cases |

**In parallel.** B2, R1 and R2. After S2-B1: S2-B2, S2-B3 and S2-B5 touch different files (the pull, the search and
`Main`); S2-B4 after S2-B2; S2-B6 and S2-BM after S2-B5.

**What each landing leaves deployable.**

- B2, R1, R2, S2-PB3, S2-B1 to S2-B4: PostgreSQL, as now. No configuration key exists and no statement of
  PostgreSQL has changed (each slice shows it by a trace). R1 and R2 change Haystack's store on ClickHouse, where
  it is selected, for the better.
- S2-B5: the store can be selected in a configuration file. A new installation can run on ClickHouse by hand; not
  for production (no collection; search as 5 says).
- S2-B6: a new installation through the module, with the wire contract's cases passed on the native executable
  under the lane's own bounds: all 140 with R2, 134 without semantic search otherwise (Q-B4, Q-B7).
- S2-BM: an existing installation can cut over.
- Production use: X1 with the period Q-B2 decides, and the items of "Before production use of ClickHouse"
  `[Plan 1172-1184]`.

## 9. Questions only the owner can answer

| # | Question | Options and what each costs | Recommendation |
|---|---|---|---|
| Q-B1 | Must a second serving process of Blabber on one database be supported (3.2)? Q279 answered for Chronicle alone | (a) One `serve` for a database; `migrate` and `check-config` beside it; said in the README and kept by the module, which runs one. Nothing to build. (b) A stand-by that serves only once the first is gone: a lease row that a serving process holds and a second refuses to start beside; a small slice. (c) Two that serve: the engine's validation of read sets in place of refusal `[D 5.4]` (an engine slice), a poll of the log in each process for the rooms the other changed (a wake delayed by the poll's interval), and the post limits kept in the store or accepted as per process | (a). It is the product's own rule today ("one replica") |
| Q-B2 | How often is Blabber's store collected (4.4)? Q278 decided a daily pass for purged bytes | (a) Daily: by the evening a post in a room of 64 waiting sessions costs 55 ms more and a step for it 150 ms more; the text of an expired message stays in the table's files for up to a day. (b) Hourly: both stay within a few milliseconds; an expired text stays up to an hour and ten minutes; a pass rewrites the parts of `control`, seconds an hour at a million messages (not measured). (c) Hourly, and a pass at the end of each retention pass | (b); the period an option of the engine's collector, which X1 builds |
| Q-B3 | May a store retain an identity longer than its chat data (1.2, pieces 1 and 2)? | (a) Yes: a row for an account is written once, by the unit that first names it, and stays; the port's sentence says "at least while". Two things then differ from PostgreSQL once every message and participant of a name has expired and no fingerprint row retains it anyway. A sign-up under the name is refused. And **a start or a reload that declares the name as an id new to the record is refused**, where PostgreSQL installs it; the only remedy is `auth.reinstatedIds`, which states that the same principal returns, and until the configuration is repaired a refused reload makes every account decision fail closed `[R BS/Main.scala:76-79]`. (b) No, exactly as PostgreSQL: a count for each account and room, raised by every post that names it and lowered by retention: a row version more for each account a post names, a read more for each retention part, and one more derived kind for the migration to verify | (a): design 4.3's purpose is that an id names one principal for the life of the instance; the operator's cost is the one line the refusal names |
| Q-B4 | When is the embedding worker's claim reworked (R2)? Semantic search on this store needs it at a chat's size (5), and the wire contract's ClickHouse lane needs it for six of its 140 cases (6.6) | (a) Before the native lanes (S2-B6): M to L in `shared/retrieval-clickhouse`, for Haystack too; the lane then runs every case, and no configuration is refused. (b) Later: `check-config` refuses `retrieval.embedding` with `storage = "clickhouse"`; the ClickHouse lane does not offer the capability `embedding`, so the six cases of `meaning.ts` are not registered there: a declared exclusion, and the drop-in claim is made without semantic search until R2. (c) Neither: every case runs and nothing is refused; an installation with an endpoint has a claim that reads the namespace every half second, seconds of the writer queue at 100 000 messages | (a): "drop-in" (Q252) includes semantic search, and R2 needs nothing of Blabber's slices |
| Q-B5 | May the production store be counted (read only)? Rooms, participants active and left, messages, the largest room, whether `retrieval.embedding` is set, whether more than one process serves | It decides whether one staged `INSERT` for several sources and the scope hint are needed before the cut-over, and how long the cut-over lasts (35 to 50 minutes for each 100 000 messages as things are). Q281 allowed the same for Chronicle `[Plan 1248-1250]` | yes |
| Q-B6 | The accounts' reload on this store: each is a unit in the writer queue, every `authReloadMs` (4.3) | (a) As it is: 3 % of the queue at the example's 1 s. (b) The module's default higher on ClickHouse. (c) The shared service skips an installation when the configuration it read is the one installed: a change of `shared/service-auth` for four services | (a); measure in S2-B5 |
| Q-B7 | The suites' bounds on a ClickHouse leg (6.6). One Scala case is 75 to 95 s under the suites' 60 s; two cases of the wire lane are 1.5 and 4.5 minutes under 60 and 120 s; the wire run is more than its 300 s. The repository forbids lengthening a timeout to obtain a pass, and Q265 decided the same matter for the retrieval contracts | (a) Bounds declared by the leg and by the lane, each with its cost stated; the cases, their assertions and the bounds of the PostgreSQL, in-memory and batching legs unchanged. Cost: a check of about half an hour and a lane of about a quarter; a case that hangs is reported after minutes. (b) (a), with the owned test server's data on a tmpfs: `fsync` was about a third of a writing unit in Q265's measurement, so the 1 001 posts are still about a minute; shorter checks, on another file system than production's. (c) The named cases are not run on ClickHouse: no bound changes; the cap of 1 000 and the candidate window of 1 000 are not shown on this store, which is a filter of cases and narrows "drop-in". (d) The cases rearranged for every leg (the Scala case stores its 1 001 messages in one unit through the port): it changes a case of the PostgreSQL legs, and the wire lane has no such means | (a), as Q265 |

Left open by S2-PB and not asked again: whether the wire contract gets a code for a failure that is not to be
repeated `[P 9.6]`. By 4.5 no request reaches a bound by what it changes.

## 10. Not verified

- **No adapter exists.** The statements of 2.3 and 2.4 are counted from `ChatService`, `SearchService` and the two
  shared adapters' READMEs. The figures of section 4 are of statements shaped as the engine's and sent by a script
  over one connection (section 11): not through the engine, the JVM, the account adapter or the retrieval adapter.
  The three statements of a standing inside a chat unit are the account adapter's token check without its opening
  read, assumed.
- **One merged part, warm, generated rows.** A table of several parts, a cold cache and real bodies were not
  measured. That a range with a limit stops early was seen on one part only (2.7). The bytes of a version on disk
  were not measured kind by kind.
- **Concurrency.** How many reading units at once the server answers without slowing; steps beside posts; a
  wake of a whole room; what group commit gains for Blabber.
- **Designed and not run:** the room list's statements and `members` (2.4), a pull's count over buckets (2.3); a
  retention part over `purgeAll`; the projection at start over `outstanding` and `putAll` at Blabber's size; every
  search statement at 100 000 sources (5), whose figures are extrapolated from 1 030.
- **Collection.** X1 does not exist; what a pass costs on Blabber's table and whether an hourly pass disturbs
  serving are inferred from the Chronicle design.
- **The sufficiency argument of 2.6 (a)** is from reading the callers of `lockParticipants`; it has no case yet.
  That the reach is what must be written was found by this design's review, not by a case: the held case 2 of
  2.6 (a) is the one that would have shown it.
- **The suites' bounds (6.6)** are counted from the cases' loops and this design's unit costs. No suite ran on
  ClickHouse; the other 138 cases of the wire run and the Scala leg's total were not counted case by case.
- **The shares of 4.3** (a tab's reports, the readers' places for the live sockets) are arithmetic over the
  statements read in `LiveHub` and the unit costs of 4.1.
- **PostgreSQL unchanged** by B2 and S2-PB3 is each slice's to show by a trace.
- **The production store**: its size, its configuration, how many processes serve it (Q-B5).
- **Deployment**: Blabber's native image with the ClickHouse path, the module's renderings, the provider's grants
  for Blabber's statements. The migration: its rates are Haystack's and nothing was run.
- As for the engine: power loss, a replicated cluster `[Plan 232]`.
- **The citations** were checked by `20261202-0055-blabber-clickhouse-design/check_citations.py`: each `[R
  path:line]` names a file that exists and lines it has. That the lines say what is claimed was checked by reading,
  once, when each was written.

## 11. The experiment

`20261202-0055-blabber-clickhouse-design/01_reads_and_ack_batches.py`; raw output
`results/01_reads_and_ack_batches.txt`. Run once, 2026-12-02 01:08 UTC, inside `nix develop .#chronicle`
under `nix/tests/with-owned-clickhouse.py` (the nixpkgs server 26.10.4.207, a process on this host). The host: 128
cores, shared, a landing run in progress; the 1-minute load was 63 at the start, 50 to 60 during the parts, and is
printed with each part. The script's own time was under a minute.

**Reused, not measured again:** the helpers and the engine's statements and settings as the Chronicle design's
`lab.py` copied them (imported from its directory); the per-statement costs and the two units of the engine
design's 5.9; the group commit figures, the collection rule and the cost of a pass of the Chronicle design; the
account adapter's token check; the retrieval adapter's `put`, its staged `INSERT`, its query and its claim;
Haystack's projection at start and its migration's rates.

**What it does.** Fills a `control` table by `INSERT … SELECT FROM numbers`: 200 rooms of 64 participants with 300
versions of each acknowledged state; four rooms whose participants have 1, 1 000, 7 000 and 20 000 versions,
three of them also as whole rows of 450 bytes; 300 000 messages of 300 bytes, 100 000 of them in one room, once
with plain keys and once with a bucket in the key. 6.6 million rows, merged into one part (302 MiB). The query
condition cache is off for every statement, as in the Chronicle design's corrected runs `[CD 1]`.

| Part | Shows | Result |
|---|---|---|
| A | a point read, the room's range and 64 keys in one statement against the number of versions, for rows with and without a body | 4.4 |
| B | a pull's reading unit: 30 units in 30 rooms | 38.7 ms at the median: the opening read 4.3, three rows in one statement 18.0, a range of ten messages 11.7 |
| C | the unit that writes N acknowledgements, with real blocks under their slots' tokens and the read-back, 12 units a shape | 4.2 |
| D | a room of 100 000 messages: ranges with a limit forwards and backwards (1 633 to 9 889 rows read, 10 to 21 ms); a point read (10 ms); a statement over a declared table of the room (105 633 rows read, 252 ms) and of its two newest buckets (11 585 rows, 27 ms) | 2.2, 2.4 |

What it is not: it holds no statement of the account or retrieval adapter, runs nothing at once, and its blocks are
written by a script that keeps the engine's settings and not its protocol's every step.

## 12. Amendments proposed to other documents

None of them is edited by this slice.

- **The plan** (`docs/drafts/20261130-1135-storage-ports-plan.md`): the row B2 names three pieces and there are
  five, behind one composition (1.2); the row S2-B becomes S2-PB3, S2-B1 to S2-B6 and S2-BM, with R1 and R2
  beside them (8); the open point "For S2-B, from the review of S2-PB2's follow-up" is answered by 2.6; "the
  start-up projection's batch of 256 messages against the 60 s bound" by 4.5; "Before production use of
  ClickHouse" gets Blabber's conditions: an hourly collection, and admissions of its own for readers and writers;
  the owner's decisions get Q-B1 to Q-B7 once answered, Q-B7 beside Q265.
- **`shared/clickhouse-runtime/README.md`**: line 193 says that a range costs a read of every version under its
  prefix whatever its limit; that is so inside `getAll` and was not what the canned range statement did here
  (2.7). "Open points" can name Blabber's uses of the scope and of the several reads, and say that the readers'
  admission of `EngineConfig.production` is a service's to change.
- **The engine's design**, 6.5: "N reads at snapshots beside each other" holds up to the readers' admission; the
  row P16 is no longer optional for a service with one source for each message (5).
- **The record of ports**, 9.8 and 9.9: `Since`; that `written` gives `seen` the reach decided in the answer's
  state; the precondition of `written`; "each time a store decides the pull again" (2.6).
- **`shared/retrieval-clickhouse/README.md`**: its two statements that read the namespace are what bounds a
  namespace of one source for each message (5).
- **`blabber/README.md`**: "one replica" is said under "Behaviour of the server"; with Q-B1 answered it belongs
  under "Deployment" as a rule, with what may run beside `serve`.

## 13. Amendments from the second review (binding on the slices named)

Added by the integrator on 2026-12-02 after the review that approved this design (round 2, eight advisories). The
sections above are as the review read them; where one of them and this section differ, this section holds. A slice
named here is briefed with its item.

1. **A cold copy of a shared state root holds Blabber's messages (6.4, 4.4, Q-B2). Binds S2-B6.** On ClickHouse
   the modules make no backup and tell the operator to make a cold copy of the managed server's whole state root
   (`nix/clickhouse/README.md`, "Backup"; the Home Manager module gives that warning for Haystack). 6.4 places
   Blabber's database on the same server, as the key `blabber`. An operator who backs up Haystack as told then
   holds every Blabber message of that moment and keeps it past its retention; that is the reason the PostgreSQL
   module makes no dump of Blabber. 6.4's conclusion that `backupWarning` has nothing to say for Blabber is
   withdrawn. **Q-B8**, the owner's, before S2-B6: (a) a ClickHouse server (state root) of Blabber's own; (b) a
   documented cold copy that leaves Blabber's database out, if the provider can offer one; (c) accept it and warn.
   Whatever the answer, the module warns when Blabber selects a managed server that other keys share, and the
   README note that 6.4 proposes says so.
2. **A room's participants are read in pages (2.1 B3 to B5 and B9, 2.3, 2.4 `roster`). Binds S2-B1.** Only active
   participants are bounded (`participantsPerRoom`); every agent session is a participant of its own, and one that
   left stays until retention's cutoff. A range of the engine carries a limit, and a `getAll` whose rows measure
   more than a sixth of the answer bound is refused: of the order of 4 000 to 7 000 participants at two rows each.
   Without this item the adapter's limit would cut the set silently (wrong uniqueness of a handle, wrong recipients
   and outlooks, wrong sweeps), or every attach, post, detach, archive, retention part and roster of such a room
   would fail where PostgreSQL answers. So B9 extends to the participants' ranges: they are read to the end in
   pages bounded by weight; the statement counts of 2.3 are counts a page; the page is a constructor value that the
   fixture sets small, as the bucket and retention's part are; the ClickHouse-only suite gets a case that crosses a
   page; and the README gives a post's and an attach's cost as a function of the participants active and left.
3. **That the cut-over is one-way is the owner's decision (7, 9). Binds S2-BM.** Section 7 establishes that after
   the first write on ClickHouse there is no safe switch back (the sessions' own cursors lie above PostgreSQL's
   heads, sequence numbers would be reused with other content, request ids stored twice) and then decides that the
   tool has no reverse step. Q269 decided Haystack's model, in which setting `storage` back is the way back.
   **Q-B9**, before S2-BM: (a) one-way, as written; (b) `migrate-store` in the reverse direction: an export on the
   ClickHouse storage (pass 1 of the verification already compares against the target's own export), a `restore`
   on PostgreSQL, and the transfer contract on the reverse pair; (c) a documented manual procedure that raises
   `last_seq` and the identity sequence.
4. **Rates, and what raises the post ceiling (4.3, 8, Q-B5). Binds S2-B2's measurements and the count of Q-B5.**
   Whether Blabber fits depends on rates: posts (about ten a second) and reports (0.55 % of the queue a tab) bound
   a deployment. Q-B5's count therefore adds the peak posts a minute, the sessions that wait, the live sockets
   open, and `pullMaxWaitMs`, `presenceWindowMs` and `authReloadMs` as deployed. The row "X3, group commit: no" of
   section 8 is corrected: what group commit gains for Blabber was not measured, and no planned slice raises the
   post ceiling. What would, if production is near it: declared reads under X3, or the index's staged `INSERT`
   made before the unit.
5. **A pull that is decided again in a step (2.3 step 3, 2.5, 2.6 (a), 4.2). Binds S2-B2.** (i) "No pull adds more
   than two statements to a step" leaves out the judgement: `PullRule.pull` asks `judge` whatever the pull finds,
   and for a credential in the account rows that is the standing's three statements. After an archive or an
   absence sweep of a room with W waiting pulls of issued tokens the next step holds the writer queue for about
   3·W statements (several seconds at W = 256). S2-B2 either counts them in the README's figures or reads the
   standings of a step's pulls together, by its measurement. (ii) 2.5's sentence that a unit is refused
   `conflict-with-writer` only while a second process writes is corrected: a step fails a pull that way in one
   process when the pull would be decided again with more than a page above its cursor (a page is ten rows with
   `limits.bodyBytes` at 1 MiB, B9); the README lists it among what is observable on this store. (iii) "2.3,
   step 5" in 2.6 (a) is step 3; the gate by which the adapter's steps are held for the held cases is a
   constructor hook, and S2-B2 states what it holds before it builds it.
6. **Retention's range reads past its own tombstones (2.2 "Why `blabber.due`", 2.3, 2.8 item 6, 4.4). Binds
   S2-B1 and S2-B3.** "A range over this kind from its beginning reads only what it returns" holds only while the
   prefix has no tombstones: each part deletes its due rows, and the next part's range reads past every tombstone
   at the start of the room's prefix until a collection pass removes them. With a backlog of N messages and a part
   of 8 the rows read grow as about N²/8 (of the order of 10⁹ for 100 000 messages). So the adapter remembers, for
   each room within a process, the last due key it deleted and starts its range beyond it, and falls back to the
   beginning after a start; or S2-B1 states the cost and chooses the part's size by it. S2-B3's measurements get a
   backlog (a burst that reaches its retention together; the first pass after downtime).
7. **The migration's verification compares the typed columns (7, pass 2). Binds S2-BM.** Pass 2 recomputes the
   derived kinds; it also compares each primary row's typed columns (`blabber.message`: s1, s2, n1, n2, t1, a1,
   a2; `blabber.participant`: n1, s1, s2) with what its body gives, by the same function a serving unit's put
   uses. The adapter's own statements answer from those columns (unread counts, `omitted`, `lastVisibleAt`, the
   online counts, `chatMessagesOf`), and passes 1 and 3 would not see a wrong one in a room whose member accounts
   have no person.
8. **R2 has a step for stores that exist (8). Binds R2.** R2 keeps the due jobs as rows of a new kind. A store
   that already holds `retrieval.job` rows (Haystack on ClickHouse where it is selected; a Blabber store created
   between S2-B5 and R2) has none of them, so jobs queued before the upgrade would never be claimed and their
   sources would stay `pending`. `migrate` builds the due rows from the job rows under a new layout number, with a
   case that upgrades a store holding queued jobs. "No port changed" stands; "changes Haystack's store only for
   the better" holds with this step.

**The questions, as they are put to the owner.** Q-B1, Q-B3, Q-B4, Q-B5 and Q-B7 at once (B2, S2-PB3, S2-B1 and
the order of R2 wait for them). Q-B2 with X1's measured cost of a pass; Q-B6 only if S2-B5's measurement calls for
a change (its recommendation is to change nothing); Q-B8 before S2-B6; Q-B9 before S2-BM. The plan's "Owner
decisions" records the numbers they get there and the answers.

## 14. What slice R1 measured (added by the integrator, 2026-12-02; binding on S2-B3, S2-B5 and retention)

R1 (the shared retrieval port's `purgeAll` and a query's id prefixes, `RetrievalQuery.under`) is merged on the
integration branch at `abc33ce2`. Its figures replace this document's estimates in sections 2.8 (item 6) and 5;
they are of the adapter through the engine at 100 000 sources in 1 024 rooms, lexical, on an index without a
profile, at a host load of 22 to 64 (`shared/retrieval-clickhouse/README.md`, "An index with a source for each
message of a chat").

- **Retention.** `purgeAll` of 256 neighbouring sources is 7 statements and a median of 92 ms of the writers' queue;
  256 `purge`s are 1 027 statements and 9.6 s. So a retention part may be 256 messages through `purgeAll`. With a
  profile (jobs, publications, accepted rows) the statements are the same and the time was not measured: S2-B3
  measures it before it fixes the part's size.
- **The scope hint.** A member of 3 rooms: 161 ms without the hint, 76 ms with it. Of 128 rooms: 262 and 215 ms. Of
  256 rooms: 781 and 779 ms. Of 512 rooms (half of the namespace): 2 008 and 2 115 ms. The hint halves a query of a
  member of few rooms and buys nothing from about 256 rooms spread over the namespace on. **A member of 512 rooms
  waits about two seconds for a search either way**: the cost grows with the scope, which the hint does not touch.
  S2-B5 states that figure in the README and decides with it whether the search's deadline and the 512-room bound
  stand on this store; a change of either is the owner's.
- **The namespace without a hint** costs 0.16 s at this size, not "of the order of a second" (section 5).
- **A source id's length.** The retrieval port does not bound a source's id; Blabber's ids are 69 bytes at the most.
  Whether the port gets a bound is with the owner (the plan's "Owner decisions").
- The hint is a hint and never a filter (R1's contract): Blabber's authorization of a hit stays where it is.

## 15. What slices R2 and R2-2 built and measured (added by the integrator, 2026-12-02; binding on S2-B2, S2-B3 and the worker's wiring)

R2 (Q295, option 1) is merged on the integration branch at `827f49b9`, its follow-up R2-2 at `61676900`; the figures
are those of `shared/retrieval-clickhouse/README.md` ("The worker's units, and what a poll reads"; "A queue that
holds jobs which cannot be claimed"), from an owned server at loads of 51 to 80. Where section 5's item "The
worker's poll", section 8's row R2 and its table of engine slices, or amendment 8 of section 13 say otherwise,
this section holds.

- **The worker's poll, as it is now (section 5).** Until R2 a claim's statement read every job and every source of
  the namespace: measured, 319 ms at 100 000 sources whose jobs were finished (not "seconds", which was inferred
  from 26 ms at 1 030), 64 % of the writers' queue at a poll each half second. Since R2 a claim reads a queue of
  the jobs that can be claimed, `retrieval.due`: one row for each unfinished job of an eligible head, written in
  the unit that writes the job's row. **Its key is the head of the unit that put the row, not the time from which
  the job is due**, and the claim's statement takes the first source by id among the due rows, which is the
  port's order; a queue ordered by due time would not keep that order and would read the same history. An index's
  object reads the queue from the oldest row that is left. A poll is then 36 ms at 100 000 sources (7 % of the
  writers' queue) **while no unfinished job precedes the history it reads**.
- **A job that stays unfinished and cannot be claimed keeps that bound at its row.** Such a job is one whose owner
  refuses (with `indexing.defaultEnabled = false` that is every parked message), one whose source expired and was
  not purged, one that fails on every attempt or whose claim fails every time, and a head without owners. With
  one such job queued before 100 000 others were finished a poll is 213 ms (43 % of the writers' queue) with an
  expired source and 224 ms (45 %) with a refusing owner; with 10 000 such jobs spread through that history
  243 ms (49 %); at least 3.2 rows are read for each job finished since, until the engine collects. **After a
  collection a poll costs what the unfinished jobs are: 51 ms at 10 000 and 173 ms at 100 000 of them (10 % and
  35 % of the writers' queue).** A poll is still a unit in the writers' queue: `claim` is a call inside a unit of
  `RetrievalStore.unit`, which runs its work once.
- **What this binds.** S2-B2 measures the poll beside posts with Blabber's own shape of index (account-controlled;
  the senders as owners; messages that expire) and states the figure with the number of parked and of expired
  messages it was taken at. Retention's purge of expired messages (section 14) is also what frees the queue's
  bound: S2-B3 states how long an expired message's job can stay queued. Before production use with an embedding
  endpoint: the engine's collection running (X1), and the two slices below decided on S2-B2's figures.
- **R2 in the slice plan (section 8), as built.** In `shared/retrieval-clickhouse`, no port changed: the jobs that
  can be claimed as rows of their own (`retrieval.due`), keyed by the head of the unit that put the row and
  claimed by id; the adapter's layout number (2) with `migrate` for a namespace of layout 1 (amendment 8 of
  section 13); the measurements above.
- **Amendment 8 of section 13, its last sentence.** "No port changed" stands; "changes Haystack's store only for
  the better" holds with this step under one rule: every process of the earlier binary is stopped before the new
  binary's first `migrate`, and none is started afterwards (the managed units do that; by hand it is the
  operator's rule). An earlier process that keeps writing leaves jobs without a row of the queue, which no claim
  finds and no call reports (they stay `pending`), and rows of the queue that no job names, on which every claim
  fails; nothing in the adapter repairs such a store.
- **Two slices that follow from the figures, neither started** (the plan's candidates R4 and X9). *R4, a poll that
  only reads*: `RetrievalStore.claim(leaseSeconds, now)`, the worker's poll as a call of the store and no longer a
  call inside `unit`: "Claims as `RetrievalUnit.claim` does, in a unit of work of its own. A store may first look
  for a due job in a unit that only reads, and open a unit that writes only when it found one; the claim is then
  decided again in that unit, at its own state. A job that becomes due between the two is claimed by the next
  call." The in-memory index and PostgreSQL implement it as that unit (PostgreSQL's statements as today);
  ClickHouse reads the queue at a snapshot and enters the writers' queue only for a job that is due. It takes a
  poll that finds nothing due out of the writers' queue altogether, whatever the queue holds (today 36 to 243 ms
  of it each `pollIntervalMs` at 100 000 sources). *X9, a fence for layout steps*: a store epoch that a layout
  step raises and every commit's condition checks, so that a process of an earlier layout cannot write after the
  step; it would turn the rule above into a refusal.
- **A source id's length (section 14's last item but one) is decided:** the port bounds a source id and a query's
  id prefix at 8 192 UTF-8 bytes (Q307; slice R3). Blabber's ids are 69 bytes at the most.

## 16. What slice S2-B1 built and left (added by the integrator, 2026-12-03; binding on S2-B1-2 to S2-B6 and S2-BM)

S2-B1 (the storage, correct and not yet fast) is merged on the integration branch at `4234fbc7`: the package
`blabber.storage.clickhouse`, every contract suite on a ClickHouse leg (13 suites, 263 cases), the lane
`blabber/scripts/test-clickhouse.sh` and the check `blabber-clickhouse-jvm`. What it built, where it differs from
the sections above and what it found are section 9.13 of the record of ports
(`docs/drafts/20261130-2100-ports-for-second-store.md`) and `blabber/README.md`. Where a section above says
otherwise, this section holds.

- **Its amendments of sections 1 to 6, accepted.** A bucket's digits in a key follow the bucket's size (2.1: seven
  hold only at a bucket of 1 024). `blabber.due` also has `s2` (a word exactly when the post had a request id) and
  `n2` (the part of the creation time below its millisecond) (2.2). `blabber.identity` is written for a recipient's
  owner too, as PostgreSQL's `owns` reads it (2.2). `lockOrCreateRoom`'s statement also reads the creator's
  identity row (2.3). The lane is 13 to 17 minutes, not half an hour (6.5). 1.3's table gains the three contracts
  of B2 and `BlabberStorageContract` on the ClickHouse leg; `exclusive` on this store refuses a second unit of the
  same kind and not a reading unit begun inside a writing one, and that a chat unit makes none is held by
  `ClickHouseStorageSuite`.
- **Retention as S2-B1 left it (13.6).** The adapter keeps no memory of the last due key it deleted; the part is 8
  and each message's source is purged by the index's `purge`. S2-B3 builds the memory and the part over `purgeAll`.
- **The bounds of the suites (6.6), as decided.** A case's bound is a value of the leg (Q297: 60 s on the three legs
  of before, 5 minutes on ClickHouse). The heaviest case of the Scala leg is not the 1 001 posts (113 to 141 s) but
  `AccountsContract`'s route table (192 to 301 s by the host's load): it has 15 minutes on this leg alone (Q327),
  **to be measured again after S2-B4 and brought back to the leg's bound if it then fits**. For any other unchanged
  contract case that does not fit a ClickHouse leg's bound, the owner's standing rule applies (Q328): three times
  its time measured at a load of about 50, rounded up to a multiple of 5 minutes, declared beside the case with the
  measurement, only for a case seen to pass on that leg when run to its end; anything else is asked.
- **B9 is corrected by S2-B1-2, before anything can select the store.** S2-B1's review found that a page of
  messages is not bounded by weight as B9 says: `messagePage = maxAnswerBytes / (6 x bodyBytes)` counts six bytes
  for a byte of a body, but a C0 control character other than `\b \t \n \f \r` (or DEL) travels as seven (`\u00XX`
  in the row's JSON document, its backslash doubled inside the answer's JSON string), and nothing else of a row is
  counted (the outlooks, the recipients). Safe at the default `bodyBytes` of 8 192; at 1 MiB bodies and the 64 MiB
  answer bound a page of ten such bodies is 70 MiB, the read ends `store-unavailable`, and it fails the same way
  for ever (pulls, the room list, history, the start's re-projection), where PostgreSQL answers. **S2-B5's merge
  follows S2-B1-2's.** B9's wording is replaced by what S2-B1-2 builds (recorded here when it is merged).
- **Found by S2-B1 and not changed, with the slice that takes each.** (i) No case of the port asks a store to refuse
  a second message of one sender and request id (PostgreSQL's unique key; the service finds the first post before
  it stores): held for this store by `ClickHouseStorageSuite` alone. (ii) The contract's legs cross neither a page
  of participants with a count nor the count statement of `pending`: likewise. S2-B2, which changes the pull and
  writes the count `n2` of a participant's description, says for (i) and (ii) whether the port states the sentence
  and, where it does, adds the contract case on every leg. (iii) A room's participants are read by `getAll`, whose
  ranges read every version under the room's prefix whatever the limit: a room with many participants that left,
  or many acknowledgements since the last collection, costs every unit that takes the room more (0.1 to 0.2 s at
  1 000 left): the engine's collection (X1b), and S2-B4's measurement. (iv) A request by a browser session
  identifies its caller in two units of the account storage before the unit that serves it, on every store; on
  this store each is a round of statements: S2-B4 measures it with the reads in few statements.
- **A name used twice.** Section 15 calls a fence for layout steps "X9". Since 2026-12-02 the plan's X9 is the
  engine's combined tree (the collection floor checked by every read, with the close's reading and the stage
  floor); the fence for layout steps has no slice yet and is listed in the plan under its description.

## 17. What slices S2-B1-2, S2-B1-3 and S2-B5 built (added by the integrator, 2026-12-03; binding on S2-B2 to S2-B6 and S2-BM)

S2-B1-2 (merge `8dc9c68c`), S2-B1-3 (`b0198c20`) and S2-B5 with its three follow-ups (`cdaf31ac`, `0bcdd29d`) are on
the integration branch; their records are sections 9.14 to 9.16 of the record of ports and `blabber/README.md`
("The storage on ClickHouse"). Where a section above says otherwise, this section holds.

- **B9 as built (replaces the wording of 2.1 B9 and closes section 16's item).** A range over `blabber.message` is
  read in pages of at most 256 rows and at most as many rows as one answer of the engine holds **of the heaviest
  row the store may hold**, counted and not estimated: `MessageWeight.row` weighs the line of a row in the answer
  of a range with every field at the heaviest value the service admits (seven bytes for each byte of a body, not
  six; the recipients and the outlooks at the most any configuration admits, `Limits.MaxRecipients` and
  `Limits.MaxParticipantsPerRoom`, whatever the configuration says). 233 126 bytes at a body limit of 8 KiB, where
  a page stays 256 rows; 7 515 817 at 1 MiB, where it is 8 at the 64 MiB answer bound. Every range over the kind
  goes through one place (`ClickHouseChatReads.page`). **A configuration whose heaviest message one answer cannot
  hold is refused where the shape is built** (`ConfigFault`, naming the weight and the engine's bound), since such
  a message could be stored and then read by no statement. What the weight relies on besides the row's codec, the
  service's shapes and the server's spelling of a JSON string, is held by cases (`MessageWeightSuite`, and the
  count against the bytes of the server's answers in `ClickHouseStorageSuite`).
- **The page holds over starts: the store records the largest body (layout 3).** A limit lowered between two starts
  would have counted a page from the new, smaller body while the store still held the heavy rows. The layout row is
  `{"layout":3,"bucket":…,"bodyBytes":…}`: `migrate` writes the configured `limits.bodyBytes` with the layout of a
  store it lays out, raises the record of a store laid out for a smaller one in the same unit, and nothing lowers
  it; a page is counted from the larger of the record and the configured limit. **No start is refused for it**, as
  none is on PostgreSQL. The costs, stated in the README: a limit raised once makes the pages small for good (8 rows
  a statement at 1 MiB, also for small bodies), and `check-config`, which reaches no store, accepts the larger limit
  without a word. A serving process keeps the page it counted while a `migrate` beside it raises the record, which
  stays sufficient because one process serves a database (Q293) and stores no body above its own limit. Layout 1
  (the bucket alone) is refused, as every other number: nothing was deployed on it.
- **The shape has no defaults.** `StoreShape(bucket, participantPage, messagePage, expiryPart, maxAnswerBytes,
  bodyBytes)`; `StoreShape.production(maxAnswerBytes, bodyBytes)` takes the engine's bound and the service's limit
  from the caller. S2-B3 sets production's retention part (section 16's "Retention as S2-B1 left it").
- **6.1 and 6.2 as built (S2-B5).** The configuration is 6.1's, validated by the engine's own rules for an endpoint
  with refusals that name the member; a section that is present is validated whichever store is selected. `Main`
  is the one place that names a store and starts on either; the stages keep their names and meanings.
  **A store whose account layout or index layout is another build's is answered `code=config`**, as Haystack
  answers it (integrator's ruling, S2-B5-2). `ClickHouseMainSuite` starts `Main` as a child on the store, with the
  three starts of the item above among its cases; `PostgresMainSuite` is its PostgreSQL leg at that lane's 60 s
  (Q297). The engine's bounds are its production values and **are not sized for Blabber**: the readers' admission
  of 3.3 comes with S2-B2.
- **Not for production, and what is still missing before it can be** (the README's "What is not there yet"): the
  pull in steps and the admissions (S2-B2), search and retention at size (S2-B3), the reads in few statements and
  the route table measured again (S2-B4), the module and the native lanes (S2-B6), and from the engine: collection
  under the provider of Q309, the server's check of the head, group commit. There is no production store of
  Blabber to carry over (Q311), so S2-BM is last.

## 18. What slices S2-B3 and S2-B3-2 built, measured and left (added by the integrator, 2026-12-03; binding on S2-B2, S2-B4, S2-B6, S2-BM and the shared slice R5)

S2-B3 (merge `21c960fe1`) and its follow-up S2-B3-2 (`b3a8db921`, with the integrator's `0337f0bcc`) are on the
integration branch; their record is section 9.17 of the record of ports and `blabber/README.md` ("Search at a chat's
size", "Retention's part"). Where a section above says otherwise, this section holds.

- **Section 5 as built.** `indexSources` asks the index which of a batch's projections it does not hold
  (`outstanding`) and writes those alone (`putAll`); a batch that changes nothing is five statements and no block at
  the default body limit. A start has a term section 5 did not count: two units a room, the last of which finds
  nothing. Measured at 100 000 messages in 1 024 rooms: a start that changes nothing is 2 266 units and 149 s (not
  16 s); one that projects everything is 3 872 s, 38.7 ms a message, because the index stages one `INSERT` a
  source.
- **4.5 is corrected: the batch of the largest bodies is at the engine's bound.** A batch of 256 messages of 1 MiB
  took 49.9 s of a unit's 60 at a load of 38 to 41 (earlier samples of the same batch: 50 to 56 s), not 4.4 s. The
  batch is the service's constant; a start that fails `unit-too-long` there fails again at every start. Before a
  deployment may raise `limits.bodyBytes` towards 1 MiB on this store, either the index stages a batch's sources in
  one `INSERT` (shared), or the projection's batch is bounded by the weight of its bodies (the service; it changes
  PostgreSQL's transactions at a start, so it is the owner's to allow). Listed with R5 below.
- **The scope hint (14) does little through Blabber's index.** A query gives 63 bytes a room and the hint decides
  nothing, as designed. But section 14's figures are of an index without account control: through Blabber's
  account-controlled index a member of 512 rooms that hold 50 000 of 100 000 messages waits 6.1 s with the hint and
  6.2 s without (the index's statement 5.2 and 5.5 s); at 3 and 128 rooms 0.57 and 1.03 s. **Whether the bound of 512
  rooms stands on this store, and whether a search gets a deadline of its own (it has none in the server: the store's
  bounds of a statement and a unit are what ends it), is open with these figures (Q-B10, new; section 14 left it to
  S2-B5, which stated the figure and decided nothing)** and goes to the owner with S2-B4's, which measures a search
  page's own reads.
- **Retention as built (replaces 13.6's remedy and section 16's "as S2-B1 left it").** Production's part is 256
  messages (`StoreShape.ProductionExpiryPart`; a message cost 17.8 ms in parts of 8 and 0.5 ms in parts of 256; the
  rows read past tombstones, 13.6's reason, cost no time that could be measured). A part purges its sources in one
  `purgeAll`: nine statements where its sources hold no more than a thousand rows of a kind. The storage remembers,
  in the process, the last `due` key up to which its parts deleted every row they read, under three rules that
  each have a case (the key is taken only from a unit that ended well; a row of the cutoff's millisecond that is
  not due yet stops it; a message stored with an earlier time gives it up); a start begins without it. It relies
  on one serving process a database (Q293).
- **A part is a number of messages, not a weight, and that is bounded in three ways** (counted; an accepted batch
  is one `accept` of a source's job). What a unit may change: from about 1 482 accepted batches a message on, a
  part of 256 is refused `unit-too-large`, **and the storage halves that room's next part, down to one message,
  and returns to the store's part after a part that left nothing**. The part's publications in one answer of the
  client: from about 6 700 accepted batches a message on. A thousand rows of accepted vectors in one answer: at
  batches of about 915 chunks or more, whatever the part, for a part of one message too. **In the last two the
  unit fails without a class, the part is not halved, and the sweep's pass ends at that room, for it and every
  later room, at every pass: retention of the store stops.** The storage does not lower a part after a failure
  without a class (integrator's ruling: a store that is away is no reason to shrink every room's parts).
- **R5 (shared, `shared/retrieval-clickhouse`), binding before this store is called fit for production**: the
  adapter's reads by weight (`held`: a part's publications; `acceptedOf`: the range of accepted rows; a search
  page of 50 chunks, which is 75 MiB against the 64 MiB answer bound where chunks pass 223 696 bytes), and a purge
  bounded by what it deletes. The reproduction it starts from is kept
  (`.local/storage-ports/evidence/blabber-search-at-size/followup-1/`). With it: one staged `INSERT` for a batch's
  sources, if the owner does not choose the weighted batch above.
- **The worker (5, 6.6, 15).** An embedding is six units of the engine, three of which write (the claim, the
  acceptance, the publication). Since R4 (section 13 of the record) a poll that finds nothing due is a look that
  only reads and takes nothing of the writers' queue; an expired or parked job between two sweeps costs that look
  (191 ms against 34 by the shared adapter's figures) and no longer the queue. So what section 15 asks of S2-B2
  is now: the look's cost beside posts with Blabber's shape of index (it takes a reader's place, 3.3), and what a
  due job's claim costs the writers' queue, with the number of parked and expired messages it was taken at. An
  expired message's job stays queued until the retention part that deletes the message; where retention stops
  (above) that has no bound.
- **Two existing expectations followed production's part** (integrator's ruling on the measurement; the owner was
  told): `ClickHouseStorageSuite`'s case of production's bucket (its cutoff moved so that a call still stops at
  the part and says `more`) and one literal of `MessageWeightSuite`.
- **Found and for the owner, with S2-B4's figures:** `SearchService.reproject` opens two units a room at every
  start on every store; ending a room at a batch of fewer than 256 messages would halve a start that changes
  nothing. It changes PostgreSQL's transactions at a start and the count of units that an existing case of
  `SearchContract` asserts.
- **What the later slices take.** S2-B2: the pull at a snapshot and the admissions (it does not touch what the
  storage remembers of retention, and its step leaves `ExpiryMemory`'s rules as they are: a step puts no message).
  S2-B4: a search page's hits in one read (a page of ten hits costs 0.4 to 0.8 s beyond the index's statement
  today), the room list and `members` as statements, the route table measured again (Q327). S2-B6: the native
  lanes, among them the cases of the two PostgreSQL suites of search by meaning that are not on this leg yet.
  S2-BM: the import writes `blabber.due` rows with the server stopped, which is what a start's empty memory is
  for.
