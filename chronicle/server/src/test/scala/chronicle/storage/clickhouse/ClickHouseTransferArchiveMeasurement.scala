package chronicle.storage.clickhouse

import chronicle.{Fixtures, PostgresTransferFence, Wire as ChronicleWire}
import chronicle.api.{IngestRequest, Message, RawFile}
import chronicle.storage.transfer.{Backend, ExportWitness, FreezeId, FreezeRequest, Frozen, NativeHead, Reservation, TargetId}
import chronicle.storage.transfer.Manifest.*
import java.lang.management.ManagementFactory
import java.nio.charset.StandardCharsets.UTF_8
import java.security.MessageDigest
import java.time.Instant
import java.util.UUID
import ponygirls.clickhouse.{ClickHouseClient, Engines, RuntimeInventory, StagedRow, Wire, WireAnswer, WireRequest}

/** Diagnostic only. Invoke through the owned-server fixture, with exactly one explicit measurement selection. */
object ClickHouseTransferArchiveMeasurement {
  import ClickHouseTransferArchiveOrder.*
  import ClickHouseTransferArchiveProducts.*

  private final case class Shape(messages: Int, rawBytes: Int, textBytes: Int)
  private val Largest = Shape(38403, 146057486, 91700000)
  private val Small = Vector(Shape(256, 2 * BlockBytes + 1024, 600000), Shape(4096, 8 * BlockBytes + 1024, 9780000))
  private val Owner = "a"
  private val Batch = 256
  private val MaxFilePlan = 4 * BlockBytes
  private val NativeStatementBytes = 16L * BlockBytes

  private final case class Counts(statements: Long = 0, blocks: Long = 0, in: Long = 0, out: Long = 0,
    readRows: Long = 0, readBytes: Long = 0, writtenRows: Long = 0, writtenBytes: Long = 0) {
    def -(other: Counts): Counts = Counts(statements - other.statements, blocks - other.blocks, in - other.in, out - other.out,
      readRows - other.readRows, readBytes - other.readBytes, writtenRows - other.writtenRows, writtenBytes - other.writtenBytes)
  }
  private final class Meter(inner: Wire) extends Wire {
    private var totals = Counts()
    def current: Counts = synchronized(totals)
    def send(request: WireRequest): WireAnswer = {
      val answer = inner.send(request)
      val summary = answer.summary.flatMap(io.circe.parser.parse(_).toOption).map(_.hcursor)
      def count(name: String): Long = summary.flatMap(c => c.get[Long](name).toOption.orElse(c.get[String](name).toOption.flatMap(_.toLongOption))).getOrElse(0L)
      synchronized {
        val prior = totals
        totals = Counts(prior.statements + 1, prior.blocks + (if (ClickHouseFixture.named(request) == "block") 1L else 0L),
          prior.in + request.body.length, prior.out + answer.body.length, prior.readRows + count("read_rows"), prior.readBytes + count("read_bytes"),
          prior.writtenRows + count("written_rows"), prior.writtenBytes + count("written_bytes"))
      }
      answer
    }
  }
  private def elapsed[A](meter: Meter, label: String)(run: => A): A = {
    val before = System.nanoTime()
    val initial = meter.current
    val result = run
    println(f"$label seconds=${(System.nanoTime() - before) / 1e9}%.4f native=${meter.current - initial}")
    result
  }
  private def rawWindow(total: Int, offset: Int): Bytes = {
    val size = (total - offset).min(BlockBytes)
    val framing = "{\"payload\":\""; val end = "\"}" + (if (offset + size < total) "\n" else "")
    utf8(framing + "z" * (size - framing.length - end.length) + end)
  }
  private def witness(native: RuntimeInventory): ExportWitness.Target = {
    val id = TargetId(native.identity(), native.database, Backend.ClickHouse)
    val head = native.current().get
    val freeze = FreezeId(UUID.randomUUID())
    val hash = Digest.hash(utf8("archive measurement"))
    val h = Header(PostgresTransferFence.Marker, UUID.randomUUID(), freeze.value, Instant.EPOCH, Placement.Store, hash, hash, hash, hash)
    ExportWitness.Target(Reservation(Frozen(FreezeRequest(freeze, id, Placement.Store), h), hash), NativeHead(id, head.sequence, utf8(head.id)))
  }

  private def run(shape: Shape): Unit = ClickHouseFixture { fixture =>
    val wire = new Meter(fixture.db.wire())
    val storage = fixture.storage(fixture.over(_ => wire))
    val declared = new ClickHouseStore(ClickHouseFixture.config, storage, () => storage)
    storage.start(declared.declaration(declared.config), _ => ())
    // One ordinary acknowledged unit before charging. It installs the source identity, without any native segments.
    val empty = RawFile("archive.jsonl", ChronicleWire.hash(""), "")
    val request = Fixtures.snapshot().copy(files = List(empty), digest = empty.sha256, messages = Nil)
    val planted = storage.ingest(Owner, request)
    val original = storage.reading(_.get(ChronicleKinds.Rev.name, RevRow.key(planted.sessionId, planted.revision))).map(RevRow.value).get
    require(original.segments == 0)
    val id = RevisionId(planted.sessionId, planted.revision)
    val origin = ArchiveOrigin.Legacy(id)
    val file = FileId(origin, 0)
    val key = revisionKey(id)
    val engine = Engines.config(fixture.db, Engines.Units)
    val native = new RuntimeInventory(new ClickHouseClient(wire, fixture.db.name, engine.statements, () => UUID.randomUUID().toString), fixture.db.name, Engines.Units)
    var messageCut = MessageCut.empty
    var records = 0
    var segmentNumber = 0
    var versions = 0L
    var charged = 0L
    var rows = 0L
    val hash = MessageDigest.getInstance("SHA-256")
    val stub = new Record.Revision(id, original.binding, origin, None, Value.SemanticJson(io.circe.Json.obj()), None, shape.messages, 1)

    def writeSegment(s: StoredSegment, inserts: Vector[ClickHouseTransferKindSeam.ProductInsert],
      index: Option[RawFiles.AtFile]): Unit = {
      val fixtureNames = inserts.map(i => ClickHouseTransferKindSeam.Acknowledged(i.table, i.namespace, i.source, RawFiles.StageWidthPlaceholder))
      val hypothetical = segmentRow(stub, s.copy(stages = ChronicleTables.SegmentTables.map(t => fixtureNames.find(_.table == t).fold("")(_.id)).toVector),
        fixtureNames, Owner, original.epoch, (s.number, s.first, s.firstRecord))
      val chargeable = hypothetical +: index.iterator.flatMap(_.index(s.number, RawFiles.StageWidthPlaceholder)).toVector
      val cost = charge(key, chargeable, inserts, storage.limits, NativeStatementBytes)
      rows += cost.stagedRows; versions += cost.versions; charged += cost.bytes
      storage.writing { view =>
        val names = inserts.map { in =>
          val stage = view.staging.open(in.table, in.namespace, in.source)
          stage.insert(in.rows)
          ClickHouseTransferKindSeam.Acknowledged(in.table, in.namespace, in.source, view.record(stage))
        }
        val actual = s.copy(stages = ChronicleTables.SegmentTables.map(t => names.find(_.table == t).fold("")(_.id)).toVector)
        view.put(segmentRow(stub, actual, names, Owner, original.epoch, (s.number, s.first, s.firstRecord)))
        index.foreach(_.index(s.number, actual.stages(1)).foreach(view.put))
      }
      segmentNumber += 1
    }

    elapsed(wire, s"plant messages=${shape.messages} rawBytes=${shape.rawBytes}") {
      (0 until shape.messages).grouped(Batch).foreach { positions =>
        val msgRows = Vector.newBuilder[StagedRow]
        val fragments = Vector.newBuilder[StagedRow]
        var fragment = 0
        positions.foreach { index =>
          val bytes = shape.textBytes / shape.messages + (if (index < shape.textBytes % shape.messages) 1 else 0)
          val message = Message(s"msg-$index", None, "user", "x" * bytes, None, 0)
          val json = ChronicleWire.encode(Message.codecJson, message)
          val portable = new Record.Message(origin, index, message.id, Value.SemanticJson(json))
          val product = messageRow(portable, json, storage.limits.stagedRowBytes, BlockBytes)
          msgRows += product.row
          product.fragments(fragment).foreach { f => fragments += f; fragment += 1 }
          messageCut = messageCut.append(message, product.bytes)
        }
        val data = Vector(ChronicleTables.Messages -> msgRows.result(), ChronicleTables.Fragments -> fragments.result()).collect {
          case (table, data) if data.nonEmpty => ClickHouseTransferKindSeam.ProductInsert(table, Owner, id.session.toString, data)
        }
        val s = StoredSegment(id.session, original.epoch, segmentNumber, positions.head, positions.size, Nil, records, 0, fragment, Vector.empty)
        writeSegment(s, data, None)
      }
      (0 until shape.rawBytes by BlockBytes).grouped(MaxFilePlan / BlockBytes).foreach { offsets =>
        val length = (shape.rawBytes - offsets.head).min(offsets.size * BlockBytes)
        val raw = offsets.iterator.map { i => val bytes = rawWindow(shape.rawBytes, i); hash.update(bytes.toArray); bytes }
        val prepared = ClickHouseTransferArchiveFiles.prepare(file, id.session, original.epoch, UUID.randomUUID(), offsets.head.toLong, 0L, length, raw, MaxFilePlan)
        val in = ClickHouseTransferKindSeam.ProductInsert(ChronicleTables.Raw, Owner, id.session.toString, prepared.rows.toVector)
        val s = StoredSegment(id.session, original.epoch, segmentNumber, shape.messages, 0, List(RawRange(0, offsets.head.toLong, length.toLong)),
          records, offsets.size, 0, Vector.empty)
        writeSegment(s, Vector(in), Some(prepared))
        records += offsets.size
      }
      val digest = Digest(hash.digest().toVector)
      val envelope = ChronicleWire.parse(chronicle.EpochWriter.envelope(request.copy(digest = digest.hex)))
      val revision = new Record.Revision(id, original.binding, origin, Some(digest.hex), Value.SemanticJson(envelope), None, shape.messages, 1)
      val prefix = new Record.RevisionFile(id, 0, file, empty.path, ValueRef(shape.rawBytes, digest))
      val row = revisionRow(revision, envelope, Some(original.epoch), segmentNumber, Vector(prefix), messageCut, RawCut(records, digest, None), BlockBytes)
      val cost = charge(key, Vector(row), Vector.empty, storage.limits, NativeStatementBytes)
      versions += cost.versions; charged += cost.bytes
      storage.writing(_.put(row))
    }

    val at = witness(native)
    val locator = storage.reading { view =>
      val bounds = CensusBounds(Batch, 2000000L, 64L * BlockBytes, storage.limits.admittedStatement)
      val mapping = sources(view, "", None, bounds).map(_._2).map(s => s.session -> s).toMap
      val cuts = revisions(view, "", None, bounds, 1, mapping.get).flatMap(_._2)
      val named = segments(view, "", None, bounds)
      require(named.size == segmentNumber)
      prepareFromCensus(at, cuts, named, Vector.empty, Set.empty, 32L * BlockBytes, Batch, 1)
    }
    val reader = new ClickHouseTransferArchiveRead(native, locator, storage.limits, BlockBytes, 256L * BlockBytes, BlockBytes, Batch)
    def cursor(position: Int) = Cursor(Kind.Message, at.snapshot, CursorPosition.Keyset(Key(Kind.Message, Vector(Part.Archive(origin), Part.Num(position)))))
    val last = elapsed(wire, "late-message") { storage.reading(reader.page(_, at, Kind.Message, Some(cursor(shape.messages - 2)), Bounds(1, BlockBytes))) }
    require(last.records.map(keyOfPosition) == Vector(shape.messages - 1))
    val end = elapsed(wire, "message-EOF") { storage.reading(reader.page(_, at, Kind.Message, last.next, Bounds(1, BlockBytes))) }
    require(end.records.isEmpty && end.next.isEmpty)
    val offset = (shape.rawBytes - 1) / BlockBytes * BlockBytes
    val bytes = elapsed(wire, "late-window") { storage.reading(reader.fileWindow(_, at, file, offset.toLong, shape.rawBytes - offset)) }
    require(bytes == rawWindow(shape.rawBytes, offset))
    val rawKey = Key(Kind.FileBlock, Vector(Part.Archive(origin), Part.Num(0), Part.Num(offset.toLong - BlockBytes)))
    val blocks = elapsed(wire, "late-file-block") { storage.reading(reader.page(_, at, Kind.FileBlock, Some(Cursor(Kind.FileBlock, at.snapshot,
      CursorPosition.Keyset(rawKey))), Bounds(1, 2L * BlockBytes))) }
    require(blocks.records == Vector(Record.FileBlock(file, offset.toLong, bytes)))
    println(s"product stagedRows=$rows versionsWithHeaders=$versions bytesWithHeaders=$charged")
  }
  private def keyOfPosition(row: Record): Int = row match {
    case message: Record.Message => message.position
    case _ => throw new IllegalStateException("not a message")
  }
  def main(args: Array[String]): Unit = {
    val load = scala.util.Using.resource(scala.io.Source.fromFile("/proc/loadavg"))(_.mkString.split(' ').head.toDouble)
    require(load <= 90, "host load above measurement bound")
    println(s"start one-minute load=$load")
    val heap = ManagementFactory.getMemoryPoolMXBeans
    heap.forEach(_.resetPeakUsage())
    args.toList match {
      case List("sample") => Small.foreach(run)
      case List("legacy") => run(Largest)
      case _ => throw new IllegalArgumentException("choose sample or legacy")
    }
    println(s"JVM heap-pool peak upper bound=${heap.stream().filter(_.getType == java.lang.management.MemoryType.HEAP).mapToLong(_.getPeakUsage.getUsed).sum()}")
  }
}
