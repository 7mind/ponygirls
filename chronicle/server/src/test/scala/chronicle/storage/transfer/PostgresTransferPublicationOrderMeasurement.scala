package chronicle.storage.transfer

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.api.PassageFormat
import chronicle.storage.transfer.Manifest.*
import chronicle.PostgresTransferOrderSeam.*
import chronicle.PostgresFrozenTransferRead.Query
import chronicle.PostgresTransferFence.ReadSession
import java.lang.management.ManagementFactory
import java.lang.reflect.{InvocationTargetException, Method, Proxy}
import java.nio.file.{Files,Path}
import java.sql.{Connection,DriverManager,PreparedStatement,Statement}
import java.time.Duration
import java.util.{Properties,UUID}
import java.util.concurrent.{ConcurrentLinkedQueue,TimeUnit}
import java.util.concurrent.atomic.{AtomicBoolean,AtomicLong}
import jdk.jfr.Recording
import jdk.jfr.consumer.RecordingFile
import ponygirls.runtime.JdbcConnectionFactory
import scala.jdk.CollectionConverters.*
import scala.util.Using

/** A reporting entrance, not a timing test. Run through the owned, durable PostgreSQL wrapper. */
object PostgresTransferPublicationOrderMeasurement {
  import PostgresTransferFenceFixture.*

  private[transfer] val kinds = Vector(Kind.Piece,Kind.PieceLink,Kind.Span)
  private[transfer] def run[A](io: IO[A]): A = io.unsafeRunSync()
  private[transfer] def temporary[A](use: Path => A): A = temporaryUnder(None)(use)
  private def temporaryUnder[A](parent: Option[Path])(use: Path => A): A = {
    val path = parent.fold(Files.createTempDirectory("publication-order-"))(Files.createTempDirectory(_,"publication-order-"))
    try use(path) finally Using.resource(Files.walk(path))(_.iterator().asScala.toVector.reverse.foreach(Files.delete))
  }
  private[transfer] def open(d: CombinedDirectory,fence: PostgresTransferFence,frozen: Frozen): Int = {
    var units = 1
    while (run(fence.readFrozen(frozen)(_ => d.prepareStep())) == PostgresTransferBlockSeam.DirectoryState.Checking) units += 1
    units
  }
  private[transfer] def seed(f: Fixture): (UUID,UUID) = {
    f.db.initialize()
    val archive = new PostgresArchive(f.db,f.config)
    val annotator = new ScriptedAnnotator {
      def annotate(owner: String,window: ProblemPassages.Window,previous: Option[ProblemPassages.Carry]): IO[ProblemPassages.Decision] = IO.pure {
        import ProblemPassages.*
        Decision(Vector(Part(Point(0,0),Point(window.fragments.size,0),false,"fixture publication",Nil)))
      }
    }
    val embedder = new Embedder {
      def documents(owner: String,text: List[String]): IO[List[List[Double]]] = IO.pure(text.map(_ => List(1.0,0.0,0.0)))
      def query(owner: String,text: String): IO[List[Double]] = IO.raiseError(new AssertionError("unexpected query"))
    }
    val ingest = archive.ingest("a",chronicle.Fixtures.snapshot())
    require(run(ModelFixtures.worker(archive,annotator,embedder,f.config,logstage.IzLogger()).once))
    val pin = archive.session("a",ingest.sessionId).view
    require(archive.pageChunks("a",ingest.sessionId,0,10,Some(pin)).chunks.nonEmpty)
    ingest.sessionId -> pin.generationId.get
  }

  private[transfer] def plantGeneration(c: Connection,id: UUID,seed: UUID,retired: Boolean): Unit = {
    Sql.exec(c,"""INSERT INTO ch_generations(id,session_id,revision,profile,passage_format,passage_count,retired)
      SELECT ?,session_id,revision,profile,?,0,? FROM ch_generations WHERE id=?""",id,PassageFormat.ContextAwareProblems.toString,retired,seed)
  }
  private[transfer] def plantChunk(c: Connection,id: UUID,origin: UUID,ordinal: Int): Unit =
    Sql.exec(c,"INSERT INTO ch_chunks(id,generation,ordinal,value) VALUES(?,?,?,'{}'::jsonb)",id,origin,ordinal)

  private case class Shape(pieces: Int,passages: Int,spans: Int)
  private def shapes(mode: String): Vector[Shape] = mode match {
    case "control" => Vector.empty
    case "mixed" | "small-mix" | "mini-bulk" => Vector.tabulate(320) { i =>
      val p = if (i%32 == 31) { if (mode == "mixed") 12000 else 1200 }
        else if (i%5 == 0) 0 else if (i%7 == 0) 36 else 3
      Shape(p,if (p == 0) 0 else 1+i%3,if (p == 0) 0 else math.max(3,p/4))
    }
    case "production" => Vector.tabulate(79719) { i =>
      val p = if (i%4001 == 4000) 80000 else if (i%101 == 100) 33000 else if (i%5 == 0) 0
        else if (i%7 == 0) 120 else 12
      Shape(p,if (p == 0) 0 else 2+(if (i%9 == 8) 1 else 0),if (p == 0) 0 else math.max(3,p/4))
    }
    case _ => throw new IllegalArgumentException("expected control, small-mix, mixed or production")
  }
  private def plant(f: Fixture,seed: UUID,shape: Vector[Shape]): Unit = {
    def origin(n: Int) = new UUID(0,n+1L)
    def passage(n: Int,p: Int) = new UUID(1,(n.toLong << 32) + p)
    def blocks(n: Int)(work: (Int,Int) => Unit): Unit = (0 until n by 2048).foreach(i => work(i,math.min(i+2047,n-1)))
    shape.grouped(128).zipWithIndex.foreach { (batch,b) => f.db.transaction { c =>
      batch.indices.foreach(i => plantGeneration(c,origin(b*128+i),seed,false))
    }}
    shape.zipWithIndex.foreach { (a,n) => if (a.pieces > 0) {
      val g = origin(n)
      f.db.transaction { c =>
        (0 until a.passages).foreach { p =>
          val count = (a.spans + a.passages - 1 - p)/a.passages
          Sql.exec(c,"""INSERT INTO ch_problem_passages(generation,id,ordinal,initial_summary,value,span_count)
            VALUES(?,?,?,'','{}'::jsonb,?)""",g,passage(n,p),p,count)
        }
      }
      blocks(a.pieces) { (lo,hi) => f.db.transaction { c =>
        val chunkId = "pg_catalog.lpad(pg_catalog.to_hex(?::bigint+i),32,'0')::uuid"
        val first = (2L << 59)+(n.toLong << 32)
        Sql.exec(c,s"INSERT INTO ch_chunks(id,generation,ordinal,value) SELECT $chunkId,?,i,'{}'::jsonb FROM pg_catalog.generate_series(?,?) AS q(i)",
          first,g,lo,hi)
        Sql.exec(c,s"""INSERT INTO ch_problem_pieces(generation,chunk_id,piece_ordinal,passage_ordinal)
          SELECT ?,$chunkId,i,i%? FROM pg_catalog.generate_series(?,?) AS q(i)""",g,first,a.passages,lo,hi)
      }}
      (0 until a.passages).foreach { p => blocks((a.spans + a.passages - 1 - p)/a.passages) { (lo,hi) => f.db.transaction { c =>
        Sql.exec(c,"""INSERT INTO ch_problem_spans(generation,passage_id,ordinal,message_id,message_position,start_byte,end_byte)
          SELECT ?,?,i,'fixture',i,0,1 FROM pg_catalog.generate_series(?,?) AS q(i)""",g,passage(n,p),lo,hi)
      }}}
    }}
  }

  // Keep the large plant set-based as well: fixture commits are not part of the measured walk.
  private def plantProduction(f: Fixture,seed: UUID,shape: Vector[Shape]): Unit = {
    def origin(n: Int) = new UUID(0,n+1L)
    def passage(n: Int,p: Int) = new UUID(1,(n.toLong << 32) + p)
    def chunkFirst(n: Int): Long = (2L << 59)+(n.toLong << 32)
    val statementRows = 2048
    def slices(n: Int): Iterator[(Int,Int)] = (0 until n by statementRows).iterator.map(lo => lo -> math.min(lo+statementRows-1,n-1))
    // Keep the transaction shape and WAL durability. Split only a large planting statement.
    def statements[A](batch: Seq[A])(count: A => Int): Seq[Seq[A]] =
      if (batch.map(count).sum <= statementRows) Vector(batch) else batch.map(Vector(_))
    shape.indices.iterator.grouped(256).foreach { batch => f.db.transaction { c =>
      val values = batch.map(_ => "(?::uuid)").mkString(",")
      Sql.exec(c,s"""INSERT INTO ch_generations(id,session_id,revision,profile,passage_format,passage_count,retired)
        SELECT v.id,g.session_id,g.revision,g.profile,?,0,false
        FROM ch_generations g CROSS JOIN (VALUES $values) AS v(id) WHERE g.id=?""",
        (Vector[Sql.Param](PassageFormat.ContextAwareProblems.toString) ++ batch.map(origin) :+ seed)*)
    }}
    val passages = () => shape.iterator.zipWithIndex.flatMap { (a,n) =>
      (0 until a.passages).iterator.map(p => (n,p,(a.spans+a.passages-1-p)/a.passages))
    }
    passages().grouped(256).foreach { batch => f.db.transaction { c =>
      val values = batch.map(_ => "(?::uuid,?::uuid,?::int,?::bigint,'','{}'::jsonb)").mkString(",")
      Sql.exec(c,s"INSERT INTO ch_problem_passages(generation,id,ordinal,span_count,initial_summary,value) VALUES $values",
        batch.flatMap((n,p,count) => Vector[Sql.Param](origin(n),passage(n,p),p,count.toLong))*)
    }}
    shape.iterator.zipWithIndex.flatMap((a,n) => slices(a.pieces).map((lo,hi) => (n,a.passages,lo,hi)))
      .grouped(4).foreach { batch => f.db.transaction { c =>
        val queries = statements(batch)((_,_,lo,hi) => hi-lo+1).map { part =>
          val values = part.map(_ => "(?::uuid,?::bigint,?::int,?::int,?::int)").mkString(",")
          val args = part.flatMap((n,fan,lo,hi) => Vector[Sql.Param](origin(n),chunkFirst(n),fan,lo,hi))
          val from = s"FROM (VALUES $values) AS v(g,start_id,fan,lo,hi) CROSS JOIN LATERAL pg_catalog.generate_series(v.lo,v.hi) q(i)"
          from -> args
        }
        val id = "pg_catalog.lpad(pg_catalog.to_hex(v.start_id+i),32,'0')::uuid"
        queries.foreach((from,args) => Sql.exec(c,s"INSERT INTO ch_chunks(id,generation,ordinal,value) SELECT $id,v.g,i,'{}'::jsonb $from",args*))
        queries.foreach((from,args) => Sql.exec(c,s"INSERT INTO ch_problem_pieces(generation,chunk_id,piece_ordinal,passage_ordinal) SELECT v.g,$id,i,i%v.fan $from",args*))
      }}
    passages().flatMap((n,p,count) => slices(count).map((lo,hi) => (n,p,lo,hi))).grouped(4).foreach { batch => f.db.transaction { c =>
      statements(batch)((_,_,lo,hi) => hi-lo+1).foreach { part =>
        val values = part.map(_ => "(?::uuid,?::uuid,?::int,?::int)").mkString(",")
        val args = part.flatMap((n,p,lo,hi) => Vector[Sql.Param](origin(n),passage(n,p),lo,hi))
        Sql.exec(c,s"""INSERT INTO ch_problem_spans(generation,passage_id,ordinal,message_id,message_position,start_byte,end_byte)
          SELECT v.g,v.p,i,'fixture',i,0,1 FROM (VALUES $values) AS v(g,p,lo,hi) CROSS JOIN LATERAL pg_catalog.generate_series(v.lo,v.hi) q(i)""",args*)
      }
    }}
  }

  private[transfer] class Meter(trace: Boolean = false, profileCommits: Boolean = false) extends JdbcConnectionFactory {
    private val observed = new ConcurrentLinkedQueue[Query]
    def drain(): Vector[Query] = Iterator.continually(observed.poll()).takeWhile(_ != null).toVector
    val executes = new AtomicLong
    val commits = new AtomicLong
    val jdbcTime = new AtomicLong
    val commitTime = new AtomicLong
    def snapshot = Vector(executes.get(),commits.get(),jdbcTime.get())
    private def invoke(target: AnyRef,m: Method,a: Array[AnyRef]): AnyRef =
      try m.invoke(target,Option(a).getOrElse(Array.empty[AnyRef])*)
      catch { case e: InvocationTargetException => throw e.getCause }
    private def proxy[A <: AnyRef](klass: Class[A])(call: (Method,Array[AnyRef]) => AnyRef): A =
      klass.cast(Proxy.newProxyInstance(klass.getClassLoader,Array(klass),(_,m,a) => call(m,a)))
    private def statement[A <: Statement](klass: Class[A],value: AnyRef,sql: String): A = {
      val parameters = scala.collection.mutable.Map.empty[Int,Sql.Param]
      proxy(klass) { (m,a) =>
        val op = m.getName
        if (!op.startsWith("execute")) {
          if (trace && a != null && a.length == 2 && Set("setString","setInt","setLong","setBoolean","setObject")(op)) {
            val i = a(0).asInstanceOf[java.lang.Integer].intValue()
            a(1) match {
              case v: String => parameters(i)=v
              case v: UUID => parameters(i)=v
              case v: java.lang.Integer => parameters(i)=v.intValue()
              case v: java.lang.Long => parameters(i)=v.longValue()
              case v: java.lang.Boolean => parameters(i)=v.booleanValue()
              case _ => ()
            }
          }
          invoke(value,m,a)
        } else {
          if (trace && op == "executeQuery") observed.add(Query(sql,parameters.toVector.sortBy(_._1).map(_._2)))
          executes.incrementAndGet()
          val start = System.nanoTime()
          try invoke(value,m,a) finally jdbcTime.addAndGet(System.nanoTime()-start)
        }
      }
    }
    def open(url: String,properties: Properties): Connection = {
      val delegate = DriverManager.getConnection(url,properties)
      proxy(classOf[Connection]) { (m,a) =>
        val op = m.getName
        val value = if (op == "commit" && profileCommits) {
          val started = System.nanoTime()
          try invoke(delegate,m,a) finally commitTime.addAndGet(System.nanoTime()-started)
        } else invoke(delegate,m,a)
        op match {
          case "commit" => commits.incrementAndGet(); value
          case "prepareStatement" => statement(classOf[PreparedStatement],value,a(0).asInstanceOf[String])
          case "createStatement" => statement(classOf[Statement],value,"")
          case _ => value
        }
      }
    }
  }

  /** Only the attribution run uses these probes. Directory calls still execute on the original
    * handle inside the original session. Count the outer calls once, not their internal work. */
  private final class UnitTiming {
    private var gross = 0L; private var pre = 0L; private var callback = 0L; private var post = 0L
    private var directory = 0L; private var update = 0L; private var commit = 0L
    private var witnessJdbc = 0L; private var readerJdbc = 0L
    private def timed[A](writing: Boolean)(call: => A): A = {
      val begin = System.nanoTime()
      try call finally {
        val elapsed = System.nanoTime()-begin
        directory += elapsed
        if (writing) update += elapsed
      }
    }
    def index(source: Index): Index = new Index {
      def partition(f: Frozen,k: Kind,locked: Long => Option[HeapFile]): Partition = {
        val p = timed(false)(source.partition(f,k,locked))
        new Partition {
          def state: State = timed(false)(p.state)
          def dependencies: Set[Heap] = timed(false)(p.dependencies)
          def prepare(s: Step): Unit = timed(true)(p.prepare(s))
          def seek(after: Option[Key],limit: Int): Vector[Entry] = timed(false)(p.seek(after,limit))
          def exact(start: Key): Option[Entry] = timed(false)(p.exact(start))
          def covering(child: Key): Option[Entry] = timed(false)(p.covering(child))
          def boundary(start: BlockStart): Option[Boundary] = timed(false)(p.boundary(start))
          def compared: Frontier = timed(false)(p.compared)
          def compare(s: Step): Unit = timed(true)(p.compare(s))
        }
      }
    }
    def unit[A](fence: PostgresTransferFence,frozen: Frozen,meter: Meter)(op: ReadSession => A): A = {
      val commitBefore = meter.commitTime.get()
      val jdbcBefore = meter.jdbcTime.get()
      val started = System.nanoTime()
      val (result,entered,left,insideJdbc) = run(fence.readFrozen(frozen) { s =>
        val entered = System.nanoTime()
        val before = meter.jdbcTime.get()
        val result = op(s)
        val left = System.nanoTime()
        (result,entered,left,meter.jdbcTime.get()-before)
      })
      val returned = System.nanoTime()
      gross += returned-started; pre += entered-started; callback += left-entered; post += returned-left
      commit += meter.commitTime.get()-commitBefore
      readerJdbc += insideJdbc; witnessJdbc += meter.jdbcTime.get()-jdbcBefore-insideJdbc
      result
    }
    def summary(units: Int): String = {
      def ms(ns: Long): String = f"${ns/1e6/units}%.3f"
      s"msPerUnit checked=${ms(gross)} readBefore=${ms(pre)} readAfter=${ms(post)} commitInReadAfter=${ms(commit)} " +
        s"orderCallback=${ms(callback)} directory=${ms(directory)} updateInDirectory=${ms(update)} readerOwn=${ms(callback-directory)} " +
        s"jdbcInBracket=${ms(witnessJdbc)} jdbcInOrder=${ms(readerJdbc)}"
    }
  }

  private def load: String = Using.resource(Files.lines(Path.of("/proc/loadavg")))(_.findFirst.get().split(" ").head)
  private def processCPU(pid: Int): Long = ProcessHandle.of(pid.toLong).flatMap(_.info().totalCpuDuration()).orElse(Duration.ZERO).toNanos
  private def disk(path: Path): Long = Using.resource(Files.walk(path))(_.iterator().asScala.filter(Files.isRegularFile(_)).map(Files.size).sum)
  private def withForces[A](profile: Boolean,base: Path)(body: => A): (A,Long,Long) = if (!profile) (body,-1L,-1L) else {
    Using.resource(new Recording()) { rec =>
      rec.enable("jdk.FileForce").withThreshold(Duration.ZERO)
      val file = base.resolve("profile.jfr")
      rec.start()
      val result = body
      rec.stop(); rec.dump(file)
      // The secure directory descriptor can give FileChannel a relative name. The read-only
      // JDBC work forces no JVM files; PostgreSQL's own WAL forces are not FileForce events here.
      val forces = RecordingFile.readAllEvents(file).asScala.filter(_.getEventType.getName == "jdk.FileForce")
      Files.delete(file)
      (result,forces.size.toLong,forces.map(_.getDuration.toNanos).sum)
    }
  }

  private final class PeakSample(pid: Int) extends AutoCloseable {
    private val alive = new AtomicBoolean(true)
    private val heap = new AtomicLong
    private val backend = new AtomicLong
    private val memory = ManagementFactory.getMemoryMXBean
    private val proc = Path.of(s"/proc/$pid/status")
    private val worker = new Thread(() => {
      while (alive.get()) {
        heap.accumulateAndGet(memory.getHeapMemoryUsage.getUsed,math.max)
        if (Files.isRegularFile(proc)) Using.resource(Files.lines(proc)) { lines =>
          lines.filter(_.startsWith("VmRSS:")).findFirst().ifPresent(s =>
            backend.accumulateAndGet(s.stripPrefix("VmRSS:").trim.takeWhile(_.isDigit).toLong*1024L,math.max))
        }
        Thread.sleep(10)
      }
    },"publication-order-memory-sample")
    worker.setDaemon(true)
    worker.start()
    def summary: String = s"sampledJvmHeapB=${heap.get()} sampledPgBackendRssB=${backend.get()}"
    def close(): Unit = { alive.set(false); worker.join() }
  }
  private def population(f: Fixture,shape: Vector[Shape],seed: UUID,bulk: Boolean): Vector[Long] = {
    val relations = Vector("ch_generations" -> "id","ch_chunks" -> "generation","ch_problem_pieces" -> "generation",
      "ch_problem_passages" -> "generation","ch_problem_spans" -> "generation")
    if (!bulk) f.db.transaction(c => relations.map((t,_) => Sql.one(c,s"SELECT count(*) FROM $t")(_.getLong(1)).get))
    else {
      // Count the planted population independently of order, in indexed ranges under the same
      // fixture statement bound. Only the product seed and the deterministic origin range were written.
      val product = f.db.transaction(c => relations.map((t,col) => Sql.one(c,s"SELECT count(*) FROM $t WHERE $col=?",seed)(_.getLong(1)).get))
      (0 until shape.size by 256).foldLeft(product) { (all,lo) =>
        val first = new UUID(0,lo+1L); val last = new UUID(0,math.min(lo+256,shape.size).toLong)
        val counts = f.db.transaction { c =>
          Sql.exec(c,"SET LOCAL enable_seqscan=off")
          relations.map((t,col) => Sql.one(c,s"SELECT count(*) FROM $t WHERE $col>=? AND $col<=?",first,last)(_.getLong(1)).get)
        }
        all.zip(counts).map(_+_)
      }
    }
  }
  private val ColdAdmission = Duration.ofMinutes(10)
  private val LoadPoll = Duration.ofSeconds(8)
  private val RestartDeadline = Duration.ofMinutes(3)
  private val ColdJvmDeadline = Duration.ofMinutes(45)
  private val ProcessGrace = Duration.ofSeconds(5)

  private def restartLoad(limit: Double): Double = {
    require(limit.isFinite && limit > 0,"invalid restart load limit")
    val start = System.nanoTime()
    var observed = load.toDouble
    while (observed >= limit) {
      val remaining = ColdAdmission.toNanos-(System.nanoTime()-start)
      if (remaining <= 0) throw new IllegalStateException(s"measurement interrupted before cold restart: load $observed did not fall below $limit within $ColdAdmission")
      TimeUnit.NANOSECONDS.sleep(math.min(remaining,LoadPoll.toNanos))
      observed = load.toDouble
    }
    observed
  }
  private def awaitOwned(process: Process,what: String,deadline: Duration): Unit = {
    try {
      if (!process.waitFor(deadline.toMillis,TimeUnit.MILLISECONDS))
        throw new IllegalStateException(s"measurement interrupted: $what exceeded $deadline")
      require(process.exitValue() == 0,s"$what failed: exit ${process.exitValue()}")
    } finally if (process.isAlive) {
      process.destroy()
      try {
        if (!process.waitFor(ProcessGrace.toMillis,TimeUnit.MILLISECONDS)) {
          process.destroyForcibly()
          if (!process.waitFor(ProcessGrace.toMillis,TimeUnit.MILLISECONDS))
            System.err.println(s"$what did not exit after forced termination")
        }
      } finally if (process.isAlive) process.destroyForcibly()
    }
  }

  private def report(f: Fixture,shape: Vector[Shape],label: String,profile: Boolean,cold: Boolean): Unit = {
    val (_,seedId) = seed(f)
    val plantedAt = System.nanoTime()
    val bulk = label == "production" || label == "mini-bulk"
    if (bulk) plantProduction(f,seedId,shape) else plant(f,seedId,shape)
    val counts = population(f,shape,seedId,bulk)
    val (fs,bytes) = f.db.transaction { c =>
      val fs = Sql.one(c,"SELECT current_setting('fsync'),current_setting('synchronous_commit'),current_setting('full_page_writes')")(
        r => Vector(r.getString(1),r.getString(2),r.getString(3))).get
      (fs,Sql.one(c,"SELECT pg_catalog.pg_database_size(pg_catalog.current_database())")(_.getLong(1)).get)
    }
    require(fs == Vector("on","on","on"),s"not durable: $fs")
    val hist = shape.groupMapReduce { s =>
      if (s.pieces == 0) "empty" else if (s.pieces <= 12) "1–12" else if (s.pieces <= 128) "13–128" else "129+"
    }(_ => 1)(_+_)
    println(s"population $label generation/chunk/link/passage/span=$counts plantedHistogram=$hist maxOrigin=${shape.map(_.pieces).maxOption} " +
      s"maxPassageFanout=${shape.map(_.passages).maxOption} plantSeconds=${(System.nanoTime()-plantedAt)/1e9} dbB=$bytes load=$load " +
      s"durability=$fs scalars=uuid/int4,int8 syntheticPayload=jsonb-empty vector=none controlVectorWidth=3")
    val (rows,parents) = f.db.transaction { c =>
      val chunks = Sql.one(c,"SELECT count(*) FROM ch_chunks WHERE generation=?",seedId)(_.getLong(1)).get
      val links = Sql.one(c,"SELECT count(*) FROM ch_problem_pieces WHERE generation=?",seedId)(_.getLong(1)).get
      val spans = Sql.one(c,"SELECT count(*),count(DISTINCT passage_id) FROM ch_problem_spans WHERE generation=?",seedId)(r => r.getLong(1)->r.getLong(2)).get
      val syntheticPieces = shape.map(_.pieces.toLong).sum
      val syntheticOrigins = shape.count(_.pieces > 0)
      val syntheticPassages = shape.map(_.passages.toLong).sum
      (Vector(syntheticPieces+chunks,syntheticPieces+links,shape.map(_.spans.toLong).sum+spans._1),
        Vector(syntheticOrigins.toLong+(if (chunks>0) 1 else 0),syntheticOrigins.toLong+(if (links>0) 1 else 0),syntheticPassages+spans._2))
    }
    require(counts(1) == rows(0) && counts(2) == rows(1) && counts(4) == rows(2))
    if (cold) {
      val root = Path.of(sys.env("PONYGIRLS_OWNED_CHRONICLE_POSTGRES_ROOT")).toRealPath()
      val data = root.resolve("data").toRealPath()
      val initial = chronicle.Fixtures.config()
      val served = Using.resource(DriverManager.getConnection(initial.jdbcUrl,initial.databaseUser,chronicle.Fixtures.databasePassword)) { c =>
        Sql.one(c,"SELECT current_setting('data_directory')")(_.getString(1)).get
      }
      require(data.getParent == root && Path.of(served).toRealPath() == data,"not the wrapper's owned cluster")
      val admitted = restartLoad(sys.env("ORDER_MEASURE_START_LIMIT").toDouble)
      println(s"owned cluster restart load=$admitted, OS page cache uncontrolled")
      val pgCtl = Path.of(sys.env("POSTGRES_HOME"),"bin","pg_ctl")
      val restart = new ProcessBuilder(pgCtl.toString,"-D",data.toString,"-m","fast","-w","-l",root.resolve("server.log").toString,"restart")
        .inheritIO().start()
      awaitOwned(restart,"owned PostgreSQL restart",RestartDeadline)
      val java = Path.of(System.getProperty("java.home"),"bin","java").toString
      val jdbcDatabase = f.config.jdbcUrl.substring(f.config.jdbcUrl.lastIndexOf('/')+1)
      val args = Vector(java,"-cp",System.getProperty("java.class.path"),"chronicle.storage.transfer.PostgresTransferPublicationOrderMeasurement",
        "cold-walk",label,jdbcDatabase,f.config.databaseUser,profile.toString) ++ (rows ++ parents).map(_.toString)
      val child = new ProcessBuilder(args*).inheritIO().start()
      awaitOwned(child,"cold and warm measurement JVM",ColdJvmDeadline)
    } else walk(f.config,label,rows,parents,profile,firstCold=false)
  }

  private def walk(config: Config,label: String,rows: Vector[Long],parents: Vector[Long],profile: Boolean,firstCold: Boolean): Unit = {
    val probe = new Meter(profileCommits=profile)
    // The wrapper removes this owned root even if the cold JVM is terminated before its finally.
    val ownedScratch = Option.when(firstCold)(Path.of(sys.env("PONYGIRLS_OWNED_CHRONICLE_POSTGRES_ROOT")).toRealPath())
    val ps = ManagementFactory.getPlatformMXBean(classOf[com.sun.management.OperatingSystemMXBean])
    Using.resource(Database.withFactory(config,IndexProfileCatalog.current(config),probe)) { db =>
      val fence = current(db)
      val frozen = run(fence.freeze(request()))
      val durability = run(fence.readFrozen(frozen)(s => Sql.one(s.connection,
        "SELECT current_setting('fsync'),current_setting('synchronous_commit'),current_setting('full_page_writes')")(
        r => Vector(r.getString(1),r.getString(2),r.getString(3))).get))
      require(durability == Vector("on","on","on"),s"not durable: $durability")
      val passes = Vector(if (firstCold) "cold/fresh" else "fresh","warm/reopened")
      for (cache <- passes) temporaryUnder(ownedScratch) { base =>
        val advances = new AtomicLong
        val factory = PostgresTransferOrderDirectory.configured(PostgresTransferOrderDirectory.SortBudget,event =>
          if (event == "committed") advances.incrementAndGet())
        var volume = factory.open(base,frozen,Set(Kind.Profile),kinds.toSet)
        try {
          val recovery = open(volume,fence,frozen)
          println(s"$label $cache initialRecoveryUnits=$recovery durable=$durability")
          val prep = scala.collection.mutable.Map.empty[Kind,Double]
          for (comparison <- Vector(false,true); (kind,i) <- kinds.zipWithIndex) {
            var units = 0
            var secs = 0.0
            val pgStats = if (!profile) None else Some(run(fence.readFrozen(frozen)(s => Sql.one(s.connection,
              "SELECT pg_catalog.pg_backend_pid(),temp_bytes FROM pg_catalog.pg_stat_database WHERE datname=current_database()")(
              r => r.getInt(1) -> r.getLong(2)).get)))
            val sampling = pgStats.map((pid,_) => new PeakSample(pid))
            val pgBeforeCPU = pgStats.map((pid,_) => processCPU(pid))
            val before = probe.snapshot
            val beforeAdvance = advances.get()
            val beforeCPU = ps.getProcessCpuTime
            val startLoad = load
            var examinedOrdinals = 0L; var consumedOrdinals = 0L
            var examinedOrigins = 0L; var consumedOrigins = 0L
            var emitted = 0L; var peakReserved = 0L; var reports = 0
            var nativeBytes = 0L; var backendBytes = 0L; var scratchBytes = 0L
            var prefixRecovery = Option.empty[(Int,Double)]
            val attributed = Option.when(profile)(new UnitTiming)
            val ((),forces,forceTime) = try withForces(profile,base) {
              var finished = false
              val begin = System.nanoTime()
              def readerOnVolume() = new PostgresFrozenTransferPublicationOrder(attributed.fold(volume.order)(_.index(volume.order)))
              var reader = readerOnVolume()
              while (!finished) {
                def operation(s: ReadSession): (Boolean,Option[PostgresFrozenTransferPublicationOrder.PieceOrderReport]) =
                  if (comparison) reader.compare(s,frozen,kind) -> None
                  else reader.prepareReported(s,frozen,kind)
                val result = attributed match {
                  case Some(timing) => timing.unit(fence,frozen,probe)(operation)
                  case None => run(fence.readFrozen(frozen)(operation))
                }
                finished = result._1; units += 1
                result._2.foreach { p =>
                  reports += 1
                  examinedOrdinals += p.outcome.examined; consumedOrdinals += p.outcome.consumed
                  examinedOrigins += p.examinedOrigins; consumedOrigins += p.consumedOrigins
                  emitted += p.parents; peakReserved = math.max(peakReserved,p.peakReserved)
                  nativeBytes += p.outcome.charged.native; backendBytes += p.outcome.charged.backend; scratchBytes += p.outcome.charged.scratch
                }
                if (firstCold && cache == "warm/reopened" && kind == Kind.Piece && !comparison && units == 1 && !finished) {
                  val start = System.nanoTime()
                  volume.close()
                  volume = factory.open(base,frozen,Set(Kind.Profile),kinds.toSet)
                  val recovered = open(volume,fence,frozen)
                  reader = readerOnVolume()
                  prefixRecovery = Some(recovered -> ((System.nanoTime()-start)/1e9))
                }
              }
              secs = (System.nanoTime()-begin)/1e9
            } finally sampling.foreach(_.close())
            val after = probe.snapshot.zip(before).map(_-_)
            val phase = if (comparison) "census" else "prepare"
            val cpuMs = (ps.getProcessCpuTime-beforeCPU)/1e6
            val endLoad = load
            val moved = advances.get()-beforeAdvance
            val pgCPU = pgStats.map((pid,_) => (processCPU(pid)-pgBeforeCPU.get)/1e6)
            val temp = pgStats.map { (_,beforeTemp) =>
              run(fence.readFrozen(frozen)(s => Sql.one(s.connection,
                "SELECT temp_bytes FROM pg_catalog.pg_stat_database WHERE datname=current_database()")(_.getLong(1)).get))-beforeTemp
            }
            if (!comparison) prep(kind)=secs
            var returned = 0L
            var afterKey = Option.empty[Key]
            var more = true
            while (more) {
              val entries = run(fence.readFrozen(frozen) { s =>
                val p = new PostgresFrozenTransferPublicationOrder(volume.order).partition(s,frozen,kind)
                if (comparison) require(p.compared == Frontier.End)
                p.seek(afterKey,Bounds.Production.records)
              })
              returned += entries.size
              more = entries.nonEmpty
              afterKey = entries.lastOption.map(PostgresFrozenTransferPublicationOrder.start(_,kind))
            }
            require(returned == parents(i), s"$kind returned $returned parents; fixture owes ${parents(i)}")
            val ordinalRate = if (comparison || kind != Kind.Piece) "n/a" else f"${rows(i)/secs}%.1f"
            println(f"$label $cache $phase $kind sec=$secs%.3f ordinalsPerSec=$ordinalRate parentsPerSec=${returned/secs}%.1f " +
              s"children=${rows(i)} emittedParents=$returned frameB=n/a units=$units advances=$moved statements=${after(0)} commits=${after(1)} " +
              f"jdbcMs=${after(2)/1e6}%.2f forces=$forces forceMs=${forceTime/1e6}%.2f cpuMs=$cpuMs%.2f " +
              s"directoryB=${disk(base)} load=$startLoad->$endLoad")
            if (!comparison && kind == Kind.Piece) {
              if (reports > 0) {
                require(consumedOrdinals == rows(i) && emitted == returned,s"piece work disagrees with plant: $consumedOrdinals/$emitted")
                println(s"$label $cache examinedOrdinals=$examinedOrdinals consumedOrdinals=$consumedOrdinals examinedOrigins=$examinedOrigins " +
                  s"consumedOrigins=$consumedOrigins peakReservedB=$peakReserved summedChargesB(native/backend/scratch)=$nativeBytes/$backendBytes/$scratchBytes " +
                  s"prefixRecovery(units,sec)=$prefixRecovery")
              } else println(s"$label $cache native candidate and charge counters not returned by the reader")
            }
            attributed.foreach(t => println(s"$label $cache $phase $kind attribution excluding prefix recovery and loop bookkeeping ${t.summary(units)}"))
            sampling.foreach(p => println(s"$label $cache $phase $kind ${p.summary} sampledPgBackendCpuMs=${pgCPU.get} pgDatabaseTempDeltaB=${temp.get}"))
            if (comparison) println(f"$label $cache combined $kind sec=${prep(kind)+secs}%.3f")
          }
          if (cache == "warm/reopened") {
            volume.close()
            val start = System.nanoTime()
            volume = factory.open(base,frozen,Set(Kind.Profile),kinds.toSet)
            val reopened = open(volume,fence,frozen)
            val done = run(fence.readFrozen(frozen)(s => kinds.forall(k => new PostgresFrozenTransferPublicationOrder(volume.order).compare(s,frozen,k))))
            require(done)
            println(f"$label reopen-complete units=$reopened sec=${(System.nanoTime()-start)/1e9}%.3f")
          }
        } finally volume.close()
      }
      val cancelling = run(fence.beginCancel(frozen.request.id))
      run(fence.thaw(cancelling,negative(cancelling),None))
    }
  }

  def main(args: Array[String]): Unit = {
    val mode = args.headOption.getOrElse("mixed")
    if (mode == "cold-walk") {
      val initial = chronicle.Fixtures.config()
      require(args.length == 11 && args(2).matches("fence_db_[0-9a-f]{32}") && args(3) == args(2).replace("fence_db_","fence_"))
      val url = initial.jdbcUrl.take(initial.jdbcUrl.lastIndexOf('/')+1)+args(2)
      val config = initial.copy(jdbcUrl=url,databaseUser=args(3))
      walk(config,args(1),args.slice(5,8).map(_.toLong).toVector,args.slice(8,11).map(_.toLong).toVector,args(4).toBoolean,firstCold=true)
    } else owned(f => report(f,shapes(mode),mode,profile=args.drop(1).contains("forces"),cold=args.drop(1).contains("cold")))
  }
}
