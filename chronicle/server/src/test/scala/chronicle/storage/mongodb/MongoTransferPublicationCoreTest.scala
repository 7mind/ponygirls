package chronicle.storage.mongodb

import chronicle.{Claim, GenerationRows, PassageStorage, ProblemPassages, ProblemRows, StagedPhase, StorageFailure, StorageFailureClass, Wire}
import chronicle.api.{ContentView, JobState}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.{Run as _, *}
import java.util.UUID
import scala.concurrent.duration.*

final class MongoTransferPublicationCoreTest extends munit.FunSuite with MongoPublicationFixtures {
  override val munitTimeout: Duration = 5.minutes
  private val one = Bounds(1, Bounds.Production.bytes)
  private def timed[A](name: String)(run: => A): A = {
    val start = System.nanoTime()
    val load = java.nio.file.Files.readString(java.nio.file.Path.of("/proc/loadavg")).takeWhile(_ != ' ')
    try run finally println(s"chronicle-mongodb core: $name ${(System.nanoTime() - start) / 1000000} ms load=$load")
  }
  private def witness(storage: MongoStorage): ExportWitness.Target = {
    val header = chronicle.storage.transfer.Fixtures.header(Placement.Store)
    val target = TargetId(UUID.randomUUID(), "owned", Backend.MongoDB)
    val reservation = Reservation(Frozen(FreezeRequest(FreezeId(header.freeze), target, Placement.Store), header), Digest.hash(Vector.empty))
    ExportWitness.Target(reservation, NativeHead(target, storage.reading(_.head), utf8("test-native-head")))
  }
  private def ordered(storage: MongoStorage, at: ExportWitness.Target, steps: Int = 100): MongoTransferPublicationCore = {
    val order = new MongoTransferPublicationCoreOrder(at)
    var done = false
    var left = steps
    while (!done && left > 0) {
      done = storage.reading(order.step(_, at, Bounds.Production))
      left -= 1
    }
    assert(done, "the native census and group comparison reached EOF")
    println(s"chronicle-mongodb core: charged order ${order.bytes} bytes")
    new MongoTransferPublicationCore(Some(order.result()), retiredWithoutJob = true)
  }
  private def readback(storage: MongoStorage, reader: MongoTransferPublicationCore, at: ExportWitness.Target, kind: Kind, expected: Vector[Record]): Unit = {
    val sorted = expected.sortBy(key)(using keyOrder)
    assert(sorted.nonEmpty)
    var after = Option.empty[Cursor]
    for (row <- sorted) {
      val next = storage.reading(reader.page(_, at, kind, after, one))
      assertEquals(next.records.map(encode), Vector(encode(row)))
      after = Some(Cursor(kind, at.snapshot, CursorPosition.Keyset(key(row))))
      assertEquals(next.next, after.filter(_ => row != sorted.last))
    }
    assertEquals(storage.reading(reader.page(_, at, kind, after, one)), Page(Vector.empty, None))
  }
  private def span(ordinal: Long, text: String): ProblemPassages.SourceSpan = ProblemPassages.SourceSpan(s"k$ordinal-dense", ordinal.toInt, 0, text.length)
  private def context(g: UUID, n: Long, span: ProblemPassages.SourceSpan): Record.Context =
    Record.Context(g, n, SpanBytes(span.messageId, span.messagePosition, span.start, span.end))
  private def passage(g: UUID, p: ProblemPassages.Passage): Record.Passage = Record.Passage(g, p.ordinal, p.id, Value.Opaque(utf8(p.initialSummary)),
    Value.SemanticJson(Wire.encode(chronicle.api.PassageInfo.codecJson, PassageStorage.info(p))), p.spanCount)
  private def contextRows(delegate: ProblemRows, rows: Vector[(Int, Long, ProblemPassages.SourceSpan)], beforeLast: Long): ProblemRows = new ProblemRows {
    val parent = delegate.parent
    def passages(from: Int)(write: (Int, ProblemRows.Passages) => Unit): ProblemRows.Replayed = {
      val replayed = delegate.passages(from) { (step, supplied) =>
        write(step, supplied.copy(context = rows.collect { case (`step`, ordinal, span) => ordinal -> span }))
      }
      replayed.copy(cut = replayed.cut.map(_.copy(context = beforeLast)))
    }
    def pieces(from: Int, stored: ProblemRows.Stored)(write: (Int, Vector[ProblemRows.Piece]) => Unit): Unit = delegate.pieces(from, stored)(write)
  }

  test("a Context-only child carries the parent's physical row but changes the lifetime of the parent's exact interval") { timed("carried context") { MongoFixture { fixture =>
    val storage = started(fixture)
    val made = source(storage)
    val first = claimed(storage)
    val shape = Outline.root(made.session, pieces = 0, perPassage = 1, perWindow = 1, "context").copy(windows = 2)
    val a = span(0L, "dense finding 0")
    val b = span(1L, "dense finding 1")
    assert(storage.publishProblems(first, contextRows(rootRows(first, shape), Vector((0, 0L, a), (1, 1L, b)), 1L)))
    val parent = viewOf(storage, made.session).generationId.get
    appended(storage, made, 5)
    val claim = claimed(storage)
    val c = span(2L, "dense finding 2")
    assert(storage.publishProblems(claim, contextRows(versionRows(storage, claim, shape, shape), Vector((1, 1L, b), (1, 2L, c)), 1L)))
    val child = viewOf(storage, made.session).generationId.get
    val at = witness(storage)
    val reader = ordered(storage, at)
    val rootCut = shape.cut(first.runId, horizon).copy(context = 1L)
    val childCut = shape.cut(claim.runId, horizon).copy(context = 1L)
    def recorded(generation: UUID, c: Claim, version: Int, predecessor: Option[UUID], cut: ProblemRows.Cut, format: String): Record.Generation =
      Record.Generation(GenerationId(made.session, generation), c.revision, c.profile, Some(format), 0L, false, Some(c.runId),
        Some(Lineage(parent, version, predecessor, Some(cut.window), Some(Value.SemanticJson(ProblemRows.Cut.json(cut))), 0L)))
    readback(storage, reader, at, Kind.Generation, Vector(recorded(parent, first, 0, None, rootCut, chronicle.api.PassageFormat.ContextAwareProblems.toString),
      recorded(child, claim, 1, Some(parent), childCut, GenerationRows.lineageFormat)))
    assertEquals(storage.reading(reader.page(_, at, Kind.StagedGeneration, None, one)), Page(Vector.empty, None))
    val docBytes = fixture.db.rows(GenerationDocs.collection.name).map(ContentRows.size).sorted
    val contextBytes = fixture.db.rows(SpanDocs.collection.name).map(ContentRows.size).sorted
    println(s"chronicle-mongodb core: generation and context BSON $docBytes $contextBytes")
    readback(beside(fixture), reader, at, Kind.Context, Vector(context(parent, 0, a), context(parent, 1, b), context(child, 1, b), context(child, 2, c)))
    val end = Position(GenerationRows.openMajor, GenerationRows.openEnd)
    val start = Position(0, 0L)
    val split = Position(0, 1L)
    val contextIntervals = Vector(Record.Interval(parent, SegmentKind.Context, Some(0), Some(parent), start, parent, Some(1), end),
      Record.Interval(parent, SegmentKind.Context, Some(1), Some(parent), start, parent, None, split),
      Record.Interval(parent, SegmentKind.Context, Some(1), Some(child), split, child, None, end))
    val versioned = (SegmentKind.values.toVector.filterNot(_ == SegmentKind.Context).flatMap { lane =>
      Vector(Record.Interval(parent, lane, Some(0), Some(parent), start, parent, Some(1), end),
        Record.Interval(parent, lane, Some(1), Some(child), start, child, None, end))
    } ++ contextIntervals)
    readback(storage, reader, at, Kind.Interval, versioned)
    var result = storage.reading(reader.checkProducts(_, at, None, one))
    var remaining = 20
    while (result.nonEmpty && remaining > 0) { result = storage.reading(reader.checkProducts(_, at, result, one)); remaining -= 1 }
    assertEquals(result, None)
    assertEquals(storage.passages("a", made.session, 0, 10, None).passages, Nil)
    val plan = storage.reindex.preview("a")
    storage.reindex("a", UUID.randomUUID(), plan.targetProfile, plan.selectionHash, true)
    val rebuilding = claimed(storage)
    assertEquals(storage.publicationParent(rebuilding), None)
    assert(storage.publishProblems(rebuilding, contextRows(rootRows(rebuilding, shape), Vector((0, 0L, a)), 1L)))
    assertEquals(code(storage.passages("a", made.session, 0, 10, Some(ContentView(1, Some(parent))))), "indexed-view-retired")
    storage.retire(rebuilding)
    val latest = viewOf(storage, made.session).generationId.get
    assertEquals(fixture.db.rows(SpanDocs.collection.name).map(doc => SpanDocs.position(doc).origin), Vector(latest))
    assert(storage.mutations.mutate("a")(_.purge(made.session)))
    import cats.effect.unsafe.implicits.global
    storage.maintenance.deletePurged.unsafeRunSync()
    val gone = witness(storage)
    assertEquals(storage.reading(new MongoTransferPublicationCore(None, retiredWithoutJob = true).page(_, gone, Kind.Passage, None, one)), Page(Vector.empty, None))
    assertEquals(storage.reading(SpanDocs.collection.in(_).count(new org.bson.BsonDocument(), None)), 0L)
    assertEquals(storage.reading(new MongoTransferPublicationCore(None, retiredWithoutJob = true).page(_, gone, Kind.Generation, None, one)), Page(Vector.empty, None))
  } }}

  test("a flat default view stays on its own revision until replaced; span seek orders passage UUIDs, not their ordinals") { timed("flat pin, wire seek") { MongoFixture { fixture =>
    val storage = started(fixture)
    val made = source(storage)
    val claim = claimed(storage)
    val origin = UUID.randomUUID()
    val high = UUID.fromString("f0000000-0000-0000-0000-000000000001")
    val low = UUID.fromString("10000000-0000-0000-0000-000000000002")
    val shape = Outline.root(made.session, pieces = 2, perPassage = 1, perWindow = 1, "flat")
    val rows = Vector(shape.passage(0).copy(id = high), shape.passage(1).copy(id = low))
    val spans = rows.flatMap(p => (0 until Outline.Spans).map(n => shape.span(p.ordinal, n).copy(passageId = p.id) -> p.ordinal))
    val flat = StoredGeneration(origin, made.session, claim.profile, GenerationRows.formats.head, None, Some(claim.runId), Some(claim.jobId), claim.revision,
      rows.size, 2, None, None, retired = false, Some(Runs.root(origin)))
    storage.writing { unit =>
      GenerationDocs.insert(unit, flat, None)
      PassageDocs.collection.in(unit).insertAll(rows.map(PassageDocs.document(origin, _)))
      SpanDocs.collection.in(unit).insertAll(spans.map((span, ordinal) => SpanDocs.document(origin, ordinal, span)))
      PieceWrite.insert(unit, (0 until 2).map(n => PieceWrite.of(claim.owner, claim.sessionId, origin, shape.piece(claim.runId, n, dimensions))))
      Published.put(unit, Published.of(claim, flat, 0, flat.holds, shape.tagCounts.keys))
      Sources.publish(unit, made.session, Some(PublishedGeneration.Flat(origin, claim.revision)))
      val job = JobDocs.get(unit, claim.jobId).get
      JobDocs.put(unit, job.copy(state = JobState.Complete, until = None))
    }
    val pin = ContentView(claim.revision, Some(origin))
    val expectedPassages = rows.map(PassageStorage.info).toList
    assertEquals(storage.passages("a", made.session, 0, 10, None).passages, expectedPassages)
    appended(storage, made, 5)
    val newer = claimed(storage)
    assertEquals(storage.publicationParent(newer), None)
    assertEquals(storage.passages("a", made.session, 0, 10, None).view, pin)
    val before = witness(storage)
    val reader = ordered(storage, before)
    readback(storage, reader, before, Kind.Passage, rows.map(passage(origin, _)))
    val expectedSpans = spans.map { (sp, _) =>
      Record.Span(origin, sp.passageId, sp.ordinal, SpanBytes(sp.span.messageId, sp.span.messagePosition, sp.span.start, sp.span.end))
    }
    readback(storage, reader, before, Kind.Span, expectedSpans)
    val first = storage.reading(reader.page(_, before, Kind.Span, None, one))
    assertEquals(key(first.records.head).parts(1), Part.Id(low))
    assertEquals(intercept[TransferFailure](storage.reading(reader.page(_, before, Kind.Context, first.next, one))).code, Refusal.InvalidCursor)
    readback(storage, reader, before, Kind.Generation, Vector(Record.Generation(GenerationId(made.session, origin), claim.revision, claim.profile,
      Some(GenerationRows.formats.head), rows.size.toLong, false, Some(claim.runId), None)))
    assert(storage.publishProblems(newer, rootRows(newer, shape)))
    val moved = storage.passages("a", made.session, 0, 10, None).view
    assertEquals(moved.revision, newer.revision)
    assertNotEquals(moved.generationId, Some(origin))
    storage.retire(newer)
    assertEquals(storage.passages("a", made.session, 0, 10, Some(pin)).passages, expectedPassages)
    assert(!fixture.db.rows(SearchDocs.words.name).exists(_.getString("_id").getValue.startsWith(s"$origin/")))
    assertEquals(intercept[TransferFailure](storage.reading(reader.page(_, before, Kind.Span, first.next, one))).code, Refusal.TargetChanged)
    val eof = Cursor(Kind.Span, before.snapshot, CursorPosition.Keyset(expectedSpans.map(key).max(using keyOrder)))
    assertEquals(intercept[TransferFailure](storage.reading(reader.page(_, before, Kind.Span, Some(eof), one))).code, Refusal.TargetChanged)
    val after = witness(storage)
    val newerOrder = ordered(storage, after)
    val id = moved.generationId.get
    val root = SegmentKind.values.toVector.map(lane => Record.Interval(id, lane, Some(0), Some(id), Position(0, 0L), id, None,
      Position(GenerationRows.openMajor, GenerationRows.openEnd)))
    readback(storage, newerOrder, after, Kind.Interval, root)
  } }}

  test("an opening recorded before a stop stays staged; closing carries its original bytes into the published row") { timed("open to closed") { MongoFixture { fixture =>
    val storage = started(fixture)
    val made = source(storage)
    val claim = claimed(storage)
    val shape = Outline.root(made.session, pieces = 3, perPassage = 3, perWindow = 1, "stage")
    val base = shape.passage(0)
    val initial = "goal\nwith decomposed e\u0301"
    val opened = base.copy(initialSummary = initial, summary = "not the final summary")
    val closed = base.copy(initialSummary = initial)
    val suppliedClosure = closed.copy(initialSummary = "not the opening evidence")
    val id = UUID.randomUUID()
    val staging = StoredStaging(claim.jobId, claim.runId, id, claim.sessionId, id, None, horizon, StagedPhase.Passages, 0, None, false,
      Last.none, Vector.empty, Vector.empty, false, false, false, 0L)
    val first = storage.writing { unit =>
      StagedDocs.insert(unit, staging)
      Publication.passages(unit, claim, staging, Publication.PassagePart(0, Vector.empty, Vector.empty, Vector(opened.id -> 0), None,
        opened = Vector(opened)), storage.limits.unit)
    }
    val reopened = beside(fixture)
    val at = witness(storage)
    assertEquals(intercept[TransferFailure](reopened.reading(new MongoTransferPublicationCore(None, retiredWithoutJob = true).page(_, at, Kind.StagedGeneration, None, one))).code, Refusal.UnrepresentableStaging)
    assertEquals(code(reopened.passages("a", made.session, 0, 10, Some(ContentView(claim.revision, Some(id))))), "not-found")
    assertEquals(reopened.reading(unit => StagedDocs.get(unit, claim.jobId, claim.runId)).flatMap(_.openings.headOption).map(_.payload),
      Some(Wire.encode(chronicle.api.PassageInfo.codecJson, PassageStorage.info(opened)).noSpaces))
    val input = rootRows(claim, shape)
    val finish = new ProblemRows {
      val parent = None
      def passages(from: Int)(write: (Int, ProblemRows.Passages) => Unit): ProblemRows.Replayed = {
        val result = input.passages(from) { (step, rows) =>
          write(step, rows.copy(opened = Vector.empty, closed = rows.closed.map(_ => suppliedClosure)))
        }
        result.copy(cut = result.cut.map { cut =>
          import io.circe.Json
          val prepared = ProblemPassages.stateJson(cut.state).deepMerge(Json.obj("open" -> Json.obj("passage" -> Json.obj("initialSummary" -> Json.fromString(initial)))))
          cut.copy(state = ProblemPassages.restore(prepared, made.session, claim.runId))
        })
      }
      def pieces(from: Int, stored: ProblemRows.Stored)(write: (Int, Vector[ProblemRows.Piece]) => Unit): Unit = input.pieces(from, stored)(write)
    }
    assert(reopened.publishProblems(claim, finish))
    val published = witness(reopened)
    assertEquals(viewOf(reopened, made.session).generationId, Some(id))
    assertEquals(reopened.reading(StagedDocs.get(_, first.job, first.run)), None)
    readback(reopened, new MongoTransferPublicationCore(None, retiredWithoutJob = true), published, Kind.Passage, Vector(passage(id, closed)))
    appended(reopened, made, 5)
    val next = claimed(reopened)
    val cut = reopened.publicationParent(next).get.cut
    assertEquals(cut.state.open.map(_.passage.initialSummary), Some(initial))
    val grown = shape.continued(4, "after the cut", relabel = true)
    val p0 = grown.passage(0).copy(initialSummary = initial)
    val p1 = grown.passage(1)
    val versionInput = versionRows(reopened, next, grown, shape)
    val continuation = new ProblemRows {
      val parent = versionInput.parent
      def passages(from: Int)(write: (Int, ProblemRows.Passages) => Unit): ProblemRows.Replayed = versionInput.passages(from) { (step, rows) =>
        write(step, rows.copy(opened = rows.opened.map(p => if (p.ordinal == 0) p.copy(initialSummary = cut.state.open.get.passage.initialSummary) else p),
          closed = rows.closed.map(p => if (p.ordinal == 0) p.copy(initialSummary = cut.state.open.get.passage.initialSummary) else p)))
      }
      def pieces(from: Int, stored: ProblemRows.Stored)(write: (Int, Vector[ProblemRows.Piece]) => Unit): Unit = versionInput.pieces(from, stored)(write)
    }
    assert(reopened.publishProblems(next, continuation))
    val child = viewOf(reopened, made.session).generationId.get
    val finalWitness = witness(reopened)
    val expected = Vector(passage(id, closed), passage(child, p0), passage(child, p1)).sortBy(key)(using keyOrder).map(encode)
    readback(reopened, new MongoTransferPublicationCore(None, retiredWithoutJob = true), finalWitness, Kind.Passage, Vector(passage(id, closed), passage(child, p0), passage(child, p1)))
    val changed = p0.copy(initialSummary = "a different valid opening")
    reopened.writing(PassageDocs.collection.in(_).put(PassageDocs.document(child, changed)))
    val fresh = witness(reopened)
    val actual = reopened.reading(new MongoTransferPublicationCore(None, retiredWithoutJob = true).page(_, fresh, Kind.Passage, None, Bounds.Production)).records.map(encode)
    assertNotEquals(actual, expected)
    assert(actual.contains(encode(passage(child, changed))) && !actual.contains(encode(passage(child, p0))))
  } }}

  for (referenced <- Vector(false, true))
  test(s"same-space work reaches replacement of a flat pin and prefers its historical work (referenced=$referenced)") { timed(s"flat work referenced=$referenced") { MongoFixture { fixture =>
    import chronicle.{IndexCheckpoints, WindowWork}
    import io.circe.Json
    val storage = started(fixture)
    val source0 = source(storage)
    val input = Json.obj("source" -> Json.fromString("same input"))
    def keyFor(c: Claim) = IndexCheckpoints.annotation(c, 0, input)
    def end(unit: ponygirls.mongodb.WriteUnit, c: Claim): Unit = {
      val job = JobDocs.get(unit, c.jobId).get
      JobDocs.put(unit, job.copy(state = JobState.Complete, until = None))
    }
    val older = claimed(storage)
    val preferred = Json.obj("accepted" -> Json.fromString("the flat pin's donor"))
    storage.checkpoint(older, keyFor(older), preferred)
    val (flatJob, flatSource) = if (referenced) {
      storage.writing(end(_, older))
      val flatSource = appended(storage, source0, 4)
      val flatJob = claimed(storage)
      val key = keyFor(flatJob)
      storage.writing(Work.inserting(StoredReference(Coordinates.of(flatJob, key), key.inputHash, IndexCheckpoints.hash(preferred),
        flatJob.sessionId, flatJob.profile, flatJob.revision, Coordinates.of(older, keyFor(older)))).write)
      (flatJob, flatSource)
    } else (older, source0)
    val id = UUID.randomUUID()
    storage.writing { unit =>
      val gen = StoredGeneration(id, flatJob.sessionId, flatJob.profile, chronicle.api.PassageFormat.ContextAwareProblems.toString,
        None, Some(flatJob.runId), None, flatJob.revision, 0, 0, None, None, retired = false, Some(Runs.root(id)))
      GenerationDocs.insert(unit, gen, None)
      Sources.publish(unit, flatJob.sessionId, Some(PublishedGeneration.Flat(id, flatJob.revision)))
      Published.put(unit, Published.of(flatJob, gen, 0, gen.holds, Nil))
      end(unit, flatJob)
      JobDocs.put(unit, JobDocs.get(unit, flatJob.jobId).get.copy(run = UUID.randomUUID()))
    }
    val later = appended(storage, flatSource, 5)
    val competitor = claimed(storage)
    storage.checkpoint(competitor, keyFor(competitor), Json.obj("accepted" -> Json.fromString("newer, but not accepted by the flat pin")))
    storage.writing(end(_, competitor))
    val latest = appended(storage, later, 6)
    val worker = claimed(storage)
    val key = keyFor(worker)
    assertEquals(storage.checkpoint(worker, key), None)
    assertEquals(storage.windowWork(worker, key), Some(WindowWork.Reused(preferred)))
    assertEquals(storage.reading(Work.get(_, Coordinates.of(worker, key))).collect { case found: StoredReference => found.named },
      Some(Coordinates.of(older, keyFor(older))))
    val shape = Outline.root(latest.session, pieces = 0, perPassage = 1, perWindow = 1, "replacement")
    assert(storage.publishProblems(worker, rootRows(worker, shape)))
    assertEquals(storage.passages("a", latest.session, 0, 1, None).view.revision, latest.revision)
  } }}

  private def checkToEnd(storage: MongoStorage, at: ExportWitness.Target, reader: MongoTransferPublicationCore): Unit = {
    var next = storage.reading(reader.checkProducts(_, at, None, one))
    var steps = 0
    while (next.nonEmpty && steps < 100) {
      next = storage.reading(reader.checkProducts(_, at, next, one)); steps += 1
    }
    assertEquals(next, None)
  }

  test("reverse density refuses an extra passage and an extra span in a live root") { timed("reverse root density") { MongoFixture { fixture =>
    val storage = started(fixture)
    val made = source(storage)
    val claim = claimed(storage)
    val shape = Outline.root(made.session, pieces = 1, perPassage = 1, perWindow = 1, "root")
    assert(storage.publishProblems(claim, rootRows(claim, shape)))
    val root = viewOf(storage, made.session).generationId.get
    val p = shape.passage(0)
    def refusal(kind: Kind): Unit = {
      val at = witness(storage)
      val reader = ordered(storage, at)
      val fault = intercept[TransferFailure](checkToEnd(storage, at, reader))
      assertEquals((fault.code, fault.kind, fault.range), (Refusal.InvalidDensity, Some(kind), Some(rangeOf(Key(kind, Vector(Part.Id(root)))))))
    }
    storage.writing(unit => PassageDocs.collection.in(unit).insert(PassageDocs.document(root, p.copy(id = UUID.randomUUID(), ordinal = 1))))
    refusal(Kind.Passage)
    storage.writing { unit =>
      PassageDocs.collection.in(unit).delete(PassageDocs.key(root, 1))
      SpanDocs.collection.in(unit).insert(SpanDocs.document(root, 0, shape.span(0, 0).copy(ordinal = p.spanCount)))
    }
    refusal(Kind.Span)
  } }}

  test("reverse span density is checked on a child even when its extra span belongs to a dense parent") { timed("reverse carried density") { MongoFixture { fixture =>
    val storage = started(fixture)
    val made = source(storage)
    val claim = claimed(storage)
    val shape = Outline.root(made.session, pieces = 3, perPassage = 3, perWindow = 1, "parent")
    assert(storage.publishProblems(claim, rootRows(claim, shape)))
    val parent = viewOf(storage, made.session).generationId.get
    appended(storage, made, 5)
    val childClaim = claimed(storage)
    val grown = shape.continued(4, "child", relabel = true)
    assert(storage.publishProblems(childClaim, versionRows(storage, childClaim, grown, shape)))
    val child = viewOf(storage, made.session).generationId.get
    val before = witness(storage)
    checkToEnd(storage, before, ordered(storage, before))
    storage.writing { unit =>
      PassageDocs.collection.in(unit).put(PassageDocs.document(child, grown.passage(0).copy(spanCount = 1L)))
      SpanDocs.collection.in(unit).delete(SpanDocs.key(child, 0, 2L))
    }
    val at = witness(storage)
    val reader = ordered(storage, at)
    val refusal = intercept[TransferFailure](checkToEnd(storage, at, reader))
    assertEquals((refusal.code, refusal.kind, refusal.range), (Refusal.InvalidDensity, Some(Kind.Span), Some(rangeOf(Key(Kind.Span, Vector(Part.Id(child)))))))
    assertEquals(storage.passageSpans("a", made.session, shape.passage(0).id, 0, 10, Some(ContentView(1, Some(parent)))).spans.size, 3)
  } }}

  test("an empty lane with a missing first point is refused by the builder and by an independent native sweep") { timed("gapped lane") { MongoFixture { fixture =>
    val storage = started(fixture)
    val made = source(storage)
    val claim = claimed(storage)
    val root = UUID.randomUUID()
    val gen = StoredGeneration(root, made.session, claim.profile, chronicle.api.PassageFormat.ContextAwareProblems.toString, root,
      claim.runId, claim.jobId, 1, 0, 0, Some(0), None, retired = false, None)
    val initial = PublicationMembership.root(root)
    val lane = GenerationRows.Kind.Passage
    val active = initial.of(lane).head
    val gapped = initial.copy(open = initial.open.updated(lane, Vector(active.copy(run = active.run.copy(lo = (0, 1L))))))
    val base = GenerationDocs.document(gen, None)
    def refused(run: => Any): Unit = {
      val found = intercept[TransferFailure](run)
      assertEquals((found.code, found.kind, found.range), (Refusal.InvalidInterval, Some(Kind.Interval), Some(rangeOf(Key(Kind.Interval, Vector(Part.Id(root)))))))
    }
    refused(GenerationDocs.withMembership(base, gapped))
    // Force an explicit valid group, then damage its native descriptor without involving the builder.
    val explicit = initial.copy(open = initial.open.updated(lane, Vector(active.copy(stagedBy = None))))
    val document = GenerationDocs.withMembership(base, explicit)
    document.getDocument("held").getArray(lane.sql).get(0).asDocument().put("lo", ponygirls.mongodb.Doc.long(1L))
    storage.writing(GenerationDocs.collection.in(_).insert(document))
    refused(ordered(storage, witness(storage)))
  } }}

  test("a carried Context interval ending at the next major still owns every Context ordinal") { timed("cross-major context") { MongoFixture { fixture =>
    val storage = started(fixture)
    val made = source(storage)
    val claim = claimed(storage)
    val parent = UUID.randomUUID(); val child = UUID.randomUUID()
    val base = StoredGeneration(parent, made.session, claim.profile, chronicle.api.PassageFormat.ContextAwareProblems.toString, parent,
      claim.runId, claim.jobId, 1, 0, 0, Some(0), None, retired = false, Some(Runs.root(parent)))
    val root = PublicationMembership.root(parent)
    val lane = GenerationRows.Kind.Context
    val split = (1, 0L)
    val before = root.of(lane).head
    val after = root.copy(open = root.open.updated(lane, Vector(
      before.copy(run = Run(parent, Points.First, split), since = 1), PublicationMembership.Active(Run(child, split, Points.Open), 1, Some(child)))),
      closed = Vector(PublicationMembership.Closed(lane, before)))
    val shape = Outline.root(made.session, pieces = 0, perPassage = 1, perWindow = 1, "context")
    val cut = ProblemRows.Cut.json(shape.cut(claim.runId, horizon).copy(context = 2L)).noSpaces
    val a = span(0L, "dense finding 0"); val b = span(1L, "dense finding 1")
    storage.writing { unit =>
      GenerationDocs.insert(unit, base, None)
      GenerationDocs.collection.in(unit).insert(GenerationDocs.withMembership(GenerationDocs.document(base.copy(id = child, version = Some(1), parent = Some(parent)), Some(cut)), after))
      SpanDocs.collection.in(unit).insertAll(Vector(SpanDocs.contextDocument(parent, 0, a), SpanDocs.contextDocument(parent, 1, b)))
    }
    val at = witness(storage)
    val reader = ordered(storage, at)
    checkToEnd(storage, at, reader)
    readback(storage, reader, at, Kind.Context, Vector(context(parent, 0, a), context(parent, 1, b)))
  } }}

  test("a flat pin does not serve a foreign origin and a substituted lineage pointer is not a parent") { timed("foreign membership") { MongoFixture { fixture =>
    val storage = started(fixture)
    val foreign = source(storage)
    val foreignClaim = claimed(storage)
    val shape = Outline.root(foreign.session, pieces = 3, perPassage = 3, perWindow = 1, "foreign")
    assert(storage.publishProblems(foreignClaim, rootRows(foreignClaim, shape)))
    val foreignPoint = publishedOf(storage, foreign.session).get
    val own = source(storage)
    val ownClaim = claimed(storage)
    appended(storage, own, 5)
    val id = UUID.randomUUID()
    storage.writing { unit =>
      GenerationDocs.insert(unit, StoredGeneration(id, own.session, ownClaim.profile, chronicle.api.PassageFormat.ContextAwareProblems.toString,
        None, Some(ownClaim.runId), None, 1, 1, 3, None, None, retired = false, Some(Runs.root(foreignPoint.generation))), None)
      Sources.publish(unit, own.session, Some(PublishedGeneration.Flat(id, 1)))
    }
    assertEquals(code(storage.passages("a", own.session, 0, 1, None)), "not-found")
    storage.writing { unit =>
      Sources.publish(unit, own.session, Some(foreignPoint))
      val old = JobDocs.get(unit, ownClaim.jobId).get
      JobDocs.put(unit, old.copy(state = JobState.Complete, until = None))
    }
    // Both extents exist on the new claim's own source; only binding the generation detects substitution.
    val newerClaim = claimed(storage)
    assertEquals(storage.publicationParent(newerClaim), None)

    def foreignSearch = Vector(SearchDocs.words, SearchDocs.vectors, TagCounts.counts.collection).map { collection =>
      fixture.db.rows(collection.name).filter(_.getString("_id").getValue.startsWith(s"${foreignPoint.lineage}/")).sortBy(_.getString("_id").getValue)
    }
    val before = foreignSearch
    assert(before.forall(_.nonEmpty))
    val scope = storage.reading(Published.get(_, foreign.session))
    val attempted = scala.util.Try(storage.publishProblems(newerClaim, rootRows(newerClaim, shape.copy(session = own.session))))
    val queued = storage.reading(Leftovers.of(_, own.session, None, 1))
    storage.retire(newerClaim)

    assertEquals(foreignSearch, before, "retirement must not remove the other source's words, vectors or lineage tag counts")
    assertEquals(storage.reading(Published.get(_, foreign.session)), scope)
    assertEquals(publishedOf(storage, foreign.session), Some(foreignPoint))
    assertEquals(attempted.failed.toOption.map(error => (StorageFailure.classOf(error), StorageFailure.state(error))),
      Some((Some(StorageFailureClass.Fault), Some("stored-row"))))
    assertEquals(publishedOf(storage, own.session), Some(foreignPoint))
    assertEquals(storage.reading(JobDocs.get(_, newerClaim.jobId)).map(_.state), Some(JobState.Running))
    assertEquals(queued, Vector.empty)
  } }}

  test("nullable generation facts and explicit decision boundaries survive; a substituted invalid cut cannot render") { timed("cut override and substitution") { MongoFixture { fixture =>
    val storage = started(fixture)
    val made = source(storage)
    val claim = claimed(storage)
    val flat = UUID.randomUUID()
    val root = UUID.randomUUID()
    val follower = UUID.randomUUID()
    val shape = Outline.root(made.session, pieces = 0, perPassage = 1, perWindow = 1, "cut")
    val value = ProblemRows.Cut.json(shape.cut(claim.runId, horizon))
    val gen = StoredGeneration(root, made.session, claim.profile, chronicle.api.PassageFormat.ContextAwareProblems.toString, root, claim.runId,
      claim.jobId, 1, 0, 0, Some(0), None, retired = true, Some(Runs.root(root)))
    val old = gen.copy(id = flat, format = null, lineageId = None, publishingRun = None, publishingJob = None, version = None, held = Some(Runs.root(flat)))
    val second = gen.copy(id = follower, version = Some(1), parent = Some(root))
    val a = GenerationDocs.withLastWindow(GenerationDocs.document(gen, Some(value.noSpaces)), made.session, claim.runId, None)
    val b = GenerationDocs.withLastWindow(GenerationDocs.withMembership(GenerationDocs.document(second, Some(value.noSpaces)), PublicationMembership.root(root)),
      made.session, claim.runId, Some(1))
    storage.writing { unit =>
      GenerationDocs.insert(unit, old, None)
      GenerationDocs.collection.in(unit).insertAll(Vector(a, b))
    }
    def record(id: UUID, v: Int, parent: Option[UUID], last: Option[Int]): Record.Generation = Record.Generation(GenerationId(made.session, id), 1,
      gen.profile, gen.formatLabel, 0L, true, gen.publishingRun, Some(Lineage(root, v, parent, last, Some(Value.SemanticJson(value)), 0L)))
    val archived = Record.Generation(GenerationId(made.session, flat), 1, gen.profile, None, 0L, true, None, None)
    val at = witness(storage)
    val reader = ordered(storage, at)
    readback(storage, reader, at, Kind.Generation, Vector(archived, record(root, 0, None, None), record(follower, 1, Some(root), Some(1))))
    checkToEnd(storage, at, reader)
    val bad = b.clone()
    bad.put(GenerationDocs.Cut, ponygirls.mongodb.Doc.text("{}"))
    storage.writing(GenerationDocs.collection.in(_).put(bad))
    val changed = witness(storage)
    val check = ordered(storage, changed)
    assertEquals(intercept[TransferFailure](storage.reading(check.page(_, changed, Kind.Generation, None, Bounds.Production))).code, Refusal.InvalidRecord)
    assertEquals(intercept[TransferFailure](storage.reading(check.block(_, changed, key(record(follower, 1, Some(root), Some(1))), ValueField.Cut, 0L))).code, Refusal.InvalidRecord)
    assertEquals(intercept[TransferFailure](checkToEnd(storage, changed, check)).code, Refusal.InvalidRecord)
  } }}

  test("a long single-passage cut gives its legitimate semantic blocks and admits the combined product precisely") { timed("blocked cut") { MongoFixture { fixture =>
    val storage = started(fixture)
    val made = source(storage)
    val claim = claimed(storage)
    val origin = UUID.randomUUID()
    // A legal prefix of repeating full windows: sixty-four one-byte messages per window,
    // all in one continuing passage. Each message contributes one piece and one span. The
    // window-head ordinal is thus the window number times maximumWindowFragments, and only
    // the bounded tail is kept. Construct the equivalent checkpoint without millions of rows.
    val windows = 145000
    val perWindow = ProblemPassages.maximumWindowFragments
    val pieces = windows.toLong * perWindow
    val end = pieces.toInt - 1
    import io.circe.Json
    def msg(n: Int): String = s"m$n"
    def spanAt(n: Int): Json = Json.obj("messageId" -> Json.fromString(msg(n)), "messagePosition" -> Json.fromInt(n),
      "start" -> Json.fromInt(0), "end" -> Json.fromInt(1))
    def point(n: Int, byte: Int): Json = Json.obj("messageId" -> Json.fromString(msg(n)), "messagePosition" -> Json.fromInt(n), "byteOffset" -> Json.fromInt(byte))
    val firstWindow = ProblemPassages.Source((0 until perWindow).map(n => chronicle.PublicationFixtures.message(msg(n), n, "x")).toList)
      .next(ProblemPassages.SourceCursor.start).get
    val opened = ProblemPassages.accept(ProblemPassages.State.start(made.session, claim.runId), firstWindow,
      ProblemPassages.Decision(Vector(ProblemPassages.Part(ProblemPassages.Point(0, 0), firstWindow.terminal, false, "long task", Nil))))
    val passageId = opened.state.open.get.passage.id
    val lastSpan = ProblemPassages.SourceSpan(msg(end), end, 0, 1)
    val held = Json.obj("id" -> Json.fromString(passageId.toString), "ordinal" -> Json.fromInt(0), "initialSummary" -> Json.fromString("long task"),
      "summary" -> Json.fromString("long task"), "tags" -> Json.arr(), "start" -> point(0, 0), "end" -> point(end, 1), "sourceBytes" -> Json.fromLong(pieces),
      "spanCount" -> Json.fromLong(pieces), "pieceCount" -> Json.fromLong(pieces))
    val state = ProblemPassages.restore(Json.obj("nextSource" -> Json.obj("messagePosition" -> Json.fromInt(end), "utf16Offset" -> Json.fromInt(1), "byteOffset" -> Json.fromInt(1)),
      "nextPassageOrdinal" -> Json.fromInt(1), "nextPieceOrdinal" -> Json.fromLong(pieces), "open" -> Json.obj("passage" -> held, "lastSpan" -> spanAt(end),
        "sourceTail" -> Json.arr((end + 1 - ProblemPassages.maximumTailFragments to end).map(n => Json.obj("span" -> spanAt(n), "role" -> Json.fromString("user"), "text" -> Json.fromString("x")))*))),
      made.session, claim.runId)
    val validation = ProblemRows.Validation.Snapshot(Some(end -> 1), 1, 0, pieces,
      Some(ProblemRows.Validation.Open(passageId, 0, pieces, pieces, pieces - 1L, Some(lastSpan))), Vector.empty, Vector.empty)
    val cut = ProblemRows.Cut(windows, horizon, state, 0L, validation, Vector.tabulate(windows + 1)(n => n.toLong * perWindow))
    val json = ProblemRows.Cut.json(cut)
    val raw = canonicalJson(json)
    assert(raw.size > BlockBytes && raw.size < 2 * BlockBytes)
    val gen = StoredGeneration(origin, made.session, claim.profile, chronicle.api.PassageFormat.ContextAwareProblems.toString,
      Some(origin), Some(claim.runId), None, claim.revision, 1, (pieces + perWindow).toInt, Some(0), None, retired = true, None)
    val base = GenerationDocs.document(gen, Some(json.noSpaces))
    val root = PublicationMembership.root(origin)
    val lane = GenerationRows.Kind.Context
    val split = (0, 1L)
    val membership = root.copy(open = root.open.updated(lane, Vector(
      PublicationMembership.Active(Run(origin, Points.First, split), 0, Some(origin)),
      PublicationMembership.Active(Run(origin, split, Points.Open), 0, Some(origin)))))
    val combined = GenerationDocs.withMembership(base, membership)
    val combinedBytes = ContentRows.size(combined)
    val expected = Record.Generation(GenerationId(made.session, origin), claim.revision, claim.profile, gen.formatLabel, 1L, true, Some(claim.runId),
      Some(Lineage(origin, 0, None, Some(cut.window), Some(Value.Blocked(ValueForm.SemanticJson, ValueRef(raw.size.toLong, Digest.hash(raw)))), gen.pieces.toLong)))
    val parent = key(expected)
    storage.writing(unit => GenerationDocs.collection.in(unit).insert(GenerationDocs.withMembership(base, membership, documentBytes = combinedBytes)))
    val original = witness(storage)
    val tooLarge = intercept[TransferFailure](storage.writing(unit => GenerationDocs.collection.in(unit).put(
      GenerationDocs.withMembership(base, membership, documentBytes = combinedBytes - 1))))
    assertEquals((tooLarge.code, tooLarge.kind, tooLarge.range), (Refusal.Limit, Some(Kind.Generation), Some(rangeOf(parent))))
    val reader = new MongoTransferPublicationCore(None, retiredWithoutJob = true)
    val bytes = encode(expected)
    assertEquals(storage.reading(reader.page(_, original, Kind.Generation, None, Bounds(2, bytes.size.toLong))).records.map(encode), Vector(bytes))
    assertEquals(intercept[TransferFailure](storage.reading(reader.page(_, original, Kind.Generation, None, Bounds(2, bytes.size.toLong - 1L)))).code, Refusal.Limit)
    val first = storage.reading(reader.block(_, original, parent, ValueField.Cut, 0L))
    val last = storage.reading(reader.block(_, original, parent, ValueField.Cut, BlockBytes.toLong))
    assertEquals(first.bytes ++ last.bytes, raw)
    assertEquals(intercept[TransferFailure](storage.reading(reader.block(_, original, parent, ValueField.Cut, 1L))).code, Refusal.InvalidBytes)
    println(s"chronicle-mongodb core: combined cut/membership ${combinedBytes} BSON bytes, frame ${bytes.size}, tail ${last.bytes.size}")
  } }}

  test("two carried snapshots larger in sum than the interval group budget compare in separate witnessed reads") { timed("carried snapshot amplification") { MongoFixture { fixture =>
    val storage = started(fixture)
    val made = source(storage)
    val claim = claimed(storage)
    val parent = UUID.randomUUID(); val child = UUID.randomUUID()
    val root = PublicationMembership.root(parent)
    val lane = GenerationRows.Kind.Context
    val count = 6000
    val carried = Vector.tabulate(count) { i =>
      val high = if (i + 1 == count) Points.Open else (0, i + 1L)
      PublicationMembership.Active(Run(parent, (0, i.toLong), high), 0, None)
    }
    val initial = root.copy(open = root.open.updated(lane, carried))
    val evolved = root.copy(open = root.open.updated(lane, carried.init :+
      PublicationMembership.Active(Run(child, carried.last.run.lo, Points.Open), 1, Some(child))),
      closed = Vector(PublicationMembership.Closed(lane, carried.last)))
    val base = StoredGeneration(parent, made.session, claim.profile, chronicle.api.PassageFormat.ContextAwareProblems.toString, parent,
      claim.runId, claim.jobId, 1, 0, 0, Some(0), None, retired = false, None)
    val first = GenerationDocs.withMembership(GenerationDocs.document(base, None), initial)
    val second = GenerationDocs.withMembership(GenerationDocs.document(base.copy(id = child, version = Some(1), parent = Some(parent)), None), evolved)
    storage.writing(GenerationDocs.collection.in(_).insertAll(Vector(first, second)))
    val at = witness(storage)
    val builder = new MongoTransferPublicationCoreOrder(at)
    val log = new StatementLog(fixture)
    var done = false
    var steps = 0
    var compared = 0
    try while (!done && steps < 100) {
      val statements = log.during { done = storage.reading(builder.step(_, at, Bounds.Production)) }
      val snapshots = statements.filter(s => s.collection == GenerationDocs.collection.name && s.plan.exists(_.contains("lineage: 1, version: 1")))
      assert(snapshots.map(_.answered).sum <= 1L)
      compared += snapshots.map(_.answered.toInt).sum
      steps += 1
    } finally log.close()
    assert(done)
    assertEquals(compared, SegmentKind.values.length * 2)
    val reader = new MongoTransferPublicationCore(Some(builder.result()), retiredWithoutJob = true)
    val end = PublicationMembership.record(parent, lane, evolved.of(lane).last, None)
    val before = PublicationMembership.record(parent, lane, carried.last, Some(1))
    val cursor = Cursor(Kind.Interval, at.snapshot, CursorPosition.Keyset(key(before)))
    assertEquals(storage.reading(reader.page(_, at, Kind.Interval, Some(cursor), one)).records, Vector(end))
    println(s"chronicle-mongodb core: ${count * 2} carried comparisons in separate reads, ${count + 1} exact Context intervals; active BSON ${ContentRows.size(first)} and ${ContentRows.size(second)}")
  } }}

  test("adjacent equal-origin intervals keep their boundaries at the admitted group size; one more is a localized refusal") { timed("interval group limit") { MongoFixture { fixture =>
    val storage = started(fixture)
    val made = source(storage)
    val claim = claimed(storage)
    val lineage = UUID.randomUUID()
    val gen = StoredGeneration(lineage, made.session, claim.profile, GenerationRows.formats.head, lineage, claim.runId, claim.jobId, claim.revision, 0, 0,
      Some(0), None, retired = false, Some(Runs.root(lineage)))
    def supplied(n: Int): Vector[Record.Interval] = Vector.tabulate(n) { i =>
      val high = if (i + 1 == n) Position(GenerationRows.openMajor, GenerationRows.openEnd) else Position(0, i + 1L)
      Record.Interval(lineage, SegmentKind.Context, Some(0), None, Position(0, i.toLong), lineage, None, high)
    }
    def installed(context: Vector[Record.Interval]): Long = {
      val other = SegmentKind.values.toVector.filterNot(_ == SegmentKind.Context).map[Record.Interval](lane =>
        Record.Interval(lineage, lane, Some(0), Some(lineage), Position(0, 0L), lineage, None, Position(GenerationRows.openMajor, GenerationRows.openEnd)))
      val slice = PublicationMembership.at(lineage, 0, context ++ other, Vector.empty)
      val doc = GenerationDocs.withMembership(GenerationDocs.document(gen, None), slice)
      storage.writing(GenerationDocs.collection.in(_).put(doc))
      ContentRows.size(doc)
    }
    val good = supplied(10000)
    val bson = installed(good)
    val at = witness(storage)
    val reader = ordered(storage, at)
    val log = new StatementLog(fixture)
    def seeks(index: Int): Vector[Statement] = log.during {
      val cursor = Cursor(Kind.Interval, at.snapshot, CursorPosition.Keyset(key(good(index))))
      val page = storage.reading(reader.page(_, at, Kind.Interval, Some(cursor), one))
      assertEquals(page.records, good.lift(index + 1).toVector)
      if (index >= 9998) assertEquals(page.next, None)
    }.filter(_.collection == GenerationDocs.collection.name)
    try {
      val (early, late, eof) = (seeks(0), seeks(9998), seeks(9999))
      assert(early.nonEmpty && !late.exists(_.scanned))
      assertEquals(late.map(s => (s.keys, s.documents)), early.map(s => (s.keys, s.documents)))
      assert(late.map(_.keys).sum <= 1L && late.map(_.documents).sum <= 1L)
      assertEquals(eof, Vector.empty)
      println(s"chronicle-mongodb core: interval early $early late $late EOF $eof")
    } finally log.close()
    val big = supplied(10001)
    val larger = installed(big)
    val tooLarge = witness(storage)
    val failure = intercept[TransferFailure](ordered(storage, tooLarge))
    assertEquals((failure.code, failure.kind, failure.range), (Refusal.Limit, Some(Kind.Interval), Some(rangeOf(key(big.last)))))
    println(s"chronicle-mongodb core: 10000 intervals $bson BSON bytes; one over $larger BSON bytes")
  } }}
}
