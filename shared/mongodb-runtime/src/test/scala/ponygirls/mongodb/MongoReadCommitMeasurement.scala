package ponygirls.mongodb

import com.mongodb.{ClientSessionOptions, MongoClientSettings, ReadConcern, ReadPreference, TransactionOptions}
import com.mongodb.client.{MongoClients, MongoDatabase}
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

  private enum Variant { case Abort, Commit, Snapshot }
  private val Variants = Variant.values.toVector
  private final case class Samples(medians: Array[Long], pooled: Array[Long]) {
    def median: Double = quantile(medians.sorted, Median)
    def p99: Double = quantile(pooled.sorted, Tail)
    def minus(before: Samples): String = {
      val difference = medians.zip(before.medians).map(_ - _).sorted
      f"${quantile(difference, Median)}%.3f [${quantile(difference, Low)}%.3f, ${quantile(difference, High)}%.3f]"
    }
  }
  private def paired[A](order: Vector[A], rotate: Boolean)(unit: A => Unit): Map[A, Samples] = {
    val samples = order.map(_ -> Samples(new Array[Long](Pairs), new Array[Long](Pairs * Batch))).toMap
    for (i <- 0 until Pairs; j <- order.indices) {
      val variant = order((j + (if (rotate) i else 0)) % order.size)
      val round = Array.fill(Batch) {
        val started = System.nanoTime()
        unit(variant)
        System.nanoTime() - started
      }.sorted
      val result = samples(variant)
      result.medians(i) = (round((Batch - 1) / 2) + round(Batch / 2)) / 2
      Array.copy(round, 0, result.pooled, i * Batch, Batch)
    }
    samples
  }

  private val Commands = Vector("find", "aggregate", "commitTransaction", "abortTransaction")
  private final case class Counters(waits: Long, waitMillis: Long, syncs: Long, syncMicros: Long, commands: Vector[Long]) {
    def since(earlier: Counters): Counters =
      Counters(waits - earlier.waits, waitMillis - earlier.waitMillis, syncs - earlier.syncs, syncMicros - earlier.syncMicros,
        commands.zip(earlier.commands).map(_ - _))
  }
  private def counters(admin: MongoDatabase): Counters = {
    val status = admin.runCommand(Doc("serverStatus" -> Doc.int(1)), classOf[BsonDocument])
    val metrics = status.getDocument("metrics")
    val waits = metrics.getDocument("getLastError").getDocument("wtime")
    val journal = status.getDocument("wiredTiger").getDocument("log")
    val commands = metrics.getDocument("commands")
    Counters(waits.getNumber("num").longValue, waits.getNumber("totalMillis").longValue,
      journal.getNumber("log sync operations").longValue, journal.getNumber("log sync time duration (usecs)").longValue,
      Commands.map(name => commands.getDocument(name).getNumber("total").longValue))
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
    val store = MongoStore.open(endpoint, limits, Application)
    val queries = keys.map(Query.id)
    try {
      val setup = client.startSession(sessions)
      val (operation, cluster) = try {
        points.insertMany(setup, keys.map(id => Doc("_id" -> Doc.text(id))).asJava)
        (setup.getOperationTime, setup.getClusterTime)
      } finally setup.close()

      store.direct.prepare()
      store.write(_.in(Collection).put(Doc("_id" -> Doc.text(keys.head))))
      def work(reads: Int)(unit: ReadUnit): Unit = {
        val points = unit.in(Collection)
        var i = 0
        while (i < reads) {
          require(points.first(queries(i)).isDefined, "the seeded point must be present in the snapshot")
          i += 1
        }
      }
      def unit(reads: Int, variant: Variant): Unit = variant match {
        case Variant.Snapshot => store.read(work(reads))
        case _ =>
          val session = client.startSession(sessions)
          try {
            session.advanceOperationTime(operation)
            session.advanceClusterTime(cluster)
            session.startTransaction(transaction)
            work(reads)(new OpenUnit(session, db, limits, None))
            if (variant == Variant.Commit) session.commitTransaction() else session.abortTransaction()
          } finally session.close()
      }

      Reads.foreach { reads =>
        val start = load
        for (i <- 0 until Warmup) unit(reads, Variants(i % Variants.size))
        val samples = paired(Variants, rotate = true)(unit(reads, _))
        val aa = paired(Vector(0, 1), rotate = false)(_ => unit(reads, Variant.Abort))
        val a = samples(Variant.Abort); val b = samples(Variant.Commit); val s = samples(Variant.Snapshot)
        val end = load
        println(f"members=$members reads=$reads load=$start->$end A=${a.median}%.3f B=${b.median}%.3f S=${s.median}%.3f " +
          s"B-A=${b.minus(a)} S-A=${s.minus(a)} S-B=${s.minus(b)} control=${aa(1).minus(aa(0))} " +
          f"p99A=${a.p99}%.3f p99B=${b.p99}%.3f p99S=${s.p99}%.3f")
      }
      if (members == 1) {
        val admin = client.getDatabase("admin")
        val interval = admin.runCommand(Doc("getParameter" -> Doc.int(1), "journalCommitInterval" -> Doc.int(1)), classOf[BsonDocument])
          .getNumber("journalCommitInterval").intValue
        println(s"journalCommitIntervalMs=$interval")
        for (reads <- Reads; variant <- Variants) {
          val before = counters(admin)
          for (_ <- 0 until Batch) unit(reads, variant)
          val delta = counters(admin).since(before)
          val commands = Commands.zip(delta.commands).map((name, count) => s"$name=$count").mkString(" ")
          println(s"serverStatus variant=$variant reads=$reads units=$Batch $commands writeConcernWaits=${delta.waits} " +
            s"writeConcernWaitMillis=${delta.waitMillis} journalSyncs=${delta.syncs} journalSyncMicros=${delta.syncMicros}")
        }
      }
    } finally try store.close() finally try db.drop() finally client.close()
  }
}
