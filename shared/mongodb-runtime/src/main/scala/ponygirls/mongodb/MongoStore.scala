package ponygirls.mongodb

import cats.effect.{IO, Resource}
import com.mongodb.{ClientSessionOptions, MongoClientSettings, MongoCommandException, MongoCredential, MongoException, ReadConcern, ReadPreference, TransactionOptions, WriteConcern}
import com.mongodb.client.{ClientSession, MongoClient, MongoClients, MongoCollection, MongoDatabase}
import com.mongodb.client.model.{Filters, IndexModel, UpdateOptions}
import java.util.concurrent.{ConcurrentLinkedQueue, Semaphore, TimeUnit}
import java.util.concurrent.atomic.{AtomicBoolean, AtomicInteger, AtomicReference}
import org.bson.{BsonDocument, BsonInt32, BsonInt64, BsonTimestamp}
import org.bson.conversions.Bson
import ponygirls.runtime.{AdmissionConfig, RuntimeFailure}
import ponygirls.storage.{StorageFailure, StorageFailureClass}
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.util.control.NonFatal

private[mongodb] final class ReentrantUnit extends IllegalStateException("a unit of work inside a unit of work of the same thread")

/** Finite admission of blocking callers: `maxActive` run at once, `maxQueued` wait in arrival order, a waiter gives up
  * after `queueTimeout` (`admission-timeout`), a caller beyond both is refused (`admission-full`), and a closed gate
  * refuses every caller (`runtime-closed`). */
private[mongodb] final class Gate(config: AdmissionConfig) {
  private val permits = new Semaphore(config.maxActive, true)
  private val admitted = new AtomicInteger(0)
  private val closed = new AtomicBoolean(false)
  def run[A](work: => A): A = {
    if (closed.get) throw RuntimeFailure("runtime-closed")
    if (admitted.incrementAndGet() > config.maxActive + config.maxQueued) { admitted.decrementAndGet(); throw RuntimeFailure("admission-full") }
    try {
      if (!permits.tryAcquire(config.queueTimeout.toNanos, TimeUnit.NANOSECONDS)) throw RuntimeFailure("admission-timeout")
      try { if (closed.get) throw RuntimeFailure("runtime-closed"); work } finally permits.release()
    } finally { admitted.decrementAndGet(); () }
  }
  /** New callers are refused from now on. */
  def close(): Unit = closed.set(true)
  /** Returns when the callers that were admitted have ended, or after `patience`. */
  def drain(patience: FiniteDuration): Unit =
    if (permits.tryAcquire(config.maxActive, patience.toNanos, TimeUnit.NANOSECONDS)) permits.release(config.maxActive)
}

/** One database of a MongoDB replica set as a store of units of work. One store for a process and a database.
  *
  * What it guarantees:
  *  - '''Atomic.''' A writing unit is one transaction of the server: every reader sees all of its writes or none, and
  *    a crash of the server or of this process leaves all or none.
  *  - '''Isolated.''' Every unit reads one state ([[ReadUnit]]). A unit that wrote moves the store's head on by one
  *    as its last write, in its transaction; the server lets no transaction change a document that another changed
  *    since the first one's state, so of two units that read the same head at most one commits, whatever the two
  *    write: writing units are serial, in this process and across processes, and a unit decides on nothing that
  *    another has changed since.
  *  - '''Ordered.''' In this process, units that may write run one at a time, in the order they arrive. Units that only
  *    read do not queue behind them. A unit that starts after a writing unit of this process has returned reads that
  *    unit's writes.
  *  - '''Durable.''' A writing unit commits with acknowledgment from a majority of the replica set, from
  *    the journal (one member: that member's journal). A reading unit uses a majority-committed snapshot without
  *    a transaction.
  *
  * What it does not: writers do not queue across processes. Of two writing units that are open at once the one that
  * ends first commits; the other fails `conflict-with-writer` where it ends (or earlier, at a write of a document
  * the first one wrote) and nothing of it exists; made again, it reads the new state (the callers of the storage
  * ports make such a unit again, a bounded number of times). A unit that wrote nothing changes no head and cannot
  * fail so. A unit can fail although its `work` succeeded ([[MongoFailure.classify]]); `outcome-unknown` applies
  * only to a unit that wrote.
  *
  * '''A transaction left open.''' The server keeps a transaction whose client went away until it is as old as its
  * `transactionLifetimeLimitSeconds` (60 by default), with the documents it changed held against every other
  * writer. A unit holds the head only from its last write to its commit, so that is where a lost client can hold
  * every writer up. A unit of this process whose end the server did not confirm is settled before the store's next
  * writing unit: the store ends the unit's session on the server (`killSessions`), so that the unit is whole or
  * absent for good and no writer waits for it. Such a unit is one whose commit failed, and every unit that failed
  * after it had sent a write, whatever became of its abort: the driver tells no caller whether an abort reached the
  * server. So a failed commit or a unit that failed after a write costs the writing unit that follows it one command
  * more, also where the server had ended the transaction already. Each
  * session stays open until settlement is confirmed, so the driver cannot give it to a new unit while it can be killed.
  * Nothing is asked for a unit aborted before it sent a write. If a process dies between a unit's last write and
  * its commit, every writing unit of every process fails `conflict-with-writer` until the server ends that
  * transaction, at most its lifetime limit later.
  *
  * The units are synchronous: [[read]] and [[write]] block the calling thread, which is a blocking thread of its
  * caller, and `work` runs on it. `work` uses nothing but its unit and must end; a unit inside a unit of the same
  * thread is refused (`IllegalStateException`). */
final class MongoStore private (client: MongoClient, database: MongoDatabase, readClient: MongoClient, val limits: MongoLimits) extends AutoCloseable {
  private val writers = new Gate(limits.writers)
  private val readers = new Gate(limits.readers)
  private val snapshotDatabase = readClient.getDatabase(database.getName)
  private val inside = new ThreadLocal[java.lang.Boolean]
  /** The latest operation time of a commit of this process: every later session reads no earlier state. */
  private val committed = new AtomicReference[Option[(BsonTimestamp, BsonDocument)]](None)
  /** A writing unit's session stays open until the server confirms its end. */
  private val unsettledWrites = new ConcurrentLinkedQueue[ClientSession]
  private val settlement = new Object
  private val options = TransactionOptions.builder().readConcern(ReadConcern.SNAPSHOT).writeConcern(MongoStore.Durable).readPreference(ReadPreference.primary())
    .maxCommitTime(limits.commit.toMillis, TimeUnit.MILLISECONDS).build()

  /** A unit of work that only reads. Returns the result of `work` after confirming the snapshot. Fails with what
    * `work` threw, with a failure of the store ([[MongoFailure]]) or with the readers' `RuntimeFailure` (the unit did
    * not start). */
  def read[A](work: ReadUnit => A): A = alone(readers.run {
    val snapshot = new Snapshot(readClient, snapshotDatabase, limits, committed.get)
    val open = new OpenUnit(snapshot.session, snapshotDatabase, limits, Some(snapshot))
    try {
      val answer = work(open)
      open.check()
      open.expire()
      answer
    } catch { case NonFatal(error) => throw MongoFailure.classify(error, MongoFailure.Phase.SnapshotRead, open.aged) }
    finally snapshot.close()
  })

  /** A unit of work that may write. `work` runs once, after every writing unit of this process that arrived before
    * it has ended. Succeeds with the result of `work` once the unit's writes are committed and durable, or its
    * snapshot is confirmed if `work` wrote nothing. Fails with what `work` threw (nothing is committed), with a
    * failure of the store, or with the writers' `RuntimeFailure` (the unit did not start). */
  def write[A](work: WriteUnit => A): A = alone(writers.run { settle(); transaction(work) })

  /** A writing unit whose ordinary single-document writes (including `insertAll` as individual inserts) are
    * measured by the runtime. No batch updates/deletes or nested attempts: a refusal aborts the whole unit.
    * The result, marker and charges describe the same durable transaction. An observation does not move the head. */
  def writeMeasured[A](work: WriteUnit => MeasuredWrite[A]): MeasuredResult[A] = write(_.measured(work))

  /** Kills and releases sessions whose transaction end was not confirmed. Serialize from selection through release:
    * a second kill of the same session could otherwise arrive after the driver had lent it to another unit. */
  private def settle(): Unit =
    if (!unsettledWrites.isEmpty) settlement.synchronized {
      val pending = unsettledWrites.iterator().asScala.toVector
      if (pending.nonEmpty) try {
        val ids = pending.map(_.getServerSession.getIdentifier)
        database.runCommand(new BsonDocument("killSessions", new org.bson.BsonArray(ids.asJava)))
        pending.foreach { session => if (unsettledWrites.remove(session)) session.close() }
      } catch { case NonFatal(_) => () }
    }

  /** Calls outside any unit ([[Direct]]). */
  val direct: Direct = new Direct(this, database)

  /** A call outside any unit, admitted as a reading unit is. */
  private[mongodb] def outside[A](work: => A): A =
    alone(readers.run(try work catch { case NonFatal(error) => throw MongoFailure.classify(error, MongoFailure.Phase.Work, aged = false) }))

  private def alone[A](work: => A): A = {
    if (inside.get != null) throw new ReentrantUnit
    inside.set(java.lang.Boolean.TRUE)
    try work finally inside.remove()
  }

  private def transaction[A](work: WriteUnit => A): A = {
    val session = MongoFailure.driverCall(client.startSession(ClientSessionOptions.builder().causallyConsistent(true).build()))
    var retained = false
    try {
      committed.get.foreach { case (operation, cluster) =>
        MongoFailure.driverCall { session.advanceOperationTime(operation); session.advanceClusterTime(cluster) }
      }
      val open = new OpenUnit(session, database, limits, None)
      val answer = try {
        MongoFailure.driverCall(session.startTransaction(options))
        val answer = work(open)
        open.check()
        if (open.wrote) { open.expire(); open.fence() }
        answer
      } catch { case NonFatal(error) =>
        abort(session)
        // What the unit wrote is held on the server until its transaction has ended there, and the abort does not say.
        retained = open.wrote
        throw MongoFailure.classify(error, MongoFailure.Phase.Work, open.aged)
      }
      // Even if work sent no writes, MongoDB guarantees this transaction's snapshot only on majority commit.
      def retain(): Unit = {
        retained = true
        // For an empty writing unit, keep even a late kill whose answer was lost away from reused sessions.
        if (!open.wrote) session.getServerSession.markDirty()
      }
      try commit(session) catch {
        case _: InterruptedException if !open.wrote =>
          retain()
          Thread.currentThread().interrupt()
          throw MongoFailure(MongoFailure.Kind.Unavailable)
        case NonFatal(error) =>
          retain()
          val phase = if (open.wrote) MongoFailure.Phase.WriteCommit else MongoFailure.Phase.EmptyCommit
          throw MongoFailure.classify(error, phase, open.aged)
      }
      if (open.wrote) recordCommit(session)
      answer
    } finally {
      if (retained) { unsettledWrites.add(session); () }
      else MongoFailure.driverCall(session.close())
    }
  }

  /** Ends the unit's transaction without a commit, as far as the server can be told: the driver answers nothing where
    * an abort did not arrive, and what an abort fails with is no failure of the unit. */
  private def abort(session: ClientSession): Unit =
    try if (session.hasActiveTransaction) session.abortTransaction() catch { case NonFatal(_) => () }

  /** The commit. [[MongoLimits.commit]] is the server's bound of it (the transaction's `maxCommitTimeMS`): the server
    * ends a commit that runs longer, which leaves the outcome open. The client waits for the answer as long as for
    * any statement's (`statement` and `answerMargin`), and an answer that arrives says the outcome: no wait is cut at
    * the commit's bound, and a commit that the server confirms after it is committed. After a failure that the driver
    * marks as leaving the outcome open the driver asks once more by itself; the store goes on asking, the same commit
    * and never a new one, until an answer says what became of it or [[MongoLimits.commit]] has passed since the
    * commit began: such a failure then fails the unit (`outcome-unknown` if it wrote, `store-unavailable` if it only
    * read), not before that bound and later than it by what the wait for the last answer took. Any other failure of
    * the commit is told at once ([[MongoFailure.classify]]). */
  private def commit(session: ClientSession): Unit = {
    val deadline = System.nanoTime() + limits.commit.toNanos
    def asked(): Unit = try session.commitTransaction() catch {
      case error: MongoException if error.hasErrorLabel(MongoException.UNKNOWN_TRANSACTION_COMMIT_RESULT_LABEL) && System.nanoTime() < deadline =>
        Thread.sleep(MongoStore.CommitPause.toMillis)
        asked()
    }
    asked()
  }

  private def recordCommit(session: ClientSession): Unit =
    (Option(session.getOperationTime), Option(session.getClusterTime)) match {
      case (Some(operation), Some(cluster)) => committed.updateAndGet(latest => if (latest.exists(_._1.compareTo(operation) >= 0)) latest else Some((operation, cluster))); ()
      case _ => ()
    }

  /** Refuses new units and calls from the call on, those that only read with those that may write; then waits for the
    * running ones (for the writing unit, and then for the others, at most the bound of a unit and its commit), and
    * closes the connections. */
  def close(): Unit = {
    val patience = limits.unit + limits.commit
    writers.close()
    readers.close()
    writers.drain(patience)
    readers.drain(patience)
    settle()
    try MongoFailure.driverCall(readClient.close()) finally MongoFailure.driverCall(client.close())
  }
}

object MongoStore {
  /** The store's own collection, and the id of the document that holds its head: `n`, the count of committed writing
    * units, and `layout`, the number of this layout. */
  private[mongodb] val StoreCollection = "ponygirls_store"
  private[mongodb] val HeadId = "head"
  private[mongodb] val Layout = 1
  /** What one document may hold, in bytes of its BSON form: the server's `maxBsonObjectSize`, which no configuration
    * of a deployment changes. A unit that writes a larger one fails `unit-too-large`. */
  val DocumentBytes: Int = 16 * 1024 * 1024
  /** What a store on this runtime lets one unit write at the most: documents, and index entries (`_id` and every
    * element of an indexed array count). The server gives no such bound and no one answer beyond it: at a cache of
    * 1 GiB a transaction failed from about 200 000 records and index entries together, as too large, as a writer's
    * conflict at every try, or by a statement that stalled (the README, "What a unit can hold"). These are half of
    * that and less; a store counts what its units write and declares it to the unit ([[WriteUnit.admit]]), which
    * refuses `unit-too-large` beyond them. */
  val UnitDocuments: Int = 25000
  val UnitIndexEntries: Int = 100000
  private val CommitPause = 100.millis
  /** Acknowledged by a majority of the replica set, from the journal. */
  private[mongodb] val Durable: WriteConcern = WriteConcern.MAJORITY.withJournal(true)

  /** A store on the database of `endpoint`, with connections of its own, named `application` in the server's log.
    * Opening connects to nothing: the first unit does, and fails `store-unavailable` where the deployment is away.
    * `IllegalArgumentException` for an endpoint or limits that no store can have, `credential-file` for a password
    * file that cannot be read. */
  def open(endpoint: MongoEndpoint, limits: MongoLimits, application: String): MongoStore = {
    val connection = endpoint.checkedConnectionString()
    limits.validate()
    val settings = try {
      val builder = MongoClientSettings.builder().applyConnectionString(connection).applicationName(application)
        .applyToSocketSettings { socket => socket.connectTimeout(limits.connect.toMillis, TimeUnit.MILLISECONDS).readTimeout((limits.statement + limits.answerMargin).toMillis, TimeUnit.MILLISECONDS); () }
        .applyToClusterSettings { cluster => cluster.serverSelectionTimeout(limits.selection.toMillis, TimeUnit.MILLISECONDS); () }
        // A connection for the writer, each reader and each direct call, and none that waits for one beyond the selection bound.
        .applyToConnectionPoolSettings { pool => pool.maxSize(limits.readers.maxActive + 2).maxWaitTime(limits.selection.toMillis, TimeUnit.MILLISECONDS); () }
        .readPreference(ReadPreference.primary()).readConcern(ReadConcern.MAJORITY).writeConcern(Durable).retryWrites(true).retryReads(true)
      endpoint.login.foreach { who =>
        val password = endpoint.password(who)
        try builder.credential(MongoCredential.createScramSha256Credential(who.user, who.source, password)) finally java.util.Arrays.fill(password, '\u0000')
      }
      builder.build()
    } catch {
      case failure: RuntimeFailure => throw failure
      case NonFatal(_) => throw new IllegalArgumentException("invalid MongoDB client settings")
    }
    MongoFailure.driverCall {
      val client = MongoClients.create(settings)
      // Retry policy is a client setting in the sync driver, not a session or collection setting.
      try {
        val readClient = MongoClients.create(MongoClientSettings.builder(settings).retryReads(false).maxAdaptiveRetries(0).build())
        new MongoStore(client, client.getDatabase(endpoint.database), readClient, limits)
      } catch { case NonFatal(error) => client.close(); throw error }
    }
  }
  def resource(endpoint: MongoEndpoint, limits: MongoLimits, application: String): Resource[IO, MongoStore] =
    Resource.make(IO.blocking(open(endpoint, limits, application)))(store => IO.blocking(store.close()))
}

/** An index of a collection as a start declares it: its key document, whether its keys are unique, and its name. */
final case class Index(name: String, keys: Bson, unique: Boolean)

/** Calls on the store's database outside any unit, for the layout alone: the store's head where the database has
  * none, and collections and indexes, by statements that leave what exists as it is. No call writes a document
  * beside that head: every other document of a store is written by a unit, so none exists that no unit's order
  * knows. A call is atomic with nothing; each is acknowledged as a unit's commit is (a majority, from the journal)
  * and can be made again as it is. */
final class Direct private[mongodb] (store: MongoStore, database: MongoDatabase) {
  private def call[A](work: => A): A = store.outside(work)
  private def collection(name: String): MongoCollection[BsonDocument] = database.getCollection(name, classOf[BsonDocument]).withWriteConcern(MongoStore.Durable)

  /** Lays the database out as a store: its head, at 0, where it has none. A database that is a store is left as it
    * is; one whose layout is another release's is refused, `store-layout`. Units need it: a writing unit on a
    * database without the head fails `store-layout`. */
  def prepare(): Unit = call {
    val head = collection(MongoStore.StoreCollection)
    head.updateOne(Filters.eq("_id", MongoStore.HeadId), new BsonDocument("$setOnInsert", new BsonDocument("n", new BsonInt64(0L)).append("layout", new BsonInt32(MongoStore.Layout))), new UpdateOptions().upsert(true))
    val stored = Option(head.find(Filters.eq("_id", MongoStore.HeadId)).first()).getOrElse(throw MongoFailure(MongoFailure.Kind.Layout))
    if (Stored(MongoStore.StoreCollection, stored).int("layout") != MongoStore.Layout) throw MongoFailure(MongoFailure.Kind.Layout)
  }
  /** Whether [[prepare]] has laid the database out. */
  def prepared: Boolean = call(collection(MongoStore.StoreCollection).find(Filters.eq("_id", MongoStore.HeadId)).first() != null)
  /** The collection `name` with `indexes`, made where they are missing. An index of one of the names that exists
    * with other keys or another uniqueness is refused by the server (`store-fault`), never replaced. Only ascending
    * and descending field indexes on non-positional paths, including compound and multikey indexes, are supported.
    * Other kinds and paths with a numeric component are refused before any part of the layout is installed.
    *
    * A collection that exists with a collation of its own is refused, `store-layout`, and no index of it is made:
    * every store on this runtime compares its keys as their bytes, which is the server's simple collation, and under
    * another one two keys that differ can be one document's. The options of a collection are asked for only where
    * the server answers that the collection exists (`NamespaceExists`). MongoDB 8.3 answers so of a collection that
    * exists with other options than these statements give one, and not of one that a store made: such a collection
    * costs no statement more. */
  def ensure(name: String, indexes: Seq[Index]): Unit = call {
    val models = indexes.iterator.map { index =>
      val keys = index.keys.toBsonDocument(classOf[BsonDocument], database.getCodecRegistry)
      IndexEntries.requireSupported(keys)
      new IndexModel(keys, new com.mongodb.client.model.IndexOptions().name(index.name).unique(index.unique))
    }.toVector
    try database.createCollection(name) catch { case exists: MongoCommandException if exists.getErrorCode == Direct.NamespaceExists =>
      if (collated(name)) throw MongoFailure(MongoFailure.Kind.Layout, None, Some(new IllegalStateException(s"the collection $name was made with a collation of its own")))
    }
    if (models.nonEmpty) collection(name).createIndexes(models.asJava)
    ()
  }
  /** Whether the collection `name` exists with a collation of its own, as the server lists its options. */
  private def collated(name: String): Boolean =
    Option(database.listCollections(classOf[BsonDocument]).filter(Filters.eq("name", name)).first()).exists(_.getDocument("options").containsKey("collation"))
}
object Direct {
  private val NamespaceExists = 48
}
