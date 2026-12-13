package chronicle.storage.transfer

import chronicle.{Fixtures as PgFixtures, *}
import java.lang.management.ManagementFactory
import java.lang.reflect.{InvocationTargetException, Method, Proxy}
import java.nio.file.{Files,Path}
import java.sql.{Connection,DriverManager,PreparedStatement,ResultSet,Statement}
import java.time.Duration
import java.util.{Properties,UUID}
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.{AtomicBoolean,AtomicLong,DoubleAccumulator,LongAdder}
import jdk.jfr.Recording
import jdk.jfr.consumer.RecordingFile
import org.postgresql.PGConnection
import ponygirls.runtime.JdbcConnectionFactory
import scala.jdk.CollectionConverters.*
import scala.jdk.OptionConverters.*
import scala.sys.process.*
import scala.util.Using
import Manifest.*

/** A reporting library, not a suite. Family mains in their own files call withFixture and
  * Reporter.phase; pass actual returned reads to Counts.read. Never use a page
  * count to infer commits/forces, or manufacture frames for a non-record-producing operation. */
object PostgresTransferThroughput {
  def main(args: Array[String]): Unit = PostgresTransferThroughputBaseline.run(args)
  def load: Double = ManagementFactory.getOperatingSystemMXBean.getSystemLoadAverage
  def source(): Unit = println(s"SOURCE commit=${Seq("git","rev-parse","HEAD").!!.trim} dirty=${Seq("git","status","--porcelain").!!.nonEmpty} processors=${Runtime.getRuntime.availableProcessors()} heapMax=${Runtime.getRuntime.maxMemory()} load1=$load")

  /** pg-one has verified the TCP endpoint, and the meter never releases its port. Verify on
    * this connection too, BEFORE using any superuser operation, even on cleanup. On failure
    * issue no cleanup SQL: pg-one disposes of its private cluster by data directory. */
  private[transfer] def verifiedAdmin[A](database: Option[String])(run: (Connection,Path) => A): A = {
    val base = PostgresAdapter.named().getOrElse(throw new IllegalStateException(PostgresAdapter.unowned))
    val root = Path.of(sys.env("PONYGIRLS_OWNED_CHRONICLE_POSTGRES_ROOT")).toRealPath()
    require(root.getFileName.toString.startsWith("chronicle-pg-one."))
    val data = root.resolve("data").toRealPath()
    val url = database.fold(base) { name =>
      require(name.matches("fence_db_[0-9a-f]{32}")); base.take(base.lastIndexOf('/')+1)+name
    }
    Using.resource(DriverManager.getConnection(url,"postgres",PgFixtures.databasePassword)) { c =>
      require(Path.of(Sql.one(c,"SHOW data_directory")(_.getString(1)).get).toRealPath() == data,"unowned measurement endpoint")
      run(c,data)
    }
  }
  def withFixture[A](width: Int)(use: (PostgresTransferFenceFixture.Fixture,Traffic) => A): A = {
    val initial = PgFixtures.config(); val suffix = UUID.randomUUID().toString.replace("-","")
    val role = s"fence_$suffix"; val database = s"fence_db_$suffix"; val outside = s"Behind $suffix"
    verifiedAdmin(None) { (c,_) =>
      require(Vector("fsync","synchronous_commit","full_page_writes").forall(n => Sql.one(c,"SELECT current_setting(?)",n)(_.getString(1)).contains("on")),"use the durable pg-one mode for a measurement")
      Sql.exec(c,s"CREATE ROLE $role LOGIN PASSWORD '${PgFixtures.databasePassword}'")
      Sql.exec(c,s"CREATE DATABASE $database TEMPLATE template0")
    }
    verifiedAdmin(Some(database)) { (c,_) =>
      val second = PostgresTransferFenceFixture.quote(outside)
      Sql.exec(c,"CREATE EXTENSION vector"); Sql.exec(c,"CREATE EXTENSION pg_trgm")
      Sql.exec(c,s"CREATE SCHEMA $role AUTHORIZATION $role"); Sql.exec(c,s"CREATE SCHEMA $second AUTHORIZATION $role")
      Sql.exec(c,s"ALTER ROLE $role IN DATABASE $database SET search_path TO $role,$second,public")
      Sql.exec(c,s"ALTER ROLE $role IN DATABASE $database SET statement_timeout TO '1000ms'")
      Sql.exec(c,s"ALTER ROLE $role IN DATABASE $database SET lock_timeout TO '250ms'")
    }
    val config = initial.copy(jdbcUrl=initial.jdbcUrl.take(initial.jdbcUrl.lastIndexOf('/')+1)+database,databaseUser=role,
      embedding=initial.embedding.copy(dimensions=width))
    val meter = new Traffic
    val result = Using.resource(Database.withFactory(config,IndexProfileCatalog.current(config),meter)) { db =>
      use(new PostgresTransferFenceFixture.Fixture(config,role,outside,db),meter)
    }
    verifiedAdmin(None) { (c,_) => Sql.exec(c,s"DROP DATABASE $database"); Sql.exec(c,s"DROP ROLE $role") }
    result
  }
  def directory[A](use: Path => A): A = {
    val path = Files.createTempDirectory("chronicle-throughput-")
    try use(path) finally Using.resource(Files.walk(path))(_.iterator().asScala.toVector.reverse.foreach(Files.delete))
  }

  final class Traffic extends JdbcConnectionFactory {
    val executes, commits, checks = new LongAdder
    private[transfer] var countOrdinals = false
    private[transfer] var ordinalRows = 0L
    private[transfer] var distinctOrdinals = 0L
    private[transfer] var lastOrdinal = Option.empty[(UUID,Int,UUID)]
    private val pids = ConcurrentHashMap.newKeySet[Int]()
    private val closedCpu = new LongAdder
    private def cpu(pid: Int): Long = ProcessHandle.of(pid).toScala.flatMap(_.info().totalCpuDuration().toScala).fold(0L)(_.toNanos)
    def backendCpuNanos: Long = closedCpu.sum() + pids.asScala.iterator.map(cpu).sum
    def backendRss: Long = pids.asScala.iterator.map { pid =>
      try Files.readAllLines(Path.of(s"/proc/$pid/status")).asScala.find(_.startsWith("VmRSS:")).fold(0L)(_.split("\\s+")(1).toLong*1024)
      catch { case _: java.nio.file.NoSuchFileException => 0L }
    }.sum
    private def invoke(target: AnyRef,m: Method,a: Array[AnyRef]): AnyRef =
      try m.invoke(target,Option(a).getOrElse(Array.empty[AnyRef])*) catch { case e: InvocationTargetException => throw e.getCause }
    private def wrap[A](t: Class[A])(call: (Method,Array[AnyRef]) => AnyRef): A =
      t.cast(Proxy.newProxyInstance(t.getClassLoader,Array(t),(_,m,a) => call(m,a)))
    private def stmt[A <: Statement](t: Class[A],statement: AnyRef,sql: String): A = {
      // Only for the Piece order phase. Its real native seek visits at most one origin and
      // re-reads the unconsumed sentinel at the start of the next seek. Count the SQL rows,
      // and the ordered identities after removing that repeat, not an assumed page width.
      val prefix = countOrdinals && (sql.startsWith("SELECT ordinal,id FROM ONLY ") || sql.startsWith("SELECT piece_ordinal,chunk_id FROM ONLY "))
      var origin = Option.empty[UUID]
      wrap(t) { (m,a) =>
      if (prefix && m.getName == "setObject" && a(0) == Integer.valueOf(1)) origin = Some(classOf[UUID].cast(a(1)))
      if (m.getName.startsWith("execute")) {
        executes.increment()
        val text = Option(a).flatMap(_.headOption).collect { case s: String => s }.getOrElse(sql)
        if (text == "SET TRANSACTION ISOLATION LEVEL READ COMMITTED, READ ONLY") checks.increment()
      }
      val result = invoke(statement,m,a)
      if (!prefix || m.getName != "executeQuery") result else {
        val rs = classOf[ResultSet].cast(result)
        wrap(classOf[ResultSet]) { (method,args) =>
          val got = invoke(rs,method,args)
          if (method.getName == "next" && got == java.lang.Boolean.TRUE) {
            val pos = (origin.get,rs.getInt(1),rs.getObject(2,classOf[UUID]))
            ordinalRows += 1
            if (!lastOrdinal.contains(pos)) distinctOrdinals += 1
            lastOrdinal = Some(pos)
          }; got
        }
      }
      }
    }
    def open(url: String,properties: Properties): Connection = {
      val c = DriverManager.getConnection(url,properties)
      val pid = c.unwrap(classOf[PGConnection]).getBackendPID
      pids.add(pid)
      wrap(classOf[Connection]) { (m,a) =>
        val endingCpu = if (m.getName == "close") cpu(pid) else 0L
        val result = invoke(c,m,a)
        m.getName match {
          case "prepareStatement" => stmt(classOf[PreparedStatement],result,a(0).toString)
          case "createStatement" => stmt(classOf[Statement],result,"")
          case "commit" => commits.increment(); result
          case "close" => if (pids.remove(pid)) closedCpu.add(endingCpu); result
          case _ => result
        }
      }
    }
  }

  final class Counts {
    var steps = 0L
    var rows = 0L; var pages = 0L; var bytes = 0L; var candidates = 0L; var charged = 0L
    var empty = 0L; var singleton = 0L; var eof = false
    var consumed = 0L; var exhausted = 0L; var exhaustionReads = 0L
    var backend = 0L; var scratch = 0L; var payload = 0L
    var nativeReads = 0L; var backendReads = 0L; var scratchReads = 0L; var windowReads = 0L
    private def add(p: Page, framed: Long): Unit = {
      rows += p.records.size; pages += 1; bytes += framed; eof = p.next.isEmpty
      if (p.records.isEmpty) empty += 1 else if (p.records.size == 1) singleton += 1
    }
    private def observePrefix(count: Int, end: Option[Boolean], backendBytes: Option[Long], scratchBytes: Option[Long]): Unit = {
      consumed += count
      end.foreach { done => exhaustionReads += 1; if (done) exhausted += 1 }
      backendBytes.foreach { n => backend += n; backendReads += 1 }
      scratchBytes.foreach { n => scratch += n; scratchReads += 1 }
    }
    def read(r: PostgresFrozenTransferRead.ReadPage): Unit = {
      val prefix = r.prefix
      observePrefix(prefix.fold(r.page.records.size)(_.consumed),prefix.map(_.exhausted),
        prefix.flatMap(_.backendBytes),prefix.flatMap(_.scratchBytes))
      candidates += r.candidates; charged += r.nativeBytes; nativeReads += 1; add(r.page,r.frameBytes)
    }
    def read(r: PostgresTransferPreparation.PageRead): Unit = {
      val ev = r.evidence
      observePrefix(ev.consumed,Some(ev.exhausted),ev.backendBytes,ev.scratchBytes)
      candidates += ev.examined
      ev.nativeBytes.foreach { n => charged += n; nativeReads += 1 }
      ev.blockWindow.foreach { w => payload += w.payloadBytes; windowReads += 1 }
      add(r.page,ev.frameBytes)
    }
  }
  /** Profile separately: JFR FileForce at zero threshold, only files inside the measured volume.
    * Attribute by directory stack, since a channel opened relative to its directory descriptor
    * need not carry the full path in JFR. Memory peaks are sampled (not exact allocation maxima); PostgreSQL temp bytes are its
    * database-statistics delta, not WAL bytes or an estimate from EXPLAIN. */
  final class Reporter(label: String, f: PostgresTransferFenceFixture.Fixture, traffic: Traffic, volume: Path, profile: Boolean) {
    private val os = ManagementFactory.getPlatformMXBean(classOf[com.sun.management.OperatingSystemMXBean])
    private def temp(): Long = Using.resource(f.connection())(c => Sql.one(c,"SELECT temp_bytes FROM pg_stat_database WHERE datname=current_database()")(r => r.getLong(1)).get)
    private def forces(recording: Recording): Long = {
      val p = Files.createTempFile("chronicle-throughput-force-",".jfr")
      try {
        recording.dump(p)
        Using.resource(new RecordingFile(p)) { events =>
          var n = 0L
          while (events.hasMoreEvents) {
            val event = events.readEvent()
            if (event.getEventType.getName == "jdk.FileForce" && Option(event.getStackTrace).exists(_.getFrames.asScala.exists { frame =>
              val owner = frame.getMethod.getType.getName
              owner.startsWith("chronicle.PostgresTransferBlockDirectory") || owner.startsWith("chronicle.PostgresTransferOrderDirectory")
            })) n += 1
          }; n
        }
      } finally Files.delete(p)
    }
    def phase[A](phase: String,kind: Option[Kind])(use: Counts => A): A = {
      val count = new Counts
      traffic.countOrdinals = phase == "prepare-order" && kind.contains(Kind.Piece)
      traffic.ordinalRows = 0; traffic.distinctOrdinals = 0; traffic.lastOrdinal = None
      val peakHeap,peakBackend = new AtomicLong
      val running = new AtomicBoolean(true)
      val maxLoad = new DoubleAccumulator(math.max,0d)
      def sample(): Unit = {
        maxLoad.accumulate(load)
        peakHeap.accumulateAndGet(ManagementFactory.getMemoryMXBean.getHeapMemoryUsage.getUsed,math.max)
        peakBackend.accumulateAndGet(traffic.backendRss,math.max)
      }
      val sampler = Thread.ofPlatform().daemon().unstarted(() => {
        while (running.get()) { sample(); Thread.sleep(25L) }
      })
      val rec = Option.when(profile)(new Recording)
      val tmp = temp(); val load0 = load; val e = traffic.executes.sum(); val c = traffic.commits.sum(); val u = traffic.checks.sum()
      try {
        rec.foreach { r => r.enable("jdk.FileForce").withThreshold(Duration.ZERO).withStackTrace(); r.start() }
        sample(); sampler.start()
        val cpu = os.getProcessCpuTime; val backendCpu = traffic.backendCpuNanos; val t = System.nanoTime()
        val result = scala.util.Try(use(count))
        val secs = (System.nanoTime()-t)/1e9; val cpuSec = (os.getProcessCpuTime-cpu)/1e9
        val backendCpuSec = (traffic.backendCpuNanos-backendCpu)/1e9
        running.set(false); sampler.join(); sample()
        rec.foreach(_.stop())
        val force = rec.map(forces); val sql = traffic.executes.sum()-e
        def rate(a: Long,b: Double): String = if (b == 0) "NA" else f"${a/b}%.4f"
        val hasPage = count.pages != 0
        def observed(n: Long, pages: Long): String = if (pages == 0) "NA" else n.toString
        val temporary = if (result.isSuccess) (temp()-tmp).toString else "NA"
        val evidenceOnly = label.startsWith("product-")
        val ordinal = if (traffic.countOrdinals) {
          val ordinalRate = if (evidenceOnly) "" else s" ordinalsPerS=${rate(traffic.distinctOrdinals,secs)}"
          s" examinedOrdinals=${traffic.ordinalRows} distinctOrdinals=${traffic.distinctOrdinals}$ordinalRate"
        } else ""
        val rates = if (evidenceOnly) "" else
          s" rowsPerS=${if (hasPage) rate(count.rows,secs) else "NA"} frameMBPerS=${if (hasPage) rate(count.bytes,secs*1e6) else "NA"}"
        println(s"M fixture=$label phase=$phase kind=${kind.fold("-")(_.toString)} profile=$profile seconds=$secs jvmCpuSeconds=$cpuSec backendCpuSeconds=$backendCpuSec " +
          s"completed=${result.isSuccess} load=$load0->$load sampledMaxLoad=${maxLoad.get} checked=${traffic.checks.sum()-u} executes=$sql commits=${traffic.commits.sum()-c} forces=${force.fold("NA")(_.toString)} " +
          s"sampledHeapPeak=${peakHeap.get} sampledBackendRSSPeak=${peakBackend.get} databaseTempBytesDelta=$temporary " +
          s"pages=${count.pages} emptyPages=${count.empty} singletonPages=${count.singleton} eof=${if (hasPage) count.eof else "NA"} " +
          s"steps=${count.steps} returned=${count.rows} consumed=${observed(count.consumed,count.pages)} candidates=${observed(count.candidates,count.pages)} exhaustedPages=${observed(count.exhausted,count.exhaustionReads)} " +
          s"nativeCharge=${observed(count.charged,count.nativeReads)} nativeChargePages=${count.nativeReads} backendCharge=${observed(count.backend,count.backendReads)} backendChargePages=${count.backendReads} " +
          s"scratchCharge=${observed(count.scratch,count.scratchReads)} scratchChargePages=${count.scratchReads} blockPayload=${observed(count.payload,count.windowReads)} windowReads=${count.windowReads} " +
          s"frameBytes=${observed(count.bytes,count.pages)}$rates " +
          s"occupancy=${rate(count.rows,count.pages.toDouble)} executesPerRow=${rate(sql,count.rows.toDouble)} forcesPerPage=${force.fold("NA")(rate(_,count.pages.toDouble))}$ordinal")
        result.get
      } finally { traffic.countOrdinals = false; running.set(false); if (sampler.isAlive) sampler.join(); rec.foreach(_.close()) }
    }
  }
}
