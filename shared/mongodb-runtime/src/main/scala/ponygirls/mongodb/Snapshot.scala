package ponygirls.mongodb

import com.mongodb.{ClientSessionOptions, MongoExecutionTimeoutException, ServerAddress, TransactionOptions}
import com.mongodb.client.{ClientSession, MongoClient, MongoDatabase, TransactionBody}
import com.mongodb.internal.{TimeoutContext, TimeoutSettings}
import com.mongodb.internal.observability.micrometer.TransactionSpan
import com.mongodb.internal.time.Timeout
import com.mongodb.session.ServerSession
import java.util.concurrent.TimeUnit.MILLISECONDS
import java.util.function.LongConsumer
import org.bson.{BsonArray, BsonDocument, BsonTimestamp}
import ponygirls.storage.{StorageFailure, StorageFailureClass}
import scala.concurrent.duration.*
import scala.util.control.NonFatal

/** Owns a reading unit's snapshot session. The driver fixes atClusterTime from its first command's reply. */
private[mongodb] final class Snapshot(client: MongoClient, database: MongoDatabase, limits: MongoLimits, floor: Option[(BsonTimestamp, BsonDocument)]) extends AutoCloseable {
  private val options = ClientSessionOptions.builder().snapshot(true).build()
  private val clientBoundMillis = {
    val socketBound = (limits.statement + limits.answerMargin).toMillis
    Option(database.getTimeout(MILLISECONDS)).map(_.longValue()).filter(_ > 0).fold(socketBound)(timeout => math.min(socketBound, timeout))
  }
  private var current = start()
  private var failed = Option.empty[Throwable]
  def session: ClientSession = current
  private def start(): ClientSession = MongoFailure.driverCall(client.startSession(options))
  def close(): Unit = MongoFailure.driverCall(current.close())
  def check(): Unit = failed.foreach(throw _)

  def call[A](work: => A): A = {
    check()
    try work catch { case NonFatal(error) => failed = Some(error); throw error }
  }

  def statement[A](bound: => Long)(run: (ClientSession, Long) => A)(discard: A => Unit): A = call {
    val millis = bound
    val started = System.nanoTime()
    val deadline = started + millis.millis.toNanos
    val clientMillis = math.min(millis + limits.answerMargin.toMillis, clientBoundMillis)
    val clientDeadline = started + clientMillis.millis.toNanos
    def sent[B](serverMillis: Long, serverDeadline: Option[Long])(work: (ClientSession, Long) => B)(abandon: B => Unit): B = {
      val timeout = new SnapshotTimeout(limits, clientDeadline, serverMillis, serverDeadline, 0)
      val answer = work(new TimedSnapshotSession(current, timeout), serverMillis)
      if (clientDeadline - System.nanoTime() <= 0) {
        abandon(answer)
        throw MongoFailure(MongoFailure.Kind.Unavailable)
      }
      answer
    }
    if (current.getSnapshotTimestamp != null) sent(millis, None)(run)(discard)
    else {
      def left(): Long = (deadline - System.nanoTime()).nanos.toMillis
      def remaining(): Long = {
        val available = left()
        if (available <= 0) throw StorageFailure(StorageFailureClass.UnitTooLong, None)
        available
      }
      val initial = sent(millis, None)(run)(discard)
      val answer = if (current.getSnapshotTimestamp != null) Some(initial) else {
        // A successful reply (e.g. find on a missing namespace) can omit the time. Select it with a
        // collectionless aggregate, then repeat the first statement: the omitted time is not evidence.
        discard(initial)
        sent(remaining(), Some(deadline)) { (session, serverMillis) =>
          database.aggregate(session, java.util.List.of(Snapshot.literal), classOf[BsonDocument]).maxTime(serverMillis, MILLISECONDS).first()
        }(_ => ())
        if (current.getSnapshotTimestamp == null) throw MongoFailure(MongoFailure.Kind.Fault, None,
          Some(new IllegalStateException("snapshot selection returned no atClusterTime")))
        None
      }
      floor match {
        case Some((operation, cluster)) if current.getSnapshotTimestamp.compareTo(operation) < 0 =>
          // Nothing has been exposed yet. The driver will not change a session's snapshot time. Use a new
          // session at the already confirmed commit and let the member wait for it within the same bound.
          answer.foreach(discard)
          close()
          current = start()
          MongoFailure.driverCall { current.advanceClusterTime(cluster); current.setSnapshotTimestamp(operation) }
          val available = left()
          if (available <= 0) throw MongoFailure(MongoFailure.Kind.Unavailable)
          sent(available, Some(deadline))(run)(discard)
        case _ => answer.getOrElse(sent(remaining(), Some(deadline))(run)(discard))
      }
    }
  }
}

private[mongodb] object Snapshot {
  def literal: BsonDocument = new BsonDocument("$documents", new BsonArray(java.util.List.of(new BsonDocument())))
}

/** CSOT's server bound is normally its client deadline minus the RTT. Retain the independent read budget;
  * cursor cleanup may use what is left, but must not start a new client wait before a repeat. */
private final class SnapshotTimeout(limits: MongoLimits, deadline: Long, maxTime: Long, serverDeadline: Option[Long], rtt: Long)
    extends TimeoutContext(SnapshotTimeout.settings(limits, deadline)) {
  override def timeoutIncludingRoundTrip(): Timeout = getTimeout.shortenBy(rtt, MILLISECONDS)
  override def withMinRoundTripTime(millis: Long): TimeoutContext = new SnapshotTimeout(limits, deadline, maxTime, serverDeadline, millis)
  override def withMaxTimeOverride(millis: Long): TimeoutContext = new SnapshotTimeout(limits, deadline, millis, None, rtt)
  override def withNewlyStartedTimeout(): TimeoutContext = this
  override def withDefaultMaxTime(): TimeoutContext = this
  override def runMaxTimeMS(consume: LongConsumer): Unit = if (maxTime > 0) {
    super.runMaxTimeMS { client =>
      val server = serverDeadline.fold(maxTime)(end => math.min(maxTime, SnapshotTimeout.left(end)))
      if (server <= 0) throw new MongoExecutionTimeoutException(MongoFailure.TimeLimit, "snapshot statement exceeded its server budget")
      consume.accept(math.min(client, server))
    }
  }
}
private object SnapshotTimeout {
  def left(deadline: Long): Long = (deadline - System.nanoTime()).nanos.toMillis
  def settings(limits: MongoLimits, deadline: Long): TimeoutSettings = {
    val millis = left(deadline)
    if (millis <= 0) throw TimeoutContext.createMongoTimeoutException(TimeoutContext.DEFAULT_TIMEOUT_MESSAGE)
    new TimeoutSettings(limits.selection.toMillis, limits.connect.toMillis, millis, java.lang.Long.valueOf(millis), limits.selection.toMillis)
  }
}

/** The pinned sync driver normally makes CSOT override maxTimeMS. Supply its operation context on the session to
  * retain an independent server cap while using one absolute client timeout. All session state remains the driver's.
  */
private final class TimedSnapshotSession(underlying: ClientSession, timeout: TimeoutContext) extends ClientSession {
  override def getTimeoutContext(): TimeoutContext = timeout
  override def getPinnedServerAddress(): ServerAddress = underlying.getPinnedServerAddress
  override def getTransactionContext(): Object = underlying.getTransactionContext
  override def setTransactionContext(address: ServerAddress, context: Object): Unit = underlying.setTransactionContext(address, context)
  override def clearTransactionContext(): Unit = underlying.clearTransactionContext()
  override def getRecoveryToken(): BsonDocument = underlying.getRecoveryToken
  override def setRecoveryToken(token: BsonDocument): Unit = underlying.setRecoveryToken(token)
  override def getOptions(): ClientSessionOptions = underlying.getOptions
  override def isCausallyConsistent(): Boolean = underlying.isCausallyConsistent
  override def getOriginator(): Object = underlying.getOriginator
  override def getServerSession(): ServerSession = underlying.getServerSession
  override def getOperationTime(): BsonTimestamp = underlying.getOperationTime
  override def advanceOperationTime(time: BsonTimestamp): Unit = underlying.advanceOperationTime(time)
  override def advanceClusterTime(time: BsonDocument): Unit = underlying.advanceClusterTime(time)
  override def setSnapshotTimestamp(time: BsonTimestamp): Unit = underlying.setSnapshotTimestamp(time)
  override def getSnapshotTimestamp(): BsonTimestamp = underlying.getSnapshotTimestamp
  override def getClusterTime(): BsonDocument = underlying.getClusterTime
  override def getOverloadRetryPolicyState(): Object = underlying.getOverloadRetryPolicyState
  override def close(): Unit = underlying.close()
  override def hasActiveTransaction(): Boolean = underlying.hasActiveTransaction
  override def notifyMessageSent(): Boolean = underlying.notifyMessageSent()
  override def notifyOperationInitiated(operation: Object): Unit = underlying.notifyOperationInitiated(operation)
  override def getTransactionOptions(): TransactionOptions = underlying.getTransactionOptions
  override def startTransaction(): Unit = underlying.startTransaction()
  override def startTransaction(options: TransactionOptions): Unit = underlying.startTransaction(options)
  override def commitTransaction(): Unit = underlying.commitTransaction()
  override def abortTransaction(): Unit = underlying.abortTransaction()
  override def withTransaction[A](body: TransactionBody[A]): A = underlying.withTransaction(body)
  override def withTransaction[A](body: TransactionBody[A], options: TransactionOptions): A = underlying.withTransaction(body, options)
  override def getTransactionSpan(): TransactionSpan = underlying.getTransactionSpan
}
