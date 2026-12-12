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
  private final class Costs(inner: ClickHouseWire, controlGranularity: Option[Int] = None) extends ClickHouseWire {
    @volatile var measuring = false
    @volatile var requests = List.empty[WireRequest]
    @volatile var measured = List.empty[(String, Long, Long, Long)]
    def send(request: WireRequest): WireAnswer = {
      val text = ClickHouseFixture.text(request)
      val wire = controlGranularity.filter(_ => text.startsWith("CREATE TABLE IF NOT EXISTS control(")).fold(request) { granularity =>
        request.copy(body = (text + s", index_granularity = $granularity").getBytes(UTF_8))
      }
      val answer = inner.send(wire)
      if (measuring) {
        requests = request :: requests
        measured = (ClickHouseFixture.text(request), metric(answer, "read_rows"), metric(answer, "read_bytes"), answer.body.length.toLong) :: measured
      }
      answer
    }
  }

  private final case class PrimaryPlan(operator: String, keys: List[String], selected: Int, total: Int, text: String)
  private def primary(text: String, table: String): PrimaryPlan = {
    val lines = text.linesIterator.dropWhile(line => !line.contains(s".$table)")).takeWhile(line => !line.contains("ReadFrom") || line.contains(s".$table)")).toList
    assert(lines.nonEmpty && lines.exists(_.contains("PrimaryKey")), text)
    val operator = lines.head.takeWhile(_ != '(').dropWhile(_ != 'R').trim
    val normalized = lines.map(_.dropWhile(char => !char.isLetterOrDigit).trim)
    val keys = normalized.dropWhile(!_.startsWith("Keys:")).drop(1).takeWhile(!_.startsWith("Condition:"))
    assert(keys.nonEmpty, text)
    val granules = "Granules: ([0-9]+)/([0-9]+)".r.findFirstMatchIn(lines.mkString("\n")).getOrElse(fail(text))
    PrimaryPlan(operator, keys, granules.group(1).toInt, granules.group(2).toInt, lines.mkString("\n"))
  }
  private def inspect(fixture: ClickHouseFixture, statement: WireRequest, text: String): WireAnswer =
    fixture.db.wire().send(statement.copy(query = statement.query.filterNot(_._1 == "query_id"), body = text.getBytes(UTF_8)))
  private def explain(fixture: ClickHouseFixture, statement: WireRequest, query: String, table: String): PrimaryPlan = {
    val plan = inspect(fixture, statement, "EXPLAIN indexes=1 " + query.stripSuffix(" FORMAT JSONEachRow"))
    val explained = new String(plan.body, UTF_8)
    assertEquals(plan.status, 200, explained)
    primary(explained, table)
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
    val table = ChronicleTables.Raw.name
    val plan = explain(fixture, statement, text, table)
    assert(plan.text.contains("ordinal in"), plan.text)
    val marks = fixture.db.rows(s"SELECT ordinal, rows_in_granule FROM mergeTreeIndex(currentDatabase(), '$table') WHERE rows_in_granule > 0")
    assert(marks.size > 1, "the merged production payload has more than one granule")
    assertEquals((plan.selected, plan.total), (1, marks.size), plan.text)
    val ordinal = statement.query.toMap.apply("param_ord0").toLong
    val containing = marks.find(row => ordinal >= row.whole("ordinal") && ordinal - row.whole("ordinal") < row.whole("rows_in_granule")).get
    val markStart = containing.whole("ordinal")
    val markRows = containing.whole("rows_in_granule")
    // Six String columns: charge eight offset bytes and a String terminator for each, plus the UInt32 ordinal.
    val granuleBytes = fixture.db.rows(s"SELECT sum(length(content) + length(namespace) + length(source) + length(stage) + length(file) + length(byte_offset) + 6 * 9 + 4) AS bytes " +
      s"FROM $table WHERE ordinal >= $markStart AND ordinal < ${markStart + markRows}").head.whole("bytes")
    val split = text.indexOf(" SELECT stage, ordinal, file")
    val guard = text.indexOf("AND (stage, ordinal) IN (")
    val limit = text.indexOf("LIMIT {rows:UInt64}", guard)
    val control = inspect(fixture, statement, text.take(split) + " SELECT a1[2] FROM owners FORMAT JSONEachRow")
    val physical = inspect(fixture, statement, text.substring(split, guard).stripPrefix(" ") + text.substring(limit))
    assertEquals((control.status, physical.status), (200, 200))
    val rawRows = metric(physical, "read_rows")
    val rawBytes = metric(physical, "read_bytes")
    val controlRows = metric(control, "read_rows")
    val controlBytes = metric(control, "read_bytes")
    println(s"chronicle-clickhouse raw seek: payload-only $rawRows rows / $rawBytes bytes, naming-control-only $controlRows rows / $controlBytes bytes")
    assert(rawRows > 0 && rawRows <= markRows && rawBytes > 0 && rawBytes <= granuleBytes,
      s"isolated payload read $rawRows rows / $rawBytes bytes; the chosen granule holds $markRows rows / up to $granuleBytes bytes")
    assert(scanned >= rawRows && scannedBytes >= rawBytes)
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


  test("a late seek uses fewer index granules than scanning the append history and does not move an earlier pin") { ClickHouseFixture { fixture =>
    val steps = Ingest.JobPage + 3
    val fileBytes = (RawFiles.BucketBytes * steps).toInt
    val of = config.copy(maxFileBytes = fileBytes.toLong, maxBodyBytes = fileBytes + EpochWriter.segmentBytes)
    val record = exact(RawFiles.BucketBytes.toInt).content
    def observe(owned: ClickHouseFixture, controlGranularity: Option[Int], revisions: Int): (String, PrimaryPlan, PrimaryPlan) = {
      val ref = new java.util.concurrent.atomic.AtomicReference[Costs]()
      val engine = owned.over(inner => { val cost = new Costs(inner, controlGranularity); ref.set(cost); cost })
      val storage = started(owned, engine, of)
      val initial = request(exact(RawFiles.BucketBytes.toInt))
      val first = storage.ingest("a", initial)
      val raws = storage.rawStore(64)
      val original = raws.pin("a", judge, first.sessionId, 1, 0)
      val head = (2 to revisions).foldLeft(first) { (prior, n) =>
        val next = record * n
        val digest = Wire.hash(next)
        storage.ingest("a", again(initial, prior.revision).copy(files = List(RawFile(initial.files.head.path, digest, next)), digest = digest))
      }
      owned.db.command("OPTIMIZE TABLE control FINAL")
      val late = raws.pin("a", judge, head.sessionId, head.revision, 0)
      val epoch = revisionOf(storage, head.sessionId, head.revision).epoch
      val costs = ref.get()
      costs.measuring = true
      val expected = record.takeRight(59).getBytes(UTF_8).toList
      assertEquals(raws.window("a", judge, late, late.file.bytes - 59, late.file.bytes).toList, expected)
      costs.measuring = false
      val index = costs.requests.filter(request => ClickHouseFixture.text(request).contains("FROM spans WHERE"))
      assertEquals(index.size, 1)
      val query = ClickHouseFixture.text(index.head)
      val seek = explain(owned, index.head, query, "control")
      val prefix = ChronicleKinds.RawSpan.prefix(head.sessionId, epoch, 0)
      val whole = explain(owned, index.head, s"SELECT key FROM control WHERE kind = '${ChronicleKinds.RawSpan.name}' AND startsWith(key, '$prefix')", "control")
      val (_, rows, bytes, wire) = costs.measured.find(_._1 == query).get
      assert(rows > 0 && bytes > 0 && wire < 1024L)
      println(s"chronicle-clickhouse raw append seek: $revisions segments, control ${seek.selected}/${seek.total} granules vs ${whole.selected}/${whole.total} for whole history, $rows rows / $bytes bytes / $wire wire")
      assertEquals(raws.window("a", judge, original, original.file.bytes - 59, original.file.bytes).toList, expected)
      (query, seek, whole)
    }
    val (normalQuery, normalPlan, _) = ClickHouseFixture(owned => observe(owned, None, 1))
    // Only this fixture's control table uses 16-row marks: 67 real appends then fill several marks after merge.
    // The production statement does not know this; the 40 MiB payload case uses production granularity throughout.
    val (query, sought, whole) = observe(fixture, Some(16), steps)
    assertEquals(query, normalQuery)
    assertEquals((sought.operator, sought.keys), (normalPlan.operator, normalPlan.keys))
    assert(whole.selected > 1 && sought.selected > 0 && sought.selected < whole.selected, s"seek:\n${sought.text}\nwhole history:\n${whole.text}")
  }}

  test("a corrupt revision extent cannot read bytes of an equal-length replacement") { ClickHouseFixture { fixture =>
    val storage = started(fixture)
    val original = exact(64)
    val changed = original.content.replace('x', 'y')
    val replacement = original.copy(content = changed, sha256 = Wire.hash(changed))
    val initial = request(original)
    val one = storage.ingest("a", initial)
    val two = storage.ingest("a", again(initial, 1).copy(files = List(replacement), digest = replacement.sha256))
    val heading = revisionOf(storage, one.sessionId, one.revision)
    val later = revisionOf(storage, one.sessionId, two.revision)
    assertNotEquals(heading.epoch, later.epoch)
    assertEquals((heading.segments, later.segments), (1, 1))
    val held = RevRow.row(heading)
    val raws = storage.rawStore(64)
    storage.writing(_.put(held.copy(columns = held.columns.copy(s1 = later.epoch.toString))))
    def read(): Array[Byte] = {
      val pin = raws.pin("a", judge, one.sessionId, 1, 0)
      raws.window("a", judge, pin, 9L, 19L)
    }
    assertEquals(code(read())._1, "internal")
    assertEquals(code(raws.pin("a", judge, one.sessionId, 1, 0))._1, "internal")
    storage.writing(_.put(held.copy(columns = held.columns.copy(s2 = "2"))))
    assertEquals(code(raws.manifest("a", judge, one.sessionId, Some(1)))._1, "internal")
  }}

  test("a receipt and a head refusal do not read job history larger than the wire answer") { ClickHouseFixture { fixture =>
    val storage = started(fixture)
    val initial = request(exact(64))
    val first = storage.ingest("a", initial)
    val head = (1 until Ingest.JobPage).foldLeft(first) { (prior, _) => storage.ingest("a", again(initial, prior.revision)) }
    val answerBytes = 24 * 1024L
    val history = storage.reading(_.range(ChronicleKinds.JobSrc.page(first.sessionId)(None, Ingest.JobPage)))
    assert(history.iterator.map(_.body.getBytes(UTF_8).length.toLong).sum > answerBytes)
    val (engine, limits) = fixture.configured(_.copy(maxAnswerBytes = answerBytes))
    val narrow = fixture.storage(engine, config, limits)
    val inventory = (slots(fixture), stages(fixture))
    assertEquals(narrow.ingest("a", initial), first)
    assertEquals(code(narrow.ingest("a", again(initial, 1)))._1, "conflict")
    assertEquals((slots(fixture), stages(fixture)), inventory)
    val appended = initial.files.head.content + "{}\n"
    val digest = Wire.hash(appended)
    val delta = again(initial, head.revision).copy(files = List(initial.files.head.copy(content = appended, sha256 = digest)), digest = digest)
    val next = narrow.ingest("a", delta)
    assertEquals(next.revision, head.revision + 1)
    assertEquals(narrow.rawStore(64).raw("a", first.sessionId, None).files, delta.files)
  }}

}
