package chronicle.storage.transfer

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.{Fixtures as PgFixtures, *}
import chronicle.api.RawFile
import chronicle.storage.transfer.Manifest.*
import java.lang.reflect.{InvocationTargetException, Proxy}
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Path}
import java.security.MessageDigest
import java.sql.{Connection, DriverManager}
import java.util.{Properties, Random}
import java.util.concurrent.{ConcurrentLinkedQueue, TimeUnit}
import java.util.concurrent.atomic.{AtomicBoolean, AtomicInteger, AtomicLong}
import ponygirls.runtime.JdbcConnectionFactory
import scala.jdk.CollectionConverters.*
import scala.util.{Failure, Try, Using}

/** An owned-cluster diagnostic of whole checked FileBlock and independent window units, not an export benchmark. */
object PostgresFrozenTransferArchiveFileLimitMeasurement {
  private val LargestFileBytes = 146057486
  private val ReportedStoredBytes = 102400538
  private val LargeMessages = 38403
  private val LargeMessageBytes = 92000000
  private val LastMessageBytes = 544844
  private val ControlBytes = 2 * BlockBytes + 11
  private val PathName = "synthetic.jsonl"
  private val FileNumber = 0
  private val MeasuredKinds = Vector(Kind.File, Kind.FileBlock)
  private val SampleMillis = 10L
  private val LargePlantLoadCeiling = 100.0

  private def elapsed(since: Long): Long = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - since)
  private def load: Double = Files.readString(Path.of("/proc/loadavg")).takeWhile(_ != ' ').toDouble
  private def hwm(pid: Long): Long = {
    try Files.readString(Path.of(s"/proc/$pid/status")).linesIterator.collectFirst {
      case line if line.startsWith("VmHWM:") => line.split("\\s+")(1).toLong * 1024
    }.getOrElse(0L)
    catch { case _: java.io.IOException => 0L }
  }
  private def digest(bytes: Array[Byte]): Digest = Digest(MessageDigest.getInstance("SHA-256").digest(bytes).toVector)

  private def raw(size: Int, entropy: Int): Array[Byte] = {
    val bytes = new Array[Byte](size)
    val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
    val rng = new Random(8109427)
    val noise = new Array[Byte](BlockBytes)
    var at = 0
    while (at < entropy) {
      rng.nextBytes(noise)
      val n = math.min(noise.length, entropy - at)
      var i = 0
      while (i < n) { bytes(at + i) = alphabet.charAt(noise(i) & 63).toByte; i += 1 }
      at += n
    }
    while (at < bytes.length) {
      bytes(at) = alphabet.charAt((at / 251) % alphabet.length).toByte
      at += 1
    }
    // JSON string records of bounded line length, no final newline: this stays in the legacy layout.
    val stride = 3800
    bytes(0) = '"'.toByte
    var end = stride - 2
    while (end < bytes.length - 3) {
      bytes(end) = '"'.toByte; bytes(end + 1) = '\n'.toByte; bytes(end + 2) = '"'.toByte
      end += stride
    }
    bytes(bytes.length - 1) = '"'.toByte
    val scalar = "€".getBytes(UTF_8)
    System.arraycopy(scalar, 0, bytes, BlockBytes - 1, scalar.length)
    bytes
  }

  private def seed(archive: PostgresArchive, initial: chronicle.api.IngestRequest, content: String, hash: String): RevisionId = {
    val saved = archive.ingest("a", initial.copy(digest = hash, messages = initial.messages.map(_.copy(parentId = None, recordIndex = 0)),
      files = List(RawFile(PathName, hash, content))))
    RevisionId(saved.sessionId, saved.revision)
  }

  private def backendPid(c: java.sql.Connection): Int = c.unwrap(classOf[org.postgresql.PGConnection]).getBackendPID

  /** An immutable synthetic revision and the projections the diagnostic's reads need.
    * Entropy is concentrated in the file to get comparable TOAST size with deterministic message text. */
  private def plantLarge(db: Database, archive: PostgresArchive, initial: chronicle.api.IngestRequest,
    bytes: Array[Byte], hash: Digest): RevisionId = {
    val id = RevisionId(java.util.UUID.randomUUID(), 1)
    val backend = new AtomicInteger(0)
    observe("plant-large-database", backend) { db.transaction { c =>
      backend.set(backendPid(c))
      Sql.exec(c, "SET LOCAL default_toast_compression = lz4")
      Sql.exec(c, "INSERT INTO ch_sources(id,owner,source_key,revision) VALUES(?,'a',?,?)", id.session, archive.sourceKey(initial), id.revision)
      val text = LargeMessageBytes - LastMessageBytes
      val inserted = Sql.exec(c, """INSERT INTO ch_revisions(session_id,revision,snapshot)
        SELECT ?,?,?::jsonb || jsonb_build_object('files',jsonb_build_array(jsonb_build_object('path',?::text,'sha256',?::text,'content',?::text)),
          'messages',jsonb_agg(jsonb_build_object('id','synthetic-'||i,'role','user','recordIndex',i,
            'text',repeat('x',CASE WHEN i=? THEN ? ELSE ?+CASE WHEN i<? THEN 1 ELSE 0 END END)) ORDER BY i))
        FROM generate_series(0,?) AS g(i)""", id.session, id.revision, EpochWriter.envelope(initial.copy(digest = hash.hex)),
        PathName, hash.hex, new String(bytes, UTF_8), LargeMessages-1, LastMessageBytes, text / (LargeMessages-1),
        text % (LargeMessages-1), LargeMessages-1)
      require(inserted == 1)
      val planted = Sql.exec(c, """INSERT INTO ch_messages(session_id,revision,position,message_id,value)
        SELECT r.session_id,r.revision,(m.n-1)::integer,m.value->>'id',m.value FROM ONLY ch_revisions r
        CROSS JOIN LATERAL jsonb_array_elements(r.snapshot->'messages') WITH ORDINALITY AS m(value,n)
        WHERE r.session_id=? AND r.revision=?""", id.session, id.revision)
      require(planted == LargeMessages)
      // Same revision-info row as ArchiveProjection.persist -> info for a legacy revision. The
      // synthetic messages have no timestamps, so the latest instant comes from the envelope.
      val time = ArchiveProjection.latest(initial.metadata, Iterator.empty)
      Sql.exec(c, """INSERT INTO ch_revision_info(session_id,revision,metadata,source,completion,redacted,
        last_timestamp,last_timestamp_order,message_count,lexical_version)
        VALUES(?,?,?::jsonb,?::jsonb,?,?,nullif(?,''),nullif(?,'')::numeric,?,?)""", id.session, id.revision,
        chronicle.Wire.encode(chronicle.api.Metadata.codecJson,initial.metadata).noSpaces,
        chronicle.Wire.encode(chronicle.api.SourceIdentity.codecJson,initial.source).noSpaces,
        initial.completion.toString, initial.redacted, time.fold("")(_.toString), time.fold("")(ArchiveProjection.timestampOrder),
        LargeMessages, ArchiveProjection.lexicalVersion)
    } }
    id
  }

  private def observe[A](label: String, pid: AtomicInteger)(run: => A): A = {
    val polling = new AtomicBoolean(true)
    val peak = new AtomicLong(0L)
    def sample(): Unit = {
      val backend = pid.get()
      if (backend > 0) { val used = hwm(backend.toLong); if (used > peak.get()) peak.set(used) }
    }
    val sampler = new Thread(() => {
      while (polling.get()) { sample(); Thread.sleep(SampleMillis) }
      sample()
    })
    sampler.setDaemon(true)
    val before = load
    sampler.start()
    val start = System.nanoTime()
    try run finally {
      val ms = elapsed(start)
      polling.set(false)
      sampler.join()
      println(s"$label ms=$ms load-before=$before load-after=$load backend-pid=${pid.get()} backend-peak-rss-bytes=${peak.get()} jvm-peak-rss-bytes=${hwm(ProcessHandle.current().pid())}")
    }
  }

  private final class FrozenTransactions extends JdbcConnectionFactory {
    private case class Transaction(ms: Long, loadBefore: Double, loadAfter: Double, end: String, backendHwm: Long)
    @volatile private var active = Option.empty[ConcurrentLinkedQueue[Transaction]]

    def open(url: String, props: Properties): Connection = {
      val c = DriverManager.getConnection(url, props)
      val pid = backendPid(c)
      var transaction = Option.empty[(ConcurrentLinkedQueue[Transaction], Long, Double)]
      Proxy.newProxyInstance(getClass.getClassLoader, Array(classOf[Connection]), (_, method, args) => {
        val parameters = Option(args).getOrElse(Array.empty[AnyRef])
        val name = method.getName
        // The driver starts the real transaction with this first fence statement. Do not count pool reset
        // SQL, and do not issue any probes, change a setting, or replace a checkout in the measured path.
        if (name == "prepareStatement" && parameters.headOption.contains("SET TRANSACTION ISOLATION LEVEL READ COMMITTED, READ ONLY"))
          transaction = active.map(run => (run, System.nanoTime(), load))
        val ends = name == "commit" || name == "rollback" || name == "close"
        var end = name
        try method.invoke(c, parameters*) catch {
          case e: InvocationTargetException => end = s"$name-failed"; throw e.getCause
        } finally if (ends) {
          transaction.foreach { (run, start, before) =>
            run.add(Transaction(elapsed(start), before, load, end, hwm(pid.toLong)))
          }
          transaction = None
        }
      }).asInstanceOf[Connection]
    }

    def time[A](label: String, allTransactions: Boolean)(io: IO[A]): IO[A] = IO.defer {
      val run = new ConcurrentLinkedQueue[Transaction]()
      val before = load
      val start = System.nanoTime()
      active = Some(run)
      io.onError { case e: TransferFailure =>
        IO.println(s"$label refusal=${e.code} kind=${e.kind} range=${e.range}")
      }.guarantee(IO {
        val wall = elapsed(start)
        active = None
        val transactions = run.iterator().asScala.toVector
        println(s"$label wall-ms=$wall transactions=${transactions.size} load-before=$before load-after=$load jvm-hwm-rss-bytes=${hwm(ProcessHandle.current().pid())}")
        val indexed = transactions.zipWithIndex
        val shown = if (allTransactions) indexed else (indexed.maxByOption(_._1.ms).toVector ++ indexed.lastOption).distinct
        shown.foreach { (t, i) =>
          println(s"$label tx=${i+1} ms=${t.ms} end=${t.end} load-before=${t.loadBefore} load-after=${t.loadAfter} backend-hwm-rss-bytes=${t.backendHwm}")
        }
      })
    }
  }

  private def measureAssembly(config: Config, db: Database, root: Path, frozen: Frozen, file: FileId,
    bytes: Array[Byte]): Unit = {
    val timings = new FrozenTransactions
    Using.resource(Database.withFactory(config, db.profiles, timings)) { pool =>
      val fence = PostgresTransferFenceFixture.current(pool)
      val base = Files.createTempDirectory(root, "file-limit-assembly-")
      def open = PostgresTransferPreparation.open(fence, frozen, base, db.profiles, config.indexingPolicy.defaultEnabled, None)
      val bounds = Bounds.Production
      timings.time("assembly-prepare", allTransactions = false)(open.use(_.prepareForSeal(bounds,bounds))).unsafeRunSync()
      val snap = ExportWitness.Source(frozen).snapshot
      val last = (bytes.length-1) / BlockBytes * BlockBytes
      val samples = Vector(0,last).flatMap { at =>
        val size = math.min(BlockBytes, bytes.length-at)
        val wanted = bytes.slice(at, at+size).toVector
        val after = Option.when(at > 0) {
          val k = Key(Kind.FileBlock, Vector(Part.Archive(file.origin), Part.Num(file.file), Part.Num(at-BlockBytes)))
          Cursor(Kind.FileBlock, snap, CursorPosition.Keyset(k))
        }
        // Reopening is outside the timers. Each sample still checks the published volume and its orders.
        Vector(Try {
          val got = open.use(p => timings.time(s"assembled-page-at=$at", allTransactions = true)(p.page(Kind.FileBlock,after,bounds))).unsafeRunSync()
          require(got.records == Vector(Record.FileBlock(file,at.toLong,wanted)))
        }, Try {
          val got = open.use(p => timings.time(s"assembled-window-at=$at", allTransactions = true)(p.fileWindow(file,at.toLong,size))).unsafeRunSync()
          require(got == wanted)
        })
      }
      samples.collectFirst { case Failure(e) => e }.foreach(throw _)
    }
  }

  private def measured(config: Config, db: Database, root: Path, frozen: Frozen, id: RevisionId,
    bytes: Array[Byte], sha: Digest, largest: Boolean, assembled: Boolean): Unit = {
    def unit[A](label: String)(run: PostgresTransferFence.ReadSession => A): A = {
      // A fresh backend makes its high-water mark independent of planting and the other probes.
      Using.resource(new Database(config, db.profiles)) { pool =>
        val backend = new AtomicInteger(0)
        observe(label, backend) {
          PostgresTransferFenceFixture.current(pool).readFrozen(frozen) { s =>
            backend.set(backendPid(s.connection))
            run(s)
          }.unsafeRunSync()
        }
      }
    }
    val legacy = PostgresFrozenTransferArchiveLegacy
    val file = FileId(ArchiveOrigin.Legacy(id), FileNumber)
    unit("effective-deadlines") { s =>
      val settings = Sql.one(s.connection, """SELECT current_setting('server_version'),current_setting('server_encoding'),
        current_setting('transaction_timeout'),current_setting('statement_timeout'),current_setting('lock_timeout'),
        current_setting('log_temp_files')""")(r => (1 to 6).map(r.getString).mkString(" ")).get
      println(s"postgres/encoding/transaction/statement/lock/log-temp=$settings")
    }
    unit("snapshot-sizes") { s =>
      val t = s.table(legacy.Relation)
      val sizes = Sql.one(s.connection, s"""SELECT pg_column_size(snapshot),pg_column_size(snapshot #> '{}'::text[]),
        pg_column_compression(snapshot) FROM ONLY $t WHERE session_id=? AND revision=? AND epoch IS NULL""",
        id.session, id.revision)(r => (r.getInt(1),r.getInt(2),Option(r.getString(3)).getOrElse("none"))).get
      println(s"stored=${sizes._1} expanded=${sizes._2} compression=${sizes._3} file=${bytes.length} windows=${(bytes.length-1)/BlockBytes+1}")
    }
    if (assembled) return measureAssembly(config, db, root, frozen, file, bytes)
    val base = Files.createTempDirectory(root, "file-limit-order-")
    val kinds = MeasuredKinds.toSet
    def reader(d: PostgresFrozenTransferBatch.Handle) = new PostgresFrozenTransferArchive(frozen, PostgresTransferDatumRenderer,
      d.order, new PostgresFrozenTransferArchiveFiles.Reads(None))
    def recover(d: PostgresFrozenTransferBatch.Handle): Unit = {
      var steps = 0
      var phase = PostgresTransferBlockSeam.DirectoryState.Checking
      while (steps < 16 && phase == PostgresTransferBlockSeam.DirectoryState.Checking) {
        phase = unit("order-recovery")(_ => d.prepareStep()); steps += 1
      }
      require(phase != PostgresTransferBlockSeam.DirectoryState.Checking)
    }
    Using.resource(PostgresTransferOrderDirectory.open(base, frozen, Set(Kind.Revision), kinds)) { d =>
      recover(d)
      val archive = reader(d)
      for (compare <- Vector(false, true); k <- MeasuredKinds) {
        var steps = 0
        var done = false
        while (steps < 16 && !done) {
          done = unit(s"order-$k-compare=$compare-step=$steps") { s =>
            if (compare) archive.compareStep(s, frozen, k) else archive.prepareStep(s, frozen, k)
          }
          steps += 1
        }
        require(done)
      }
    }
    val last = (bytes.length - 1) / BlockBytes * BlockBytes
    def size(at: Int): Int = math.min(BlockBytes, bytes.length - at)
    def wanted(at: Int): Bytes = bytes.slice(at, at + size(at)).toVector
    val snap = ExportWitness.Source(frozen).snapshot
    val bounds = Bounds.Production
    val positions = if (largest) Vector(0, last) else Vector(0, BlockBytes, last)
    def trial(label: String)(run: => Unit): Try[Unit] = Try(run).recoverWith {
      case e: TransferFailure =>
        println(s"$label refusal=${e.code} kind=${e.kind} range=${e.range}"); Failure(e)
    }
    val trials = Using.resource(PostgresTransferOrderDirectory.open(base, frozen, Set(Kind.Revision), kinds)) { d =>
      recover(d)
      val archive = reader(d)
      val ref = trial("file-reference") {
        val p = unit("file-reference")(s => archive.parents(s, frozen, Kind.File, None, bounds).read.page)
        require(p.records == Vector(Record.File(file, ValueRef(bytes.length.toLong, sha))))
      }
      val reads = positions.flatMap { at =>
        // Resume at the preceding grid key; the whole product page rederives its revision and file cut.
        val after = Option.when(at > 0) {
          val key = Key(Kind.FileBlock, Vector(Part.Archive(file.origin), Part.Num(FileNumber), Part.Num(at - BlockBytes)))
          Cursor(Kind.FileBlock, snap, CursorPosition.Keyset(key))
        }
        Vector(trial(s"page-at=$at") {
          val p = unit(s"page-at=$at")(s => archive.parents(s, frozen, Kind.FileBlock, after, bounds).read.page)
          require(p.records == Vector(Record.FileBlock(file, at.toLong, wanted(at))))
        }, trial(s"window-at=$at") {
          val got = unit(s"window-at=$at")(s => archive.storeFileWindow(s, frozen, file, at.toLong, size(at)))
          require(got == wanted(at))
        })
      }
      ref +: reads
    }
    // Time components separately; successful stand-alone timings cannot substitute for either unit.
    val components = Vector[(String, PostgresTransferFence.ReadSession => PostgresFrozenTransferRead.Query)](
      "message-count" -> (s => legacy.count(s, id, files = false)),
      "file-count" -> (s => legacy.count(s, id, files = true)),
      "metadata-charge" -> (s => legacy.fileMetadata(s, id, FileNumber).size),
      "metadata-payload" -> (s => legacy.fileMetadata(s, id, FileNumber).payload),
      "raw-first" -> (s => legacy.raw(s, id, FileNumber, 0L, size(0))),
      "raw-last" -> (s => legacy.raw(s, id, FileNumber, last.toLong, size(last))))
    val probes = components.map { (name, query) =>
      trial(name) {
        unit(s"component-$name") { s =>
          val q = query(s)
          val start = System.nanoTime()
          try require(Sql.one(s.connection, q.sql, q.args*)(_ => ()).nonEmpty)
          finally println(s"component-$name statement-ms=${elapsed(start)}")
        }
      }
    }
    (trials ++ probes).collectFirst { case Failure(e) => e }.foreach(throw _)
  }

  def main(args: Array[String]): Unit = {
    val (largest, assembled) = args.toVector match {
      case Vector("control") => (false,false)
      case Vector("largest") => (true,false)
      case Vector("assembled") => (true,true)
      case _ => throw new IllegalArgumentException("expected control, largest or assembled")
    }
    PostgresAdapter.required()
    val config = PgFixtures.config()
    val root = Path.of(sys.env("PONYGIRLS_OWNED_CHRONICLE_POSTGRES_ROOT"))
    try Using.resource(new Database(config, IndexProfileCatalog.current(config))) { db =>
      db.initialize()
      val initial = PgFixtures.snapshot()
      val archive = new PostgresArchive(db, config)
      val before = System.nanoTime()
      val shapeLoad = load
      println(s"plant-start load=$shapeLoad")
      require(!largest || shapeLoad < LargePlantLoadCeiling, s"largest shape not planted: load=$shapeLoad")
      val bytes = if (largest) raw(LargestFileBytes, ReportedStoredBytes) else raw(ControlBytes, BlockBytes)
      val sha = digest(bytes)
      val id = if (largest) plantLarge(db, archive, initial, bytes, sha) else seed(archive, initial, new String(bytes, UTF_8), sha.hex)
      val messages = if (largest) LargeMessages else initial.messages.size
      val textBytes = if (largest) LargeMessageBytes else initial.messages.map(_.text.getBytes(UTF_8).length).sum
      println(s"plant ms=${elapsed(before)} file-bytes=${bytes.length} messages=$messages message-text-bytes=$textBytes load-before=$shapeLoad load-after=$load")
      val fence = PostgresTransferFenceFixture.current(db)
      val frozen = fence.freeze(PostgresTransferFenceFixture.request()).unsafeRunSync()
      measured(config, db, root, frozen, id, bytes, sha, largest, assembled)
    } finally println(s"measurement end-load=$load jvm-peak-rss-bytes=${hwm(ProcessHandle.current().pid())}")
  }
}
