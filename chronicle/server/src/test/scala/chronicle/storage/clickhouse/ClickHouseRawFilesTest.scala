package chronicle.storage.clickhouse

import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.api.{IngestRequest, RawFile}
import java.nio.charset.StandardCharsets.UTF_8
import java.util.concurrent.CountDownLatch
import scala.concurrent.duration.Duration
import ponygirls.clickhouse.{Engines, Wire as ClickHouseWire, WireAnswer, WireRequest}

final class ClickHouseRawFilesTest extends munit.FunSuite with ClickHouseContentFixtures {
  override val munitTimeout: Duration = ClickHouseAdapter.LegBound
  private val judge: AccountReading => Unit = _ => ()
  private def request(content: RawFile): IngestRequest =
    Fixtures.snapshot().copy(source = identity(), files = List(content), digest = content.sha256, messages = Nil)
  private def exact(bytes: Int): RawFile = {
    val tail = "\"}\n"
    val start = "{\"data\":\""
    val text = start + ("x" * (bytes - start.length - tail.length)) + tail
    RawFile("raw.jsonl", Wire.hash(text), text)
  }
  private def metric(answer: WireAnswer, name: String): Long =
    io.circe.parser.parse(answer.summary.getOrElse("{}")).toOption.flatMap(_.hcursor.get[String](name).toOption).flatMap(_.toLongOption).getOrElse(0L)
  private final class Costs(inner: ClickHouseWire) extends ClickHouseWire {
    @volatile var measuring = false
    @volatile var requests = List.empty[WireRequest]
    @volatile var measured = List.empty[(String, Long, Long, Long)]
    def send(request: WireRequest): WireAnswer = {
      val answer = inner.send(request)
      if (measuring) {
        requests = request :: requests
        measured = (ClickHouseFixture.text(request), metric(answer, "read_rows"), metric(answer, "read_bytes"), answer.body.length.toLong) :: measured
      }
      answer
    }
  }

  test("a long JSONL record is laid out in bounded native payload rows without changing its bytes or provenance") { ClickHouseFixture { fixture =>
    val storage = started(fixture)
    val framing = line("large", "").length - 2
    val text = "x" * (EpochWriter.segmentBytes - framing - 1) + "😀é終" + "y" * EpochWriter.segmentBytes
    val raw = file("session.jsonl", List(header, line("large", text)))
    val made = storage.ingest("a", request(raw))
    val stored = revisionOf(storage, made.sessionId, made.revision)
    assertEquals(stored.records, 2)
    val spans = fixture.db.rows(s"SELECT length(content) AS bytes FROM ${ChronicleTables.Raw.name} WHERE source = '${made.sessionId}' ORDER BY ordinal")
    assert(spans.forall(_.whole("bytes") <= EpochWriter.segmentBytes), spans.map(_.whole("bytes")).toString)
    val raws = storage.rawStore(64)
    val pin = raws.pin("a", judge, made.sessionId, 1, 0)
    val from = header.length + 1 + EpochWriter.segmentBytes - 2
    val until = from + 5
    assertEquals(raws.window("a", judge, pin, from.toLong, until.toLong).toList, raw.content.getBytes(UTF_8).slice(from, until).toList)
    assertEquals(store(storage).headSnapshot("a", made.sessionId).files, List(raw))
  }}

  test("a late byte window of a merged native stage reads an ordinal, not the preceding record bytes") { ClickHouseFixture { fixture =>
    val size = 40 * EpochWriter.segmentBytes
    val of = config.copy(maxFileBytes = size.toLong)
    val capture = new java.util.concurrent.atomic.AtomicReference[Costs]()
    val engine = fixture.over(inner => { val cost = new Costs(inner); capture.set(cost); cost })
    val storage = started(fixture, engine, of)
    val raw = exact(size)
    val made = storage.ingest("a", request(raw))
    fixture.db.command(s"OPTIMIZE TABLE ${ChronicleTables.Raw.name} FINAL")
    val port = storage.rawStore(64)
    val pin = port.pin("a", judge, made.sessionId, 1, 0)
    val from = size - 61L
    val costs = capture.get()
    costs.measuring = true
    assertEquals(port.window("a", judge, pin, from, size.toLong).toList, raw.content.takeRight(61).getBytes(UTF_8).toList)
    costs.measuring = false
    val payload = costs.measured.filter(_._1.contains(s"FROM ${ChronicleTables.Raw.name} WHERE"))
    val index = costs.measured.filter(_._1.contains("FROM spans WHERE"))
    assertEquals(payload.size, 1)
    assertEquals(index.size, 1)
    val (_, scanned, scannedBytes, wire) = payload.head
    val (_, seekRows, seekBytes, seekWire) = index.head
    val statement = costs.requests.find(request => ClickHouseFixture.text(request).contains(s"FROM ${ChronicleTables.Raw.name} WHERE")).get
    val text = ClickHouseFixture.text(statement)
    println(s"chronicle-clickhouse raw seek: $size stage bytes, total payload statement $scanned rows / $scannedBytes bytes / $wire wire, index $seekRows rows / $seekBytes bytes / $seekWire wire")
    val diagnostic = fixture.db.wire()
    def run(query: String): WireAnswer = diagnostic.send(statement.copy(query = statement.query.filterNot(_._1 == "query_id"), body = query.getBytes(UTF_8)))
    val plan = run("EXPLAIN indexes=1 " + text.stripSuffix(" FORMAT JSONEachRow"))
    val explained = new String(plan.body, UTF_8)
    assertEquals(plan.status, 200, explained)
    val table = ChronicleTables.Raw.name
    val seeking = explained.linesIterator.dropWhile(line => !line.contains(s".$table)")).takeWhile(line => !line.contains("ReadFrom") || line.contains(s".$table)")).mkString("\n")
    assert(seeking.contains("PrimaryKey") && seeking.contains("ordinal in") && seeking.contains("Granules: 1/"), seeking)
    val split = text.indexOf(" SELECT stage, ordinal, file")
    val guard = text.indexOf("AND (stage, ordinal) IN (")
    val limit = text.indexOf("LIMIT {rows:UInt64}", guard)
    val control = run(text.take(split) + " SELECT a1[2] FROM owners FORMAT JSONEachRow")
    val physical = run(text.substring(split, guard).stripPrefix(" ") + text.substring(limit))
    assertEquals((control.status, physical.status), (200, 200))
    val rawRows = metric(physical, "read_rows")
    val rawBytes = metric(physical, "read_bytes")
    val controlRows = metric(control, "read_rows")
    val controlBytes = metric(control, "read_bytes")
    println(s"chronicle-clickhouse raw seek: payload-only $rawRows rows / $rawBytes bytes, naming-control-only $controlRows rows / $controlBytes bytes")
    assert(rawRows > 0 && rawRows < size / EpochWriter.segmentBytes && rawBytes > 0 && rawBytes < size / 2L)
    assert(scanned >= rawRows && scannedBytes >= rawBytes && scannedBytes < size / 2L)
    assert(seekRows > 0 && seekWire < 1024L && wire < 512L)
  }}

  test("whole-ingest and block preflight refuse before staging, and a narrow wire serves the accepted revision in slices") { ClickHouseFixture { fixture =>
    started(fixture)
    val exactBytes = (2 * RawFiles.BucketBytes).toInt
    val (engine, limits) = fixture.configured(base => base.copy(maxAnswerBytes = 24 * 1024, units = base.units.copy(rows = 15)))
    val storage = fixture.storage(engine, config, limits.copy(rawIngestBytes = exactBytes.toLong))
    val rowLimited = fixture.storage(engine, config, limits.copy(rawIngestBytes = exactBytes + 1L))
    val input = request(exact(exactBytes))
    val beforeSlot = slots(fixture)
    val made = storage.ingest("a", input)
    assertEquals(count(fixture, s"control WHERE seq = ${beforeSlot + 1}"), 15L)
    val raws = storage.rawStore(Int.MaxValue)
    val pinned = raws.pin("a", judge, made.sessionId, 1, 0)
    assert(pinned.windowBytes > 0 && pinned.windowBytes < exactBytes)
    assertEquals(raws.window("a", judge, pinned, exactBytes - pinned.windowBytes, exactBytes.toLong).toList,
      input.files.head.content.takeRight(pinned.windowBytes).getBytes(UTF_8).toList)
    assertEquals(raws.raw("a", made.sessionId, None).files, input.files)
    val before = (state(fixture), slots(fixture), stages(fixture))
    assertEquals(failure(rowLimited.ingest("a", request(exact(exactBytes + 1)))), (Some(StorageFailureClass.UnitTooLarge), Some("raw-index")))
    assertEquals(failure(storage.ingest("a", request(exact(exactBytes + 1)))), (Some(StorageFailureClass.UnitTooLarge), Some("raw-ingest")))
    assertEquals((state(fixture), slots(fixture), stages(fixture)), before)
  }}

  test("a missing offset is an inconsistency, not authority to search a raw stage") { ClickHouseFixture { fixture =>
    val engine = fixture.engine()
    val storage = started(fixture, engine)
    val made = storage.ingest("a", request(exact(64)))
    val raws = storage.rawStore(64)
    val pinned = raws.pin("a", judge, made.sessionId, 1, 0)
    assertEquals(raws.window("a", judge, pinned, 0L, 3L).toList, "{\"d".getBytes(UTF_8).toList)
    val epoch = revisionOf(storage, made.sessionId, 1).epoch
    val kind = ChronicleKinds.RawSpan
    val key = kind.key(made.sessionId, epoch, 0, 0L, 0L)
    val present = storage.reading(_.get(kind.name, key)).get
    storage.writing(_.delete(kind.name, key))
    assertEquals(code(raws.window("a", judge, pinned, 0L, 3L))._1, "internal")
    val limited = fixture.storage(engine, config.copy(maxRawReadBytes = 63L)).rawStore(64)
    assertEquals(code(limited.raw("a", made.sessionId, None))._1, "too-large", "an aggregate refusal never reaches the inconsistent bytes")
    assertEquals(code(raws.window("a", judge, pinned, Long.MinValue, Long.MaxValue))._1, "internal")
    assert(count(fixture, ChronicleTables.Raw.name) > 0)
    storage.writing(_.put(present.copy(columns = present.columns.copy(n1 = 2L))))
    assertEquals(code(raws.window("a", judge, pinned, 0L, 3L))._1, "internal", "a short extent")
    val overlap = kind.key(made.sessionId, epoch, 0, 0L, 1L)
    storage.writing { view => view.put(present); view.put(present.copy(key = overlap, columns = present.columns.copy(n1 = 1L))) }
    assertEquals(code(raws.window("a", judge, pinned, 0L, 3L))._1, "internal", "overlapping extents")
    storage.writing(_.delete(kind.name, overlap))
    val table = ChronicleTables.Raw.name
    fixture.db.command(s"INSERT INTO $table SELECT * FROM $table WHERE source = '${made.sessionId}'")
    assertEquals(count(fixture, table), 2L)
    assertEquals(code(raws.window("a", judge, pinned, 0L, 3L))._1, "internal", "duplicate physical rows")
  }}

  test("an ingest at the production raw ceiling publishes the byte index and reads its last bytes") { ClickHouseFixture { fixture =>
    val bytes = RawFiles.MaxIngestBytes.toInt
    val of = config.copy(maxFileBytes = bytes.toLong, maxBodyBytes = bytes + EpochWriter.segmentBytes)
    val batchSizes = new java.util.concurrent.ConcurrentLinkedQueue[Int]()
    val controlSizes = new java.util.concurrent.ConcurrentLinkedQueue[Int]()
    val engine = fixture.over(inner => new ClickHouseWire {
      def send(request: WireRequest): WireAnswer = {
        ClickHouseFixture.named(request) match {
          case "staged ch_raw" => batchSizes.add(request.body.length)
          case "block" => controlSizes.add(request.body.length)
          case _ => ()
        }
        inner.send(request)
      }
    })
    val storage = started(fixture, engine, of)
    controlSizes.clear()
    val one = exact(16 * EpochWriter.segmentBytes).content
    val text = one * (bytes / one.length)
    val raw = RawFile("large.jsonl", Wire.hash(text), text)
    val (made, elapsed) = timed(storage.ingest("a", request(raw)))
    val raws = storage.rawStore(64)
    val pin = raws.pin("a", judge, made.sessionId, 1, 0)
    assertEquals(pin.file.bytes, bytes.toLong)
    assertEquals(raws.window("a", judge, pin, bytes - 64L, bytes.toLong).toList, one.takeRight(64).getBytes(UTF_8).toList)
    val kind = ChronicleKinds.RawSpan
    val index = fixture.db.rows(s"SELECT count() AS n, sum(512 + length(kind) + length(key) + length(s1) + length(s2)) AS bytes FROM control WHERE kind = '${kind.name}'").head
    assertEquals(index.whole("n"), bytes / RawFiles.BucketBytes)
    import scala.jdk.CollectionConverters.*
    val sizes = batchSizes.iterator().asScala.toVector
    println(s"chronicle-clickhouse raw ceiling: $bytes raw bytes, $elapsed ms, ${sizes.size} payload statements, ${sizes.map(_.toLong).sum} encoded bytes, max ${sizes.max}; ${index.whole("n")} spans, ${index.whole("bytes")} measured index bytes, ${controlSizes.peek()} encoded commit bytes")
  }}

  test("a read already admitted still names its bytes while a purge bars a prepared replacement and new windows") { ClickHouseFixture { fixture =>
    val storage = started(fixture)
    val raw = exact(90)
    val input = request(raw)
    val made = storage.ingest("a", input)
    val peer = storage.ingest("a", request(exact(94)))
    val raws = storage.rawStore(64)
    val pin = raws.pin("a", judge, made.sessionId, 1, 0)
    val other = raws.pin("a", judge, peer.sessionId, 1, 0)
    val (opened, proceed) = (new CountDownLatch(1), new CountDownLatch(1))
    val (_, oldRead) = UploadHooks.started("clickhouse-raw-open-before-purge") {
      raws.window("a", _ => { opened.countDown(); Engines.await(proceed) }, pin, 0L, 3L)
    }
    val index = ChronicleKinds.RawSpan
    var unnamed = Set.empty[String]
    try {
      Engines.await(opened)
      val next = again(request(exact(102)), 1).copy(source = input.source)
      val refusal = code(storage.ingest("a", next, next, prepared => {
        unnamed = prepared.stages.filter(_.table == ChronicleTables.Raw).map(_.id).toSet
        assert(storage.mutations.mutate("a")(_.purge(made.sessionId)))
      }))
      assertEquals(refusal._1, "gone")
      assert(unnamed.nonEmpty && (unnamed intersect named(fixture)).isEmpty)
      assertEquals(code(raws.window("a", judge, pin, 0L, 3L))._1, "not-found")
      assert(state(fixture).keysIterator.exists((kind, key) => kind == index.name && key.startsWith(index.prefix(made.sessionId))))
      storage.maintenance.deletePurged.unsafeRunSync()
      assert(!state(fixture).keysIterator.exists((kind, key) => kind == index.name && key.startsWith(index.prefix(made.sessionId))))
    } finally proceed.countDown()
    assertEquals(UploadHooks.outcome(oldRead).toList, raw.content.take(3).getBytes(UTF_8).toList)
    assertEquals(raws.window("a", judge, other, 0L, 3L).toList, raw.content.take(3).getBytes(UTF_8).toList)
    assertEquals(storage.ingest("a", input), made)
    assert(count(fixture, s"${ChronicleTables.Raw.name} WHERE source = '${made.sessionId}'") > 0L, "a purge is not physical collection")
  }}


  test("a late seek uses only its bucket across a long append history without moving an earlier pin") { ClickHouseFixture { fixture =>
    val ref = new java.util.concurrent.atomic.AtomicReference[Costs]()
    val engine = fixture.over(inner => { val cost = new Costs(inner); ref.set(cost); cost })
    val steps = Ingest.JobPage + 3
    val fileBytes = (RawFiles.BucketBytes * steps).toInt
    val storage = started(fixture, engine, config.copy(maxFileBytes = fileBytes.toLong, maxBodyBytes = fileBytes + EpochWriter.segmentBytes))
    val record = exact(RawFiles.BucketBytes.toInt).content
    val initial = request(exact(RawFiles.BucketBytes.toInt))
    val first = storage.ingest("a", initial)
    val raws = storage.rawStore(64)
    val original = raws.pin("a", judge, first.sessionId, 1, 0)
    val head = (2 to steps).foldLeft(first) { (prior, n) =>
      val next = record * n
      val digest = Wire.hash(next)
      storage.ingest("a", again(initial, prior.revision).copy(files = List(RawFile(initial.files.head.path, digest, next)), digest = digest))
    }
    val late = raws.pin("a", judge, head.sessionId, head.revision, 0)
    val costs = ref.get()
    costs.measuring = true
    assertEquals(raws.window("a", judge, late, late.file.bytes - 59, late.file.bytes).toList, record.takeRight(59).getBytes(UTF_8).toList)
    costs.measuring = false
    val seek = costs.measured.filter(_._1.contains("FROM spans WHERE"))
    assertEquals(seek.size, 1)
    val (_, rows, bytes, wire) = seek.head
    assert(rows > 0 && wire < 1024L && bytes < late.file.bytes)
    println(s"chronicle-clickhouse raw append seek: $steps segments, late index reads $rows rows / $bytes bytes / $wire wire")
    assertEquals(raws.window("a", judge, original, original.file.bytes - 59, original.file.bytes).toList, record.takeRight(59).getBytes(UTF_8).toList)
  }}

}
