package ponygirls.mongodb

import com.mongodb.{ClientSessionOptions, MongoClientSettings, ReadConcern, ReadPreference, TransactionOptions}
import com.mongodb.client.{MongoClients, MongoDatabase}
import com.mongodb.client.model.Filters
import java.nio.file.{Files, Path}
import java.util.UUID
import java.util.concurrent.TimeUnit.MILLISECONDS
import org.bson.BsonDocument
import scala.jdk.CollectionConverters.*

/** An alternating, paired measurement on the owned fixtures, not a test suite. */
object MongoReadCommitMeasurement {
  private val Warmup = 2000
  private val Pairs = 30
  private val Batch = 500
  private val Reads = Vector(1, 5)
  private val Collection = "points"
  private val Application = "ponygirls-read-commit-measurement"
  private val Median = 0.50
  private val Low = 0.10
  private val High = 0.90
  private val Tail = 0.99
  private val NanosPerMillis = 1000000.0

  private def load: String = Files.readString(Path.of("/proc/loadavg")).takeWhile(_ != ' ')

  private def quantile(sorted: Array[Long], fraction: Double): Double = {
    val position = fraction * (sorted.length - 1)
    val low = position.toInt
    val high = math.ceil(position).toInt
    (sorted(low) + (sorted(high) - sorted(low)) * (position - low)) / NanosPerMillis
  }

  private final case class Comparison(a: Double, b: Double, delta: Double, low: Double, high: Double, p99a: Double, p99b: Double)

  private def paired(first: => Unit, second: => Unit): Comparison = {
    def round(unit: => Unit): Array[Long] = Array.fill(Batch) {
      val started = System.nanoTime()
      unit
      System.nanoTime() - started
    }.sorted
    val a = new Array[Long](Pairs)
    val b = new Array[Long](Pairs)
    val pooledA = new Array[Long](Pairs * Batch)
    val pooledB = new Array[Long](Pairs * Batch)
    def medianNanos(samples: Array[Long]): Long = (samples((Batch - 1) / 2) + samples(Batch / 2)) / 2
    for (i <- 0 until Pairs) {
      val one = round(first)
      val two = round(second)
      a(i) = medianNanos(one)
      b(i) = medianNanos(two)
      Array.copy(one, 0, pooledA, i * Batch, Batch)
      Array.copy(two, 0, pooledB, i * Batch, Batch)
    }
    val difference = a.indices.map(i => b(i) - a(i)).toArray.sorted
    Comparison(quantile(a.sorted, Median), quantile(b.sorted, Median), quantile(difference, Median),
      quantile(difference, Low), quantile(difference, High), quantile(pooledA.sorted, Tail), quantile(pooledB.sorted, Tail))
  }

  private final case class Durability(waits: Long, waitMillis: Long, syncs: Long, syncMicros: Long) {
    def since(earlier: Durability): Durability =
      Durability(waits - earlier.waits, waitMillis - earlier.waitMillis, syncs - earlier.syncs, syncMicros - earlier.syncMicros)
  }
  private def durability(admin: MongoDatabase): Durability = {
    val status = admin.runCommand(Doc("serverStatus" -> Doc.int(1)), classOf[BsonDocument])
    val waits = status.getDocument("metrics").getDocument("getLastError").getDocument("wtime")
    val journal = status.getDocument("wiredTiger").getDocument("log")
    Durability(waits.getNumber("num").longValue, waits.getNumber("totalMillis").longValue,
      journal.getNumber("log sync operations").longValue, journal.getNumber("log sync time duration (usecs)").longValue)
  }

  def main(args: Array[String]): Unit = {
    require(args.toList == List("1") || args.toList == List("3"), "expected the fixture member count, 1 or 3")
    val members = args(0).toInt
    val endpoint = OwnedMongo.required.endpoint("ponygirls_read_measurement_" + UUID.randomUUID().toString.replace("-", ""))
    val connection = endpoint.checkedConnectionString()
    require(connection.getHosts.size == members, "the fixture has a different member count")
    val limits = MongoLimits.production
    // Match MongoStore.open (the fixture has no login) and the store's transaction and session options.
    val settings = MongoClientSettings.builder().applyConnectionString(connection).applicationName(Application)
      .applyToSocketSettings { socket => socket.connectTimeout(limits.connect.toMillis, MILLISECONDS).readTimeout((limits.statement + limits.answerMargin).toMillis, MILLISECONDS); () }
      .applyToClusterSettings { cluster => cluster.serverSelectionTimeout(limits.selection.toMillis, MILLISECONDS); () }
      .applyToConnectionPoolSettings { pool => pool.maxSize(limits.readers.maxActive + 2).maxWaitTime(limits.selection.toMillis, MILLISECONDS); () }
      .readPreference(ReadPreference.primary()).readConcern(ReadConcern.MAJORITY).writeConcern(MongoStore.Durable).retryWrites(true).retryReads(true).build()
    val transaction = TransactionOptions.builder().readConcern(ReadConcern.SNAPSHOT).writeConcern(MongoStore.Durable)
      .readPreference(ReadPreference.primary()).maxCommitTime(limits.commit.toMillis, MILLISECONDS).build()
    val sessions = ClientSessionOptions.builder().causallyConsistent(true).build()
    val client = MongoClients.create(settings)
    val db = client.getDatabase(endpoint.database)
    val points = db.getCollection(Collection, classOf[BsonDocument])
    val keys = Vector.tabulate(Reads.max)(i => i.toString)
    val filters = keys.map(Filters.eq("_id", _))
    try {
      val setup = client.startSession(sessions)
      val (operation, cluster) = try {
        points.insertMany(setup, keys.map(id => Doc("_id" -> Doc.text(id))).asJava)
        (setup.getOperationTime, setup.getClusterTime)
      } finally setup.close()

      def unit(reads: Int, commit: Boolean): Unit = {
        val session = client.startSession(sessions)
        try {
          session.advanceOperationTime(operation)
          session.advanceClusterTime(cluster)
          session.startTransaction(transaction)
          var i = 0
          while (i < reads) {
            val row = points.find(session, filters(i)).limit(1).maxTime(limits.statement.toMillis, MILLISECONDS).first()
            require(row != null, "the seeded point must be present in the snapshot")
            i += 1
          }
          if (commit) session.commitTransaction() else session.abortTransaction()
        } finally session.close()
      }

      val comparisons = Reads.map { reads =>
        val start = load
        for (i <- 0 until Warmup) unit(reads, commit = i % 2 == 1)
        val ab = paired(unit(reads, commit = false), unit(reads, commit = true))
        val aa = paired(unit(reads, commit = false), unit(reads, commit = false))
        val end = load
        println(f"members=$members reads=$reads load=$start->$end A=${ab.a}%.3f B=${ab.b}%.3f " +
          f"diff=${ab.delta}%.3f [${ab.low}%.3f, ${ab.high}%.3f] control=${aa.delta}%.3f [${aa.low}%.3f, ${aa.high}%.3f] " +
          f"p99A=${ab.p99a}%.3f p99B=${ab.p99b}%.3f")
        ab
      }
      if (members == 1 && comparisons.exists(_.delta > 0.5)) {
        val admin = client.getDatabase("admin")
        val interval = admin.runCommand(Doc("getParameter" -> Doc.int(1), "journalCommitInterval" -> Doc.int(1)), classOf[BsonDocument])
          .getNumber("journalCommitInterval").intValue
        println(s"journalCommitIntervalMs=$interval")
        for (commit <- Vector(false, true)) {
          val before = durability(admin)
          for (_ <- 0 until Batch) unit(Reads.head, commit)
          val delta = durability(admin).since(before)
          println(s"serverStatus commit=$commit units=$Batch writeConcernWaits=${delta.waits} writeConcernWaitMillis=${delta.waitMillis} " +
            s"journalSyncs=${delta.syncs} journalSyncMicros=${delta.syncMicros}")
        }
      }
    } finally try db.drop() finally client.close()
  }
}
