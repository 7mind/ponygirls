package ponygirls.mongodb

import com.mongodb.ClientSessionOptions
import com.mongodb.client.{ClientSession, MongoClient, MongoDatabase}
import java.util.concurrent.TimeUnit.MILLISECONDS
import org.bson.{BsonArray, BsonDocument, BsonTimestamp}
import ponygirls.storage.{StorageFailure, StorageFailureClass}
import scala.concurrent.duration.*
import scala.util.control.NonFatal

/** Owns a reading unit's snapshot session. The driver fixes atClusterTime from its first command's reply. */
private[mongodb] final class Snapshot(client: MongoClient, database: MongoDatabase, floor: Option[(BsonTimestamp, BsonDocument)]) extends AutoCloseable {
  private val options = ClientSessionOptions.builder().snapshot(true).build()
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
    if (current.getSnapshotTimestamp != null) run(current, millis)
    else {
      val deadline = System.nanoTime() + millis.millis.toNanos
      def left(): Long = (deadline - System.nanoTime()).nanos.toMillis
      def remaining(): Long = {
        val available = left()
        if (available <= 0) throw StorageFailure(StorageFailureClass.UnitTooLong, None)
        available
      }
      val initial = run(current, millis)
      val answer = if (current.getSnapshotTimestamp != null) Some(initial) else {
        // A successful reply (e.g. find on a missing namespace) can omit the time. Select it with a
        // collectionless aggregate, then repeat the first statement: the omitted time is not evidence.
        discard(initial)
        database.aggregate(current, java.util.List.of(Snapshot.literal), classOf[BsonDocument]).maxTime(remaining(), MILLISECONDS).first()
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
          try run(current, available) catch { case NonFatal(error) =>
            throw MongoFailure.classify(error, MongoFailure.Phase.SnapshotFloor, aged = false)
          }
        case _ => answer.getOrElse(run(current, remaining()))
      }
    }
  }
}

private[mongodb] object Snapshot {
  def literal: BsonDocument = new BsonDocument("$documents", new BsonArray(java.util.List.of(new BsonDocument())))
}
