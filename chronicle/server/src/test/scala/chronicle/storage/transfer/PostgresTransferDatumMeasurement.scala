package chronicle.storage.transfer

import chronicle.{Database, PostgresFrozenTransferRead, PostgresTransferDatumRenderer, PostgresTransferFence, PostgresTransferFrozenBudget, Sql}
import cats.effect.unsafe.implicits.global
import Manifest.*
import java.lang.management.{ManagementFactory,MemoryType}
import java.lang.reflect.{InvocationTargetException, Method, Proxy}
import java.nio.file.{Files, Path}
import java.sql.{Connection, DriverManager, PreparedStatement}
import java.util.Properties
import scala.collection.mutable.ArrayBuffer
import scala.jdk.CollectionConverters.*
import scala.util.Using

/** Bounded measurements of the actual renderer over local input and owned PostgreSQL. */
object PostgresTransferDatumMeasurement {
  private val kind = Kind.Profile
  private val opening = "{\"𐀀\":-2.0e-100,\"\uE000\":[0,1e100,\"a\\t\\\\\\\"\\u2028\"],\"body\":\""
  private val depth = 60
  private val wide = 2048
  private val prefix = "["*depth + "[" + "0,"*wide + opening
  private val suffix = "\"}]" + "]"*depth
  private def value(n: Int): String = prefix + "x"*(n-prefix.length-suffix.length) + suffix
  private val heap = ManagementFactory.getMemoryPoolMXBeans.asScala.filter(_.getType == MemoryType.HEAP).toVector
  private def timed[A](tier: String,phase: String)(run: => A): Either[Refusal,A] = {
    System.gc()
    heap.foreach(_.resetPeakUsage())
    val before = heap.map(_.getUsage.getUsed).sum
    val start = System.nanoTime()
    val result = try Right(run) catch { case e: TransferFailure => Left(e.code) }
    val ms = (System.nanoTime()-start)/1000000.0
    val peak = heap.map(_.getPeakUsage.getUsed).sum
    println(f"renderer tier=$tier phase=$phase ms=$ms%.2f beforeHeap=$before peakHeapUpper=$peak result=${result.fold(_.toString,_ => "admitted")}")
    result
  }
  private def sample(tier: String,n: Int): Unit = {
    val source = value(n)
    timed(tier,"proof")(PostgresTransferDatumRenderer.proof(kind,source)).foreach { r =>
      println(s"renderer tier=$tier lexicalUnits=$n canonicalBytes=${r.ref.length}")
      if (r.ref.length > BlockBytes) {
        timed(tier,"early")(PostgresTransferDatumRenderer.window(kind,source,r.ref,0))
        val late = (r.ref.length-1)/BlockBytes * BlockBytes
        timed(tier,"late")(PostgresTransferDatumRenderer.window(kind,source,r.ref,late))
      }
    }
  }
  private val NearNativeCap = "pg-near-native-cap" -> (2*BlockBytes-1024)
  private def postgres(tiers: Vector[(String,Int)]): Unit = {
    import chronicle.{IndexProfileCatalog,PostgresFrozenTransferRegistry}
    import java.util.Base64
    import scala.util.Using
    import PostgresTransferFenceFixture.*
    tiers.foreach { (label,n) => owned { f =>
      val source = new Array[Byte](n*3/4)
      new java.util.Random(837L).nextBytes(source)
      val name = Base64.getEncoder.withoutPadding().encodeToString(source)
      val config = f.config.copy(annotation=f.config.annotation.copy(model=name))
      Using.resource(new Database(config,IndexProfileCatalog.current(config))) { db =>
        db.initialize()
        val profile = db.profiles.preferred.profile
        val size = db.transaction(c => Sql.one(c,"SELECT pg_catalog.pg_column_size(descriptor) FROM ch_index_profiles WHERE profile=?",profile)(_.getLong(1))).get
        println(s"renderer tier=$label storedBytes=$size")
        val fence = current(db)
        val frozen = fence.freeze(request()).unsafeRunSync()
        val registry = new PostgresFrozenTransferRegistry(fence,frozen)
        def read[A](work: chronicle.PostgresTransferRenderSeam.Admitted => A): A = fence.readFrozen(frozen) { s =>
          val range = registry.blockOrderedRange(s,kind,None)
          val q = PostgresFrozenTransferRead.Query(s"SELECT descriptor FROM ONLY ${range.table} WHERE profile=?",Vector(profile))
          work(PostgresTransferDatumRenderer.admit(s,kind,q))
        }.unsafeRunSync()
        timed(label,"proof")(read(a => a.nativeCharge -> a.prove())).foreach { (charge,p) =>
          println(s"renderer tier=$label expandedCharge=${charge.expandedBytes} textCharge=${charge.textBytes} canonicalBytes=${p.ref.length}")
          timed(label,"early")(read(_.window(p.ref,0)))
          val late = (p.ref.length-1)/BlockBytes * BlockBytes
          timed(label,"late")(read(_.window(p.ref,late)))
        }
      }
    }}
  }

  private def compressedPostgres(): Unit = {
    import PostgresTransferFenceFixture.owned
    import PostgresCompressedDatumFixture.*
    owned { f =>
      f.db.initialize()
      // The fixture role's statement timeout (1 s, unchanged) bounds the planting. A 64 MiB expansion is planted in
      // about 0.3 s; 128 MiB took 0.83 s and 256 MiB (the jsonb maximum) over 1.5 s on this host, so the largest tier
      // is this one. The measurement of the maximum value, planted by an unbounded session, is reported separately.
      val samples = Vector(
        ("production-shape", "pglz", 142172, 613900 - 142172),
        ("large-expansion", "lz4", 1000000, 64 * 1024 * 1024 - 1000000))
      val sizes = samples.map { (id, method, prefix, padding) =>
        val shape = plant(f.db, id, method, prefix, padding)
        println(s"compressed tier=$id $shape")
        id -> shape
      }.toMap
      val largest = sizes("large-expansion")
      require(largest.compression.contains("lz4") && largest.stored <= 2L * BlockBytes && largest.expanded == 64L * 1024 * 1024 + 12,
        s"large tier missed its shape: $largest")
      val frozen = PostgresTransferFenceFixture.current(f.db).freeze(PostgresTransferFenceFixture.request()).unsafeRunSync()
      samples.foreach { (id, _, _, _) =>
        val probe = new StatementProbe(measure = true)
        val start = System.nanoTime()
        val charge = checked(f, frozen, probe) { s =>
          val plan = query(s, id)
          try {
            val a = PostgresTransferDatumRenderer.admit(s, Kind.Message, plan)
            if (id == "production-shape") a.prove()
            Right(a.nativeCharge)
          } catch { case TransferFailure(Refusal.Limit, _, _) => Left(Refusal.Limit) }
        }
        val observation = probe.observations.toVector
        val admission = observation.filterNot(_.sql.contains("SELECT value::text"))
        println(s"compressed tier=$id result=$charge checkedMs=${(System.nanoTime() - start) / 1e6} " +
          s"admissionStatementMs=${admission.map(_.millis).sum} admissionPeakBytes=${admission.last.peakAfter} " +
          s"peakGrowthBytes=${admission.last.peakAfter - admission.head.peakBefore}")
        observation.foreach(o => println(s"compressed tier=$id $o"))
        if (id == "production-shape") require(charge.exists(_.expandedBytes == sizes(id).expanded))
        else require(charge == Left(Refusal.Limit))
      }
      // Independent, low-cost inspection of the datum CTE and empty-path result on the production shape.
      val columns = f.db.transaction(c => Sql.one(c, """WITH datum(value) AS MATERIALIZED
        (SELECT value FROM zz_transfer_datum_fixture WHERE id='production-shape'),
        expanded(value) AS MATERIALIZED (SELECT value #> '{}' FROM datum)
        SELECT pg_column_size(datum.value),pg_column_compression(datum.value),
          pg_column_size(expanded.value),pg_column_compression(expanded.value),datum.value = expanded.value
        FROM datum, expanded""")(r => (r.getLong(1), Option(r.getString(2)), r.getLong(3), Option(r.getString(4)), r.getBoolean(5))).get)
      println(s"compressed CTE stored/compression/expanded/compression/equal=$columns")
      val shape = sizes("production-shape")
      require(columns == (shape.stored, shape.compression, shape.expanded, None, true))
    }
  }

  def main(args: Array[String]): Unit = {
    println(s"renderer maxHeap=${Runtime.getRuntime.maxMemory()}")
    args.toVector match {
      case Vector("--registry") => postgres(Vector("pg-1MiB" -> BlockBytes,"pg-8MiB" -> (8*BlockBytes),"pg-64MiB" -> (64*BlockBytes),NearNativeCap))
      case Vector("--near-native-cap") => postgres(Vector(NearNativeCap))
      case Vector("--compressed") => compressedPostgres()
      case Vector() => local()
      case _ => throw new IllegalArgumentException("unknown measurement mode")
    }
  }
  private def local(): Unit = {
    sample("1MiB",BlockBytes)
    sample("8MiB",8*BlockBytes)
    sample("64MiB",64*BlockBytes)
    // Determine the exact lexical step for this shape before running the costly path at the last admitted
    // and first refused sizes. This measures a shape, not a universal bound on all JSONB inputs.
    var low = prefix.length+suffix.length; var high = 16*BlockBytes
    while (high-low > 1) {
      val next = low + (high-low)/2
      try { PostgresTransferFrozenBudget.preflight(kind,value(next),true); low = next }
      catch { case e: TransferFailure if e.code == Refusal.Limit => high = next }
    }
    println(s"renderer lexicalWindowCap=$low firstRefused=$high")
    sample("window-cap",low)
    val above = value(high)
    timed("above-window-cap","proof")(PostgresTransferDatumRenderer.proof(kind,above))
    timed("wide","proof")(PostgresTransferDatumRenderer.proof(kind,"[" + "0,"*100000 + "0]"))
    timed("deep","proof")(PostgresTransferDatumRenderer.proof(kind,"["*100 + "0" + "]"*100))
    timed("expansive","proof")(PostgresTransferDatumRenderer.proof(kind,"1e-20000000"))
  }
}

/** Synthetic on-disk JSONB, with the original size taken before TOAST storage. */
private[transfer] object PostgresCompressedDatumFixture {
  import PostgresTransferFenceFixture.{current, Fixture}
  import PostgresFrozenTransferRead.Query

  final case class Shape(stored: Long, compression: Option[String], expanded: Long)
  private val Table = "zz_transfer_datum_fixture"
  def plant(db: Database, id: String, method: String, prefix: Int, padding: Int): Shape = db.transaction { c =>
    require(Set("pglz", "lz4", "external")(method))
    Sql.exec(c, s"CREATE TABLE IF NOT EXISTS $Table(id text PRIMARY KEY, value jsonb NOT NULL, expanded bigint NOT NULL)")
    if (method == "external") Sql.exec(c, s"ALTER TABLE $Table ALTER COLUMN value SET STORAGE EXTERNAL")
    else Sql.exec(c, s"ALTER TABLE $Table ALTER COLUMN value SET STORAGE EXTENDED, ALTER COLUMN value SET COMPRESSION $method")
    val rng = new java.util.Random(82304)
    val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789"
    val noise = Array.fill(prefix)(alphabet(rng.nextInt(alphabet.length))).mkString
    // Build the large pad server-side in chunks: repeat(text,n) makes one copy per repetition.
    // Avoid hundreds of millions of one-byte copies without changing the datum or the timeout.
    val chunk = 10000
    val suffix = "x" * (padding % chunk) + noise
    // A one-row subquery shares the expression with pg_column_size without spooling a
    // second 256 MiB copy through a materialized CTE's tuplestore.
    Sql.exec(c, s"""INSERT INTO $Table SELECT ?, value, pg_column_size(value)::bigint
      FROM (SELECT to_jsonb(repeat(repeat('x',?),?) || ?::text) AS value OFFSET 0) datum""", id, chunk, padding / chunk, suffix)
    Sql.one(c, s"SELECT pg_column_size(value),pg_column_compression(value),expanded FROM $Table WHERE id=?", id)(r =>
      Shape(r.getLong(1), Option(r.getString(2)), r.getLong(3))).get
  }
  def query(s: PostgresTransferFence.ReadSession, id: String): Query =
    Query(s"SELECT value FROM ONLY ${s.table(Table)} WHERE id=?", Vector(id))
  def checked[A](f: Fixture, frozen: Frozen, probe: StatementProbe)(run: PostgresTransferFence.ReadSession => A): A =
    Using.resource(Database.withFactory(f.config, f.db.profiles, probe))(db => current(db).readFrozen(frozen)(run).unsafeRunSync())

  final case class Observation(sql: String, millis: Double, rssBefore: Long, peakBefore: Long, peakAfter: Long)
  /** Observe actual executions, never synthesize results or capture arguments. Memory is process RSS/HWM,
    * including mapped shared pages; elapsed time includes the local JDBC round trip. */
  final class StatementProbe(measure: Boolean = false, oracleSql: String => String = identity) extends ponygirls.runtime.JdbcConnectionFactory {
    val observations = ArrayBuffer.empty[Observation]
    private def invoke(target: AnyRef, method: Method, args: Array[AnyRef]): AnyRef =
      try method.invoke(target, Option(args).getOrElse(Array.empty[AnyRef])*)
      catch { case e: InvocationTargetException => throw e.getCause }
    private def proxy[A <: AnyRef](kind: Class[A])(call: (Method, Array[AnyRef]) => AnyRef): A =
      kind.cast(Proxy.newProxyInstance(kind.getClassLoader, Array(kind), (_, method, args) => call(method, args)))
    private def memory(pid: Int, name: String): Long =
      Files.readAllLines(Path.of(s"/proc/$pid/status")).asScala.find(_.startsWith(s"$name:")).get.split("\\s+")(1).toLong * 1024
    def open(url: String, properties: Properties): Connection = {
      val actual = DriverManager.getConnection(url, properties)
      val pid = actual.unwrap(classOf[org.postgresql.PGConnection]).getBackendPID
      def read(name: String): Long = if (measure) memory(pid, name) else 0L
      proxy(classOf[Connection]) { (method, args) =>
        val prepared = if (method.getName == "prepareStatement") {
          val rewritten = args.clone()
          rewritten(0) = oracleSql(args(0).toString)
          rewritten
        } else args
        val result = invoke(actual, method, prepared)
        if (method.getName != "prepareStatement" || !args(0).toString.startsWith("WITH datum(value) AS MATERIALIZED")) result
        else {
          val sql = args(0).toString
          proxy(classOf[PreparedStatement]) { (op, params) =>
            if (op.getName != "executeQuery") invoke(result, op, params)
            else {
              val rss = read("VmRSS"); val peak = read("VmHWM"); val start = System.nanoTime()
              try invoke(result, op, params)
              finally {
                val elapsed = (System.nanoTime() - start) / 1e6
                observations += Observation(sql, elapsed, rss, peak, read("VmHWM"))
              }
            }
          }
        }
      }
    }
  }
}
