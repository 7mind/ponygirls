package chronicle.storage.mongodb

import cats.effect.unsafe.implicits.global
import chronicle.{ActivityClaimOrderView, GenerationRows, HintField, ProblemRows, PublicationFixtures, ReadBudget, SessionScope, StorageFailure, StorageFailureClass}
import com.mongodb.ExplainVerbosity
import com.mongodb.client.MongoClients
import com.mongodb.client.model.Filters
import org.bson.{BsonDocument, BsonValue}
import chronicle.api.{ExpressionHintTarget, JobState, SearchFilter}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import java.time.Clock
import java.util.UUID
import ponygirls.mongodb.{Doc, MongoStore, Query}
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.util.Using

final class MongoTransferPublicationTagsTest extends munit.FunSuite with MongoPublicationFixtures {
  override val munitTimeout: Duration = 5.minutes
  private val one = Bounds(1, Bounds.Production.bytes)
  private val filter = SearchFilter(None, None, None, None, Nil)
  private final class Stopped extends RuntimeException

  private def timed[A](name: String)(run: => A): A = {
    val start = System.nanoTime()
    val load = java.nio.file.Files.readString(java.nio.file.Path.of("/proc/loadavg")).takeWhile(_ != ' ')
    try run finally println(s"chronicle-mongodb tags: $name ${(System.nanoTime() - start) / 1000000} ms load=$load")
  }
  private def witness(storage: MongoStorage): ExportWitness.Target = {
    val header = chronicle.storage.transfer.Fixtures.header(Placement.Store)
    val target = TargetId(UUID.randomUUID(), "owned", Backend.MongoDB)
    val reservation = Reservation(Frozen(FreezeRequest(FreezeId(header.freeze), target, Placement.Store), header), Digest.hash(Vector.empty))
    ExportWitness.Target(reservation, NativeHead(target, storage.reading(_.head), utf8("tag witness")))
  }
  private def ordered(storage: MongoStorage, at: ExportWitness.Target, limit: Long = MongoTransferPublicationTagsOrder.DirectoryBytes): MongoTransferPublicationTags = {
    val order = new MongoTransferPublicationTagsOrder(at, limit)
    var done = false
    var remaining = 2000
    while (!done && remaining > 0) {
      done = storage.reading(order.step(_, at, Bounds.Production))
      remaining -= 1
    }
    assert(done)
    println(s"chronicle-mongodb tags: prepared ${order.bytes} bytes")
    new MongoTransferPublicationTags(order.result())
  }
  private def coverage(storage: MongoStorage, view: MongoTransferPublicationTags, at: ExportWitness.Target): Unit =
    coverage(after => storage.reading(view.checkProducts(_, at, after, Bounds.Production)))
  private def coverage(advance: Option[Bytes] => Option[Bytes]): Unit = {
    var position = advance(None)
    var remaining = 2000
    while (position.nonEmpty && remaining > 0) {
      position = advance(position)
      remaining -= 1
    }
    assertEquals(position, None)
  }
  private def refused(code: Refusal, kind: Kind, id: UUID)(run: => Any): TransferFailure = {
    val error = intercept[TransferFailure](run)
    assertEquals((error.code, error.kind, error.range), (code, Some(kind), Some(rangeOf(MongoTransferPublicationTags.parentKey(kind, id)))))
    error
  }
  private def expected(kind: Kind, records: Vector[Record]): KindSummary = {
    val accumulator = new KindAccumulator(kind)
    records.foreach(accumulator.add)
    accumulator.finish()
  }
  private def readback(storage: MongoStorage, view: MongoTransferPublicationTags, at: ExportWitness.Target, kind: Kind, supplied: Vector[Record]): Unit = {
    val sorted = supplied.sortBy(key)(using keyOrder)
    val answers = Vector.newBuilder[Record]
    var after = Option.empty[Cursor]
    sorted.zipWithIndex.foreach { (row, index) =>
      val next = storage.reading(view.page(_, at, kind, after, if (index % 2 == 0) one else Bounds(5, encode(row).size.toLong)))
      assertEquals(next.records.map(encode), Vector(encode(row)))
      answers ++= next.records
      after = Some(Cursor(kind, at.snapshot, CursorPosition.Keyset(key(row))))
      assertEquals(next.next, after.filter(_ => index + 1 < sorted.size))
    }
    assertEquals(storage.reading(view.page(_, at, kind, after, one)), Page(Vector.empty, None))
    val got = expected(kind, answers.result())
    val want = expected(kind, sorted)
    assertEquals(got, want)
    def sealedFamily(summary: KindSummary): Digest = seal(at.reservation.frozen.header,
      Kind.values.toVector.map(k => if (k == kind) summary else summarize(k, Vector.empty))).root
    assertEquals(sealedFamily(got), sealedFamily(want))
  }

  test("a counted row with another tag's native key cannot supply either lineage counts or pending deltas") { timed("wrong tag identity") { MongoFixture { fixture =>
    val storage = started(fixture)
    val parent = UUID.randomUUID()
    for (counted <- Vector(TagCounts.counts, TagCounts.deltas)) {
      val misplaced = counted.document(parent, "substituted", 13L)
      misplaced.put("_id", Doc.text(counted.key(parent, "original")))
      storage.writing(unit => counted.collection.in(unit).insert(misplaced))
      val error = intercept[StorageFailure](storage.reading(counted.under(_, parent, 2)))
      assertEquals((StorageFailure.classOf(error), StorageFailure.state(error)), (Some(StorageFailureClass.Fault), Some("stored-row")))
    }
  } }}

  test("a flat compatibility projection can retain a tag no longer on any piece or passage") { timed("flat projection, replacement and purge") { MongoFixture { fixture =>
    val storage = started(fixture)
    val request = PublicationFixtures.request(PublicationFixtures.dense(3))
    val metadataOnly = "revision only"
    val receipt = storage.ingest("a", request.copy(metadata = request.metadata.copy(tags = List(metadataOnly, "kept"))))
    val claim = claimed(storage)
    val origin = UUID.randomUUID()
    val shape = Outline.root(receipt.sessionId, pieces = 1, perPassage = 1, perWindow = 1, FlatTagHistory.Kept)
    val passage = shape.passage(0)
    val pieces = Vector.tabulate(shape.pieces)(shape.piece(claim.runId, _, dimensions))
    // PublicationTagsHistoricalPostgresTest checks these fixture oracles by reading the actual rows
    // after running the historical flattening (not by predicting what it would copy from lineage counts).
    val old = FlatTagHistory.Tail
    val membership = FlatTagHistory.FlatProjection
    val flat = StoredGeneration(origin, receipt.sessionId, claim.profile, GenerationRows.formats.head, None, Some(claim.runId), Some(claim.jobId), claim.revision,
      1, pieces.size, None, None, retired = false, Some(Runs.root(origin)))
    val basis = GenerationDocs.document(flat, None)
    val document = GenerationDocs.withPublicationTags(basis, membership, MongoStore.DocumentBytes)
    val retiredId = UUID.randomUUID()
    val older = flat.copy(id = retiredId, held = Some(Runs.root(retiredId)), pieces = 0, passages = 0)
    val historic = "another preserved flat tag"
    val olderDoc = GenerationDocs.withPublicationTags(GenerationDocs.document(older, None), Set(historic), MongoStore.DocumentBytes)
    val emptyId = UUID.randomUUID()
    val emptyPin = older.copy(id = emptyId, held = Some(Runs.root(emptyId)))
    val emptyDoc = GenerationDocs.withPublicationTags(GenerationDocs.document(emptyPin, None), Set.empty, MongoStore.DocumentBytes)
    val size = ContentRows.size(document)
    assertEquals(GenerationDocs.withPublicationTags(basis, membership, size), document)
    refused(Refusal.Limit, Kind.PublicationTag, origin)(GenerationDocs.withPublicationTags(basis, membership, size - 1L))
    val description = storage.reading(unit => Revisions.collection.in(unit).first(Query.id(Revisions.key(flat.source, flat.revision))
      .projected(Revisions.describedFields)).map(Revisions.described).get)
    val scope = Published.ofFlat(claim.owner, document, description, fail("the exact set takes priority"), PublicationLimits.production)
    val empty = GenerationDocs.withPublicationTags(basis, Set.empty, MongoStore.DocumentBytes)
    val suppressed = Published.ofFlat(claim.owner, empty, description, fail("the exact empty set takes priority"), PublicationLimits.production)
    assertEquals((suppressed.generated, suppressed.metadata.toSet), (Vector.empty, Set(metadataOnly, "kept")))
    storage.writing { unit =>
      GenerationDocs.collection.in(unit).insertAll(Vector(document, olderDoc, emptyDoc))
      PassageDocs.collection.in(unit).insert(PassageDocs.document(origin, passage))
      SpanDocs.collection.in(unit).insertAll((0 until Outline.Spans).map(n => SpanDocs.document(origin, 0, shape.span(0, n))))
      PieceWrite.insert(unit, pieces.map(PieceWrite.of(claim.owner, claim.sessionId, origin, _)))
      Published.put(unit, scope)
      Sources.publish(unit, receipt.sessionId, Some(PublishedGeneration.Flat(origin, claim.revision)))
      val job = JobDocs.get(unit, claim.jobId).get
      JobDocs.put(unit, job.copy(state = JobState.Complete, until = None))
    }
    println(s"chronicle-mongodb tags: flat base/combined/scope BSON ${ContentRows.size(basis)}/$size/${ContentRows.size(Published.document(scope))}")
    def facets: Set[String] = storage.facets("a", filter, SessionScope.none, ReadBudget.unrestricted).tags.map(_.value).toSet
    val clock = Clock.systemUTC()
    val hints = new MongoExpressionHints(storage, storage.activity(ActivityClaimOrderView.default, clock), clock)
    assertEquals(facets, membership + metadataOnly)
    assertEquals(hints.read("a", ExpressionHintTarget.Archive(), Some(HintField.Tag), "only in", 10).values, List(old))
    val rows: Vector[Record.PublicationTag] = membership.toVector.map(tag => Record.PublicationTag(origin, tag))
    val before = witness(storage)
    val reader = ordered(storage, before)
    coverage(storage, reader, before)
    readback(beside(fixture), reader, before, Kind.PublicationTag, rows :+ Record.PublicationTag(retiredId, historic))
    val published = read(storage, receipt.sessionId, viewOf(storage, receipt.sessionId))
    val inverse = (published.passages.flatMap(_.tags) ++ published.chunks.flatMap(_._3)).toSet
    val observed = storage.reading(reader.page(_, before, Kind.PublicationTag, None, Bounds.Production)).records.collect {
      case row: Record.PublicationTag if row.generation == origin => row.tag
    }.toSet
    assertEquals(inverse, FlatTagHistory.Remaining)
    assertEquals((observed -- inverse, inverse -- observed), (membership -- FlatTagHistory.Remaining, FlatTagHistory.Remaining -- membership))
    readback(storage, reader, before, Kind.LineageTag, Vector.empty)
    assertEquals(MongoTransferPublicationTags.checkSourcePublicationTags(flat, rows.iterator, Iterator(passage.tags), Iterator.empty), membership)
    storage.ingest("a", PublicationFixtures.request(PublicationFixtures.dense(5), Some(request.source), 1))
    val later = claimed(storage)
    assertEquals(storage.publicationParent(later), None)
    val replacement = Outline.root(receipt.sessionId, 2, 1, 1, "replacement")
    assert(storage.publishProblems(later, rootRows(later, replacement)))
    storage.retire(later)
    assert(!facets(old))
    // The cohort's recognition of flat pins belongs to WORK; exercise the checked product retirement
    // write for a retired flat payload without changing the new scope or the ordinary historical pin.
    storage.writing(unit => GenerationDocs.retireFlat(unit, older.id, older.formatLabel))
    val retired = storage.reading(GenerationDocs.collection.in(_).get(retiredId.toString)).get
    assert(GenerationDocs.generation(retired).retired)
    assertEquals(GenerationDocs.publicationTags(retired), None)
    val after = witness(storage)
    readback(storage, ordered(storage, after), after, Kind.PublicationTag,
      rows ++ replacement.tagCounts.keysIterator.map(Record.PublicationTag(viewOf(storage, receipt.sessionId).generationId.get, _)))
    val prepared = new MongoTransferPublicationTagsOrder(after, MongoTransferPublicationTagsOrder.DirectoryBytes)
    while (!storage.reading(prepared.step(_, after, Bounds.Production))) ()
    val order = prepared.result()
    val found = order.keys(Kind.PublicationTag)
    val substitutions = Vector(
      origin -> found.updated(origin, found(origin) - old + "substituted flat tag"),
      emptyId -> found.updated(emptyId, MongoTransferPublicationTags.emptyGroup + "not in the authoritative empty set"))
    // Inject only incorrect prepared keys, against unchanged physical products and a current witness.
    for ((id, keys) <- substitutions) refused(Refusal.ManifestMismatch, Kind.PublicationTag, id) {
      coverage(position => storage.reading(order.checkProducts(_, after, position, Bounds.Production, keys)))
    }
    assert(storage.mutations.mutate("a")(_.purge(receipt.sessionId)))
    storage.maintenance.deletePurged.unsafeRunSync()
    val gone = witness(storage)
    readback(storage, ordered(storage, gone), gone, Kind.PublicationTag, Vector.empty)
    assertEquals(storage.reading(GenerationDocs.collection.in(_).get(origin.toString)), None)
  } }}

  private def changedPieces(delegate: ProblemRows, change: (Int, List[String]) => List[String]): ProblemRows = new ProblemRows {
    val parent = delegate.parent
    def passages(from: Int)(write: (Int, ProblemRows.Passages) => Unit): ProblemRows.Replayed = delegate.passages(from)(write)
    def pieces(from: Int, stored: ProblemRows.Stored)(write: (Int, Vector[ProblemRows.Piece]) => Unit): Unit =
      delegate.pieces(from, stored)((step, rows) => write(step, rows.map(p => p.copy(chunk = p.chunk.copy(tags = change(p.ordinal, p.chunk.tags))))))
  }

  test("own-origin tags keep a root's final membership and a child's closures through replacement, retirement and rebuild") { timed("carried and retired") { MongoFixture { fixture =>
    val storage = started(fixture)
    val made = source(storage)
    val claim = claimed(storage)
    val root = Outline.root(made.session, 8, 2, 2, "root").copy(labels = Vector("café", "cafe\u0301", "\uE000", "😀"))
    assert(storage.publishProblems(claim, rootRows(claim, root)))
    val origin = viewOf(storage, made.session).generationId.get
    val nextSource = appended(storage, made, 9)
    val next = claimed(storage)
    val child = root.continued(10, "child", relabel = true)
    val ownPiece = "only a rewritten piece"
    val carry = versionRows(storage, next, child, root)
    val changed = changedPieces(carry, (_, tags) => tags :+ ownPiece)
    assert(storage.publishProblems(next, changed))
    val pin = viewOf(storage, made.session).generationId.get
    assert(carry.rewritten.nonEmpty)
    val from = root.open.get
    val childTags = (from until child.passages).flatMap(child.tags).toSet
    val membership = root.tagCounts.keysIterator.map(Record.PublicationTag(origin, _)).toVector ++ childTags.toVector.map(Record.PublicationTag(pin, _))
    val childCounts = child.tagCounts + (ownPiece -> (child.pieces - child.firstPiece(from)).toLong)
    val counts = childCounts.toVector.map(Record.LineageTag(origin, _, _))
    val nextAt = witness(storage)
    val prepared = ordered(storage, nextAt)
    coverage(storage, prepared, nextAt)
    readback(storage, prepared, nextAt, Kind.PublicationTag, membership)
    readback(storage, prepared, nextAt, Kind.LineageTag, counts)
    val newest = replaced(storage, nextSource)
    val replacement = claimed(storage)
    val shape = Outline.root(made.session, 3, 1, 1, "replacement")
    assert(storage.publishProblems(replacement, rootRows(replacement, shape)))
    val newRoot = viewOf(storage, newest.session).generationId.get
    val replacedAt = witness(storage)
    val removedHead = ordered(storage, replacedAt)
    val nowCounts = shape.tagCounts.toVector.map(Record.LineageTag(newRoot, _, _))
    val stillHeld = membership ++ shape.tagCounts.keysIterator.map(Record.PublicationTag(newRoot, _))
    readback(storage, removedHead, replacedAt, Kind.LineageTag, counts ++ nowCounts)
    val olderEnd = counts.maxBy(key)(using keyOrder)
    val ended = Cursor(Kind.LineageTag, replacedAt.snapshot, CursorPosition.Keyset(key(olderEnd)))
    storage.retire(replacement)
    assertEquals(intercept[TransferFailure](storage.reading(removedHead.page(_, replacedAt, Kind.LineageTag, Some(ended), one))).code, Refusal.TargetChanged)
    val retiredAt = witness(storage)
    val afterDrain = ordered(storage, retiredAt)
    readback(storage, afterDrain, retiredAt, Kind.LineageTag, nowCounts)
    readback(storage, afterDrain, retiredAt, Kind.PublicationTag, stillHeld)
    val neighbor = source(storage, owner = "b")
    val neighborClaim = claimed(storage, "b")
    val neighborShape = Outline.root(neighbor.session, 1, 1, 1, "neighbor")
    assert(storage.publishProblems(neighborClaim, rootRows(neighborClaim, neighborShape)))
    val rebuild = storage.reindex.preview("a")
    storage.reindex("a", UUID.randomUUID(), rebuild.targetProfile, rebuild.selectionHash, true)
    val rebuildClaim = claimed(storage)
    assert(storage.publishProblems(rebuildClaim, rootRows(rebuildClaim, shape)))
    storage.retire(rebuildClaim)
    assert(storage.mutations.mutate("a")(_.purge(made.session)))
    storage.maintenance.deletePurged.unsafeRunSync()
    val neighborAt = witness(storage)
    val neighborOrigin = viewOf(storage, neighbor.session).generationId.get
    val onlyNeighbor = ordered(storage, neighborAt)
    coverage(storage, onlyNeighbor, neighborAt)
    readback(storage, onlyNeighbor, neighborAt, Kind.PublicationTag, neighborShape.tagCounts.keysIterator.map(Record.PublicationTag(neighborOrigin, _)).toVector)
  } }}

  test("a discarded root piece's old tag in a frozen source refuses preflight, but its exact inverse passes") { timed("versioned preflight") { MongoFixture { fixture =>
    val seam = new CaseSeam
    val storage = started(fixture, seam = seam)
    val made = source(storage)
    val claim = claimed(storage)
    val outline = Outline.root(made.session, 2, 2, 1, "closed only")
    val previous = "discarded piece tag"
    val current = "admitted piece tag"
    seam.outside { case (Units.PublishSwitch, 0) => throw new Stopped }
    intercept[Stopped](storage.publishProblems(claim, changedPieces(rootRows(claim, outline), (_, _) => List(previous))))
    val stage = stagedOf(storage, claim).get
    assertEquals(storage.reading(TagCounts.deltas.under(_, stage.generation, 5)), Vector(previous -> outline.pieces.toLong))
    storage.writing(Publication.invalidate(_, claim.jobId, claim.runId))
    seam.reset()
    assert(storage.publishProblems(claim, changedPieces(rootRows(claim, outline), (_, _) => List(current))))
    val gen = storage.reading(GenerationDocs.get(_, stage.generation, None)).get
    val names = outline.passage(0).tags.toSet + current
    val good: Vector[Record.PublicationTag] = names.toVector.map(tag => Record.PublicationTag(gen.id, tag))
    // PostgreSQL rewrite has already discarded its old chunks but still holds the old generation tag.
    val bad: Vector[Record.PublicationTag] = good :+ Record.PublicationTag(gen.id, previous)
    def preflight(rows: Vector[Record.PublicationTag]): Set[String] = MongoTransferPublicationTags.checkSourcePublicationTags(gen, rows.iterator,
      Iterator(outline.passage(0).tags), Iterator(List(current), List(current)))
    val before = storage.reading(_.head)
    refused(Refusal.ManifestMismatch, Kind.PublicationTag, gen.id)(preflight(bad))
    assertEquals(preflight(good), names)
    assertEquals(storage.reading(_.head), before)
    val at = witness(storage)
    readback(storage, ordered(storage, at), at, Kind.PublicationTag, good)
  } }}

  test("native signed deltas and a retained zero survive rollback but are neither flat stages nor applied wire history") { timed("signed pending and rollback") { MongoFixture { fixture =>
    val seam = new CaseSeam
    val storage = started(fixture, seam = seam)
    val made = source(storage)
    val first = claimed(storage)
    val root = Outline.root(made.session, 4, 2, 1, "before")
    assert(storage.publishProblems(first, rootRows(first, root)))
    val rootId = viewOf(storage, made.session).generationId.get
    appended(storage, made, 7)
    val claim = claimed(storage)
    val next = root.continued(4, "after", relabel = true)
    seam.outside { case (Units.PublishSwitch, 0) => throw new Stopped }
    intercept[Stopped](storage.publishProblems(claim, versionRows(storage, claim, next, root)))
    val stage = stagedOf(storage, claim).get
    val difference = (root.tagCounts.keySet ++ next.tagCounts.keySet).iterator.map { tag =>
      tag -> (next.tagCounts.getOrElse(tag, 0L) - root.tagCounts.getOrElse(tag, 0L))
    }.filter(_._2 != 0L).toMap
    assert(difference.values.exists(_ < 0L) && difference.values.exists(_ > 0L))
    assertEquals(storage.reading(TagCounts.deltas.under(_, stage.generation, 20)).toMap, difference)
    val zero: Record.TagDelta = Record.TagDelta(stage.generation, "historical zero", 0L)
    storage.writing(unit => TagCounts.deltas.collection.in(unit).insert(TagCounts.deltas.document(zero.generation, zero.tag, zero.delta)))
    val at = witness(storage)
    val native = storage.reading(MongoTransferPublicationTags.prepareNativeDeltas(_, at, stage.generation))
    val adapter = beside(fixture)
    val signed = (difference.toVector.map(Record.TagDelta(stage.generation, _, _)) :+ zero).sortBy(key)(using keyOrder)
    var after = Option.empty[Cursor]
    signed.foreach { expected =>
      val got = adapter.reading(native.page(_, at, after, one))
      assertEquals(got.page.records.map(encode), Vector(encode(expected)))
      after = Some(Cursor(Kind.TagDelta, at.snapshot, CursorPosition.Keyset(key(expected))))
    }
    assertEquals(adapter.reading(native.page(_, at, after, one)).fetched, 0)
    val reader = ordered(storage, at)
    coverage(storage, reader, at)
    readback(storage, reader, at, Kind.TagDelta, Vector.empty)
    refused(Refusal.UnrepresentableStaging, Kind.TagDelta, stage.generation)(MongoTransferPublicationTags.checkSourceDelta(zero))
    seam.within { case (Units.PublishSwitch, 0) => throw new Stopped }
    intercept[Stopped](storage.publishProblems(claim, versionRows(storage, claim, next, root)))
    seam.reset()
    assertEquals(tagCounts(storage, rootId), root.tagCounts)
    assertEquals(storage.reading(TagCounts.deltas.under(_, stage.generation, 20)).toMap, difference.updated(zero.tag, 0L))
    lapse(storage, claim.jobId)
    assert(!storage.publishProblems(claim, versionRows(storage, claim, next, root)))
    val resumed = claimed(storage)
    assert(storage.publishProblems(resumed, versionRows(storage, resumed, next, root)))
    assertEquals(storage.reading(TagCounts.deltas.under(_, stage.generation, 20)), Vector.empty)
    assertEquals(tagCounts(storage, rootId), next.tagCounts)
    val other = source(storage)
    val end = claimed(storage)
    seam.outside { case (Units.PublishSwitch, 0) => throw new Stopped }
    intercept[Stopped](storage.publishProblems(end, rootRows(end, Outline.root(other.session, 2, 2, 1, "swept"))))
    val abandoned = stagedOf(storage, end).get
    seam.reset()
    planted(storage, end.jobId)(_.copy(state = JobState.Failed, until = None))
    storage.maintenance.sweepStaged.unsafeRunSync()
    assertEquals(storage.reading(TagCounts.deltas.under(_, abandoned.generation, 20)), Vector.empty)
    val switched = witness(storage)
    readback(storage, ordered(storage, switched), switched, Kind.TagDelta, Vector.empty)
  } }}

  test("lineage tag seeks charge the frame-cut candidate, not sized neighbors, and verify exact keys after reopen") { timed("UTF-8 seek, bytes and substitution") { MongoFixture { fixture =>
    val storage = started(fixture)
    val made = source(storage)
    val claim = claimed(storage)
    val regular = Outline.root(made.session, 2, 1, 1, "normal")
    val alphabet = List("Cafe\u0301", "Café", "a/b", "\uE000", "😀")
    assert(storage.publishProblems(claim, changedPieces(rootRows(claim, regular), (_, _) => alphabet)))
    val root = viewOf(storage, made.session).generationId.get
    val count = TagCounts.counts
    val exactLong = Int.MaxValue.toLong + 17L
    storage.writing(unit => count.collection.in(unit).put(count.document(root, alphabet.head, exactLong)))
    // These are empty genuine generation products: they have neither a passage nor a piece to contribute.
    val stored = storage.reading(GenerationDocs.get(_, root, None)).get
    val silence = Vector.fill(48)(UUID.randomUUID())
    storage.writing { unit =>
      GenerationDocs.collection.in(unit).insertAll(silence.map(id => GenerationDocs.document(stored.copy(id = id, lineageId = Some(id), pieces = 0, passages = 0,
        held = Some(Runs.root(id))), None)))
    }
    val at = witness(storage)
    val prepared = new MongoTransferPublicationTagsOrder(at, MongoTransferPublicationTagsOrder.DirectoryBytes)
    while (!storage.reading(prepared.step(_, at, Bounds.Production))) ()
    val view = new MongoTransferPublicationTags(prepared.result())
    val admitted = prepared.bytes
    val narrow = new MongoTransferPublicationTagsOrder(at, admitted - 1L)
    val limit = intercept[TransferFailure] { while (!storage.reading(narrow.step(_, at, Bounds.Production))) () }
    assertEquals(limit.code, Refusal.Limit)
    val same = ordered(storage, at, admitted)
    coverage(storage, same, at)
    val entries = alphabet.toVector.map(tag => Record.LineageTag(root, tag, if (tag == alphabet.head) exactLong else regular.pieces.toLong)).sortBy(key)(using keyOrder)
    readback(beside(fixture), view, at, Kind.LineageTag, entries)
    val first = entries.head
    val length = encode(first).size.toLong
    refused(Refusal.Limit, Kind.LineageTag, root)(storage.reading(view.page(_, at, Kind.LineageTag, None, Bounds(2, length - 1L))))
    val measured = storage.reading(view.measured(_, at, Kind.LineageTag, None, Bounds(4, length)))
    val expectedBson = entries.take(2).map {
      case row: Record.LineageTag => ContentRows.size(count.document(root, row.tag, row.pieces))
      case _ => fail("not a lineage tag")
    }.sum
    assertEquals((measured.page.records, measured.sized, measured.fetched, measured.nativeBytes, measured.frameBytes), (Vector(first), 2, 2, expectedBson, length))
    def cursor(row: Record): Cursor = Cursor(Kind.LineageTag, at.snapshot, CursorPosition.Keyset(key(row)))
    val last = cursor(entries.last)
    val late = storage.reading(view.measured(_, at, Kind.LineageTag, Some(cursor(entries(entries.size - 2))), one))
    val eof = storage.reading(view.measured(_, at, Kind.LineageTag, Some(last), one))
    assertEquals((late.sized, late.fetched, eof.sized, eof.fetched), (1, 1, 0, 0))
    val missing = Cursor(Kind.LineageTag, at.snapshot, CursorPosition.Keyset(MongoTransferPublicationTags.tagKey(Kind.LineageTag, root, "missing predecessor")))
    assertEquals(intercept[TransferFailure](storage.reading(view.page(_, at, Kind.LineageTag, Some(missing), one))).code, Refusal.InvalidCursor)
    Using.resource(MongoClients.create(fixture.db.server.uri)) { client =>
      val native = client.getDatabase(fixture.db.name).getCollection(count.collection.name, classOf[BsonDocument])
      def stats(v: BsonValue): Iterator[BsonDocument] = if (v.isDocument) {
        val d = v.asDocument()
        Option(d.getDocument("executionStats", null)).iterator ++ d.values().iterator().asScala.flatMap(stats)
      } else if (v.isArray) v.asArray().iterator().asScala.flatMap(stats) else Iterator.empty
      def visits(answer: BsonDocument): (Long, Long) = {
        val found = stats(answer).next()
        found.getNumber("totalKeysExamined").longValue() -> found.getNumber("totalDocsExamined").longValue()
      }
      def sizing(filter: org.bson.conversions.Bson, ask: Int): (Long, Long) =
        visits(native.aggregate(MongoTransferPublicationTags.sizing(filter, ask).asJava).explain(classOf[BsonDocument], ExplainVerbosity.EXECUTION_STATS))
      val range = Keys.under(Keys.id(root))
      val addresses = entries.collect { case row: Record.LineageTag => count.key(root, row.tag) }.sorted
      val prefix = sizing(range, 2)
      val latePrefix = sizing(Filters.and(range, Filters.gt("_id", addresses(addresses.size - 2))), 2)
      val emptyPrefix = sizing(Filters.and(range, Filters.gt("_id", addresses.last)), 2)
      assertEquals((prefix, latePrefix, emptyPrefix), ((2L, 2L), (1L, 1L), (0L, 0L)))
      val points = Vector(addresses.head, addresses.last).map { id =>
        val q = Filters.eq("_id", id)
        sizing(q, 1) -> visits(native.find(q).limit(1).explain(classOf[BsonDocument], ExplainVerbosity.EXECUTION_STATS))
      }
      assertEquals(points, Vector.fill(2)((1L, 1L) -> (1L, 1L)))
      println(s"chronicle-mongodb tags: native prefix keys/docs $prefix/$latePrefix/$emptyPrefix; point sizing/fetch $points")
    }
    println(s"chronicle-mongodb tags: $admitted prepared bytes for ${silence.size} nonemitting parents; $length framed, $expectedBson charged for frame cut; late ${late.nativeBytes}, EOF ${eof.nativeBytes}")
    val original = alphabet.last
    val substituted = "not retained in the scope"
    storage.writing { unit =>
      assert(count.collection.in(unit).delete(count.key(root, original)))
      count.collection.in(unit).insert(count.document(root, substituted, regular.pieces.toLong))
    }
    for (after <- List(measured.page.next, Some(last)))
      assertEquals(intercept[TransferFailure](storage.reading(view.page(_, at, Kind.LineageTag, after, one))).code, Refusal.TargetChanged)
    val later = witness(storage)
    val newer = ordered(storage, later)
    val mismatch = refused(Refusal.ManifestMismatch, Kind.LineageTag, root)(coverage(storage, newer, later))
    assert(!mismatch.getMessage.contains(substituted))
    val bad = count.document(root, substituted, 1L)
    bad.put(count.field, Doc.int(1))
    storage.writing(unit => count.collection.in(unit).put(bad))
    refused(Refusal.InvalidRecord, Kind.LineageTag, root)(ordered(storage, witness(storage)))
  } }}


  test("reverse census cannot skip a nontext count key beyond a complete string-key batch") { timed("mixed BSON key census") { MongoFixture { fixture =>
    val storage = started(fixture)
    val made = source(storage, messages = 8)
    val claim = claimed(storage)
    val shape = Outline.root(made.session, 8, 1, 1, "census").copy(own = 33)
    assert(storage.publishProblems(claim, rootRows(claim, shape)))
    val root = viewOf(storage, made.session).generationId.get
    assert(shape.tagCounts.size > Bounds.Production.records)
    val counts = TagCounts.counts
    val stray = counts.document(root, "orphan", 1L)
    stray.put("_id", new org.bson.BsonObjectId())
    storage.writing(unit => counts.collection.in(unit).insert(stray))
    val at = witness(storage)
    val reader = ordered(storage, at)
    val error = intercept[TransferFailure](coverage(storage, reader, at))
    assertEquals((error.code, error.kind), (Refusal.InvalidRecord, Some(Kind.LineageTag)))
  } }}

  test("sizing returns a bounded fragment even when a native prefix contains long malformed keys") { timed("bounded sizing projection") { MongoFixture { fixture =>
    val storage = started(fixture)
    val parent = UUID.randomUUID()
    val counted = TagCounts.deltas
    val oversized = 65536
    val rows = Vector.tabulate(3) { n =>
      val doc = counted.document(parent, s"oversized-$n", -1L)
      doc.put("_id", Doc.text(s"$parent/$n" + "x" * oversized))
      doc
    }
    storage.writing(unit => counted.collection.in(unit).insertAll(rows))
    val at = witness(storage)
    val range = Keys.under(Keys.id(parent))
    val projected = storage.reading(_.in(counted.collection.name).aggregate(MongoTransferPublicationTags.sizing(range, rows.size), None))
    assertEquals(projected.size, rows.size)
    assert(projected.map(ContentRows.size).sum <= 512L * rows.size, "the wire response does not carry the full oversized keys")
    refused(Refusal.InvalidRecord, Kind.TagDelta, parent)(storage.reading(MongoTransferPublicationTags.prepareNativeDeltas(_, at, parent)))
  } }}

  test("coverage requires an actual native predecessor even at the last phase's EOF") { timed("census predecessor binding") { MongoFixture { fixture =>
    val storage = started(fixture)
    val sources = Vector.fill(2)(source(storage).session.toString).sorted
    val at = witness(storage)
    val reader = ordered(storage, at)
    val positions = Iterator.unfold(Option.empty[Bytes]) { after =>
      storage.reading(reader.checkProducts(_, at, after, one)).map(raw => raw -> Some(raw))
    }.take(30).toVector
    val last = positions.last
    val mark = decodeCursor(new String(last.toArray, java.nio.charset.StandardCharsets.UTF_8))
    val CursorPosition.Keyset(keyAt) = mark.position: @unchecked
    assertEquals(keyAt.parts.last, Part.Text(sources.head))
    assertEquals(storage.reading(reader.checkProducts(_, at, Some(last), one)), None)
    for (prior <- Vector("zzzz", UUID.randomUUID().toString)) {
      val invalid = mark.copy(position = CursorPosition.Keyset(keyAt.copy(parts = keyAt.parts.updated(1, Part.Text(prior)))))
      val raw = utf8(encodeCursor(invalid))
      assertEquals(intercept[TransferFailure](storage.reading(reader.checkProducts(_, at, Some(raw), one))).code, Refusal.InvalidCursor)
    }
  } }}

}
