package ponygirls.mongodb

import com.mongodb.{MongoBulkWriteException, MongoCommandException, MongoException, MongoExecutionTimeoutException, MongoInterruptedException, MongoNodeIsRecoveringException,
  MongoNotPrimaryException, MongoOperationTimeoutException, MongoSocketException, MongoTimeoutException, MongoWriteException}
import org.bson.{BSONException, BsonMaximumSizeExceededException}
import ponygirls.storage.{StorageFailure, StorageFailureClass}
import scala.jdk.CollectionConverters.*
import scala.util.control.NonFatal

/** A failure of a store on MongoDB that the stores' common vocabulary has no class for: a fixed code and, where the
  * server named one, its error code. Its message is the fixed code. Driver failures never retain the driver's text
  * or cause, which can include connection settings or document values. `origin` is for runtime-authored diagnostics.
  *
  * What a unit of a [[MongoStore]] fails with:
  *  - what its `work` threw that is no failure of the driver: such a unit commits nothing;
  *  - a `ponygirls.storage.StorageFailure` of one of the four classes every storage port names, with the guarantee of
  *    its class ([[MongoFailure.classify]] says when the store raises each);
  *  - a [[MongoFailure]], the store's own: `store-unavailable`, `store-fault`, `store-layout`, `stored-row` ([[Kind]]).
  *    After each of them nothing of the unit exists;
  *  - the runtime's `RuntimeFailure`, from the writers' queue and the readers' admission: `admission-full`,
  *    `admission-timeout`, `runtime-closed` (the unit did not start); or `batch-write-not-supported-in-attempt`
  *    (the unit cannot commit). */
final case class MongoFailure(kind: MongoFailure.Kind, server: Option[Int], origin: Option[Throwable]) extends RuntimeException(kind.code, origin.orNull) {
  def code: String = kind.code
}
object MongoFailure {
  enum Kind(val code: String) {
    /** The deployment could not be reached, has no primary now, the connection was lost before the unit's commit
      * was sent, or a read's snapshot could not be confirmed. Nothing of the unit exists and no read result was
      * returned; the same call can be made again, later. */
    case Unavailable extends Kind("store-unavailable")
    /** The server refused a statement for a reason that a repeat does not change (a rule of the server, a missing
      * privilege, a duplicate of a unique key that the unit's adapter did not look for), or the driver failed
      * otherwise. Nothing of the unit exists. */
    case Fault extends Kind("store-fault")
    /** The database is not laid out as a store: no call of [[Direct.prepare]] has ended on it, its layout is not one
      * this release reads, or a collection that a store is to have exists with a collation of its own
      * ([[Direct.ensure]]). Waiting does not change it. */
    case Layout extends Kind("store-layout")
    /** A stored document is not what its adapter writes: a field is missing or of another type. Never read as a
      * default. */
    case StoredRow extends Kind("stored-row")
  }
  def apply(kind: Kind): MongoFailure = MongoFailure(kind, None, None)
  /** The failure for a stored document of `collection` whose field `field` cannot be read. The message names both,
    * which are the adapter's own words, and nothing of the document. */
  def stored(collection: String, field: String): MongoFailure =
    MongoFailure(Kind.StoredRow, None, Some(new IllegalStateException(s"a stored document of $collection cannot be read at $field")))

  /** Where in a unit a failure arose: at a statement before the commit was sent, or at the commit. */
  private[mongodb] enum Phase { case Work, SnapshotRead, WriteCommit, EmptyCommit }

  private val TransactionTooLarge = 388
  private val DocumentTooLarge = Set(10334, 17419, 17420)
  private[mongodb] val TimeLimit = 50
  // Server 8.3 adds this context to MaxTimeMSExpired in waitUntilMajorityOpTime, but supplies no separate code.
  private val WaitingForSnapshot = "Error waiting for snapshot not less than "
  private val SnapshotErrors = Set(134, 239, 246) // ReadConcernMajorityNotAvailableYet, SnapshotTooOld, SnapshotUnavailable
  /** The server interrupted a statement because its transaction outlived the server's bound of a transaction. */
  private val TransactionLifetime = 290
  /** The server's codes for a member that is no primary now, is shutting down or cannot be reached. */
  private val Away = Set(6, 7, 89, 91, 189, 262, 9001, 10107, 11600, 11602, 13435, 13436)

  private def serverCodes(error: Throwable): List[Int] = error match {
    case bulk: MongoBulkWriteException => bulk.getWriteErrors.asScala.toList.map(_.getCode) ++ Option(bulk.getWriteConcernError).map(_.getCode)
    case write: MongoWriteException => List(write.getError.getCode)
    case command: MongoCommandException => List(command.getErrorCode)
    case mongo: MongoException => List(mongo.getCode)
    case _ => Nil
  }

  /** A call into the driver alone, where even an exception of an otherwise unrecognised type is a driver failure. */
  private[mongodb] def driverCall[A](work: => A): A = try work catch {
    case NonFatal(error) =>
      val failure = classify(error, Phase.Work, aged = false)
      throw (if (failure eq error) MongoFailure(Kind.Fault) else failure)
  }

  /** What a caller is told for `error`, which a statement of a unit or its commit threw. `aged`: the unit was older
    * than its bound when it failed.
    *
    * | The driver's failure | Told |
    * |---|---|
    * | no failure of the driver (what the unit's `work` threw) | itself |
    * | a document beyond the server's 16 MiB, or a transaction beyond what the server's cache takes (code 388) | `unit-too-large` |
    * | a statement that the server ended at its time bound (code 50), or interrupted because its transaction outlived the server's bound of a transaction (code 290) | `unit-too-long` |
    * | at the commit of a unit that wrote, a failure after which the server may have committed (the driver's label `UnknownTransactionCommitResult`) | `outcome-unknown` |
    * | at the commit of a writing unit that sent no writes, an open outcome, a timeout, a connection failure, or the server asks for the transaction again | `store-unavailable`: no result, no writes, and the same unit can be made again |
    * | any other failure at an empty writing commit | `store-fault` |
    * | a snapshot that is unavailable (codes 134, 239, 246), or a timeout waiting for the requested snapshot | `store-unavailable` |
    * | a connection that failed or timed out, no primary within the selection bound, a member that is shutting down or stepping down | `store-unavailable` |
    * | the server ended the transaction and asks for it again (the driver's label `TransientTransactionError`: another writer changed a document this unit writes, or holds it; the transaction outlived the server's bound; the server rolled the transaction back to free its cache, code 112 as a writer's conflict) | `unit-too-long` for a unit older than its bound, else `conflict-with-writer` |
    * | anything else | `store-fault` |
    *
    * At a writing unit's commit, unclassified failures also leave the outcome unknown (the commit was sent).
    *
    * A unit that writes more than the server's cache lets one transaction hold is not always told `unit-too-large`:
    * the server answers code 388 only for a transaction that holds most of what its cache has to free, and otherwise
    * rolls it back with a writer's conflict's code, each time it is made again, or stalls it up to its bound of a
    * transaction. A store keeps its units below that by what it puts into them (the README, "What a unit can hold"). */
  private[mongodb] def classify(failure: Throwable, phase: Phase, aged: Boolean): Throwable = {
    val error = failure match {
      case timeout: MongoOperationTimeoutException if phase == Phase.SnapshotRead => timeout.getCause match {
        case server: MongoExecutionTimeoutException => server
        case _ => timeout
      }
      case other => other
    }
    val codes = serverCodes(error)
    def common(failureClass: StorageFailureClass): StorageFailure = StorageFailure(failureClass, None)
    def labelled(label: String): Boolean = error match { case mongo: MongoException => mongo.hasErrorLabel(label); case _ => false }
    def unknown: Boolean = phase == Phase.WriteCommit && !labelled(MongoException.TRANSIENT_TRANSACTION_ERROR_LABEL)
    def timedOut(mongo: MongoException): Boolean = mongo.isInstanceOf[MongoExecutionTimeoutException] || codes.contains(TimeLimit) || codes.contains(TransactionLifetime)
    def unavailable: MongoFailure = MongoFailure(Kind.Unavailable, codes.headOption.filter(_ > 0), None)
    if (phase == Phase.EmptyCommit) error match {
      case mongo: MongoException if labelled(MongoException.UNKNOWN_TRANSACTION_COMMIT_RESULT_LABEL) ||
        labelled(MongoException.TRANSIENT_TRANSACTION_ERROR_LABEL) || timedOut(mongo) || away(mongo, codes) => unavailable
      case _ => MongoFailure(Kind.Fault, codes.headOption.filter(_ > 0), None)
    } else error match {
      case mongo: MongoException if phase == Phase.SnapshotRead && (codes.exists(SnapshotErrors) ||
        (codes.contains(TimeLimit) && Option(mongo.getMessage).exists(_.startsWith(WaitingForSnapshot)))) => unavailable
      case _: BsonMaximumSizeExceededException => if (phase == Phase.WriteCommit) common(StorageFailureClass.OutcomeUnknown) else common(StorageFailureClass.UnitTooLarge)
      case mongo: MongoException =>
        if (labelled(MongoException.UNKNOWN_TRANSACTION_COMMIT_RESULT_LABEL)) common(StorageFailureClass.OutcomeUnknown)
        else if (codes.exists(code => code == TransactionTooLarge || DocumentTooLarge(code))) { if (unknown) common(StorageFailureClass.OutcomeUnknown) else common(StorageFailureClass.UnitTooLarge) }
        else if (timedOut(mongo)) { if (unknown) common(StorageFailureClass.OutcomeUnknown) else common(StorageFailureClass.UnitTooLong) }
        else if (away(mongo, codes)) { if (unknown) common(StorageFailureClass.OutcomeUnknown) else unavailable }
        else if (labelled(MongoException.TRANSIENT_TRANSACTION_ERROR_LABEL)) common(if (aged) StorageFailureClass.UnitTooLong else StorageFailureClass.ConflictWithWriter)
        else if (phase == Phase.WriteCommit) common(StorageFailureClass.OutcomeUnknown)
        else MongoFailure(Kind.Fault, codes.headOption.filter(_ > 0), None)
      case _: BSONException => if (phase == Phase.WriteCommit) common(StorageFailureClass.OutcomeUnknown) else MongoFailure(Kind.Fault)
      case other => if (phase == Phase.WriteCommit) common(StorageFailureClass.OutcomeUnknown) else other
    }
  }

  private def away(error: MongoException, codes: List[Int]): Boolean = error match {
    case _: MongoSocketException | _: MongoTimeoutException | _: MongoNotPrimaryException | _: MongoNodeIsRecoveringException | _: MongoInterruptedException => true
    case _ => codes.exists(Away)
  }
}
