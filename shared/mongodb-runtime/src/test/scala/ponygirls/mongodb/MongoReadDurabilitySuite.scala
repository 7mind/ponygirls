package ponygirls.mongodb

import com.mongodb.{ConnectionString, MongoSocketException, ReadPreference}
import com.mongodb.client.{ClientSession, MongoClient, MongoClients}
import com.mongodb.client.model.Filters
import java.util.concurrent.TimeUnit.MILLISECONDS
import org.bson.BsonDocument
import ponygirls.storage.{StorageFailure, StorageFailureClass}
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*

/** Snapshot reads while a primary has a write that neither secondary has applied. */
class MongoReadDurabilitySuite extends ServerSuite {
  private val CommitBound = 2.seconds
  private val ElectionBound = 30.seconds
  private val ReaderLimits = ServerSuite.Limits.copy(commit = CommitBound, statement = 3.seconds, answerMargin = 1.second)
  private val ReplicationBound = 8.seconds
  private val StopFetching = "stopReplProducer"
  private val ReaderApp = "ponygirls-read-durability-test"
  private val MonitorPoll = 500.millis
  private val Collection = "checkpoints"
  private val Id = "checkpoint"

  private def classified[A](read: => A): A = try read catch {
    case scala.util.control.NonFatal(error) => throw MongoFailure.classify(error, MongoFailure.Phase.SnapshotRead, aged = false)
  }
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
    val uri = s"mongodb://$host/?replicaSet=$set&directConnection=true&serverMonitoringMode=poll&heartbeatFrequencyMS=${MonitorPoll.toMillis}"
    val endpoint = MongoEndpoint(uri, db.name, None)
    val reader = MongoStore.open(endpoint, ReaderLimits, ReaderApp)
    try work(reader) finally reader.close()
  }

  private def withUnreplicatedCheckpoint[A](db: TestDatabase, writer: MongoStore, primary: MongoClient, secondaries: Vector[MongoClient])(work: => A): A = {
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

  database.test("a snapshot below the confirmed floor waits within the statement bound and exposes no older answer") { db =>
    withMembers(db) { (primary, secondaries) =>
      val secondary = secondaries.head
      val points = primary.getDatabase(db.name).getCollection(Collection, classOf[BsonDocument]).withWriteConcern(MongoStore.Durable)
      val readPoints = secondary.getDatabase(db.name).getCollection(Collection, classOf[BsonDocument]).withReadPreference(ReadPreference.secondary())
      val key = Filters.eq("_id", Id)
      val confirmed = primary.startSession()
      try {
        points.insertOne(confirmed, checkpoint(1))
        secondary.getDatabase(db.name).runCommand(Doc("find" -> Doc.text(Collection),
          "readConcern" -> Doc("level" -> Doc.text("majority"), "afterClusterTime" -> confirmed.getOperationTime),
          "maxTimeMS" -> Doc.long(ReplicationBound.toMillis)), ReadPreference.secondary())
        val pause = "disableSnapshotting"
        def snapshotting(mode: String): Unit = { admin(secondary, "configureFailPoint" -> Doc.text(pause), "mode" -> Doc.text(mode)); () }
        snapshotting("alwaysOn")
        try {
          points.replaceOne(confirmed, key, checkpoint(2))
          val floor = Some(confirmed.getOperationTime -> confirmed.getClusterTime)
          def step(session: ClientSession, millis: Long): Int =
            Stored(Collection, readPoints.find(session, key).limit(1).maxTime(millis, MILLISECONDS).first()).int("version")
          val bound = ReaderLimits.statement
          val stale = new Snapshot(secondary, secondary.getDatabase(db.name).withReadPreference(ReadPreference.secondary()), ReaderLimits, floor)
          try {
            var first = Option.empty[Int]
            val started = System.nanoTime()
            val refused = intercept[MongoFailure] {
              classified(stale.statement(bound.toMillis) { (session, millis) =>
                val found = step(session, millis)
                first = Some(found)
                found
              }(_ => ()))
            }
            assertEquals(first, Some(1), "the secondary offered an older snapshot, but the unit did not return it")
            assertEquals(refused, MongoFailure(MongoFailure.Kind.Unavailable, Some(50), None))
            val elapsed = (System.nanoTime() - started).nanos
            assert(elapsed >= bound - 1.milli && elapsed < bound + ReaderLimits.answerMargin, elapsed.toString)
          } finally stale.close()

          val recovering = new Snapshot(secondary, secondary.getDatabase(db.name).withReadPreference(ReadPreference.secondary()), ReaderLimits, floor)
          try {
            val found = recovering.statement(bound.toMillis) { (session, millis) =>
              val value = step(session, millis)
              if (value == 1) {
                snapshotting("off")
                points.replaceOne(confirmed, key, checkpoint(3))
              }
              value
            }(_ => ())
            assertEquals(found, 2)
            assertEquals(recovering.statement(bound.toMillis)(step)(_ => ()), 2)
          } finally recovering.close()
        } finally snapshotting("off")
      } finally confirmed.close()
    }
  }

  database.test("a later pinned read waiting for its time fails as unavailable, not as query expiry") { db =>
    withMembers(db) { (primary, secondaries) =>
      val points = primary.getDatabase(db.name).getCollection(Collection, classOf[BsonDocument]).withWriteConcern(MongoStore.Durable)
      val confirmed = primary.startSession()
      val client = MongoClients.create(db.server.uri)
      val database = client.getDatabase(db.name)
      val pause = "disableSnapshotting"
      def snapshotting(mode: String): Unit = secondaries.foreach(member => admin(member, "configureFailPoint" -> Doc.text(pause), "mode" -> Doc.text(mode)))
      try {
        points.insertOne(confirmed, checkpoint(1))
        secondaries.foreach { member =>
          member.getDatabase(db.name).runCommand(Doc("find" -> Doc.text(Collection),
            "readConcern" -> Doc("level" -> Doc.text("majority"), "afterClusterTime" -> confirmed.getOperationTime),
            "maxTimeMS" -> Doc.long(ReplicationBound.toMillis)), ReadPreference.secondary())
        }
        snapshotting("alwaysOn")
        try {
          points.replaceOne(confirmed, Filters.eq("_id", Id), checkpoint(2))
          val snapshot = new Snapshot(client, database, ReaderLimits, None)
          def step(preference: ReadPreference)(session: ClientSession, millis: Long): Int =
            Stored(Collection, database.getCollection(Collection, classOf[BsonDocument]).withReadPreference(preference)
              .find(session, Filters.eq("_id", Id)).limit(1).maxTime(millis, MILLISECONDS).first()).int("version")
          try {
            assertEquals(snapshot.statement(ReaderLimits.statement.toMillis)(step(ReadPreference.primary()))(_ => ()), 2)
            val failed = intercept[MongoFailure] {
              classified(snapshot.statement(ReaderLimits.statement.toMillis)(step(ReadPreference.secondary()))(_ => ()))
            }
            assertEquals(failed, MongoFailure(MongoFailure.Kind.Unavailable, Some(50), None))
          } finally snapshot.close()
        } finally snapshotting("off")
      } finally { client.close(); confirmed.close() }
    }
  }

  database.test("a read cannot return a checkpoint before a majority confirms it") { db =>
    withMembers(db) { (primary, secondaries) =>
      // This case keeps its primary: exclude topology rediscovery from the same reader's recovery.
      withPrimaryReader(db, primary) { reader =>
        val writer = db.store(ServerSuite.Limits.copy(commit = CommitBound))
        val writtenAt = withUnreplicatedCheckpoint(db, writer, primary, secondaries) {
          assertEquals(reader.read(version), 1)
          assertEquals(reader.read { unit =>
            assertEquals(unit.in("missing").get(Id), None)
            version(unit)
          }, 1)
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

  database.test("a reading unit gives out no checkpoint that a new primary loses") { db =>
    val writer = db.store(ServerSuite.Limits.copy(commit = CommitBound, selection = ElectionBound))
    val observed = withMembers(db) { (primary, secondaries) =>
      withUnreplicatedCheckpoint(db, writer, primary, secondaries) {
        val before = db.store(ReaderLimits).read(version)
        // Stop only the primary from the marker-checked fixture, before either secondary starts fetching again.
        try admin(primary, "shutdown" -> Doc.int(1), "force" -> Doc.flag(true), "timeoutSecs" -> Doc.int(0))
        catch { case _: MongoSocketException => () }
        before
      }
    }
    // The original writer now selects the new primary; no barrier read first advances that member.
    val after = writer.read(version)
    assertEquals(after, 1)
    assertEquals(observed, 1, s"new primary returned checkpoint $after")
  }
}
