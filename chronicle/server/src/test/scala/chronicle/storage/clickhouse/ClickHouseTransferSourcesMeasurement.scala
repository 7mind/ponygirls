package chronicle.storage.clickhouse

import cats.effect.unsafe.implicits.global
import chronicle.{Fixtures, Wire as ChronicleWire}
import chronicle.api.{IngestReceipt, RawFile}
import chronicle.storage.transfer.{ExportWitness, Refusal, TransferFailure}
import chronicle.storage.transfer.Manifest.*
import java.util.UUID
import scala.concurrent.duration.*
import ponygirls.clickhouse.{ClickHouseClient, Engines, RuntimeInventory, Wire, WireAnswer, WireRequest}

final class ClickHouseTransferSourcesMeasurement extends munit.FunSuite with ClickHouseContentFixtures {
  import ClickHouseTransferSources.*
  import ClickHouseTransferSourcesRead.*
  override val munitTimeout = 45.seconds // First owned case: 12.728 s.

  private final case class Work(rows: Long = 0, bytes: Long = 0, answer: Long = 0, statements: Long = 0) {
    def +(other: Work): Work = Work(rows + other.rows, bytes + other.bytes, answer + other.answer, statements + other.statements)
  }
  private final class Meter(inner: Wire) extends Wire {
    var tables = Work()
    var snapshots = Work()
    var witness = Work()
    def reset(): Unit = { tables = Work(); snapshots = Work(); witness = Work() }
    def send(request: WireRequest): WireAnswer = {
      val answer = inner.send(request)
      val summary = answer.summary.flatMap(io.circe.parser.parse(_).toOption).map(_.hcursor)
      def read(field: String): Long = summary.flatMap(c => c.get[Long](field).toOption.orElse(c.get[String](field).toOption.flatMap(_.toLongOption))).getOrElse(0L)
      val work = Work(read("read_rows"), read("read_bytes"), answer.body.length.toLong, 1)
      val name = ClickHouseFixture.named(request)
      if (name == "opening read" || name == ClickHouseFixture.Floor) snapshots += work
      else if (ClickHouseFixture.text(request).contains("currentDatabase() AS name")) witness += work
      else tables += work
      answer
    }
  }

  test("skewed source populations and exact receipt and source-count edge") {
    ClickHouseFixture { fixture =>
      val wire = new Meter(fixture.db.wire())
      val physical = new Meter(fixture.db.wire())
      val engine = fixture.over(_ => wire)
      val storage = started(fixture, engine)
      val raw = RawFile("archive.jsonl", ChronicleWire.hash(""), "")
      val original = Fixtures.snapshot().copy(files = List(raw), digest = raw.sha256, messages = Nil)
      val (written, real) = ClickHouseFixture { donor =>
        val originalStore = started(donor)
        val result = originalStore.ingest("a", original)
        (result, revisionOf(originalStore, result.sessionId, result.revision))
      }
      val templateId = new UUID(0x7000000000000000L, 0L)
      val assignment = real.copy(source = templateId)
      val liveRecord: Record.Source = new Record.Source(templateId, "a", chronicle.Uploads.sourceKey(original.source), 1, None, false)
      val plan = livePlan(liveRecord, assignment, assignment, None, measured)
      val price = plan.cost(fixture.limits).product
      val synthetic = Vector.tabulate(measured.sources - 1) { n =>
        val owner = if (n < measured.byOwner - 1) "a" else "b"
        val prefix = if (n < 22) 0L else if (n < 43) 0x8000000000000000L else 0xf000000000000000L
        val id = new UUID(prefix, n.toLong + 1L)
        val digest = Digest.hash(utf8(s"synthetic $n")).hex
        val head = if (n == 0) measured.byReceipt else 1
        val row: Record.Source = new Record.Source(id, owner, digest, head, None, true)
        val results = Vector.tabulate(head)(i => IngestReceipt(new UUID(0L, head.toLong - i), id, i + 1, UUID.randomUUID()))
        (row, results)
      }
      val (ordinary, spent) = timed {
        storage.writing { view =>
          // Its donor's empty raw revision needs no segment stages. Assign an id with known byte order here.
          view.put(RevRow.row(assignment))
          val digest = ChronicleWire.hash(ChronicleWire.canonical(ChronicleWire.encode(chronicle.api.IngestRequest.codecJson, original)))
          view.put(ReceiptRow.row(digest, written.copy(sessionId = templateId)))
          val acknowledgement = plan.inserts.map { insert =>
            val stage = view.staging.open(insert.table, insert.namespace, insert.source)
            stage.insert(insert.rows)
            ClickHouseTransferKindSeam.Acknowledged(insert.table, insert.namespace, insert.source, view.record(stage))
          }
          plan.control(acknowledgement).foreach(view.put)
          liveRecord
        }
      }
      val start = System.nanoTime()
      // A few separate committed blocks make the newest-state scans read repeated versions as well as current rows.
      Vector.fill(3)(()).foreach { _ => storage.writing { view => synthetic.foreach { (s, results) =>
        view.put(SourceRow.row(s.owner, s.sourceKey, s.session)); view.put(tombstone(s.session, s.owner))
        results.foreach(r => view.put(ReceiptRow.row(Digest.hash(utf8("measured")).hex, r)))
      }}}
      val planted = (System.nanoTime() - start) / 1e9
      val granules = fixture.db.rows("SELECT table, count() AS parts, sum(rows) AS rows, sum(marks) AS marks FROM system.parts " +
        "WHERE database = currentDatabase() AND table IN ('control','ch_fragments') AND active GROUP BY table ORDER BY table")
      granules.foreach(r => println(s"${r.text("table")}: ${r.whole("parts")} parts, ${r.whole("rows")} physical rows, ${r.whole("marks")} marks"))
      println(f"plant ${synthetic.size} rows, ${(synthetic.size * 3) / planted}%.1f source versions/s; live control ${price.versions} versions/${price.bytes} bytes " +
        s"and ${price.stagedRows} staged rows/${price.statementBytes} encoded bytes, live switch ${spent}ms")
      val (_, at) = ClickHouseTransferSourcesFixture.witness(fixture)
      val native = new RuntimeInventory(new ClickHouseClient(physical, fixture.db.name, Engines.config(fixture.db, Engines.Units).statements, () => UUID.randomUUID().toString),
        fixture.db.name, Engines.Units)
      def time[A](label: String, records: Int)(f: => A): A = {
        wire.reset(); physical.reset()
        val from = System.nanoTime()
        val value = f
        val seconds = (System.nanoTime() - from) / 1e9
        println(f"$label: $seconds%.4f s, ${records / seconds}%.1f rows/s, product=${wire.tables}, snapshot=${wire.snapshots}, witness=${physical.tables + wire.witness}")
        value
      }
      val prepared = time("whole-kind audit", measured.sources)(engine.read(prepareRead(_, native, at, measured)).unsafeRunSync())
      println(s"locator peak charge ${prepared.locatorBytes} bytes")
      val expected: Vector[Record.Source] = (synthetic.map(_._1) :+ ordinary).sortBy(key)(using keyOrder)
      def after(i: Int): Option[Cursor] = Some(Cursor(Kind.Source, at.snapshot, CursorPosition.Keyset(key(expected(i)))))
      def probe(label: String, predecessor: Option[Int], expectedIndex: Option[Int]): Unit = {
        val page = time(label, expectedIndex.size)(engine.read(prepared.page(_, at, Kind.Source, predecessor.flatMap(after), Bounds(1, Bounds.Production.bytes))).unsafeRunSync())
        assertEquals(page.records.map(encode), expectedIndex.toVector.map(i => encode(expected(i))))
      }
      probe("early (eight receipts)", None, Some(0))
      val gap = expected.indexWhere(_.session == templateId)
      probe("sparse prefix gap", Some(gap - 1), Some(gap))
      probe("late", Some(expected.size - 2), Some(expected.size - 1))
      probe("EOF", Some(expected.size - 1), None)
      val page = time("full page", expected.size)(engine.read(prepared.page(_, at, Kind.Source, None, Bounds.Production)).unsafeRunSync())
      assertEquals(page.records.map(encode), expected.map(encode))
      val reverse = time("reverse proof of one source", 1)(engine.read(prepared.checkProducts(_, at, None, Bounds.Production)).unsafeRunSync())
      assertEquals(reverse.map(b => decodeCursor(new String(b.toArray, java.nio.charset.StandardCharsets.UTF_8)).position),
        Some(CursorPosition.Keyset(key(expected.head))))
      val census = startCensus(Placement.Store, measured, fixture.limits.answerBytes)
      expected.foreach(admitSource(census, _))
      val extra = new Record.Source(new UUID(-1L, -1L), "c", Digest.hash(utf8("excess")).hex, 1, None, true)
      assertEquals(intercept[TransferFailure](admitSource(census, extra)), TransferFailure(Refusal.Limit, Some(Kind.Source), Some(rangeOf(key(extra)))))
      val heavy = expected.head
      storage.writing(_.put(ReceiptRow.row(Digest.hash(utf8("over")).hex, IngestReceipt(UUID.randomUUID(), heavy.session, 99, UUID.randomUUID()))))
      val (_, now) = ClickHouseTransferSourcesFixture.witness(fixture)
      val blocked = engine.read(prepareRead(_, native, now, measured)).unsafeRunSync()
      val failure = time("one extra receipt", 0)(intercept[TransferFailure](engine.read(blocked.page(_, now, Kind.Source, None, Bounds.Production)).unsafeRunSync()))
      assertEquals(failure, TransferFailure(Refusal.Limit, Some(Kind.Source), Some(rangeOf(key(heavy)))))
      storage.writing { view =>
        view.put(SourceRow.row(extra.owner, extra.sourceKey, extra.session)); view.put(tombstone(extra.session, extra.owner))
      }
      val (_, outside) = ClickHouseTransferSourcesFixture.witness(fixture)
      val tooMany = time("one extra permanent mapping", 0)(intercept[TransferFailure](engine.read(prepareRead(_, native, outside, measured)).unsafeRunSync()))
      assertEquals(tooMany.code, Refusal.Limit)
    }
  }

  test("the whole-kind execution guard includes retained versions") {
    ClickHouseFixture { fixture =>
      val wire = new Meter(fixture.db.wire())
      val engine = fixture.over(_ => wire)
      val storage = started(fixture, engine)
      val mapping = ChronicleKinds.Source
      fixture.db.command("SYSTEM STOP MERGES control")
      val seeds = Vector.tabulate(48) { n =>
        val owner = if (n < 16) "a" else "b"
        SourceRow.row(owner, Digest.hash(utf8(s"physical guard $n")).hex, new UUID(0L, n.toLong))
      }
      // All of these versions are still in control. The newest-state CTE emits only a single version per key.
      Vector.fill(3)(()).foreach { _ => storage.writing { view => seeds.foreach(view.put) } }
      val k = sourceKey(new UUID(0L, 0L))
      def read(guard: Physical): Vector[ponygirls.clickhouse.Row] = {
        wire.reset()
        engine.read(scanBounded(_, k, mapping, "", guard, measured.sources, measured.locatorBytes,
          None, exact = false, latest = false, selected = Vector.empty)).unsafeRunSync()
      }
      val rows = read(physicalGuard(""))
      assertEquals(rows, seeds.sortBy(_.key))
      val physical = wire.tables
      assert(physical.rows > rows.size.toLong && physical.bytes > rows.iterator.map(projectionBytes).sum)
      assertEquals(physical.statements, 1L)
      val observed = Physical(physical.rows, physical.bytes)
      println(s"single whole-kind read: $physical")
      assertEquals(read(observed), rows)
      // The summary is not the guard's counter. Test a clearly insufficient setting, not a one-unit delta.
      assertEquals(intercept[TransferFailure](read(observed.copy(rows = rows.size.toLong / 2L))),
        TransferFailure(Refusal.Limit, Some(Kind.Source), Some(rangeOf(k))))
      assert(wire.tables.answer < physical.answer)
    }
  }
}
