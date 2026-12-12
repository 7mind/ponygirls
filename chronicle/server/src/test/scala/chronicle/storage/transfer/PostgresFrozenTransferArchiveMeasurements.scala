package chronicle.storage.transfer

import cats.effect.unsafe.implicits.global
import chronicle.{Fixtures as PgFixtures, *}
import chronicle.api.*
import chronicle.storage.transfer.Manifest.*
import PostgresFrozenTransferRead.Query
import java.lang.management.ManagementFactory
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Path}
import java.sql.DriverManager
import java.util.{Random, UUID}
import java.util.concurrent.TimeUnit
import scala.jdk.CollectionConverters.*
import scala.util.Using

/** Deliberately slow diagnostics, not a timed test case. Use only in an owned fixture cluster. */
object PostgresFrozenTransferArchiveMeasurements {
  private val MessageCount = 38403
  private val MessageBytes = 92000000
  private val LastMessageBytes = 544844
  private val FileBytes = 146057486
  private val HighEntropyRawBytes = 10000000
  // A second fixture keeps the same expanded shape and varies the location of the entropy. It avoids
  // the expensive random trigram projection by placing almost all the stored bytes in the file instead.
  private val CompactProjectionRawEntropy = 92000000
  private val random = new Random(8109427)
  private val alphabet = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789+/"
  private def ascii(n: Int): String = {
    val a = new Array[Byte](n)
    random.nextBytes(a)
    var i = 0
    while (i < n) { a(i) = alphabet.charAt(a(i) & 63).toByte; i += 1 }
    new String(a, UTF_8)
  }
  private def request(compactProjection: Boolean): IngestRequest = {
    val initial = PgFixtures.snapshot()
    val raw = new java.lang.StringBuilder(FileBytes)
    val lineOverhead = 3 // quotation marks and newline
    val normal = FileBytes / MessageCount
    val noise = (if (compactProjection) CompactProjectionRawEntropy else HighEntropyRawBytes) / MessageCount
    (0 until MessageCount).foreach { i =>
      val length = if (i == MessageCount - 1) FileBytes - raw.length() - 2 else normal - lineOverhead
      raw.append('"').append(ascii(noise)).append("x" * (length - noise)).append('"')
      if (i < MessageCount - 1) raw.append('\n')
    }
    val content = raw.toString
    require(content.length == FileBytes && !content.endsWith("\n"))
    val remaining = MessageBytes - LastMessageBytes
    val each = remaining / (MessageCount - 1)
    val extra = remaining % (MessageCount - 1)
    val messages = List.tabulate(MessageCount) { i =>
      val size = if (i == MessageCount - 1) LastMessageBytes else each + (if (i < extra) 1 else 0)
      Message(s"generated-$i", None, "user", if (compactProjection && i < MessageCount-1) "x" * size else ascii(size), None, i)
    }
    val digest = chronicle.Wire.hash(content)
    initial.copy(messages = messages, files = List(RawFile("synthetic.jsonl", digest, content)), digest = digest)
  }

  private def millis(nanos: Long): Long = TimeUnit.NANOSECONDS.toMillis(nanos)
  private def timed[A](what: String)(run: => A): A = {
    val start = System.nanoTime()
    try run finally println(s"$what ms=${millis(System.nanoTime() - start)}")
  }
  private def memory(pid: Int, name: String): Long =
    Files.readAllLines(Path.of(s"/proc/$pid/status")).asScala.find(_.startsWith(s"$name:")).get.split("\\s+")(1).toLong * 1024

  private def peak(pid: Int): Option[Long] = try Some(memory(pid, "VmHWM")) catch {
    case _: java.nio.file.NoSuchFileException => None
  }
  private def statement[A](s: PostgresTransferFence.ReadSession, label: String, q: Query)(read: java.sql.ResultSet => A): A = {
    val pid = Sql.one(s.connection, "SELECT pg_catalog.pg_backend_pid()")(_.getInt(1)).get
    val rss = memory(pid, "VmRSS")
    val hwm = memory(pid, "VmHWM")
    try timed(label)(Sql.one(s.connection, q.sql, q.args*)(read).get)
    finally println(s"$label rss-before=$rss hwm-before=$hwm hwm-after=${peak(pid)}")
  }

  private def plan(s: PostgresTransferFence.ReadSession, label: String, query: Query): Unit = {
    val q = query.copy(sql = "EXPLAIN (ANALYZE, BUFFERS, FORMAT JSON) " + query.sql)
    val json = io.circe.parser.parse(Sql.one(s.connection, q.sql, q.args*)(_.getString(1)).get).toOption.get
    val root = json.hcursor.downArray.downField("Plan")
    def walk(c: io.circe.ACursor): Unit = {
      val attrs = List("Node Type", "Index Name", "Actual Rows", "Actual Loops", "Rows Removed by Filter",
        "Rows Removed by Index Recheck", "Shared Hit Blocks", "Shared Read Blocks", "Temp Read Blocks", "Temp Written Blocks")
      println(s"$label ${attrs.flatMap(name => c.downField(name).focus.map(v => s"$name=$v")).mkString(" ")}")
      c.get[Vector[io.circe.Json]]("Plans").getOrElse(Vector.empty).foreach(p => walk(p.hcursor))
    }
    walk(root)
  }

  private def rendering(s: PostgresTransferFence.ReadSession, label: String, q: Query): Unit = {
    val pools = ManagementFactory.getMemoryPoolMXBeans.asScala.filter(_.getType == java.lang.management.MemoryType.HEAP)
    pools.foreach(_.resetPeakUsage())
    val pid = Sql.one(s.connection, "SELECT pg_catalog.pg_backend_pid()")(_.getInt(1)).get
    val hwm = memory(pid, "VmHWM")
    val admitted = timed(s"$label admit") {
      try Some(PostgresTransferDatumRenderer.admit(s, Kind.Message, q))
      catch { case TransferFailure(Refusal.Limit, _, _) => println(s"$label refusal=Limit"); None }
    }
    println(s"$label hwm-after-admission=${peak(pid)}")
    admitted.foreach { admitted =>
      try {
        val proof = timed(s"$label read")(admitted.prove())
        println(s"$label canonical-bytes=${proof.ref.length} native-charge=${admitted.nativeCharge}")
        if (proof.ref.length > BlockBytes) {
          timed(s"$label first value block")(admitted.window(proof.ref, 0L))
          val late = (proof.ref.length - 1) / BlockBytes * BlockBytes
          timed(s"$label last value block")(admitted.window(proof.ref, late))
        }
      } catch { case TransferFailure(Refusal.Limit, _, _) => println(s"$label refusal=Limit") }
    }
    println(s"$label hwm-before=$hwm hwm-after=${peak(pid)} jvm-peak-pools=${pools.map(_.getPeakUsage.getUsed).sum}")
  }

  def main(args: Array[String]): Unit = {
    PostgresAdapter.required()
    require(args.isEmpty || args.toVector == Vector("compact-projection"), "unknown archive diagnostic shape")
    val initial = PgFixtures.config()
    val role = "archive_measure_" + UUID.randomUUID().toString.replace("-", "")
    val config = initial.copy(databaseUser = role, maxBodyBytes = Config.maximumBodyBytes,
      maxFileBytes = Config.maximumBodyBytes.toLong, maxMessages = MessageCount)
    val credentials = PgFixtures.databasePassword
    Using.resource(DriverManager.getConnection(initial.jdbcUrl, initial.databaseUser, credentials)) { admin =>
      Sql.exec(admin, s"CREATE ROLE $role LOGIN PASSWORD '$credentials'")
      try {
        Sql.exec(admin, s"CREATE SCHEMA $role AUTHORIZATION $role")
        Sql.exec(admin, s"ALTER ROLE $role SET search_path TO $role,public")
        Sql.exec(admin, s"ALTER ROLE $role SET log_parameter_max_length TO 0")
        Sql.exec(admin, s"ALTER ROLE $role SET log_parameter_max_length_on_error TO 0")
        Using.resource(new Database(config, IndexProfileCatalog.current(config))) { db =>
          db.initialize()
          val archive = new PostgresArchive(db, config)
          val started = System.nanoTime()
          val planted = timed("plant legacy")(archive.ingest("a", request(args.nonEmpty)))
          val id = RevisionId(planted.sessionId, planted.revision)
          val neighbor = {
            val raw = "{}\n{}\n{}"
            val digest = chronicle.Wire.hash(raw)
            val input = PgFixtures.snapshot().copy(digest = digest, files = List(RawFile("small.jsonl", digest, raw)),
              messages = List.tabulate(3)(i => Message(s"small-$i", None, "user", s"text $i", None, i)))
            val saved = archive.ingest("a", input)
            RevisionId(saved.sessionId, saved.revision)
          }
          val plantedDisk = Sql.one(admin, "SELECT pg_catalog.pg_database_size(pg_catalog.current_database())")(_.getLong(1)).get
          println(s"planted database bytes=$plantedDisk")
          require(plantedDisk <= 30000000000L, "planting disk bound")
          val fence = PostgresTransferFenceFixture.current(db)
          val asked = PostgresTransferFenceFixture.request()
          var frozen = fence.freeze(asked).unsafeRunSync()
          def unit[A](label: String)(body: PostgresTransferFence.ReadSession => A): A = {
            // A new pool cannot borrow the backend that planted or ran the preceding measurement. Its
            // kernel high-water mark belongs to this unit (and session initialization), not the ingest.
            Using.resource(new Database(config, db.profiles)) { pool =>
              timed(s"$label whole unit")(PostgresTransferFenceFixture.current(pool).readFrozen(frozen) { s =>
                val pid = Sql.one(s.connection, "SELECT pg_catalog.pg_backend_pid()")(_.getInt(1)).get
                val before = peak(pid)
                try body(s) finally println(s"$label whole unit backend-hwm-before=$before backend-hwm-after=${peak(pid)}")
              }.unsafeRunSync())
            }
          }
          val (stored, expanded) = unit("legacy sizes") { s =>
            val t = s.table(PostgresFrozenTransferArchiveLegacy.Relation)
            val lookup = "WHERE session_id=? AND revision=? AND epoch IS NULL"
            val q = Query(s"SELECT pg_catalog.pg_column_size(snapshot)::bigint,pg_catalog.pg_column_size(snapshot #> '{}'::text[])::bigint FROM ONLY $t $lookup",
              Seq(id.session, id.revision))
            statement(s, "legacy sizes", q)(r => r.getLong(1) -> r.getLong(2))
          }
          val late = MessageCount - 1
          val byteAt = (FileBytes.toLong - 1) / BlockBytes * BlockBytes
          val byteCount = (FileBytes - byteAt).toInt
          val populations = Vector(("large", id, late, byteAt, byteCount), ("small", neighbor, 2, 0L, 8))
          populations.foreach { (label, revision, position, offset, length) =>
            unit(s"late message plans $label") { s =>
              PostgresFrozenTransferRead.requireOrders(s, Vector(PostgresFrozenTransferArchive.LegacyPositions, PostgresFrozenTransferArchive.Revisions))
              val table = s.table(PostgresFrozenTransferArchive.LegacyPositions.relation)
              val seek = Query(s"SELECT session_id,revision,position FROM ONLY $table WHERE (session_id,revision,position)>(?,?,?) ORDER BY session_id,revision,position LIMIT 1",
                Seq(revision.session, revision.revision, position-1))
              plan(s, s"$label position", seek)
              val source = PostgresFrozenTransferArchiveLegacy.message(s, revision, position)
              plan(s, s"$label message size", source.copy(sql = s"WITH datum(value) AS MATERIALIZED (${source.sql}) SELECT pg_catalog.pg_column_size(value)::bigint,pg_catalog.pg_column_compression(value),pg_catalog.current_setting('server_encoding')='UTF8' FROM datum"))
              plan(s, s"$label message render", source.copy(sql = s"WITH datum(value) AS MATERIALIZED (${source.sql}) SELECT value::text FROM datum"))
            }
            unit(s"late file plans $label") { s =>
              PostgresFrozenTransferRead.requireOrders(s, Vector(PostgresFrozenTransferArchive.Revisions))
              val meta = PostgresFrozenTransferArchiveLegacy.fileMetadata(s, revision, 0)
              plan(s, s"$label legacy message count", PostgresFrozenTransferArchiveLegacy.count(s, revision, files = false))
              plan(s, s"$label legacy file count", PostgresFrozenTransferArchiveLegacy.count(s, revision, files = true))
              plan(s, s"$label file metadata size", meta.size)
              plan(s, s"$label file metadata payload", meta.payload)
              plan(s, s"$label raw payload", PostgresFrozenTransferArchiveLegacy.raw(s, revision, 0, offset, length))
            }
          }
          System.gc() // isolate rendering's JVM-pool high water from planting
          unit("late message") { s => rendering(s, "late legacy message", PostgresFrozenTransferArchiveLegacy.message(s, id, late)) }
          unit("late raw") { s =>
            val q = PostgresFrozenTransferArchiveLegacy.raw(s, id, 0, byteAt, byteCount)
            val actual = statement(s, "late legacy window", q)(_.getBytes(1)).length
            require(actual == byteCount)
          }
          println(s"legacy snapshot stored=$stored expanded=$expanded messages=$MessageCount raw=$FileBytes")
          val rawWindows = byteAt / BlockBytes + 1
          val kinds = PostgresFrozenTransferArchive.orderKinds
          val prepared = new PostgresFrozenTransferArchive(PostgresTransferDatumRenderer,
            new PostgresTransferOrderMemory().open(frozen, kinds), new PostgresFrozenTransferArchiveFiles.Reads(None))
          def prep(kind: Kind): Unit = {
            var done = false; var steps = 0
            while (!done && steps < 16) {
              done = fence.readFrozen(frozen)(s => prepared.prepareStep(s, frozen, kind)).unsafeRunSync()
              steps += 1
            }
            require(done, "small number of revision cuts must fit preparation budget")
          }
          Vector(Kind.Message, Kind.File, Kind.FileBlock).foreach(prep)
          val archiveOrigin = ArchiveOrigin.Legacy(id)
          val file = FileId(archiveOrigin, 0)
          val digest = ExportWitness.Source(frozen).snapshot
          val msgCursor = Cursor(Kind.Message, digest, CursorPosition.Keyset(Key(Kind.Message, Vector(Part.Archive(archiveOrigin), Part.Num(late-1)))))
          val rawCursor = Cursor(Kind.FileBlock, digest, CursorPosition.Keyset(Key(Kind.FileBlock,
            Vector(Part.Archive(archiveOrigin), Part.Num(0), Part.Num(byteAt-BlockBytes)))))
          val oneRow = Bounds(1, Bounds.Production.bytes)
          unit("late message page including seek") { s =>
            val page = prepared.parents(s, frozen, Kind.Message, Some(msgCursor), oneRow).read.page
            require(page.records.size == 1)
          }
          unit("late file block page including seek and file metadata") { s =>
            val page = prepared.parents(s, frozen, Kind.FileBlock, Some(rawCursor), oneRow).read.page
            require(page.records.size == 1)
          }
          unit("late independent file window") { s => require(prepared.storeFileWindow(s, frozen, file, byteAt, byteCount).size == byteCount) }
          // Count only accesses to the large snapshot. A semantic proof selects it three times
          // (size, numeric/depth probe, text); Revision also has two array counts. Each file block has
          // two counts, two size extractions, three metadata extractions, and one raw extraction.
          val parentWalk = 3L * MessageCount + 5
          // Origin reads two counts twice (row and resume); RevisionFile and File each read a seven-fetch
          // row and a two-fetch resume; FileBlock rereads seven metadata scalars when crossing its end.
          val remainingKinds = 4L + 9L + 9L + 8L * rawWindows + 7L
          val copyFetches = parentWalk + remainingKinds
          // Each order walk reads two counts for Origin, Message, RecordKey, RevisionFile, and File.
          // FileBlock additionally reads the seven-fetch row, then two counts on leaving its slots.
          val largeKey = Key(Kind.Revision, Vector(Part.Id(id.session), Part.Num(id.revision)))
          val smallKey = Key(Kind.Revision, Vector(Part.Id(neighbor.session), Part.Num(neighbor.revision)))
          val prepare = 19L + (if (keyOrder.lt(largeKey, smallKey)) 2L else 0L) // the small row checks its base predecessor
          val compare = 19L
          val fileProof = 8L * rawWindows
          val phases = Vector("order-prepare" -> prepare, "order-compare" -> compare, "parent-record" -> parentWalk,
            "parent-compare" -> parentWalk, "remaining-seal-kinds" -> remainingKinds, "whole-file-proof" -> fileProof,
            "revision-prefix-proof" -> fileProof)
          val sealFetches = phases.map(_._2).sum
          (phases ++ Vector("seal-known" -> sealFetches, "copy" -> copyFetches)).foreach { (phase, fetches) =>
            println(s"legacy projection phase=$phase snapshot-fetches=$fetches repeated-stored-bytes=${BigInt(stored) * fetches}")
          }
          println("legacy projection assumes one seal traversal doubles as parent recording; add a parent walk if integration uses a separate recording walk")
          val cancelling = fence.beginCancel(asked.id).unsafeRunSync()
          fence.thaw(cancelling, PostgresTransferFenceFixture.negative(cancelling), None).unsafeRunSync()
          // Leave deterministic JSONB headroom below JENTRY_OFFLENMASK (postgres utils/jsonb.h)
          // for the message wrapper, arrays and ingest envelope at the highest diagnostic tier.
          val postgresEntryMax = (1 << 28) - 1
          val nearRenderer = 2 * BlockBytes - 4096
          val tiers = Vector(BlockBytes, nearRenderer, 8 * BlockBytes, 64 * BlockBytes, postgresEntryMax - 65536)
          val raw = "{}"
          val rawDigest = chronicle.Wire.hash(raw)
          val probes = tiers.map { n =>
            val input = PgFixtures.snapshot().copy(digest = rawDigest, files = List(RawFile("short.jsonl", rawDigest, raw)),
              messages = List(Message("m", None, "user", if (n <= nearRenderer) ascii(n) else "x" * n, None, 0)))
            val r = timed(s"plant message of $n")(archive.ingest("a", input))
            n -> RevisionId(r.sessionId, r.revision)
          }
          val plantMillis = millis(System.nanoTime() - started)
          val databaseBytes = Sql.one(admin, "SELECT pg_catalog.pg_database_size(pg_catalog.current_database())")(_.getLong(1)).get
          println(s"planted all tiers elapsed-ms=$plantMillis database-bytes=$databaseBytes")
          require(plantMillis <= TimeUnit.MINUTES.toMillis(40) && databaseBytes <= 30000000000L, "planting budget")
          frozen = fence.freeze(PostgresTransferFenceFixture.request()).unsafeRunSync()
          probes.foreach { (n, r) =>
            System.gc() // isolate each diagnostic's JVM allocation from the loaded fixture
            unit(s"legacy message of $n")(s => rendering(s, s"legacy message of $n", PostgresFrozenTransferArchiveLegacy.message(s, r, 0)))
          }
        }
      } finally {
        Sql.exec(admin, s"DROP SCHEMA $role CASCADE")
        Sql.exec(admin, s"DROP ROLE $role")
      }
    }
  }
}
