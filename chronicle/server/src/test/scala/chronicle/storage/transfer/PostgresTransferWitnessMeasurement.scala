package chronicle.storage.transfer

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.{Fixtures as PgFixtures, *}
import chronicle.storage.files.{DiskByteFixture, Shard}
import chronicle.storage.transfer.Manifest.*
import java.lang.management.ManagementFactory
import java.lang.reflect.{InvocationTargetException, Method, Proxy}
import java.nio.file.{Files, Path}
import java.sql.{Connection, DriverManager, PreparedStatement, Statement}
import java.util.{Properties, UUID}
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.{AtomicBoolean, AtomicLong}
import jdk.jfr.{FlightRecorder, Recording}
import jdk.jfr.consumer.RecordingFile
import org.postgresql.PGConnection
import ponygirls.runtime.JdbcConnectionFactory
import scala.jdk.CollectionConverters.*
import scala.util.Using
import PostgresTransferFenceFixture.*

/** Assembly-driven source-side diagnostic. No target, seal, assertion on elapsed time or reused
  * observation. Wall time uses the ordinary pool; a separate pool/volume profiles the same calls.
  */
object PostgresTransferWitnessMeasurement {
  private def run[A](body: IO[A]): A = body.unsafeRunSync()
  private val wide = Bounds.Production
  private val one = Bounds(1,wide.bytes)
  private val cpu = ManagementFactory.getPlatformMXBean(classOf[com.sun.management.OperatingSystemMXBean])
  private def load = Files.readString(Path.of("/proc/loadavg")).takeWhile(_ != ' ')

  private class Trace extends JdbcConnectionFactory {
    val executes, commits, units, fenceSql = new AtomicLong
    val pids = ConcurrentHashMap.newKeySet[Integer]()
    private def invoke(o: AnyRef,m: Method,a: Array[AnyRef]): AnyRef =
      try m.invoke(o,Option(a).getOrElse(Array.empty[AnyRef])*) catch { case e: InvocationTargetException => throw e.getCause }
    private def proxy[A](t: Class[A])(call: (Method,Array[AnyRef]) => AnyRef): A =
      t.cast(Proxy.newProxyInstance(t.getClassLoader,Array(t),(_,m,a) => call(m,a)))
    def open(url: String, props: Properties): Connection = {
      val c = DriverManager.getConnection(url,props)
      pids.add(c.unwrap(classOf[PGConnection]).getBackendPID)
      proxy(classOf[Connection]) { (method,args) =>
        val result = invoke(c,method,args)
        if (method.getName == "commit") commits.incrementAndGet()
        def statement[A <: Statement](t: Class[A],prepared: String): A = proxy(t) { (m,a) =>
          if (m.getName.startsWith("execute")) {
            executes.incrementAndGet()
            val sql = Option(prepared).orElse(Option(a).flatMap(_.headOption).map(_.toString)).getOrElse("")
            if (sql.contains("pg_advisory_xact_lock_shared")) units.incrementAndGet()
            val caller = Thread.currentThread().getStackTrace.iterator.map(_.getClassName).find { n =>
              n.startsWith("chronicle.") && !n.startsWith("chronicle.storage.transfer.PostgresTransferWitnessMeasurement") && !n.startsWith("chronicle.Sql")
            }
            if (caller.exists(_.startsWith("chronicle.PostgresTransferFence"))) fenceSql.incrementAndGet()
          }
          invoke(result,m,a)
        }
        method.getName match {
          case "prepareStatement" => statement(classOf[PreparedStatement],args(0).toString)
          case "createStatement" => statement(classOf[Statement],null)
          case _ => result
        }
      }
    }
    def backendKiB: Long = pids.asScala.iterator.map { pid =>
      val p = Path.of(s"/proc/$pid/status")
      if (!Files.exists(p)) 0L else Files.readAllLines(p).asScala.find(_.startsWith("VmRSS:")).fold(0L)(_.split("\\s+")(1).toLong)
    }.maxOption.getOrElse(0L)
  }

  // Sum phase counters over identical calls. Directory-relative channels need not report an absolute path: attribute force events by stack, not
  // inferred from a directory commit. Wall timings exclude JFR, JDBC wrappers and samplers.
  private class Meter(label: String,base: Path,trace: Option[Trace]) {
    def apply[A](phase: String,n: Int = 1,records: Int = 0,framed: Long = 0)(body: => A): A = {
      val before = trace.map(t => (t.executes.get,t.commits.get,t.units.get,t.fenceSql.get))
      val heap,rss = new AtomicLong
      val stop = new AtomicBoolean(false)
      def sample(t: Trace): Unit = {
        heap.accumulateAndGet(ManagementFactory.getMemoryMXBean.getHeapMemoryUsage.getUsed,math.max)
        rss.accumulateAndGet(t.backendKiB,math.max)
      }
      val sampler = trace.map(t => Thread.ofPlatform().daemon().start(() => while (!stop.get()) { sample(t); Thread.sleep(20) }))
      val recording = trace.map { _ =>
        require(FlightRecorder.getFlightRecorder.getEventTypes.asScala.exists(_.getName == "jdk.FileForce"))
        val r = new Recording; r.enable("jdk.FileForce").withoutThreshold().withStackTrace(); r.start(); r
      }
      val beginLoad = load; val cpu0 = cpu.getProcessCpuTime; val start = System.nanoTime()
      try {
        var last = body; var i = 1
        while (i < n) { last = body; i += 1 }
        val ms = (System.nanoTime()-start)/1e6; val cpuMs = (cpu.getProcessCpuTime-cpu0)/1e6; val endLoad = load
        val profile = trace.zip(before).map { (t,b) =>
          val r = recording.get; r.stop()
          val tmp = Files.createTempFile(base.getParent,"force-",".jfr")
          val (count,all) = try {
            r.dump(tmp)
            val events = RecordingFile.readAllEvents(tmp).asScala.filter(_.getEventType.getName == "jdk.FileForce")
            events.count(e => Option(e.getStackTrace).exists(_.getFrames.asScala.exists { frame =>
              val owner = frame.getMethod.getType.getName
              owner.startsWith("chronicle.PostgresTransferBlockDirectory") || owner.startsWith("chronicle.PostgresTransferOrderDirectory")
            })) -> events.size
          } finally Files.delete(tmp)
          s"exec=${t.executes.get-b._1} commits=${t.commits.get-b._2} units=${t.units.get-b._3} fenceSql=${t.fenceSql.get-b._4} dirForces=$count allForces=$all peakHeapB=${heap.get} maxBackendRssKiB=${rss.get}"
        }.getOrElse("untraced")
        println(f"$label $phase n=$n rowsEach=$records bytesEach=$framed msEach=${ms/n}%.3f rowsSec=${records*n*1000/ms}%.2f framedMBs=${framed*n/ms/1000}%.4f cpuMs=$cpuMs%.2f load=$beginLoad->$endLoad $profile")
        last
      } finally { stop.set(true); sampler.foreach(_.join()); recording.foreach(_.close()) }
    }
  }

  private final case class Origin(id: UUID, passage: UUID, count: Int)
  private def span(o: Origin,i: Int): Record.Span = Record.Span(o.id,o.passage,i,SpanBytes(s"span-$i",i,0,1))
  private def plant(f: PostgresTransferFenceFixture.Fixture,session: UUID,population: Int): Vector[Origin] = {
    // Two flat published origins, one short and one long, with identical sampled keys and
    // values across revisions and placements. Native reader fixture, not a closed archive.
    val origins = Vector(3,population-3).zipWithIndex.map { (n,i) => Origin(new UUID(1,i),new UUID(2,i),n) }
    origins.foreach { o =>
      f.db.transaction { c =>
      Sql.exec(c,"INSERT INTO ch_generations(id,session_id,revision,profile,passage_format,passage_count) VALUES(?,?,1,?,'ContextAwareProblems',1)",o.id,session,f.db.profiles.preferred.profile)
      Sql.exec(c,"INSERT INTO ch_problem_passages(generation,id,ordinal,initial_summary,value,span_count) VALUES(?,?,0,'summary','{}',?)",o.id,o.passage,o.count)
      }
      (0 until o.count by 1024).foreach { start => f.db.transaction { c =>
        Sql.exec(c,"""INSERT INTO ch_problem_spans(generation,passage_id,ordinal,message_id,message_position,start_byte,end_byte)
          SELECT ?,?,i,'span-'||i,i,0,1 FROM generate_series(?,?) i""",o.id,o.passage,start,math.min(o.count,start+1024)-1)
      }}
    }
    origins
  }

  private def measure(f: PostgresTransferFenceFixture.Fixture,db: Database,w: Frozen,bindings: PostgresTransferFence.Bindings,
    root: Option[PostgresTransferPreparation.RootBorrow],origins: Vector[Origin],trace: Option[Trace],base: Path): Unit = {
    val fence = current(db,bindings); val snap = ExportWitness.Source(w).snapshot
    val kind = Kind.Span; val o = origins.last
    val meter = new Meter(s"${if(root.isEmpty) "Store" else "Files"}/${origins.map(_.count).sum}/${if(trace.isEmpty) "wall" else "profile"}",base,trace)
    val reps = if (trace.nonEmpty) 1 else 100
    val checkRoot = root.fold(IO.unit)(_.requireUnchanged)
    val stop = new AtomicBoolean(false)
    val running = IO { if (stop.get) throw TransferFailure(Refusal.Interrupted) }
    var index: PostgresTransferOrderSeam.Index = null
    val factory = new PostgresTransferOrderSeam.Factory {
      def open(path: Path,frozen: Frozen,blocks: Set[Kind],orders: Set[Kind]): PostgresTransferOrderSeam.CombinedDirectory = {
        val d = PostgresTransferOrderDirectory.open(path,frozen,blocks,orders); index = d.order; d
      }
    }
    val resource = PostgresTransferPreparation.openWith(fence,w,base,db.profiles,f.config.indexingPolicy.defaultEnabled,root,factory)
    val (cold,release) = meter("first-open")(run(resource.allocated))
    try meter("prepare")(run(cold.prepareForSeal(wide,wide))) finally run(release)
    val (p,close) = meter("reopen")(run(resource.allocated))
    try {
      val unchanged = IO { if (p.frozen != w) throw TransferFailure(Refusal.SourceChanged) } *> checkRoot *> p.requireUnchanged
      val standing = fence.standing.map(s => if (s != SourceStanding.Frozen(w)) throw TransferFailure(Refusal.SourceChanged))
      val empty = fence.readFrozen(w)(_ => ())
      meter("empty-first")(run(empty)); meter("empty",reps)(run(empty)); meter("standing",reps)(run(standing))
      meter("historical",reps)(run(empty *> empty *> standing)); meter("unchanged",reps)(run(unchanged))
      def cursor(r: Record) = Cursor(r.kind,snap,CursorPosition.Keyset(key(r)))
      def sample(label: String,k: Kind,after: Option[Cursor],b: Bounds,expected: Vector[Record],n: Int): Page = {
        val page = p.page(k,after,b)
        val bracket = running *> checkRoot *> unchanged *> (running *> checkRoot *> page).flatTap(_ => unchanged).flatTap(_ => standing)
        val bytes = expected.map(encode(_).size.toLong).sum
        def checked(operation: IO[Page]): Page = { val got = run(operation); require(got.records == expected,label); got }
        // Observe correctness once outside timed loops, including the returned cursor.
        val want = checked(page); require(checked(bracket) == want)
        if (trace.nonEmpty && k == kind) {
          val native = new PostgresFrozenTransferPublication(PostgresTransferDatumRenderer,index)
          val q = run(checkRoot *> fence.readFrozen(w)(native.parents(_,w,k,after,b))).read
          require(q.page == want); println(s"$label sampledCandidates=${q.candidates} returned=${q.page.records.size} nativeCharge=${q.nativeBytes} frameBytes=${q.frameBytes}")
        }
        meter(s"$label/page",n,expected.size,bytes)(run(page)); meter(s"$label/bracket",n,expected.size,bytes)(run(bracket))
        want
      }
      val first = sample("early",kind,None,wide,Vector.tabulate(origins.head.count)(span(origins.head,_)),reps)
      val head = run(p.page(kind,first.next,one)); require(head.records == Vector(span(o,0)))
      val after = head.next; require(after.isDefined)
      val ordinary = run(p.page(kind,after,wide)); val count = ordinary.records.size
      require(count > 1 && count < o.count-3)
      sample("materialized",kind,after,wide,Vector.tabulate(count)(i => span(o,i+1)),reps)
      val bytes = Vector(span(o,1),span(o,2)).map(encode(_).size.toLong).sum
      val byteShort = sample("byte-short",kind,after,Bounds(wide.records,bytes),Vector(span(o,1),span(o,2)),reps)
      require(byteShort.next.contains(cursor(span(o,2))),"byte-short continuation did not name planted span 2")
      sample("singleton",kind,after,one,Vector(span(o,1)),reps)
      val near = run(p.page(kind,Some(cursor(span(o,o.count-4))),one)); require(near.records == Vector(span(o,o.count-3)))
      val short = sample("late-short",kind,near.next,wide,Vector(span(o,o.count-2),span(o,o.count-1)),reps)
      require(short.next.isEmpty)
      val last = run(p.page(kind,Some(cursor(short.records.head)),one)); require(last.records == short.records.tail && last.next.nonEmpty)
      sample("late-EOF",kind,last.next,wide,Vector.empty,reps)
      sample("empty-kind",Kind.Group,None,wide,Vector.empty,reps)
      val user = f.db.transaction(c => Sql.rows(c,"SELECT id,login,enabled,credential FROM ch_users ORDER BY id COLLATE \"C\" LIMIT 1")(r => Record.User(r.getString(1),r.getString(2),r.getBoolean(3),r.getString(4))).toVector); require(user.nonEmpty)
      sample("product-user",Kind.User,None,one,user,reps)
    } finally run(close)
  }

  private def fixture(population: Int,files: Boolean): Unit = owned { f =>
    f.db.initialize(); val active = run(current(f.db).standing).asInstanceOf[SourceStanding.Active]
    DiskByteFixture.unbound { disk =>
      val binding = disk.reserve().copy(archive=active.archive); disk.adopt(binding)
      Using.resource(disk.openExclusive(binding)) { bytes =>
        val root = Option.when(files)(PostgresTransferPreparation.RootBorrow(PostgresFrozenTransferArchiveFiles.RootBytes(binding,bytes),
          IO.blocking { bytes.candidates(Shard(0),None,1); () })) // live marker and object-tree check on the held exclusive handle
        val bindings = stored.copy(placement=if (files) Placement.Files(binding) else Placement.Store)
        val snapshot = PgFixtures.snapshot()
        val receipt = if (!files) new PostgresArchive(f.db,f.config).ingest("a",snapshot)
        else Using.resource(new Database(f.config,f.db.profiles)) { sessions =>
          new PostgresFileWrites.External(binding,bytes).archive(f.db,f.config,RevisionLayoutPolicy.production,RawStream.Policy.production,
            logstage.IzLogger(),new PostgresFilePlacement.Gate(sessions)).ingest("a",snapshot)
        }
        val origins = plant(f,receipt.sessionId,population)
        val w = run(current(f.db,bindings).freeze(request(bindings.placement)))
        println(s"origins=${origins.map(_.count)} Span messageId=span-<decimal ordinal> pos=ordinal [0,1); spans have no vectors/postings")
        DiskByteFixture.fresh { path => measure(f,f.db,w,bindings,root,origins,None,Files.createTempDirectory(path,"volume-")) }
        val t = new Trace
        Using.resource(Database.withFactory(f.config,f.db.profiles,t)) { d =>
          DiskByteFixture.fresh { path => measure(f,d,w,bindings,root,origins,Some(t),Files.createTempDirectory(path,"volume-")) }
        }
      }
    }
  }
  def main(args: Array[String]): Unit = {
    val Array(population, placement) = args: @unchecked
    require(Set("Store","Files")(placement))
    fixture(population.toInt,placement == "Files")
  }
}
