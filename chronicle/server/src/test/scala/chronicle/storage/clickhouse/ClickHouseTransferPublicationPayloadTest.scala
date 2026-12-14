package chronicle.storage.clickhouse

import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.ProblemPassages.Passage
import chronicle.PublicationFixtures.*
import chronicle.api.PassageInfo
import java.nio.charset.StandardCharsets.UTF_8

final class ClickHouseTransferPublicationPayloadTest extends munit.FunSuite with ClickHouseContentFixtures {
  override val munitTimeout = ClickHouseAdapter.LegBound

  test("native closed rows retain their closing notification's opening, even across a resumed part") { ClickHouseFixture { fixture =>
    val gate = new UnitGate
    val db = fixture.storage(fixture.engine(), config, fixture.limits, gate)
    db.start(declared(), _ => ())
    final class Interrupted extends RuntimeException
    var parts = 0
    gate.before = name => if (name == Units.PublishPassages) {
      parts += 1
      if (parts == 2) throw new Interrupted
    }
    val receipt = db.ingest("a", request(long(PassageStorage.rowsPerBatch + 36, PassageStorage.rowsPerBatch + 24)))
    val openings = scala.collection.mutable.Map.empty[Int, Passage]
    val closings = scala.collection.mutable.Map.empty[Int, Passage]
    var resumedFrom = 0
    val archive = new ForwardingArchive(db) {
      override def publishProblems(claim: Claim, rows: ProblemRows): Boolean = {
        val watched = new ProblemRows {
          def parent: Option[PublicationParent] = rows.parent
          def passages(from: Int)(write: (Int, ProblemRows.Passages) => Unit): ProblemRows.Replayed = {
            resumedFrom = from
            rows.passages(from) { (step, batch) =>
              batch.opened.foreach(p => openings.getOrElseUpdate(p.ordinal, p))
              val closed = batch.closed.map(p => if (p.ordinal == 0) p.copy(initialSummary = p.summary) else p)
              closed.foreach(p => closings.getOrElseUpdate(p.ordinal, p))
              write(step, batch.copy(closed = closed))
            }
          }
          def pieces(from: Int, stored: ProblemRows.Stored)(write: (Int, Vector[ProblemRows.Piece]) => Unit): Unit = rows.pieces(from, stored)(write)
        }
        intercept[Interrupted](db.publishProblems(claim, watched))
        val resumed = started(fixture, fixture.engine())
        resumed.publishProblems(claim, watched)
      }
    }
    assert(ModelFixtures.worker(archive, new Scripted, new Vectors, config, new WorkerLog().logger).once.unsafeRunSync())
    assert(resumedFrom > 0)
    val reopened = started(fixture, fixture.engine())
    val pin = reopened.session("a", receipt.sessionId).view
    val served = store(reopened).reader.passages("a", receipt.sessionId, 0, 20, Some(pin))
    assertEquals(served.total, closings.size.toLong)
    def checked(p: Passage): Vector[Byte] = {
      assertEquals(served.passages.count(_.id == p.id), 1)
      val info = served.passages.find(_.id == p.id).get
      assertEquals(info, PassageStorage.info(p))
      val actual = reopened.reading { view =>
        val held = GenRow.value(view.get(ChronicleKinds.Gen.name, GenRow.key(receipt.sessionId, pin.generationId.get)).get)
        val parents = Generations.Held.version("a", held, GenerationRows.Kind.Passage)
        view.select(parents.query("r.value AS value", (0, 0L), Points.Open, 2L, "r.ordinal ASC", " AND r.passage_id = {passage:String}",
          List("passage" -> ponygirls.clickhouse.Parameter.Text(p.id.toString))))(_.text("value"))
      }
      assertEquals(actual.size, 1)
      val (inverse, original) = Generations.closedValue(actual.head)
      assertEquals(Wire.encode(PassageInfo.codecJson, inverse), Wire.encode(PassageInfo.codecJson, info))
      assertEquals(inverse.spanCount, p.spanCount)
      original.get.getBytes(UTF_8).toVector
    }
    // Native cross-part limit: reopening the run does not recover the earlier accepted A separately.
    val late = closings(0)
    assertNotEquals(openings(0).initialSummary, late.initialSummary)
    assertEquals(checked(late), late.initialSummary.getBytes(UTF_8).toVector)
    // The second passage opens and closes in the final part and passes the same opening to its close.
    assertEquals(checked(closings(1)), openings(1).initialSummary.getBytes(UTF_8).toVector)
  }}

  private object Dispatch extends ClickHouseTransferFixtureData {
    import cats.effect.IO
    import chronicle.storage.transfer.*
    import chronicle.storage.transfer.Manifest.{Kind as Logical, *}
    import ponygirls.clickhouse.Engines

    def limit(f: ClickHouseFixture): Unit = {
      val native = target(f)
      val cfg = Engines.config(f.db, Engines.Units)
      val narrow = Bounds(1, batches.bytes)
      val rows = Vector.tabulate(ClickHouseTransferPublicationPayloadProof.CensusRows + 1) { n =>
        Record.Context(archive, n.toLong, SpanBytes("context only", n, 0, 1))
      }
      val source = new FrozenMemory(native.id, rows :+ Record.Epochs(0L, 0L), narrow)
      run(ClickHouseTransferSliceOpen.resource(cfg, deployment, Placement.Store, digest, digest, digest, narrow).use { importer => IO.blocking {
        val empty = run(importer.standing())
        val expected = seal(source.witness.header, Logical.values.toVector.map { k =>
          val acc = new KindAccumulator(k)
          (if (k == Logical.Context) rows else if (k == Logical.Epochs) Vector(Record.Epochs(0L, 0L)) else Vector.empty).foreach(acc.add)
          acc.finish()
        })
        val result = refused(Refusal.Limit, Some(Logical.Context))(run(importer.preflight(Reservation(source.frozen, expected.root), expected, source)))
        assertEquals(result.range, Some(rangeOf(key(rows.last))))
        assertEquals(run(importer.standing()), empty)
      }})
    }
  }

  test("default dispatch refuses the whole oversized Context inventory even for one-record pages") { ClickHouseFixture(Dispatch.limit) }


  test("equal Context cardinalities cannot substitute an earlier origin for a parent's carried range") {
    import chronicle.storage.transfer.{Refusal, TransferFailure}
    import chronicle.storage.transfer.Manifest.{Kind as Logical, *}
    import ClickHouseTransferPublicationPayloadProof.{Directory, Pin}
    import java.util.UUID
    val source = UUID.randomUUID()
    val a = UUID.randomUUID(); val b = UUID.randomUUID(); val c = UUID.randomUUID()
    val pins = Vector(Pin(source, a, 1, a, Some(0), None, 0, false), Pin(source, b, 2, a, Some(1), Some(a), 0, false),
      Pin(source, c, 3, a, Some(2), Some(b), 0, false))
    val start = Position(0, 0)
    val end = Position(Points.Open._1, Points.Open._2)
    val first = Position(0, 1); val second = Position(0, 2)
    def ranges(lane: SegmentKind): Vector[Record.Interval] = Vector(
      Record.Interval(a, lane, Some(0), Some(a), start, a, Some(1), end),
      Record.Interval(a, lane, Some(1), Some(a), start, a, None, first),
      Record.Interval(a, lane, Some(1), Some(b), first, b, Some(2), end),
      Record.Interval(a, lane, Some(2), Some(b), first, b, None, second),
      Record.Interval(a, lane, Some(2), Some(c), second, c, None, end))
    val intervals = Vector(SegmentKind.Passage, SegmentKind.Span, SegmentKind.Context).flatMap(ranges)
    val payload = Vector((a, 0, "first"), (a, 1, "old"), (b, 1, "revised"), (c, 2, "appended"))
      .map((origin, n, id) => Record.Context(origin, n.toLong, SpanBytes(id, n, 0, 1)))
    new Directory(pins, intervals, payload).prove(Some(Map.empty))
    val corrupted = intervals.map { i =>
      if (i.segment == SegmentKind.Context && i.origin == b && i.since.contains(2)) new Record.Interval(i.lineage, i.segment, i.since, Some(a), i.lo, a, i.until, i.hi) else i
    }
    val refused = intercept[TransferFailure](new Directory(pins, corrupted, payload).prove(Some(Map.empty)))
    assertEquals((refused.code, refused.kind), (Refusal.InvalidInterval, Some(Logical.Interval)))
  }


  test("equal and dense span counts do not authenticate a span attached to the wrong passage") {
    import chronicle.api.PassagePoint
    import chronicle.storage.transfer.{Refusal, TransferFailure}
    import chronicle.storage.transfer.Manifest.{Kind as Logical, *}
    import ClickHouseTransferPublicationPayloadProof.{Directory, Pin}
    import java.util.UUID
    val session = UUID.randomUUID()
    val origin = UUID.randomUUID()
    val g = Pin(session, origin, 1, origin, None, None, 2, false)
    val ends = Vector("left", "right").zipWithIndex.map { (id, index) =>
      val p = PassageInfo(UUID.randomUUID(), index, id, Nil, PassagePoint(id, index, 0), PassagePoint(id, index, 1), 1, 1, 1)
      val row = Record.Passage(origin, index, p.id, Value.Opaque(utf8(id)), Value.SemanticJson(chronicle.Wire.encode(PassageInfo.codecJson, p)), 1L)
      (row, p, new Record.Span(origin, p.id, 0L, SpanBytes(id, index, 0, 1)))
    }
    val descriptions = ends.map((r, p, _) => key(r) -> p).toMap
    val passages = ends.map(_._1)
    val spans = ends.map(_._3)
    new Directory(Vector(g), Vector.empty, passages ++ spans).prove(Some(descriptions))
    val altered = spans.zip(spans.reverse).map((s, other) => s.copy(bytes = other.bytes))
    val refused = intercept[TransferFailure](new Directory(Vector(g), Vector.empty, passages ++ altered).prove(Some(descriptions)))
    assertEquals((refused.code, refused.kind, refused.range), (Refusal.MissingLink, Some(Logical.Passage), Some(rangeOf(key(passages.head)))))
  }

}
