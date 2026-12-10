package ponygirls.mongodb

import com.mongodb.{ConnectionString, MongoSocketException}
import com.mongodb.client.{MongoClient, MongoClients}
import java.util.concurrent.{CompletableFuture, TimeUnit}
import org.bson.BsonDocument
import ponygirls.storage.{StorageFailure, StorageFailureClass}
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.util.control.NonFatal

/** Snapshot reads while a primary has a write that neither secondary has applied. */
class MongoReadDurabilitySuite extends ServerSuite {
  private val CommitBound = 2.seconds
  private val ElectionBound = 30.seconds
  private val ReaderLimits = ServerSuite.Limits.copy(commit = CommitBound, statement = 3.seconds, answerMargin = 1.second)
  private val ReplicationBound = 8.seconds
  private val StopFetching = "stopReplProducer"
  private val InjectFault = "failCommand"
  private val ReaderApp = "ponygirls-read-durability-test"
  private val InterruptPoll = 1.milli
  private val MonitorPoll = 500.millis
  private val InternalError = 1
  private val MaxTimeMSExpired = 50
  private val Collection = "checkpoints"
  private val Id = "checkpoint"

  private def checkpoint(version: Int): BsonDocument = Doc("_id" -> Doc.text(Id), "version" -> Doc.int(version))
  private def version(unit: ReadUnit): Int = unit.in(Collection).get(Id).get.getInt32("version").getValue

  private def admin(client: MongoClient, fields: (String, org.bson.BsonValue)*): BsonDocument =
    client.getDatabase("admin").runCommand(Doc(fields*), classOf[BsonDocument])

  private def isPrimary(client: MongoClient): Boolean = admin(client, "hello" -> Doc.int(1)).getBoolean("isWritablePrimary").getValue

  private def withMembers[A](db: TestDatabase)(work: (MongoClient, Vector[MongoClient]) => A): A = {
    val connection = new ConnectionString(db.server.uri)
    val hosts = connection.getHosts.asScala.toVector
    assertEquals(hosts.distinct.size, 3, "this suite requires the owned three-member fixture")
    assert(hosts.forall(_.matches("127\\.0\\.0\\.1:[0-9]+")))
    val name = connection.getRequiredReplicaSetName
    val members = hosts.map(host => MongoClients.create(s"mongodb://$host/?replicaSet=$name&directConnection=true&serverSelectionTimeoutMS=2000&socketTimeoutMS=10000"))
    try {
      val (primaries, secondaries) = members.partition(isPrimary)
      assertEquals(primaries.size, 1)
      work(primaries.head, secondaries)
    } finally members.foreach(_.close())
  }

  private def withPrimaryReader[A](db: TestDatabase, primary: MongoClient)(work: MongoStore => A): A = {
    val host = admin(primary, "hello" -> Doc.int(1)).getString("me").getValue
    val connection = new ConnectionString(db.server.uri)
    assert(connection.getHosts.contains(host))
    val set = connection.getRequiredReplicaSetName
    // A commit timeout can invalidate the driver's server description even if the primary never changed.
    val uri = s"mongodb://$host/?replicaSet=$set&directConnection=true&serverMonitoringMode=poll&heartbeatFrequencyMS=${MonitorPoll.toMillis}"
    val endpoint = MongoEndpoint(uri, db.name, None)
    val reader = MongoStore.open(endpoint, ReaderLimits, ReaderApp)
    try work(reader) finally reader.close()
  }

  private def withUnreplicatedCheckpoint[A](db: TestDatabase, primary: MongoClient, secondaries: Vector[MongoClient])(work: => A): A = {
    val writer = db.store(ServerSuite.Limits.copy(commit = CommitBound))
    writer.direct.prepare()
    writer.direct.ensure(Collection, Seq.empty)
    writer.write(_.in(Collection).insert(checkpoint(1)))
    // fsyncLock alone leaves oplog entries in the secondaries' fetch buffers. Stop fetching, not just applying.
    def paused(rest: List[MongoClient])(run: => A): A = rest match {
      case member :: more =>
        val enabled = admin(member, "configureFailPoint" -> Doc.text(StopFetching), "mode" -> Doc.text("alwaysOn"))
        try {
          admin(member, "waitForFailPoint" -> Doc.text(StopFetching),
            "timesEntered" -> Doc.long(enabled.getNumber("count").longValue + 1), "maxTimeMS" -> Doc.long(ReplicationBound.toMillis))
          paused(more)(run)
        } finally admin(member, "configureFailPoint" -> Doc.text(StopFetching), "mode" -> Doc.text("off"))
      case Nil => run
    }
    paused(secondaries.toList) {
      val started = System.nanoTime()
      val failed = intercept[StorageFailure](writer.write(_.in(Collection).put(checkpoint(2))))
      val elapsed = (System.nanoTime() - started).nanos
      assertEquals(failed.failureClass, StorageFailureClass.OutcomeUnknown)
      assert(elapsed >= CommitBound, s"writer failed before the commit bound: $elapsed")
      assert(isPrimary(primary))
      val local = primary.getDatabase(db.name).getCollection(Collection, classOf[BsonDocument]).find().first()
      assertEquals(Stored(Collection, local).int("version"), 2)
      work
    }
  }

  private def answer(reader: MongoStore): Either[String, Int] = {
    var snapshot = Option.empty[Int]
    try Right(reader.read { unit =>
      val found = version(unit)
      snapshot = Some(found)
      found
    }) catch { case unavailable: MongoFailure =>
      assertEquals(snapshot, Some(2), "failure must be from confirming the snapshot, not from reading it")
      assertEquals(unavailable.server, Some(MaxTimeMSExpired), "the primary must time out waiting for the majority")
      Left(unavailable.code)
    }
  }

  database.test("a read cannot return a checkpoint before a majority confirms it") { db =>
    withMembers(db) { (primary, secondaries) =>
      // This case keeps its primary: exclude topology rediscovery from the same reader's recovery.
      withPrimaryReader(db, primary) { reader =>
        val writtenAt = withUnreplicatedCheckpoint(db, primary, secondaries) {
          assertEquals(answer(reader), Left("store-unavailable"))
          admin(primary, "replSetGetStatus" -> Doc.int(1)).getDocument("optimes").getDocument("appliedOpTime").getTimestamp("ts")
        }
        // Turning the failpoint off resumes fetching; it does not wait for the majority to catch up.
        primary.getDatabase(db.name).runCommand(Doc("find" -> Doc.text(Collection),
          "readConcern" -> Doc("level" -> Doc.text("majority"), "afterClusterTime" -> writtenAt),
          "maxTimeMS" -> Doc.long(ReplicationBound.toMillis)))
        assertEquals(reader.read(version), 2)
      }
    }
  }

  database.test("interrupting the wait to retry an open read commit retains its session and reports an unconfirmed read") { db =>
    val writer = db.store()
    writer.direct.ensure(Collection, Seq.empty)
    writer.write(_.in(Collection).insert(checkpoint(1)))
    withMembers(db) { (primary, _) =>
      withPrimaryReader(db, primary) { reader =>
        assertEquals(reader.read(version), 1)
        admin(primary, "configureFailPoint" -> Doc.text(InjectFault), "mode" -> Doc.text("alwaysOn"), "data" -> Doc(
          "appName" -> Doc.text(ReaderApp), "failCommands" -> Doc.texts(List("commitTransaction")), "errorCode" -> Doc.int(InternalError),
          "errorLabels" -> Doc.texts(List(com.mongodb.MongoException.UNKNOWN_TRANSACTION_COMMIT_RESULT_LABEL))))
        try {
          val result = new CompletableFuture[(Either[Throwable, Int], Boolean)]()
          val worker = new Thread(() => {
            val answer = try Right(reader.read(version)) catch {
              case error: InterruptedException => Left(error)
              case NonFatal(error) => Left(error)
            }
            result.complete(answer -> Thread.currentThread().isInterrupted)
            ()
          })
          worker.setDaemon(true)
          worker.start()
          try {
            // Interrupt only the retry pause, not a command in the driver or the work callback.
            def pausing: Boolean = {
              val frames = worker.getStackTrace
              frames.exists(frame => frame.getClassName == "java.lang.Thread" && frame.getMethodName == "sleep") &&
                frames.exists(frame => frame.getClassName == classOf[MongoStore].getName && frame.getMethodName.startsWith("asked"))
            }
            val deadline = System.nanoTime() + CommitBound.toNanos
            var waiting = pausing
            while (!waiting && !result.isDone && System.nanoTime() < deadline) {
              Thread.sleep(InterruptPoll.toMillis)
              waiting = pausing
            }
            assert(waiting, "the commit must be waiting to retry")
            worker.interrupt()
            val (completed, interrupted) = result.get(CommitBound.toMillis, TimeUnit.MILLISECONDS)
            assertEquals(completed, Left(MongoFailure(MongoFailure.Kind.Unavailable)))
            assert(interrupted)
          } finally worker.join(CommitBound.toMillis)
        } finally admin(primary, "configureFailPoint" -> Doc.text(InjectFault), "mode" -> Doc.text("off"))
        val before = db.ran("killSessions")
        assertEquals(reader.read(version), 1)
        assertEquals(db.ran("killSessions") - before, 1L)
      }
    }
  }

  database.test("a reading unit gives out no checkpoint that a new primary loses") { db =>
    val observed = withMembers(db) { (primary, secondaries) =>
      withUnreplicatedCheckpoint(db, primary, secondaries) {
        val before = answer(db.store(ReaderLimits))
        // Stop only the primary from the marker-checked fixture, before either secondary starts fetching again.
        try admin(primary, "shutdown" -> Doc.int(1), "force" -> Doc.flag(true), "timeoutSecs" -> Doc.int(0))
        catch { case _: MongoSocketException => () }
        before
      }
    }
    val after = db.store(ServerSuite.Limits.copy(selection = ElectionBound)).read(version)
    assertEquals(after, 1)
    assertEquals(observed, Left("store-unavailable"), s"new primary returned checkpoint $after")
  }
}
