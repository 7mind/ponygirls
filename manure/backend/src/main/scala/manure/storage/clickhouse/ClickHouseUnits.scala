package manure.storage.clickhouse

import cats.effect.IO
import java.time.Clock
import manure.{AuthReads,AuthTxn,Exact,StoreAuthReads,StoreAuthTxn}
import manure.storage.RootLease
import ponygirls.auth.{AccountEffects,AccountRules}
import ponygirls.auth.clickhouse.ClickHouseAccounts
import ponygirls.clickhouse.{ClickHouseEngine,Parameter,ReadView,SnapshotQuery,SnapshotTable,WriteView}

/** The units of work of Manure's storage on ClickHouse: the unit in which every member of [[manure.Metadata]] runs on
  * this store. It is the port's `transaction` and `read` over the storage's own view of a unit ([[WritingUnit]],
  * [[ReadingUnit]]); the metadata and search adapters build their port views over those units.
  *
  * What keeps each sentence of the port about a unit:
  *
  *  - '''"`body` is synchronous and runs once, under the validated root lease."''' A unit of work is one unit of the
  *    engine, and its `work` runs once, on the engine's thread of the unit, inside `root.run`: the root is validated
  *    when the work begins, and nothing of the work runs on a root that was replaced under its path. In a unit that
  *    may write the root is validated once more when the work has returned, before the unit's block is sent: a root
  *    replaced while the work ran writes nothing. With the lease of the shared kind no statement of a unit is made
  *    inside a monitor of the process, and the works of several units are inside the lease together; with the
  *    exclusive kind a work waits for the work in progress, a reading unit's included.
  *  - '''"Units that may write take effect one after another."''' In the process they wait in the engine's one
  *    queue and run one at a time, each on the state the one before it left. Between processes nothing waits: of two
  *    units that read the same head one commits, and the other fails `conflict-with-writer` and nothing of it
  *    exists. Every unit is submitted to the engine alone, never as a member of a group: its work runs once, and a
  *    unit the engine could give back to be submitted again does not arise.
  *  - '''"A unit of work that only reads ... each call answers from one state; where the store can, the unit waits
  *    for no unit that writes."''' It is a unit of the engine that only reads: every call answers from the state at
  *    the head it opened at, it does not wait in the writers' queue, and it is not fenced. It leaves nothing behind.
  *  - '''A unit that runs holds its caller.''' A transaction of PostgreSQL cannot be left once it runs. Here a
  *    writing unit is `engine.writeHolding`: a caller cancelled while its unit waits withdraws it, and it never
  *    runs; a caller cancelled once the unit runs is held until the unit has been answered. So the gate that the
  *    caller holds for an artifact operation is not given back while the unit's work and its file work go on, and
  *    a file that the work opened is still its caller's to close. A reading unit is `engine.read`, whose caller
  *    waits for a work that runs as well.
  *  - '''"A unit of work fails with what `body` threw, and then nothing of it exists."''' The engine commits nothing
  *    of a unit whose work threw. The store's own failures are the engine's, passed on as they are: the four classes
  *    of `ponygirls.storage.StorageFailure`, the engine's `ClickHouseFailure`, and the `RuntimeFailure` of its queue
  *    and of its readers' admission (`admission-full`, `admission-timeout`, `runtime-closed`: the unit did not
  *    start). This storage's own refusal is [[StoreRefusal]]: here the fence's.
  *  - '''The fence''' ([[RootFence]]; `RootMigrationStore`: "no unit of work that may write ... takes effect for a
  *    process whose start observed the store without that receipt"). Every writing unit reads the two rows of
  *    `manure.root` at its head and is judged by what the process's start accepted ([[UnitRows]]): at its first
  *    use, the accounts included, and where its work has returned without one, then, before its block and its
  *    answer. Where the rows differ the unit fails `root-binding-changed` and wrote nothing. A storage whose start
  *    has not ended its unit of the binding has accepted nothing and runs no writing unit at all.
  *  - '''What a unit read and wrote''' of the store's own rows is kept for the unit and for no longer
  *    ([[UnitRows]]): a row is read once in a unit.
  *  - '''The accounts''' of a unit (`MetadataTxn.accounts`, `MetadataReads.accounts`) are Manure's one
  *    implementation of its account port ([[manure.StoreAuthTxn]], [[manure.StoreAuthReads]]) over the account
  *    library's storage of the unit's view (`ClickHouseAccounts.writing` and `reading`), under the standard rules
  *    and with no effects, as on PostgreSQL: the account rows are read and written at the unit's head, and what a
  *    unit writes of them is in the unit's one block with its other rows. The start-up of the account rows
  *    (`AuthTxn.initialize`) is the layout of the account kinds, recorded or found recorded, which the start's unit
  *    of the binding has written already ([[ClickHouseStartup]]). Manure's part of the identity history of the
  *    imperative accounts is [[CreatorCheck]]. A failure that a work kept to itself is raised when the work has
  *    returned, as the fence's refusal is, and such a unit commits nothing: a failure of a call of the account
  *    rows, which the library's row store keeps for the unit (`ClickHouseAccounts.writing`), and a refusal of the
  *    bring-up, which is no call of that row store and which this storage keeps ([[UnitRows.kept]]): a store whose
  *    account kinds another layout wrote is written by no unit that brought the accounts up.
  *
  * Where it cannot equal PostgreSQL:
  *
  *  - '''A unit's bound is on its reads and on its commit, not on its work.''' A read of a unit is admitted until
  *    the engine's bound from the unit's opening read (60 s in production), and a unit that has written commits
  *    only where its work returned within it, the file work inside it included: a later read fails
  *    `unit-too-long`, and so does a unit that has written and whose work returns later, with nothing of it
  *    existing. The work itself is not ended by the bound. The engine fails no unit that wrote nothing, whatever
  *    its age: a unit that changed no row and made its reads in time is answered what its work returned, however
  *    late (the cleaner's pass, whose file work follows its reads; the design's amendment of its 2.6). Such a unit
  *    holds the writers' queue until its work returns, so what bounds it for the service is the wait of the units
  *    behind it (below), not this bound. A unit that no use has judged reads the fence's rows when its work has
  *    returned: that is a read, and after the bound it fails as every late read does. PostgreSQL bounds each
  *    statement and each pause between two. A unit also changes at most one block of rows: `unit-too-large`.
  *  - '''The work holds the writers' queue.''' While a writing unit's work runs, its file work included, no other
  *    unit of the process that may write runs, and a unit that waits behind it longer than the queue's time fails
  *    `admission-timeout`. On PostgreSQL such a unit waits at the advisory lock, inside its transaction.
  *  - '''A unit that only reads sees one state''' in all its calls, and with the shared lease runs beside the units
  *    that write, where PostgreSQL's waits for the unit before it and reads each statement's own state.
  *  - '''The root is validated twice''' in a unit that may write; PostgreSQL validates it when the body begins.
  *  - '''No sample of clients, a fence:''' a server that still runs on a store whose root identity is being migrated
  *    is not refused the migration's commands; it fails its next unit that may write.
  *
  * `engine`: the engine of the process, over the store's database. `root`: the lease of the payload root under which
  * the service's units run. `fence`: what the process's start accepted, which the storage's start-up port fills
  * ([[ClickHouseStartup]]). `clock`: the clock of the account storage, which the account library takes on this
  * store as a value: it stamps what the accounts create, an issued token with its creation time.
  */
private[clickhouse] final class ClickHouseUnits(engine: ClickHouseEngine,root: RootLease,fence: RootFence,clock: Clock,
  session: Option[ClickHousePayloadSession]):
  def this(engine: ClickHouseEngine,root: RootLease,fence: RootFence,clock: Clock) = this(engine,root,fence,clock,None)
  // In store mode the root is process-local, not an authority. In particular, never take its monitor from
  // the engine queue: a gated payload cleanup can hold that monitor while waiting for the queue.
  private def underRoot[A](work: => A): A = if session.isDefined then work else root.run(work)
  /** A unit of work that may write. `work` runs once, inside the root lease; its argument is not used after it
    * returns.
    * @throws IllegalStateException (in the effect) in a storage whose start has not ended its unit of the binding
    * @throws StoreRefusal (in the effect) `root-binding-changed` where the fence refuses the unit */
  def transaction[A](work: WritingUnit => A): IO[A] =
    def body(view: WriteView): A =
      val result = underRoot {
        val rows = UnitRows.writing(view,fence)
        val result = ClickHouseAccounts.writing(view,clock,fingerprints => fingerprints,AccountRules.standard,AccountEffects.none) { store =>
          work(new WritingUnit(rows,new StoreAuthTxn(store,() => rows.kept(ClickHouseAccounts.initialize(view)),CreatorCheck.created(rows,_),
            AuthorCheck.wrote(rows,_))))
        }
        rows.verify()
        result
      }
      if session.isEmpty then root.validate()
      result
    session.fold(engine.writeHolding(body))(_.writing(body))
  /** A unit of work that only reads. `work` runs once, inside the root lease; its argument is not used after it
    * returns. */
  def read[A](work: ReadingUnit => A): IO[A] =
    def body(view: ReadView): A = underRoot {
      ClickHouseAccounts.reading(view,clock,AccountRules.standard)(reads => work(new ReadingUnit(UnitRows.reading(view),new StoreAuthReads(reads))))
    }
    session.fold(engine.read(body))(_.reading(body))

/** One unit of work of the storage that only reads: the store's own rows as the unit has them, and the reads of the
  * accounts, [[manure.StoreAuthReads]] over the account library's reads of the unit's view. */
private[clickhouse] final class ReadingUnit(val rows: UnitRows,val accounts: AuthReads)

/** One unit of work of the storage that may write: the store's own rows as the unit has them, and the accounts. */
private[clickhouse] final class WritingUnit(val rows: UnitRows,held: => AuthTxn):
  /** The accounts of the unit: [[manure.StoreAuthTxn]] over the account library's store of the unit's view. To ask
    * for them is a use of the unit: the fence is judged first, and a unit that it refuses is handed no accounts.
    * @throws StoreRefusal `root-binding-changed` where the fence refuses the unit, or has refused it */
  def accounts: AuthTxn = { rows.use(); held }

/** Manure's part of the identity history of the imperative accounts (`manure.StoreAuthTxn`: "whether an artifact
  * records the name as its creator, read in the same unit of work"). PostgreSQL asks
  * `EXISTS(SELECT 1 FROM manure.artifacts WHERE created_by_user=?)`; here it is one statement of the storage at the
  * unit's snapshot over `manure.listed` with `LIMIT 1` (the design's 3.3), the row of an artifact that is written
  * only when what a catalogue shows of it changes. It sees the unit's state: a row that the unit itself has put, no
  * row that was removed, and of a row that was written again its newest version alone. As every statement of an
  * adapter's own it reads every version of its kind, and the engine sends the floor's statement after it: two
  * statements for a name.
  *
  * The creator of an artifact is the fifth element of `a1` of its row of `manure.listed`, whose elements are, by the
  * design's 3.2: name, visibility, state, kind, creator, hostname or empty, project path or empty, reserved bytes,
  * then the tags. [[MetadataRows]] writes the creator there. The name travels as a parameter and is compared byte for byte, U+0000 included; a name
  * that UTF-8 cannot encode is refused as PostgreSQL's adapter refuses it, by the encoding's own failure, before
  * anything is sent.
  */
private[clickhouse] object CreatorCheck:
  /** The place of the creator in `a1` of a row of `manure.listed`, counted from 1 as ClickHouse counts. */
  val Creator = 5
  private val text = s"SELECT key FROM listed WHERE length(a1) >= $Creator AND a1[$Creator] = {creator:String} LIMIT 1"
  /** Whether an artifact of the unit's state records `username` as its creator. */
  def created(rows: UnitRows,username: String): Boolean =
    Exact.utf8(username)
    rows.select(SnapshotQuery(text,List(SnapshotTable("listed",ManureKinds.Listed,"")),List("creator" -> Parameter.Text(username))))(_.text("key")).nonEmpty

/** The other part of that history: whether an edit records the name as its author, where PostgreSQL asks
  * `EXISTS(SELECT 1 FROM manure.artifact_edits WHERE author=?)`. It is one statement at the unit's snapshot over
  * `manure.edit` with `LIMIT 1`, as [[CreatorCheck]] is over `manure.listed`, with what that one sees, refuses and
  * costs. A row of an edit has no typed column: its author is read from its body, the edit as [[MetadataRows]] writes
  * it, where the author is a string or, of an edit without one, `null`, which is no name.
  */
private[clickhouse] object AuthorCheck:
  private val text = "SELECT key FROM edits WHERE JSONExtract(body, 'author', 'Nullable(String)') = {author:String} LIMIT 1"
  /** Whether an edit of the unit's state records `username` as its author. */
  def wrote(rows: UnitRows,username: String): Boolean =
    Exact.utf8(username)
    rows.select(SnapshotQuery(text,List(SnapshotTable("edits",ManureKinds.Edit,"")),List("author" -> Parameter.Text(username))))(_.text("key")).nonEmpty
