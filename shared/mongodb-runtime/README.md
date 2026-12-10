# MongoDB runtime

Namespace `ponygirls.mongodb`: one database of a MongoDB replica set as a store of units of work, for the storage
adapters of the services. The one library it adds to the services' is the official sync driver
(`org.mongodb:mongodb-driver-sync`). The Scaladoc of each type is its contract; this page says what there is and what
was measured.

- `MongoEndpoint(uri, database, login)`: the members of one replica set, the store's database and who asks. The URI
  names no user, password or database. It accepts the driver's options except for the following credential-bearing
  keys (matched without regard to case):
  - `proxyUsername` and `proxyPassword` are the SOCKS5 authentication pair documented by the pinned driver's
    [`ConnectionString`](https://github.com/mongodb/mongo-java-driver/blob/r5.16.0/driver-core/src/main/com/mongodb/ConnectionString.java#L158-L166).
    `proxyHost` and `proxyPort` are not credentials and remain accepted.
  - `authMechanismProperties` sets properties on the driver's
    [credential](https://github.com/mongodb/mongo-java-driver/blob/r5.16.0/driver-core/src/main/com/mongodb/ConnectionString.java#L1005-L1023),
    including secrets such as the [AWS session token](https://github.com/mongodb/mongo-java-driver/blob/r5.16.0/driver-core/src/main/com/mongodb/MongoCredential.java#L166-L171).

  For an explicit login, the runtime supplies SCRAM-SHA-256 credentials from `MongoLogin`: user and authentication
  database, with the password read from `MongoLogin.passwordFile` at open. There is no separate runtime configuration
  for proxy authentication or mechanism properties. A replica set is required, one member is enough: MongoDB has
  multi-document transactions on replica sets only. A `mongodb+srv` URI may discover its set through DNS.
  Use the fields of `endpoint.identity` for records or display: they give the seed hosts and configured ports (or SRV
  name), replica set if specified or supplied by DNS, and store database, but no other options or login.

  The runtime rejects the credential-bearing keys before constructing a `ConnectionString` or client. Its refusal names
  the key, not the value. The runtime's own diagnostics, including endpoint and identity `toString`, omit the URI,
  option values and raw driver failures.

  Driver diagnostics for admitted endpoints are separate. In 5.16.0, `MongoClientImpl` logs metadata and
  `MongoClientSettings` at INFO on client creation. Settings include `ClusterSettings`, which prints hosts, the replica
  set name and other topology settings. `MongoCredential.toString` prints the mechanism and authentication database
  but hides the user, password and mechanism properties. `DefaultConnectionPool` logs server addresses and pool
  settings at DEBUG. `BaseCluster` logs topology and server selection, including failure descriptions, and
  `DefaultServerMonitor` can attach driver exceptions to its connection messages. The services' logging configuration
  decides the level of the driver's loggers under `org.mongodb.driver`.
- `MongoLimits`: the bounds of a store, all required; `MongoLimits.production` is 5 s to connect and to find the
  primary, 20 s a statement on the server and 25 s on the client, 45 s a unit, 10 s a commit on the server, 64 waiting
  writers and 8 readers at once.
- `MongoStore.open(endpoint, limits, application)` (or `resource`): one for a process and a database.
  - `read(work: ReadUnit => A): A`: a unit that only reads. Everything it reads is of one state, whatever commits
    meanwhile. It does not queue behind a writer, but returns only after its transaction commits with the durable
    write concern: that state is acknowledged by a majority of the replica set, from the journal. This does not
    promise that a member stays primary after the answer, or that a later call succeeds or sees the same state.
    On a one-member set there is no second copy; durability is that member's journal.
  - `write(work: WriteUnit => A): A`: a unit that may write. Its writes take effect together, when `work` has
    returned, or not at all, and are durable when the call returns (acknowledged by a majority, from the journal).
    Writing units of one process run one at a time, in the order they arrive. If `work` only reads, its snapshot
    must be confirmed just as in `read`; it does not change the head.
  - `direct`: calls outside any unit, for the layout alone. `prepare()` lays a database out as a store (its head,
    where it has none) and `ensure(collection, indexes)` makes collections and indexes where they are missing, and
    refuses a collection that exists with a collation of its own: a store's keys compare as their bytes. Supported
    indexes have ascending or descending keys on non-positional paths, single or compound, unique or not, over
    scalars and arrays. Paths with a numeric component (such as `a.0`) are refused, as are other index kinds
    (including text, wildcard, hashed and geospatial). No other document is written
    outside a unit.
- `ReadUnit`, `WriteUnit`: `in(collection)` gives the collection as the unit sees it (`Reads`: `get`, `all`, `first`,
  `foreach`, `count`, `aggregate`; `Writes` adds `insert`, `insertAll`, `put`, `update`, `updateAll`, `upsert`,
  `updated`, `delete`, `deleteAll`); `now` is the server's clock, read once a unit; `head` counts the writing units
  the store had committed in the unit's state; `wrote` (of a `WriteUnit`) says whether the unit has sent a write. A
  unit that only reads cannot write: its view has no call that does.
- `WriteUnit.attempt(step)(refusal)` is a logical savepoint within the same transaction. Reads see the step's
  writes; a successful step keeps them. For a failure the caller names, the unit undoes every write since entry,
  newest first, before invoking `refusal`. This restores document ids and fields and frees unique keys, including
  for writes made by another adapter through the same unit. Earlier writes stay. A failure not named by `refusal`
  propagates out of `attempt`; its writes stay in the unit and join the journal of any enclosing attempt, which
  may undo them. As usual, the unit can commit only if its work returns. Driver and runtime failures are never
  refusals, and a failed undo prevents commit. An undone write still counts for `wrote` and for the head at commit.
  An attempt supports `insert`, `insertAll`, `put`, `update`, `updated`, `upsert` and `delete`, journaling each
  document’s preimage or inserted id. To change several documents, name them and write each. `updateAll` and
  `deleteAll` fail the unit with `batch-write-not-supported-in-attempt` before sending a command; a refusal handler
  cannot recover from that failure. Both remain ordinary batch writes outside attempts.
- `Doc` and `Stored`: the values of a stored document with explicit BSON types, and their reads, which fail
  `stored-row` for a field that is missing or of another type. An instant is a 64-bit number of microseconds. A vector of
  single-precision numbers is BSON's binary vector (`Doc.vector`), which the server's `$similarityCosine` reads.

## How writing units are serial

MongoDB gives a transaction one snapshot and refuses the later of two transactions that change the same document
(`WriteConflict`, at once: nothing waits). It does not refuse two transactions that read each other's documents and
write different ones: both commit (write skew). A store therefore makes every unit that wrote change one document of
its own, the head (`ponygirls_store`, `_id: "head"`), as its last write before the commit. Of two units that read the
same head at most one commits, whatever the two write; so writing units are serial across processes, and a unit
decides on nothing that another changed since its state. In one process they queue instead of meeting. Between
processes nothing waits: of two units that are open at once the one that ends first commits, the other fails
`conflict-with-writer` (`ponygirls.storage.StorageFailureClass`), nothing of it exists, and its caller makes it again.
A unit that wrote nothing changes no head and cannot fail so.

`MongoStoreSuite` holds each sentence as a case; with the head's change taken out of a unit, the cases of two
processes fail (two units that read each other's documents both commit).

## A transaction left open

The server keeps a transaction whose client went away until it is as old as `transactionLifetimeLimitSeconds` (60 by
default), and the documents it changed stay held against every other writer. The head is a unit's last write, so a
unit holds it for the time of its commit alone. A unit of this process whose end the server did not confirm is settled
before the store's next writing unit: the store ends that unit's session on the server (`killSessions`), so no writer
waits for it. Such a unit is one whose commit failed, and every unit that failed after it had sent a write, whatever
became of its abort: the driver tells no caller whether an abort reached the server (`ClientSessionImpl.abortTransaction`
of the sync driver 5.16.0 catches every `RuntimeException` of the abort and returns). `MongoCommitSuite` cuts the
connection at a commit, once after the server took it and once before: the caller is told `outcome-unknown` both times,
the unit is whole in the first case and absent in the second, and the store's next unit commits at once; without the
session's end that unit fails `conflict-with-writer`. It also cuts the connection at the abort of a unit that failed
after a write: the server holds that unit's transaction open, a unit of another store that changes the same document
is refused, and the store's own next unit changes it at once.

A failed read commit is also unsettled: it holds no changes against writers but may still hold a snapshot on the
server. The next reader can settle failed read commits even in a store that never writes. Writers and close can
settle both kinds. Settlement sends one `killSessions` when there are sessions to settle, even if the server already
ended those transactions. No settlement command is sent by a healthy read when there are no failed read commits.
Settlement commands are serial and keep their sessions open until `killSessions` is answered. A failed read's
session is then discarded rather than reused: even a late kill whose answer was lost cannot reach another unit.
Nothing is asked for a unit aborted before it sent a write.

What is left: a process that dies between a unit's last write and its commit holds the head until the server ends its
transaction; every writing unit of every process fails `conflict-with-writer` until then. And what a unit whose abort
was lost had written is held against the units of other processes until its own process's next writing unit, or until
the server ends the transaction.

## Failures

`MongoFailure.classify` has the table. In short: a document beyond 16 MiB or a transaction beyond what the server's
cache takes is `unit-too-large`; a statement the server ended at its time bound, and a unit older than
`MongoLimits.unit`, is `unit-too-long`; another writer is `conflict-with-writer`; a writing commit whose outcome no
answer told is `outcome-unknown` (below); a deployment that is away is `store-unavailable`
(`MongoFailure`); a database that no `prepare` laid out is `store-layout`, and so is a collection that `ensure` finds
with a collation of its own; the queue's refusals are the runtime's (`admission-full`, `admission-timeout`,
`runtime-closed`).

`MongoLimits.commit` bounds the commit on the server, not the caller's wait. The server ends a commit that runs longer
(the transaction's `maxCommitTimeMS`), which leaves its outcome open. The client waits for each answer as long as for
a statement's (`statement` and `answerMargin`, 25 s in production), and an answer that arrives says the outcome,
however long after the commit's bound: a commit that the server confirms late is committed, not `outcome-unknown`.
Where a failure leaves the outcome open (the driver's label `UnknownTransactionCommitResult`), the store asks again,
the same commit, until an answer tells the outcome or the bound has passed since the commit began. If the last
answer still leaves it open, a unit that wrote fails `outcome-unknown`: not at the bound, but when the answer that
was awaited at the bound has failed. A unit that only read instead fails `store-unavailable`: it wrote nothing,
returned no result, and the caller can make the same read again. A timeout, lost primary, or transaction the server
asks for again at read commit also fails `store-unavailable`; a definitive fault such as a privilege refusal fails
`store-fault`. Interruption of the pause before retrying a read commit also returns `store-unavailable`, with the
thread's interruption signal preserved and the session retained for settlement. The store retries only the commit,
never the caller's work.

## What a unit can hold

A unit is one transaction, and the server keeps everything a transaction wrote in its cache until the commit. What
that allows was measured with a cache of 1 GiB (the owned test server's; a deployment's default is half of the
machine's memory less 1 GiB, and the bounds grow with it):

| A transaction of | commits | fails |
|---|---|---|
| documents of 1 MiB | 128 MiB | 256 MiB (code 388) |
| documents of 1 KiB, no index beside `_id` | | from 70 000 documents, 70 MiB (code 388) |
| documents of 200 bytes, no index beside `_id` | 55 000 documents in 0.5 s | from 170 000 documents, 33 MiB (code 388) |
| documents of 200 bytes, three more indexes of keys in no order | 25 000 documents in 0.4 s | at 45 000 documents a statement stalls until the server ends the transaction (code 290), 90 to 110 s after the unit began: in each of four runs |
| small documents with one more index, into a collection of a million | 100 000 documents in 1.1 s | at 150 000 documents, each of three tries (code 112, "Transaction has the oldest pinned transaction ID", labelled transient) |
| documents with an indexed array of 200 or 400 words | 500 documents, 200 000 index entries, in 1.1 s | at 210 000 index entries (code 112, the same) |

So the bound is not one of bytes alone: a transaction fails from about 200 000 records and index entries together,
and the failure is not one answer. The server tells code 388 (`unit-too-large` here) only for a transaction that
holds most of what its cache has to free; otherwise it rolls the transaction back with the code of a writer's
conflict and its label "transient" (`conflict-with-writer` here, which a caller answers by making the unit again: it
fails again at the same place), or one of its statements stalls until the server ends it: the transaction 30 to
50 s after the server's bound of 60 s, or the statement 14 s after a bound of 5 s of its own (experiment 11). Here
that is `unit-too-long` where the server's answer arrives within the client's wait for an answer (a statement's
bound and 5 s), and `store-unavailable` where it does not.

A store on this runtime therefore bounds its units by what it puts into them, and refuses beyond its bound itself:
**at most 25 000 documents and 100 000 index entries a unit (`_id` and every element of an indexed array count:
`MongoStore.UnitDocuments`, `UnitIndexEntries`), and some tens of MiB**; what is larger is several units. A store
declares what it is about to write to the unit (`WriteUnit.admit(documents, indexEntries)`); the unit adds up what
its stores declare and fails `unit-too-large` beyond the bound of the store's limits, before the write is sent. The
runtime counts nothing by itself outside an attempt.

An attempt also measures its writes, even without declarations. On the first journaled change to a collection it
reads its installed indexes (`listIndexes`). Each document costs its `_id` entry and its indexed values, counting
array elements along the index's field paths; a replacement counts both its new entries and the old entries it
removes. This is the runtime's logical indexed-value count, not an estimate of storage-engine bytes. Declarations
inside a step cover its writes, including nested writes, without charging them twice. Undo charges its writes
against the remaining unit budget; it does not refund the forward charges. A refused inner step that was already
undone is not replayed or charged again by the outer step.

The journal holds at most `min(unitDocuments, unitIndexEntries)` preimages or inserted ids across all active steps,
each at most one BSON document (16 MiB). Undo can exceed a bound even when the step fit; the transaction then aborts.

## What was measured

MongoDB Community 8.3.17 (`mongodb-ce` of the flake's nixpkgs), one member, on the development host
(`docs/drafts/20261208-0130-chronicle-mongodb-design/` has the scripts and their output; the table above is its
experiments 05 and 07 to 11):

- a transaction is ended by the server once it is older than `transactionLifetimeLimitSeconds` (60 by default): a
  unit's bound must stay below it. A statement that is running then is interrupted (code 290, `unit-too-long` here);
- any failed statement ends its transaction, a time bound's among them: a unit does not go on after a failure;
- a document of exactly 16 MiB is stored and one byte more is refused (`MongoStore.DocumentBytes`);
- a writing unit (the head, a read, an insert, the commit from the journal) took 1.4 and 2.3 ms at the median in two
  runs (host load 34 and 39), a reading unit of two reads 1.1 and 1.9 ms, through the Python driver;
- the settling of a unit that failed after a write took 0.4 ms in each of two runs, through the store: a writing unit
  of one write took 3.1 and 2.1 ms at the median of 300, and the one that follows a failed unit 3.5 and 2.5 ms (host
  load 82 and 59);
- a `killSessions` of a session that the driver had given to another unit ended that unit: with the failed unit's
  session closed before it was settled, a reading unit that opened next was given it, and the writing unit after that
  ended the reading unit's transaction (`NoSuchTransaction`, code 251). `MongoStoreSuite` holds that a unit which is
  open while a failed unit is settled goes on;
- `create` of a collection that exists answers `ok` where the collection has the options asked for (none: a
  collection that a store made, one that an insert made, one made with the simple collation) and `NamespaceExists`
  (code 48) where it has others (a collation, a validator) or is a view. So `ensure` asks for a collection's options
  only after that answer, and a start on a database that a store laid out asks for none (`MongoStoreSuite`, by the
  server's count of its `listCollections`). In a collection made with the collation `{locale: "en", strength: 2}` the
  key `A` finds the document `a`, and an insert of `A` is refused as a duplicate of it;
- the plain server does not start in the Nix build sandbox, which has no `/sys`: its allocator aborts
  (`nix/tests/sandboxed-mongod.nix` gives it the one file it reads).

`nix develop .#chronicle --command bash shared/mongodb-runtime/scripts/measure-read-commit.sh` uses one driver JVM
per healthy owned topology, the store's settings, 2,000 warm-up units per read shape, then 30 alternating A/B
pairs of 500 units per round and 30 A/A control pairs. A aborts and B commits; timings are milliseconds, A/B are
medians of round medians, differences are paired round-median differences (median [p10, p90]), and p99 is pooled
across rounds for each variant.

| Members | Reads | A / B | B−A [p10, p90] | A/A difference [p10, p90] | p99 A / B | One-minute load, start → end |
|---:|---:|---:|---:|---:|---:|---:|
| 1 | 1 | 0.225 / 1.822 | 1.640 [1.341, 2.127] | 0.000 [−0.055, 0.033] | 0.836 / 20.993 | 78.07 → 72.52 |
| 1 | 5 | 0.430 / 1.612 | 1.204 [0.809, 1.962] | 0.009 [−0.123, 0.123] | 1.565 / 17.804 | 72.52 → 68.16 |
| 3 | 1 | 0.180 / 1.403 | 1.235 [1.096, 1.485] | −0.005 [−0.028, 0.016] | 0.565 / 9.429 | 62.87 → 51.33 |
| 3 | 5 | 0.460 / 1.896 | 1.416 [1.219, 1.859] | 0.004 [−0.049, 0.073] | 1.316 / 13.961 | 51.33 → 52.06 |

A read-only commit [writes an oplog no-op](https://github.com/mongodb/mongo/blob/r8.3.17/src/mongo/db/transaction/transaction_participant.cpp#L2299-L2301)
and waits for its journal durability, triggering a flush rather than waiting for the 100 ms `journalCommitInterval`
tick: single-member `serverStatus` reported 368 ms of write-concern wait and 348.910 ms in 500 WiredTiger log
syncs for 500 commits, versus no wait or log syncs for 500 aborts in the diagnostic batch.
With lagging secondaries a read can wait for majority acknowledgment up to the commit bound on a primary that
stays up; the healthy-set medians do not measure that wait.

## Tests

`nix develop .#chronicle --command shared/mongodb-runtime/scripts/test-mongodb.sh` runs the module's suites against a
MongoDB replica set it owns (`nix/tests/with-owned-mongodb.py`: loopback ports, private data directory, removed with
the run). A suite accepts only the set whose URI the fixture's marker file names, and each case works in a database
of its own. Only `MongoReadDurabilitySuite` runs with `--three-members`. On 8.3.17 an `fsyncLock` on each secondary
stops the majority from advancing but leaves fetched changes buffered, which the survivors can apply after the
primary stops. The fixture enables test commands for this suite so it can pause each secondary's oplog fetcher
(`stopReplProducer`) instead. Before the fix a read returned a checkpoint the writer failed to confirm; after the
primary shut down, the new primary returned the previous checkpoint.

Not covered: a login (the owned server has no access control). Not built: a start's bounded wait for the
deployment.
