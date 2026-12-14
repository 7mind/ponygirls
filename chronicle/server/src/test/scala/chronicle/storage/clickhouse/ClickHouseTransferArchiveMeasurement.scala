package chronicle.storage.clickhouse

import chronicle.{Fixtures, PostgresLifecycle, Wire as ChronicleWire}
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

  private final case class Shape(messages: Int, rawBytes: Int, textBytes: Int, precedingOrigins: Int = 0)
  private val Largest = Shape(38403, 146057486, 91700000)
  private val Small = Vector(Shape(256, 2 * BlockBytes + 1024, 600000), Shape(4096, 8 * BlockBytes + 1024, 9780000),
    Shape(256, 2 * BlockBytes + 1024, 600000, precedingOrigins = 15))
  private val ManyOrigins = Shape(256, 2 * BlockBytes + 1024, 600000, precedingOrigins = 159)
  private val Owner = "a"
  private val Batch = 256
  private val MaxFilePlan = 4 * BlockBytes
  private val NativeStatementBytes = 16L * BlockBytes

  private final case class Counts(statements: Long = 0, blocks: Long = 0, in: Long = 0, out: Long = 0,
    readRows: Long = 0, readBytes: Long = 0, writtenRows: Long = 0, writtenBytes: Long = 0) {
    def +(other: Counts): Counts = Counts(statements + other.statements, blocks + other.blocks, in + other.in, out + other.out,
      readRows + other.readRows, readBytes + other.readBytes, writtenRows + other.writtenRows, writtenBytes + other.writtenBytes)
    def -(other: Counts): Counts = Counts(statements - other.statements, blocks - other.blocks, in - other.in, out - other.out,
      readRows - other.readRows, readBytes - other.readBytes, writtenRows - other.writtenRows, writtenBytes - other.writtenBytes)
  }
  private final class Meter(inner: Wire) extends Wire {
    private var totals = Counts()
    private var snapshot = Counts()
    def current: Counts = synchronized(totals)
    def snapshotReads: Counts = synchronized(snapshot)
    def send(request: WireRequest): WireAnswer = {
      val answer = inner.send(request)
      val summary = answer.summary.flatMap(io.circe.parser.parse(_).toOption).map(_.hcursor)
      def count(name: String): Long = summary.flatMap(c => c.get[Long](name).toOption.orElse(c.get[String](name).toOption.flatMap(_.toLongOption))).getOrElse(0L)
      val name = ClickHouseFixture.named(request)
      val next = Counts(1L, if (name == "block") 1L else 0L, request.body.length, answer.body.length,
        count("read_rows"), count("read_bytes"), count("written_rows"), count("written_bytes"))
      synchronized {
        totals += next
        if (name == "opening read" || name == ClickHouseFixture.Floor) snapshot += next
      }
      answer
    }
  }
  private def elapsed[A](meter: Meter, witness: Meter, label: String)(run: => A): A = {
    val before = System.nanoTime()
    val initial = meter.current
    val engineReads = meter.snapshotReads
    val physicalReads = witness.current
    val result = run
    val snapshot = meter.snapshotReads - engineReads
    println(f"$label seconds=${(System.nanoTime() - before) / 1e9}%.4f products=${meter.current - initial - snapshot} " +
      s"snapshot=$snapshot witness=${witness.current - physicalReads}")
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
    val h = Header(PostgresLifecycle.searchFillSchema._2, UUID.randomUUID(), freeze.value, Instant.EPOCH, Placement.Store, hash, hash, hash, hash)
    ExportWitness.Target(Reservation(Frozen(FreezeRequest(freeze, id, Placement.Store), h), hash), NativeHead(id, head.sequence, utf8(head.id)))
  }

  private def run(shape: Shape): Unit = ClickHouseFixture { fixture =>
    val wire = new Meter(fixture.db.wire())
    val witnessWire = new Meter(fixture.db.wire())
    val storage = fixture.storage(fixture.over(_ => wire))
    val declared = new ClickHouseStore(ClickHouseFixture.config, storage, () => storage)
    storage.start(declared.declaration(declared.config), _ => ())
    // One ordinary acknowledged unit before charging. It installs the source identity, without any native segments.
    val empty = RawFile("archive.jsonl", ChronicleWire.hash(""), "")
    val seeds = Vector.fill(shape.precedingOrigins + 1) {
      val base = Fixtures.snapshot()
      val ask = base.copy(requestId = UUID.randomUUID(), source = base.source.copy(collectorNamespace = UUID.randomUUID().toString),
        files = List(empty), digest = empty.sha256, messages = Nil)
      ask -> storage.ingest(Owner, ask)
    }.sortBy { (_, r) => Key(Kind.Revision, Vector(Part.Id(r.sessionId), Part.Num(r.revision))) }(using keyOrder)
    val (request, planted) = seeds.last
    if (shape.precedingOrigins > 0) {
      val rawSize = 6 * BlockBytes / shape.precedingOrigins
      val raw = new String(rawWindow(rawSize, 0).toArray, UTF_8)
      val f = RawFile(empty.path, ChronicleWire.hash(raw), raw)
      val messages = List.tabulate(shape.messages)(i => Message(s"preceding-$i", None, "user", "p" * (shape.textBytes / shape.messages), None, 0))
      elapsed(wire, witnessWire, s"plant ${shape.precedingOrigins} preceding legacy origins") {
        seeds.init.foreach { (base, prior) =>
          storage.ingest(Owner, base.copy(requestId = UUID.randomUUID(), expectedRevision = prior.revision,
            files = List(f), digest = f.sha256, messages = messages))
        }
      }
    }
    val original = storage.reading(_.get(ChronicleKinds.Rev.name, RevRow.key(planted.sessionId, planted.revision))).map(RevRow.value).get
    require(original.segments == 0)
    val id = RevisionId(planted.sessionId, planted.revision)
    val origin = ArchiveOrigin.Legacy(id)
    val file = FileId(origin, 0)
    val key = revisionKey(id)
    val engine = Engines.config(fixture.db, Engines.Units)
    val native = new RuntimeInventory(new ClickHouseClient(witnessWire, fixture.db.name, engine.statements, () => UUID.randomUUID().toString), fixture.db.name, Engines.Units)
    var records = 0
    var segmentNumber = 0
    var versions = 0L
    var charged = 0L
    var rows = 0L
    val hash = MessageDigest.getInstance("SHA-256")
    def writeSegment(parent: Record.Revision, coordinate: SegmentCoordinate, s: StoredSegment,
      inserts: Vector[ClickHouseTransferKindSeam.ProductInsert], index: Option[RawFiles.AtFile]): Unit = {
      val fixtureNames = inserts.map(i => ClickHouseTransferKindSeam.Acknowledged(i.table, i.namespace, i.source, RawFiles.StageWidthPlaceholder))
      val hypothetical = segmentRow(parent, s.copy(stages = ChronicleTables.SegmentTables.map(t => fixtureNames.find(_.table == t).fold("")(_.id)).toVector),
        fixtureNames, Owner, coordinate, (s.number, s.first, s.firstRecord))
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
        view.put(segmentRow(parent, actual, names, Owner, coordinate, (s.number, s.first, s.firstRecord)))
        index.foreach(_.index(s.number, actual.stages(1)).foreach(view.put))
      }
      segmentNumber += 1
    }

    elapsed(wire, witnessWire, s"plant messages=${shape.messages} rawBytes=${shape.rawBytes} precedingOrigins=${shape.precedingOrigins}") {
      def messageAt(index: Int): Message = {
        val bytes = shape.textBytes / shape.messages + (if (index < shape.textBytes % shape.messages) 1 else 0)
        Message(s"msg-$index", None, "user", "x" * bytes, None, 0)
      }
      val windows = 0 until shape.rawBytes by BlockBytes
      windows.foreach(i => hash.update(rawWindow(shape.rawBytes, i).toArray))
      val digest = Digest(hash.digest().toVector)
      val envelope = ChronicleWire.parse(chronicle.EpochWriter.envelope(request.copy(digest = digest.hex)))
      val revision = new Record.Revision(id, original.binding, origin, Some(digest.hex), Value.SemanticJson(envelope), None, shape.messages, 1)
      val prefix = new Record.RevisionFile(id, 0, file, empty.path, ValueRef(shape.rawBytes, digest))
      val cut = (0 until shape.messages).foldLeft(MessageCut.empty) { (before, i) =>
        val message = messageAt(i)
        before.append(message, ChronicleWire.encode(Message.codecJson, message).noSpaces.getBytes(UTF_8).length.toLong)
      }
      val segments = Math.ceilDiv(shape.messages, Batch) + Math.ceilDiv(windows.size, MaxFilePlan / BlockBytes)
      val row = revisionRow(revision, envelope, Some(original.epoch), segments, Vector(prefix), cut, RawCut(windows.size, digest, None), BlockBytes)
      val coordinate = segmentCoordinate(revision, row)
      (0 until shape.messages).grouped(Batch).foreach { positions =>
        val msgRows = Vector.newBuilder[StagedRow]
        val fragments = Vector.newBuilder[StagedRow]
        var fragment = 0
        positions.foreach { index =>
          val message = messageAt(index)
          val json = ChronicleWire.encode(Message.codecJson, message)
          val portable = new Record.Message(origin, index, message.id, Value.SemanticJson(json))
          val product = messageRow(portable, json, storage.limits.stagedRowBytes, BlockBytes)
          msgRows += product.row
          product.fragments(fragment).foreach { f => fragments += f; fragment += 1 }
        }
        val data = Vector(ChronicleTables.Messages -> msgRows.result(), ChronicleTables.Fragments -> fragments.result()).collect {
          case (table, data) if data.nonEmpty => ClickHouseTransferKindSeam.ProductInsert(table, Owner, id.session.toString, data)
        }
        val s = StoredSegment(id.session, original.epoch, segmentNumber, positions.head, positions.size, Nil, records, 0, fragment, Vector.empty)
        writeSegment(revision, coordinate, s, data, None)
      }
      windows.grouped(MaxFilePlan / BlockBytes).foreach { offsets =>
        val length = (shape.rawBytes - offsets.head).min(offsets.size * BlockBytes)
        val raw = offsets.iterator.map(rawWindow(shape.rawBytes, _))
        val prepared = ClickHouseTransferArchiveFiles.prepare(file, id.session, original.epoch, UUID.randomUUID(), offsets.head.toLong, 0L, length, raw, MaxFilePlan)
        val in = ClickHouseTransferKindSeam.ProductInsert(ChronicleTables.Raw, Owner, id.session.toString, prepared.rows.toVector)
        val s = StoredSegment(id.session, original.epoch, segmentNumber, shape.messages, 0, List(RawRange(0, offsets.head.toLong, length.toLong)),
          records, offsets.size, 0, Vector.empty)
        writeSegment(revision, coordinate, s, Vector(in), Some(prepared))
        records += offsets.size
      }
      val cost = charge(key, Vector(row), Vector.empty, storage.limits, NativeStatementBytes)
      versions += cost.versions; charged += cost.bytes
      storage.writing(_.put(row))
    }

    def parts(label: String): Unit = {
      val layout = fixture.db.rows("SELECT name, extract(engine_full, 'index_granularity = ([0-9]+)') AS mark " +
        "FROM system.tables WHERE database = currentDatabase() AND name IN ('control', 'ch_messages', 'ch_raw') ORDER BY name")
        .map(row => row.text("name") -> row.text("mark"))
      val default = fixture.db.rows("SELECT value FROM system.merge_tree_settings WHERE name = 'index_granularity'").head.text("value")
      val counts = fixture.db.rows("SELECT table, count() AS parts, sum(rows) AS rows, sum(marks) AS marks FROM system.parts " +
        "WHERE database = currentDatabase() AND active AND table IN ('control','ch_messages','ch_raw') GROUP BY table ORDER BY table")
        .map(row => (row.text("table"), row.whole("parts"), row.whole("rows"), row.whole("marks")))
      println(s"$label active name/parts/rows/marks=$counts markRows=$layout default=$default")
    }
    val at = witness(native)
    val locator = storage.reading { view =>
      val bounds = CensusBounds(Batch, 2000000L, 64L * BlockBytes, storage.limits.admittedStatement)
      val mapping = sources(view, ChronicleKinds.Source.prefix(Owner), None, bounds).map(_._2).map(s => s.session -> s).toMap
      val cuts = uuidPrefixes.flatMap(prefix => revisions(view, prefix, None, bounds, 1, mapping.get).flatMap(_._2))
      val named = uuidPrefixes.flatMap(prefix => segments(view, prefix, None, bounds))
      require(cuts.map(_.id) == cuts.map(_.id).sortBy(revisionKey)(using keyOrder))
      require(named.count(_._2 == id.session) == segmentNumber)
      val spans = uuidPrefixes.flatMap { prefix =>
        Iterator.unfold(Option.empty[String]) { after =>
          val got = rawSpans(view, prefix, after, bounds)
          got.lastOption.map(last => got -> Some(last.native))
        }.flatten
      }
      prepareFromCensus(at, cuts, named, Vector.empty, spans, Set.empty, 32L * BlockBytes, Batch, 1)
    }
    parts("before probes")
    val reader = new ClickHouseTransferArchiveRead(native, locator, storage.limits, BlockBytes, 256L * BlockBytes, BlockBytes, Batch)
    def cursor(position: Int) = Cursor(Kind.Message, at.snapshot, CursorPosition.Keyset(Key(Kind.Message, Vector(Part.Archive(origin), Part.Num(position)))))
    val last = elapsed(wire, witnessWire, "late-message") { storage.reading(reader.page(_, at, Kind.Message, Some(cursor(shape.messages - 2)), Bounds(1, BlockBytes))) }
    require(last.records.map(keyOfPosition) == Vector(shape.messages - 1))
    val batch = elapsed(wire, witnessWire, "late-message-page-32") {
      storage.reading(reader.page(_, at, Kind.Message, Some(cursor(shape.messages - 33)), Bounds(32, BlockBytes)))
    }
    require(batch.records.map(keyOfPosition) == (shape.messages - 32 until shape.messages).toVector)
    val end = elapsed(wire, witnessWire, "message-EOF") { storage.reading(reader.page(_, at, Kind.Message, last.next, Bounds(1, BlockBytes))) }
    require(end.records.isEmpty && end.next.isEmpty)
    val offset = (shape.rawBytes - 1) / BlockBytes * BlockBytes
    val bytes = elapsed(wire, witnessWire, "late-window") { storage.reading(reader.fileWindow(_, at, file, offset.toLong, shape.rawBytes - offset)) }
    require(bytes == rawWindow(shape.rawBytes, offset))
    val rawKey = Key(Kind.FileBlock, Vector(Part.Archive(origin), Part.Num(0), Part.Num(offset.toLong - BlockBytes)))
    val blocks = elapsed(wire, witnessWire, "late-file-block") { storage.reading(reader.page(_, at, Kind.FileBlock, Some(Cursor(Kind.FileBlock, at.snapshot,
      CursorPosition.Keyset(rawKey))), Bounds(1, 2L * BlockBytes))) }
    require(blocks.records == Vector(Record.FileBlock(file, offset.toLong, bytes)))
    if (shape == Small.head) elapsed(wire, witnessWire, "check-one-entire-revision") {
      require(storage.reading(reader.checkProducts(_, at, None, Bounds.Production)).nonEmpty)
    }
    parts("after probes")
    println(s"product stagedRows=$rows versionsWithHeaders=$versions bytesWithHeaders=$charged")
  }
  /** Separate diagnostic: no largest-shape replay. The measured target remains inside the kind-22 gate. */
  private def sparse(before: Int): Unit = ClickHouseFixture { fixture =>
    import chronicle.UploadFixtures.{Content as Data, request as snapshot}
    val wire = new Meter(fixture.db.wire())
    val physical = new Meter(fixture.db.wire())
    val storage = fixture.storage(fixture.over(_ => wire))
    val declared = new ClickHouseStore(ClickHouseFixture.config, storage, () => storage)
    storage.start(declared.declaration(declared.config), _ => ())
    val engine = Engines.config(fixture.db, Engines.Units)
    val native = new RuntimeInventory(new ClickHouseClient(physical, fixture.db.name, engine.statements, () => UUID.randomUUID().toString),
      fixture.db.name, Engines.Units)
    val base = Data(List("{\"id\":\"start\"}"), Nil)
    val seeds = Vector.fill(before + 1) {
      val source = chronicle.UploadFixtures.source()
      val result = storage.ingest(Owner, snapshot(source, 0, base))
      val cut = storage.reading(_.get(ChronicleKinds.Rev.name, RevRow.key(result.sessionId, result.revision))).map(RevRow.value).get
      (source, result, ArchiveOrigin.Epoch(cut.epoch))
    }.sortBy { (_, _, origin) => Key(Kind.Origin, Vector(Part.Archive(origin))) }(using keyOrder)
    val (source, head, origin) = seeds.last
    val delta = Data(List("{}", "{}", "{}", "{\"id\":\"y\",\"uuid\":\"x\"}"), Nil)
    storage.ingest(Owner, snapshot(source, head.revision, base ++ delta))
    val at = witness(native)
    val directory = storage.reading { view =>
      val bounds = CensusBounds(32, 200000L, 16L * BlockBytes, storage.limits.admittedStatement)
      val mapping = sources(view, ChronicleKinds.Source.prefix(Owner), None, bounds).map(_._2).map(s => s.session -> s).toMap
      val cuts = uuidPrefixes.flatMap(prefix => revisions(view, prefix, None, bounds, 1, mapping.get).flatMap(_._2))
      val segs = uuidPrefixes.flatMap(segments(view, _, None, bounds))
      val spans = uuidPrefixes.flatMap(rawSpans(view, _, None, bounds))
      prepareFromCensus(at, cuts, segs, Vector.empty, spans, Set.empty, 128 * 1024, 8, 1)
    }
    val reader = new ClickHouseTransferArchiveRead(native, directory, storage.limits, BlockBytes, BlockBytes, BlockBytes, 16)
    def keyRecord(index: Int, text: String): Record = Record.RecordKey(origin, index, Digest.hash(utf8(text)))
    val anchor = keyRecord(0, "start")
    val dual = Vector(keyRecord(4, "x"), keyRecord(4, "y")).sortBy(key)(using keyOrder)
    val cursor = Cursor(Kind.RecordKey, at.snapshot, CursorPosition.Keyset(key(anchor)))
    def read(after: Option[Cursor]) = storage.reading(reader.page(_, at, Kind.RecordKey, after, Bounds(1, BlockBytes)))
    val crossed = elapsed(wire, physical, s"sparse-gap preceding=$before") { read(Some(cursor)) }
    require(crossed.records == dual.take(1))
    val same = elapsed(wire, physical, s"sparse-dual preceding=$before") { read(crossed.next) }
    require(same.records == dual.drop(1))
    val eof = elapsed(wire, physical, s"sparse-EOF preceding=$before") { read(same.next) }
    require(eof.records.isEmpty && eof.next.isEmpty)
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
      case List("kind") => run(ManyOrigins)
      case List("sparse") => Vector(0, 1).foreach(sparse)
      case List("legacy") => run(Largest)
      case _ => throw new IllegalArgumentException("choose sample, kind, sparse or legacy")
    }
    println(s"JVM heap-pool peak upper bound=${heap.stream().filter(_.getType == java.lang.management.MemoryType.HEAP).mapToLong(_.getPeakUsage.getUsed).sum()}")
  }
}
