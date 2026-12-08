package chronicle.storage.mongodb

import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.api.{ContentView, JobState}
import java.time.Instant
import java.util.UUID
import java.util.concurrent.atomic.{AtomicBoolean, AtomicReference}
import org.bson.BsonDocument
import scala.collection.mutable
import scala.concurrent.duration.*

/** Publications on the MongoDB storage: what the contract suites cannot arrange on this store, and what only this
  * store has. The rows of a publication are written down by the case ([[Outline]], [[OutlinedRows]]), so that a part
  * of any size, a version of any shape and a repeat at any unit can be arranged, over sources of real ingests whose
  * jobs the real claim takes. */
final class MongoPublicationTest extends munit.FunSuite with MongoPublicationFixtures {
  override val munitTimeout: Duration = 5.minutes
  private def rows(fixture: MongoFixture, collection: Collection): Vector[BsonDocument] = fixture.db.rows(collection.name)
  private def keys(fixture: MongoFixture, collection: Collection): Vector[String] = rows(fixture, collection).map(_.getString("_id").getValue)
  private def security(storage: MongoStorage): Long = storage.reading(Epochs.security)
  /** The entries of the search index that the scope documents select: of every document of words, whether a run of
    * its source's scope document holds its generation and its ordinal. The key and the text of each selected entry's
    * piece, by source. */
  private def selected(fixture: MongoFixture, storage: MongoStorage): Map[UUID, Vector[String]] = {
    val scopes = rows(fixture, Published.collection).map(Published.scope).map(scope => scope.source -> scope).toMap
    rows(fixture, SearchDocs.words).flatMap { document =>
      val (source, generation, ordinal) = (UUID.fromString(document.getString("source").getValue), UUID.fromString(document.getString("gen").getValue), document.getInt32("ord").getValue)
      Option.when(scopes.get(source).exists(_.runs.exists(run => run.origin == generation && run.lo <= ordinal && ordinal < run.hi)))(source -> document.getString("_id").getValue)
    }.groupMap(_._1)(_._2)
  }
  /** The keys of the pieces that the published generation of `source` holds, by its runs. */
  private def held(storage: MongoStorage, source: UUID): Vector[String] = storage.reading { unit =>
    val published = Sources.get(unit, source).flatMap(_.published).getOrElse(fail(s"nothing of $source is published"))
    val generation = Generations.get(unit, published.generation).getOrElse(fail("the published generation is not in the store"))
    Runs.ordinals(generation.holds.piece, 0L, generation.pieces.toLong).flatMap(run => (run.lo._2 until run.hi._2).map(ordinal => PieceDocs.key(run.origin, ordinal.toInt)))
  }
  /** The rows of the passages' phase that a part of the port's size holds: how many parts the phase is, the last
    * one, which carries the counts, among them. */
  private def passageParts(outline: Outline): Int = {
    val written = new OutlinedRows(outline, UUID.randomUUID(), dimensions, horizon, None, None)
    var count = 0
    written.passages(0)((_, step) => count += step.opened.size + step.closed.size + step.spans.size)
    count / PassageStorage.rowsPerBatch + 1
  }

  test("a root is published in parts and read whole: the passages with their spans and then the pieces, each part a unit of its own; nothing of it is a view before its switch; after it the source's published generation is the root, version 0 of a lineage of its own, read through every page as its rows say; its job is Complete, nothing is staged, and what a search reads of it is its pieces, their tags and the scope document") { MongoFixture { fixture =>
    val seam = new CaseSeam
    val storage = started(fixture, seam = seam)
    val made = source(storage)
    val claim = claimed(storage)
    val outline = Outline.root(made.session, pieces = 1100, perPassage = 4, perWindow = 50, "root")
    val written = rootRows(claim, outline)
    val epoch = security(storage)
    var before = Option.empty[(Option[PublishedGeneration], String, String, Int)]
    seam.outside { case (Units.PublishSwitch, 0) =>
      val staged = stagedOf(storage, claim).getOrElse(fail("nothing is staged before the switch"))
      val pin = ContentView(1, Some(staged.generation))
      before = Some((publishedOf(storage, made.session), code(storage.passages("a", made.session, 0, 10, Some(pin))), code(storage.reading(PublicationPorts.forView(_, made.session, staged.generation, 1, None))),
        selected(fixture, storage).size))
    }
    assert(storage.publishProblems(claim, written))
    assertEquals(written.asked.toList, List("passages from 0", "pieces from 0"))
    assertEquals(seam.units, Vector(Units.PublishStart) ++ Vector.fill(passageParts(outline))(Units.PublishPassages) ++ Vector.fill(3)(Units.PublishPieces) :+ Units.PublishSwitch)
    assert(passageParts(outline) >= 3, "the passages' phase is several parts")
    assertEquals(before, Some((None, "not-found", "not-found", 0)), "the staged generation was no view and no search entry of it was selected")
    val published = publishedOf(storage, made.session).getOrElse(fail("nothing is published"))
    assertEquals((published.revision, published.version, published.lineage), (1, 0, published.generation))
    assertEquals(read(storage, made.session, viewOf(storage, made.session)), outline.content)
    assertEquals((jobOf(storage, claim.jobId).state, stagedOf(storage, claim), security(storage), MongoAttempt.of(claim).progressed), (JobState.Complete, None, epoch, true))
    val generation = storage.reading(Generations.get(_, published.generation)).getOrElse(fail("the published generation is not in the store"))
    assertEquals(generation, StoredGeneration(published.generation, made.session, claim.profile, "ContextAwareProblems", published.generation, claim.runId, claim.jobId, 1, 275, 1100, Some(0), None,
      retired = false, Some(Runs.root(published.generation))))
    assertEquals(storage.reading(GenerationDocs.cut(_, published.generation)), Some(ProblemRows.Cut.json(outline.cut(claim.runId, horizon)).noSpaces))
    // What a search reads of the source.
    val scope = storage.reading(Published.get(_, made.session)).getOrElse(fail("the source has no scope document"))
    assertEquals(scope, PublishedScope(made.session, "a", published.generation, published.generation, claim.profile, 1, 0, current = true, retired = false, Revisions.described(claim.snapshot),
      Some(1767225600000000L), Some("project"), Some("main"), Vector(PieceRun(published.generation, 0, 1100)),
      outline.tagCounts.keys.toVector.sorted(using TextOrder.codePoints), Vector("synthetic")))
    assertEquals(tagCounts(storage, published.lineage), outline.tagCounts)
    assertEquals((keys(fixture, SearchDocs.words), keys(fixture, SearchDocs.vectors), keys(fixture, PieceDocs.collection)), (held(storage, made.session).sorted, held(storage, made.session).sorted,
      held(storage, made.session).sorted))
    assertEquals(selected(fixture, storage).view.mapValues(_.sorted).toMap, Map(made.session -> held(storage, made.session).sorted))
    assertEquals((rows(fixture, TagCounts.deltas.collection), rows(fixture, Leftovers.collection), rows(fixture, StagedDocs.collection)), (Vector.empty, Vector.empty, Vector.empty))
    // Published once: a further call of the claim publishes nothing and writes nothing.
    val head = storage.reading(_.head)
    assert(!storage.publishProblems(claim, rootRows(claim, outline)))
    assertEquals((storage.reading(_.head), viewOf(storage, made.session)), (head, ContentView(1, Some(published.generation))))
  }}

  for ((phase, fault, kept) <- List(("passages", StoreOperation.StagePassages(200), "passages"), ("pieces", StoreOperation.StagePieces(700), "pieces")))
  test(s"a part that the store refuses leaves nothing of itself and the parts before it stay: a publication stopped in a part of its $phase keeps the parts that it recorded with the step at which a repeat starts; made again it asks its rows from that step, writes no row twice, and publishes the generation that it staged") { MongoFixture { fixture =>
    val faults = new StoreFaults
    val storage = started(fixture, seam = faults)
    val made = source(storage)
    val claim = claimed(storage)
    val outline = Outline.root(made.session, pieces = 1100, perPassage = 4, perWindow = 50, "root")
    faults.arm(StoreFault(fault, StorageFailureClass.DeadlineExceeded, FaultEffect.Refused, 1))
    val stopped = rootRows(claim, outline)
    assertEquals(tried(storage.publishProblems(claim, stopped)), Left(StorageFailureClass.DeadlineExceeded))
    val staged = stagedOf(storage, claim).getOrElse(fail("the stopped publication staged nothing"))
    assertEquals((publishedOf(storage, made.session), jobOf(storage, claim.jobId).state, MongoAttempt.of(claim).progressed), (None, JobState.Running, true))
    val recorded = (keys(fixture, PassageDocs.collection).size, keys(fixture, SpanDocs.collection).size, keys(fixture, PieceDocs.collection).size, keys(fixture, SearchDocs.words).size)
    if (kept == "passages") {
      // The first part of the passages is recorded: the passages that it closed and the spans that it made final.
      assertEquals((staged.phase, staged.described, staged.rows, recorded._3), (StagedPhase.Passages, false, true, 0))
      assert(recorded._1 > 0 && recorded._1 < 200 && staged.last.passage == recorded._1 - 1L && staged.step > 0, s"$recorded at step ${staged.step}")
      assertEquals(stopped.asked.toList, List("passages from 0"))
    } else {
      assertEquals((staged.phase, staged.described, staged.step, staged.last.piece, recorded), (StagedPhase.Pieces, true, 499 / 50, 499L, (275, 825, 500, 500)))
      assertEquals(stopped.asked.toList, List("passages from 0", "pieces from 0"))
    }
    val again = rootRows(claim, outline)
    assert(storage.publishProblems(claim, again))
    assertEquals(again.asked.toList, if (kept == "passages") List(s"passages from ${staged.step}", "pieces from 0") else List(s"pieces from ${staged.step}"))
    assertEquals(viewOf(storage, made.session), ContentView(1, Some(staged.generation)))
    assertEquals(read(storage, made.session, viewOf(storage, made.session)), outline.content)
    assertEquals((keys(fixture, PassageDocs.collection).size, keys(fixture, SpanDocs.collection).size, keys(fixture, PieceDocs.collection).size, keys(fixture, SearchDocs.words).size, keys(fixture, SearchDocs.vectors).size),
      (275, 825, 1100, 1100, 1100))
    assertEquals(tagCounts(storage, staged.generation), outline.tagCounts)
  }}

  test("a part of pieces is as many units as the bounds of a unit make it: each unit writes the pieces above the last one recorded, as many as the bounds admit, and records the point above which the next writes; a repeat after any of the units resumes there; and a piece that no unit admits is refused before anything of it is written") { MongoFixture { fixture =>
    val seam = new CaseSeam
    val bounds = UnitBounds(documents = 40, indexEntries = 400)
    val storage = started(fixture, limits = Limits.production.copy(unit = bounds), seam = seam)
    val made = source(storage)
    val claim = claimed(storage)
    val outline = Outline.root(made.session, pieces = 90, perPassage = 45, perWindow = 30, "root")
    // The last piece recorded before each unit of the pieces.
    val reached = mutable.ListBuffer.empty[Long]
    seam.outside { case (Units.PublishPieces, _) => reached += stagedOf(storage, claim).getOrElse(fail("nothing is staged")).last.piece }
    assert(storage.publishProblems(claim, rootRows(claim, outline)))
    val units = seam.units.count(_ == Units.PublishPieces)
    val written = (reached.toList :+ 89L).zip((reached.toList :+ 89L).drop(1)).map((from, to) => to - from)
    assert(units >= 7 && written.forall(count => count >= 1 && 3 * count + 1 <= bounds.documents) && written.sum == 90L, s"$units units wrote $written pieces")
    assert(written.dropRight(1).forall(_ >= 10), s"a unit takes what the bounds admit: $written")
    assertEquals(read(storage, made.session, viewOf(storage, made.session)), outline.content)
    assertEquals((keys(fixture, SearchDocs.words).size, tagCounts(storage, viewOf(storage, made.session).generationId.get)), (90, outline.tagCounts))

    // A second source: its publication ends after the third unit of its pieces, as a process ends.
    val other = source(storage)
    val next = claimed(storage)
    val second = Outline.root(other.session, pieces = 90, perPassage = 45, perWindow = 30, "root")
    seam.within { case (Units.PublishPieces, 3) => throw new Abandoned }
    intercept[Abandoned](storage.publishProblems(next, rootRows(next, second)))
    seam.reset()
    val staged = stagedOf(storage, next).getOrElse(fail("the stopped publication staged nothing"))
    val pieces = keys(fixture, PieceDocs.collection).count(_.startsWith(staged.generation.toString))
    assert(pieces > 20 && pieces < 45 && staged.last.piece == pieces - 1L && staged.step == (pieces - 1) / 30, s"$pieces pieces at step ${staged.step}, last ${staged.last.piece}")
    val again = rootRows(next, second)
    assert(storage.publishProblems(next, again))
    assertEquals(again.asked.toList, List(s"pieces from ${staged.step}"))
    assertEquals(read(storage, other.session, viewOf(storage, other.session)), second.content)
    assertEquals(keys(fixture, SearchDocs.words).size, 180)

    // Under bounds that admit no piece at all the part is refused, and what was recorded before it stays.
    val narrow = beside(fixture, limits = Limits.production.copy(unit = UnitBounds(documents = 40, indexEntries = 12)))
    val third = source(narrow)
    val refused = claimed(narrow)
    val failure = intercept[StorageFailure](narrow.publishProblems(refused, rootRows(refused, Outline.root(third.session, pieces = 4, perPassage = 4, perWindow = 4, "root"))))
    assertEquals((failure.failureClass, failure.state), (StorageFailureClass.UnitTooLarge, Some(UnitBounds.State)))
    val kept = stagedOf(narrow, refused).getOrElse(fail("the refused publication staged nothing"))
    assertEquals((kept.phase, kept.step, kept.last.piece, keys(fixture, PieceDocs.collection).count(_.startsWith(kept.generation.toString)), publishedOf(narrow, third.session)), (StagedPhase.Pieces, 0, -1L, 0, None))
  }}

  private def worker(archive: SessionArchive, of: Config, model: ProblemPassageAnnotator): Worker = ModelFixtures.worker(archive, model, new PublicationFixtures.Vectors, of, new WorkerLog().logger)
  /** The worker's attempts over `archive` until no job waits: each job's accepted work replayed as the rows of its publication. */
  private def drain(archive: SessionArchive, of: Config, model: ProblemPassageAnnotator): Unit = while (worker(archive, of, model).once.unsafeRunSync()) {}
  /** What a reader is shown of a view, with the ids of the passages replaced by their places: rows carry the ids of the runs that wrote them. */
  private def placed(storage: MongoStorage, source: UUID, view: ContentView, reader: String = "a"): Outline.Content = {
    val content = read(storage, source, view, reader)
    content.copy(passages = content.passages.map(passage => passage.copy(id = new UUID(1, passage.ordinal))))
  }

  for (horizon <- List(ProblemRows.metadataHorizonWindows, 2))
  test(s"the worker's publications of a session that grows (metadata horizon $horizon): each append is published as the next version of the root's lineage, from annotations of the windows from its parent's cut on only, and reads, through every page of passages, spans and chunks, as a root of the same revision of another source does, where the open passage's summary and tags change and after it closed; every earlier view reads as when it was published; a version writes the pieces that it holds as its own and no piece that it shares; after each switch and the worker's retirement a search selects exactly the pieces that the published generation holds, no other entry exists, and the lineage's tag counts and the session's generated tags are those pieces' tags") { MongoFixture { fixture =>
    import PublicationFixtures.{long, request, windows, Scripted}
    val of = config.copy(indexing = config.indexing.copy(metadataHorizonWindows = horizon))
    val storage = started(fixture, of = of)
    val model = new Scripted
    val revisions = List(long(150), long(260), long(300, 270))
    val first = storage.ingest("a", request(revisions.head)); drain(storage, of, model)
    val source = MongoContentHooks.headSnapshot(storage, "a", first.sessionId).source
    assertEquals((model.calls.get, jobOf(storage, first.jobId).state), (windows(revisions.head), JobState.Complete))
    val views = mutable.ListBuffer(viewOf(storage, first.sessionId) -> placed(storage, first.sessionId, viewOf(storage, first.sessionId)))
    assert(views.head._2.passages.nonEmpty && views.head._2.chunks.nonEmpty, "the root holds passages and pieces")
    /** What a search reads of the session is what its published generation holds, and nothing else is kept. */
    def searchable(): Unit = {
      val pieces = held(storage, first.sessionId).sorted
      val scope = storage.reading(Published.get(_, first.sessionId)).getOrElse(fail("the source has no scope document"))
      val tags = TagCounts.counted(read(storage, first.sessionId, viewOf(storage, first.sessionId)).chunks.map(_._3))
      assertEquals((keys(fixture, SearchDocs.words).sorted, keys(fixture, SearchDocs.vectors).sorted, selected(fixture, storage).view.mapValues(_.sorted).toMap), (pieces, pieces, Map(first.sessionId -> pieces)))
      assertEquals((tagCounts(storage, scope.lineage), scope.generated, rows(fixture, TagCounts.deltas.collection)), (tags, tags.keys.toVector.sorted(using TextOrder.codePoints), Vector.empty))
    }
    searchable()
    for ((values, revision) <- revisions.zipWithIndex.drop(1)) {
      val asked = model.calls.get
      val job = storage.ingest("a", request(values, Some(source), revision)).jobId; drain(storage, of, model)
      assertEquals(model.calls.get - asked, windows(values) - (windows(revisions(revision - 1)) - 1), "the windows from the parent's cut on")
      val published = viewOf(storage, first.sessionId)
      val incremental = placed(storage, first.sessionId, published)
      assertEquals((published.revision, jobOf(storage, job).state, publications(storage).retirements, rows(fixture, StagedDocs.collection)), (revision + 1, JobState.Complete, 0, Vector.empty))
      searchable()
      views += (published -> incremental)
    }
    // The same revisions published whole, as roots of other sources: what each version has to read as.
    for (((values, revision), (_, incremental)) <- revisions.zipWithIndex.drop(1).zip(views.toList.drop(1))) {
      val whole = storage.ingest("b", request(values)); drain(storage, of, new Scripted)
      assertEquals(incremental, placed(storage, whole.sessionId, viewOf(storage, whole.sessionId), "b"), s"revision ${revision + 1}")
    }
    views.foreach((pin, read) => assertEquals(placed(storage, first.sessionId, pin), read, s"the view of revision ${pin.revision}"))
    // One lineage, the root's, in versions 0, 1 and 2.
    val lineage = views.head._1.generationId.get
    val versions = storage.reading(unit => Generations.versions(unit, lineage, 10).flatMap(version => Generations.get(unit, version.generation)))
    assertEquals((versions.map(of => (of.version, of.lineage, of.revision)), views.map(_._1.generationId).toList), (Vector(0, 1, 2).map(version => (Option(version), lineage, version + 1)), versions.map(of => Option(of.id)).toList))
    // Under a horizon of two windows a version writes again the open passage's pieces of the last windows alone, and
    // writes fewer pieces than it holds; under the default horizon it writes every piece of that passage again while
    // the passage's summary and tags change, and never more than it holds.
    def written(generation: UUID): Int = keys(fixture, PieceDocs.collection).count(_.startsWith(generation.toString))
    assertEquals(written(lineage), versions.head.pieces, "the root wrote every piece it holds")
    versions.tail.foreach(of => assert(if (horizon == 2) written(of.id) < of.pieces else written(of.id) <= of.pieces, s"version ${of.version} wrote ${written(of.id)} of its ${of.pieces} pieces"))
  }}

  test("an incremental version reads as a root through every page: each append's publication continues the published generation as the next version of its lineage, writes the passages, the spans and the pieces from its parent's cut on and, where the passage open at the cut changed its summary and tags, that passage's pieces before the cut again; it reads, through every page of passages, spans and chunks, as its rows say, and every earlier view reads as when it was published; a search selects the pieces that the latest version holds, by the runs of the scope document, the lineage's tag counts and the session's generated tags are those pieces' tags, and after the retirement no other entry exists") { MongoFixture { fixture =>
    val seam = new CaseSeam
    val storage = started(fixture, seam = seam)
    val made = source(storage)
    val first = claimed(storage)
    val root = Outline.root(made.session, pieces = 230, perPassage = 100, perWindow = 50, "root")
    assertEquals(storage.publicationParent(first), None)
    assert(storage.publishProblems(first, rootRows(first, root)))
    val rootView = viewOf(storage, made.session)
    val origin = rootView.generationId.get
    assertEquals((read(storage, made.session, rootView), indexedRevision(storage, first.jobId)), (root.content, Some(1)))

    // The first append: the passage that is open at the root's cut, the second, changes its summary and tags.
    val second = appended(storage, made, 5)
    val next = claimed(storage)
    assertEquals((next.revision, next.jobId == first.jobId, indexedRevision(storage, next.jobId)), (2, false, Some(1)))
    assertEquals(storage.publicationParent(next), Some(PublicationParent(origin, origin, 0, root.cut(next.runId, horizon))))
    val grown = root.continued(pieces = 330, label = "next", relabel = true)
    val written = versionRows(storage, next, grown, root)
    seam.reset()
    assert(storage.publishProblems(next, written))
    assertEquals((written.asked.toList, written.carried.toList, written.rewritten.toList), (List("passages from 0", "pieces from 0"), List(100L, 150L), List((100L, 150L), (150L, 200L))))
    assertEquals(seam.units, Vector(Units.PublishStart, Units.PublishPassages, Units.PublishPieces, Units.PublishSwitch))
    val grownView = viewOf(storage, made.session)
    val version = grownView.generationId.get
    assertEquals((grownView.revision, publishedOf(storage, made.session), indexedRevision(storage, next.jobId)), (2, Some(PublishedGeneration(version, 2, origin, 1)), Some(2)))
    assertEquals((read(storage, made.session, grownView), read(storage, made.session, rootView)), (grown.content, root.content))
    val stored = storage.reading(Generations.get(_, version)).getOrElse(fail("the version is not in the store"))
    assertEquals((stored.format, stored.lineage, stored.version, stored.parent, stored.passages, stored.pieces), (GenerationRows.lineageFormat, origin, Some(1), Some(origin), 4, 330))
    assertEquals(stored.holds, Held(Vector(Run(origin, (0, 0L), (0, 100L)), Run(version, (0, 100L), Points.Open)), Vector(Run(origin, (0, 0L), (0, 1L)), Run(version, (0, 1L), Points.Open)),
      Vector(Run(origin, (0, 0L), (1, 2L)), Run(version, (1, 2L), Points.Open))))
    // What a search reads: the root's pieces before the rewritten ones and the version's from there on.
    def scope: PublishedScope = storage.reading(Published.get(_, made.session)).getOrElse(fail("the source has no scope document"))
    def sorted(tags: Iterable[String]): Vector[String] = tags.toVector.sorted(using TextOrder.codePoints)
    assertEquals((scope.generation, scope.lineage, scope.revision, scope.version, scope.runs, scope.generated), (version, origin, 2, 1, Vector(PieceRun(origin, 0, 100), PieceRun(version, 100, 330)), sorted(grown.tagCounts.keys)))
    assertEquals((tagCounts(storage, origin), rows(fixture, TagCounts.deltas.collection)), (grown.tagCounts, Vector.empty))
    assertEquals(selected(fixture, storage).view.mapValues(_.sorted).toMap, Map(made.session -> held(storage, made.session).sorted))
    // The root's pieces that the version wrote again, and its pieces from the cut on, wait for the retirement.
    assertEquals(rows(fixture, Leftovers.collection).map(Leftovers.entry), Vector[Leftover](Leftover.Range(made.session, origin, 100L, 100L, 230L)))
    assertEquals((keys(fixture, SearchDocs.words).size, keys(fixture, SearchDocs.vectors).size, publications(storage).retirements), (230 + 230, 230 + 230, 1))
    storage.retire(next)
    assertEquals((keys(fixture, SearchDocs.words).sorted, keys(fixture, SearchDocs.vectors).sorted, publications(storage).retirements), (held(storage, made.session).sorted, held(storage, made.session).sorted, 0))
    assertEquals((keys(fixture, PieceDocs.collection).size, read(storage, made.session, rootView), read(storage, made.session, grownView)), (230 + 230, root.content, grown.content))

    // The second append: the passage that is open at the version's cut keeps its summary and tags, and no piece
    // before the cut is written again.
    appended(storage, second, 7)
    val last = claimed(storage)
    val more = grown.continued(pieces = 400, label = "third", relabel = false)
    val further = versionRows(storage, last, more, grown)
    assertEquals(further.parent.map(parent => (parent.generation, parent.lineage, parent.version)), Some((version, origin, 1)))
    assert(storage.publishProblems(last, further))
    assertEquals((further.carried.toList, further.rewritten.toList), (List(200L, 250L), Nil))
    val moreView = viewOf(storage, made.session)
    val latest = moreView.generationId.get
    assertEquals(publishedOf(storage, made.session), Some(PublishedGeneration(latest, 3, origin, 2)))
    assertEquals((read(storage, made.session, moreView), read(storage, made.session, grownView), read(storage, made.session, rootView)), (more.content, grown.content, root.content))
    assertEquals(storage.reading(Generations.get(_, latest)).map(_.holds), Some(Held(Vector(Run(origin, (0, 0L), (0, 100L)), Run(version, (0, 100L), (0, 300L)), Run(latest, (0, 300L), Points.Open)),
      Vector(Run(origin, (0, 0L), (0, 1L)), Run(version, (0, 1L), (0, 2L)), Run(latest, (0, 2L), Points.Open)),
      Vector(Run(origin, (0, 0L), (1, 2L)), Run(version, (1, 2L), (2, 2L)), Run(latest, (2, 2L), Points.Open)))))
    assertEquals((scope.runs, scope.generated, tagCounts(storage, origin)), (Vector(PieceRun(origin, 0, 100), PieceRun(version, 100, 300), PieceRun(latest, 300, 400)), sorted(more.tagCounts.keys), more.tagCounts))
    assertEquals(rows(fixture, Leftovers.collection).map(Leftovers.entry), Vector[Leftover](Leftover.Range(made.session, version, 300L, 300L, 330L)))
    assertEquals(selected(fixture, storage).view.mapValues(_.sorted).toMap, Map(made.session -> held(storage, made.session).sorted))
    storage.maintenance.retire.unsafeRunSync()
    assertEquals((keys(fixture, SearchDocs.words).sorted, keys(fixture, SearchDocs.vectors).sorted, rows(fixture, Leftovers.collection)), (held(storage, made.session).sorted, held(storage, made.session).sorted, Vector.empty))
    assertEquals(storage.reading(Generations.versions(_, origin, 10)).map(of => (of.version, of.generation)), Vector((0, origin), (1, version), (2, latest)))
    assertEquals((read(storage, made.session, moreView), read(storage, made.session, grownView), read(storage, made.session, rootView)), (more.content, grown.content, root.content))
  }}

  test("a root that replaces a lineage leaves the lineage to a retirement: a revision that replaces its source's content has no parent and is published as a root of a lineage of its own; a search selects its pieces alone from the switch on, and the session's generated tags and its lineage's counts are its pieces' tags; the retirement removes what made the replaced lineage's pieces searchable, version by version, and its tag counts, in units of at most the bound, each of which moves its entry on, so that a pass that ends between two units is completed by the next; a second pass changes nothing; the replaced generations stay views and read as when they were published") { MongoFixture { fixture =>
    val seam = new CaseSeam
    val storage = started(fixture, limits = Limits.production.copy(publications = PublicationLimits.production.copy(maintenanceRows = 40)), seam = seam)
    val made = source(storage)
    val first = claimed(storage)
    val root = Outline.root(made.session, pieces = 90, perPassage = 30, perWindow = 30, "old")
    assert(storage.publishProblems(first, rootRows(first, root)))
    val rootView = viewOf(storage, made.session)
    val second = appended(storage, made, 5)
    val next = claimed(storage)
    val grown = root.continued(pieces = 150, label = "grown", relabel = true)
    assert(storage.publishProblems(next, versionRows(storage, next, grown, root)))
    storage.retire(next)
    val grownView = viewOf(storage, made.session)
    val (origin, version) = (rootView.generationId.get, grownView.generationId.get)
    val before = held(storage, made.session).sorted
    assertEquals((keys(fixture, SearchDocs.words).sorted, before.size), (before, 150))

    // A revision that replaces the content: its publication has no parent.
    replaced(storage, second)
    val last = claimed(storage)
    assertEquals((last.revision, storage.publicationParent(last)), (3, None))
    val other = Outline.root(made.session, pieces = 20, perPassage = 10, perWindow = 10, "new")
    assert(storage.publishProblems(last, rootRows(last, other)))
    val otherView = viewOf(storage, made.session)
    val replacing = otherView.generationId.get
    assertEquals(publishedOf(storage, made.session), Some(PublishedGeneration(replacing, 3, replacing, 0)))
    val scope = storage.reading(Published.get(_, made.session)).getOrElse(fail("the source has no scope document"))
    assertEquals((scope.runs, scope.lineage, scope.version, scope.generated), (Vector(PieceRun(replacing, 0, 20)), replacing, 0, other.tagCounts.keys.toVector.sorted(using TextOrder.codePoints)))
    assertEquals((tagCounts(storage, replacing), tagCounts(storage, origin)), (other.tagCounts, grown.tagCounts))
    assertEquals(selected(fixture, storage).view.mapValues(_.sorted).toMap, Map(made.session -> held(storage, made.session).sorted))
    assertEquals((rows(fixture, Leftovers.collection).map(Leftovers.entry), keys(fixture, SearchDocs.words).size), (Vector[Leftover](Leftover.Lineage(made.session, origin, 0)), 150 + 20))

    // The retirement of the port, ended in its third unit, as a process ends: the units before it stay. The first
    // took the 30 entries that the root still had and moved the entry on to the version; the second took 40 of the
    // version's 120 and left the entry at the version.
    seam.within { case (Units.Retire, 2) => throw new Abandoned }
    intercept[Abandoned](storage.retire(last))
    seam.reset()
    assertEquals((keys(fixture, SearchDocs.words).size, keys(fixture, SearchDocs.vectors).size, rows(fixture, Leftovers.collection).map(Leftovers.entry)), (170 - 30 - 40, 170 - 30 - 40, Vector[Leftover](Leftover.Lineage(made.session, origin, 1))))
    // A reader of the replaced views beside a unit of the retirement, in another process, and after it, reads them whole.
    val reader = this.beside(fixture)
    var beside = Option.empty[Outline.Content]
    seam.within { case (Units.Retire, 1) => beside = Some(read(reader, made.session, grownView)) }
    storage.maintenance.retire.unsafeRunSync()
    val units = seam.units.count(_ == Units.Retire)
    seam.reset()
    assertEquals((beside, read(storage, made.session, grownView), read(storage, made.session, rootView), read(storage, made.session, otherView)), (Some(grown.content), grown.content, root.content, other.content))
    assertEquals((keys(fixture, SearchDocs.words).sorted, keys(fixture, SearchDocs.vectors).sorted), (held(storage, made.session).sorted, held(storage, made.session).sorted))
    assertEquals((tagCounts(storage, origin), tagCounts(storage, replacing), rows(fixture, Leftovers.collection), publications(storage).retirements), (Map.empty[String, Long], other.tagCounts, Vector.empty, 0))
    // The version's 80 entries that were left in two units of 40 keys, the unit that finds the version done and moves
    // the entry on, and the unit that finds no further version, removes the lineage's tag counts and its entry.
    assertEquals(units, 4)
    assertEquals(keys(fixture, PieceDocs.collection).size, 90 + 120 + 20, "the pieces of the replaced generations stay")
    assertEquals(storage.reading(Generations.versions(_, origin, 10)).map(of => (of.version, of.generation)), Vector((0, origin), (1, version)))
    // A second pass changes nothing.
    val head = storage.reading(_.head)
    storage.retire(last); storage.maintenance.retire.unsafeRunSync(); storage.maintenance.sweepStaged.unsafeRunSync()
    assertEquals(storage.reading(_.head), head)
    // The parent of the next append's publication is the published root, while it is in a current format and no
    // rebuild has retired it; a retired generation is no view either.
    storage.ingest("a", PublicationFixtures.request(PublicationFixtures.passages(4), Some(made.identity), 3))
    val later = claimed(storage)
    def parent: Option[(UUID, UUID, Int)] = storage.publicationParent(later).map(found => (found.generation, found.lineage, found.version))
    assertEquals((later.revision, parent), (4, Some((replacing, replacing, 0))))
    publications(storage).leftover(replacing)(assertEquals((parent, code(storage.passages("a", made.session, 0, 10, Some(otherView)))), (None, "unavailable")))
    assertEquals(parent, Some((replacing, replacing, 0)))
    publications(storage).retire(replacing)
    assertEquals((parent, code(storage.passages("a", made.session, 0, 10, Some(otherView))), code(storage.passageSpans("a", made.session, other.id(0), 0, 10, Some(otherView)))), (None, "indexed-view-retired", "indexed-view-retired"))
    assertEquals(storage.reading(Published.get(_, made.session)).map(scope => (scope.retired, scope.current)), Some((true, true)))
  }}

  test("the fixture's stored publication is a published generation as a switch leaves one: version 0 of a lineage of its own without passages and without a cut, so it is no parent; its chunks are read through the page of a generation's chunks and found by what a search reads, with their words, their vectors, the lineage's tag counts and the scope document; its job is Complete; and where it replaces a lineage the entry of that lineage is completed at once") { MongoFixture { fixture =>
    val storage = started(fixture)
    val made = source(storage)
    val first = claimed(storage)
    val root = Outline.root(made.session, pieces = 12, perPassage = 4, perWindow = 6, "root")
    assert(storage.publishProblems(first, rootRows(first, root)))
    val rootView = viewOf(storage, made.session)
    appended(storage, made, 5)
    val next = claimed(storage)
    def chunk(ordinal: Int, tags: List[String]): IndexedChunk = IndexedChunk(chronicle.api.Chunk(UUID.randomUUID(), made.session, s"stored text $ordinal", s"stored summary $ordinal", tags, Nil, 0.0), List(1.0, ordinal.toDouble, 0.5))
    val chunks = List(chunk(0, List("one", "both")), chunk(1, List("both", "")), chunk(2, Nil))
    publications(storage).storePublication(next, chunks)
    val view = viewOf(storage, made.session)
    val generation = view.generationId.get
    assertEquals((view.revision, publishedOf(storage, made.session), jobOf(storage, next.jobId).state, indexedRevision(storage, next.jobId)), (2, Some(PublishedGeneration(generation, 2, generation, 0)), JobState.Complete, Some(2)))
    assertEquals(read(storage, made.session, view), Outline.Content(Nil, Nil, chunks.map(of => (of.chunk.text, of.chunk.summary, of.chunk.tags))))
    assertEquals(storage.passages("a", made.session, 0, 10, Some(view)).format, chronicle.api.PassageFormat.ContextAwareProblems)
    val scope = storage.reading(Published.get(_, made.session)).getOrElse(fail("the source has no scope document"))
    assertEquals((scope.generation, scope.lineage, scope.version, scope.revision, scope.runs, scope.generated, scope.metadata), (generation, generation, 0, 2, Vector(PieceRun(generation, 0, 3)), Vector("", "both", "one"), Vector("synthetic")))
    assertEquals(tagCounts(storage, generation), Map("one" -> 1L, "both" -> 2L, "" -> 1L))
    // The replaced lineage is retired at once: what a search reads is the stored chunks alone.
    val expected = (0 until 3).map(PieceDocs.key(generation, _)).toVector
    assertEquals((keys(fixture, SearchDocs.words).sorted, keys(fixture, SearchDocs.vectors).sorted, publications(storage).retirements, tagCounts(storage, rootView.generationId.get)), (expected, expected, 0, Map.empty[String, Long]))
    assertEquals(rows(fixture, SearchDocs.vectors).map(document => SearchDocs.vector(ponygirls.mongodb.Stored(SearchDocs.vectors.name, document))).toSet, chunks.map(_.vector.map(_.toFloat.toDouble).toVector).toSet)
    assertEquals(selected(fixture, storage), Map(made.session -> expected))
    // It has no cut: a later revision's publication has no parent.
    appended(storage, made.copy(revision = 2), 7)
    assertEquals(storage.publicationParent(claimed(storage)), None)
    assertEquals(read(storage, made.session, rootView), root.content)
    // A stored publication that is refused has written nothing.
    def searchable: List[Vector[String]] = List(PieceDocs.collection, SearchDocs.words, SearchDocs.vectors).map(keys(fixture, _).sorted)
    val before = (searchable, head(storage))
    assertEquals((code(publications(storage).storePublication(first, chunks)), searchable, head(storage)), ("test", before._1, before._2))
  }}

  test("a stored cut that this storage does not write is the store's stored-row to the publication that asks for its parent, whether it is no JSON, JSON of another shape, a cut that the rule of a cut refuses or one with a value that cannot be read as what it stands for, and it is never a parent") { MongoFixture { fixture =>
    val storage = started(fixture)
    val made = source(storage)
    val first = claimed(storage)
    val root = Outline.root(made.session, pieces = 12, perPassage = 4, perWindow = 6, "root")
    assert(storage.publishProblems(first, rootRows(first, root)))
    val generation = viewOf(storage, made.session).generationId.get
    appended(storage, made, 5)
    val next = claimed(storage)
    val kept = storage.reading(GenerationDocs.cut(_, generation)).getOrElse(fail("the root has a cut"))
    def stored(cut: String): Unit = storage.writing { unit => GenerationDocs.collection.in(unit).update(com.mongodb.client.model.Filters.eq("_id", generation.toString), ponygirls.mongodb.Doc("$set" -> ponygirls.mongodb.Doc("cut" -> ponygirls.mongodb.Doc.text(cut)))); () }
    def asked(): String = try { storage.publicationParent(next).fold("no parent")(parent => s"the parent ${parent.generation}") } catch {
      case refused: DomainError => s"refused ${refused.code}"
      case error: Throwable if StorageFailure.classOf(error).nonEmpty => s"${StorageFailure.classOf(error).get} ${StorageFailure.state(error).getOrElse("")}"
      case error: RuntimeException => s"raised ${error.getClass.getName}"
    }
    assertEquals(asked(), s"the parent $generation")
    // The cut as it was written, but for the id of the passage that is open at it, which is no id.
    val unnamed = io.circe.parser.parse(kept).toOption.flatMap(_.hcursor.downField("state").downField("open").downField("passage").downField("id").set(io.circe.Json.fromString("not-a-uuid")).top)
      .getOrElse(fail("the root's cut has an open passage")).noSpaces
    List("no json", """{"window":"first"}""", """{"window":1,"horizon":1,"state":{},"context":0,"validation":{},"firstPieces":[0]}""", kept.replace("\"firstPieces\":[", "\"firstPieces\":[7,"), unnamed).foreach { cut =>
      stored(cut)
      assertEquals(asked(), "Fault stored-row", cut)
    }
    stored(kept)
    assertEquals(asked(), s"the parent $generation")
  }}

  test("two processes publish one job: the process whose switch had taken its state when the other published is refused for the other writer, and nothing of its switch exists; made again it finds the job published and publishes nothing; the job is published once, whole") { MongoFixture { fixture =>
    val (storage, gate) = gated(fixture)
    val other = beside(fixture)
    val made = source(storage)
    val claim = claimed(storage)
    val outline = Outline.root(made.session, pieces = 40, perPassage = 8, perWindow = 10, "root")
    val once = new AtomicBoolean(true)
    var meanwhile = Option.empty[Boolean]
    gate.inside = name => if (name == Units.PublishSwitch && once.getAndSet(false)) meanwhile = Some(other.publishProblems(claim, rootRows(claim, outline)))
    assertEquals(tried(storage.publishProblems(claim, rootRows(claim, outline))), Left(StorageFailureClass.ConflictWithWriter))
    assertEquals(meanwhile, Some(true), "the other process continued the staged generation and switched to it")
    val view = viewOf(storage, made.session)
    assertEquals((rows(fixture, GenerationDocs.collection).size, jobOf(storage, claim.jobId).state, stagedOf(storage, claim), read(storage, made.session, view)), (1, JobState.Complete, None, outline.content))
    assertEquals((keys(fixture, SearchDocs.words).sorted, keys(fixture, PieceDocs.collection).sorted), (held(storage, made.session).sorted, held(storage, made.session).sorted))
    val before = head(storage)
    assertEquals((tried(storage.publishProblems(claim, rootRows(claim, outline))), tried(other.publishProblems(claim, rootRows(claim, outline))), head(storage), viewOf(storage, made.session)), (Right(false), Right(false), before, view))
  }}

  test("a claim whose lease ends between two units of a part records nothing further and publishes nothing: it answers false, what it recorded stays staged for its run and is no view; the job's next claim, of the same run, continues from the step that the store kept and publishes that generation; the first claim made again publishes nothing and writes nothing") { MongoFixture { fixture =>
    val seam = new CaseSeam
    val storage = started(fixture, limits = Limits.production.copy(unit = UnitBounds(documents = 40, indexEntries = 400)), seam = seam)
    val made = source(storage)
    val claim = claimed(storage)
    val outline = Outline.root(made.session, pieces = 90, perPassage = 45, perWindow = 30, "root")
    // The lease ends before the third unit of the pieces.
    seam.outside { case (Units.PublishPieces, 2) => lapse(storage, claim.jobId) }
    val first = rootRows(claim, outline)
    assertEquals(tried(storage.publishProblems(claim, first)), Right(false))
    seam.reset()
    val staged = stagedOf(storage, claim).getOrElse(fail("the parts that were recorded stay staged"))
    val recorded = keys(fixture, PieceDocs.collection).size
    assert(recorded > 0 && recorded < 90 && staged.last.piece == recorded - 1L && staged.step == (recorded - 1) / 30, s"$recorded pieces at step ${staged.step}")
    assertEquals((publishedOf(storage, made.session), jobOf(storage, claim.jobId).state, code(storage.passages("a", made.session, 0, 10, Some(ContentView(1, Some(staged.generation))))), selected(fixture, storage)),
      (None, JobState.Running, "not-found", Map.empty[UUID, Vector[String]]))
    val before = head(storage)
    assertEquals((tried(storage.publishProblems(claim, rootRows(claim, outline))), head(storage)), (Right(false), before), "the first claim, whose lease has ended")
    val next = claimed(storage)
    assertEquals((next.jobId, next.runId, next.fence > claim.fence), (claim.jobId, claim.runId, true))
    val again = rootRows(next, outline)
    assert(storage.publishProblems(next, again))
    assertEquals((again.asked.toList, viewOf(storage, made.session), read(storage, made.session, viewOf(storage, made.session))), (List(s"pieces from ${staged.step}"), ContentView(1, Some(staged.generation)), outline.content))
    assertEquals((keys(fixture, PieceDocs.collection).size, keys(fixture, SearchDocs.words).size), (90, 90))
    val after = head(storage)
    assertEquals((tried(storage.publishProblems(claim, rootRows(claim, outline))), tried(storage.publishProblems(next, rootRows(next, outline))), head(storage)), (Right(false), Right(false), after))
  }}

  test("a lease that ends inside the switch's unit leaves nothing of it: the unit judges the claim current by its reading of the store's clock, its last statement, which completes the job, finds the lease ended by the server's clock and writes nothing, and the unit is given up; the publication answers false, nothing is published, the job is Running as it was and the generation stays staged for its run, whose next claim switches to it and asks for no row") { MongoFixture { fixture =>
    val (storage, gate) = gated(fixture)
    val other = beside(fixture)
    val made = source(storage)
    val claim = claimed(storage)
    val outline = Outline.root(made.session, pieces = 40, perPassage = 8, perWindow = 10, "root")
    val judged = new AtomicReference(Option.empty[Instant])
    var leased = Option.empty[StoredJob]
    // The lease is made short once every part is recorded, and the switch's unit, which has read the store's clock,
    // goes on once that clock, as another process reads it, has passed the lease's end. Nobody writes meanwhile.
    gate.before = name => if (name == Units.PublishSwitch && leased.isEmpty) {
      val end = now(storage).plusSeconds(3)
      planted(storage, claim.jobId)(_.copy(until = Some(end)))
      leased = Some(jobOf(storage, claim.jobId))
    }
    gate.timed = Some((name, read) => if (name == Units.PublishSwitch && judged.compareAndSet(None, Some(read))) while (!now(other).isAfter(leased.get.until.get)) Thread.sleep(50))
    val before = (security(storage), keys(fixture, GenerationDocs.collection))
    val answered = try tried(storage.publishProblems(claim, rootRows(claim, outline))) finally { gate.timed = None; gate.before = _ => () }
    assert(judged.get.exists(_.isBefore(leased.get.until.get)), s"the switch's unit read the store's clock, ${judged.get}, before the lease's end, ${leased.get.until}")
    assertEquals(answered, Right(false))
    val staged = stagedOf(storage, claim).getOrElse(fail("the generation stays staged"))
    assertEquals((jobOf(storage, claim.jobId), publishedOf(storage, made.session), rows(fixture, Published.collection), rows(fixture, TagCounts.counts.collection), security(storage)),
      (leased.get, None, Vector.empty, Vector.empty, before._1))
    assertEquals((staged.step, staged.counts.map(_.steps), rows(fixture, TagCounts.deltas.collection).size, storage.reading(Generations.get(_, staged.generation)).map(_.version)), (5, Some(5), outline.tagCounts.size, Some(None)))
    val next = claimed(storage)
    val again = rootRows(next, outline)
    assert(storage.publishProblems(next, again))
    assertEquals((again.asked.toList, viewOf(storage, made.session), read(storage, made.session, viewOf(storage, made.session)), jobOf(storage, claim.jobId).state),
      (Nil, ContentView(1, Some(staged.generation)), outline.content, JobState.Complete))
  }}

  test("a claim whose job ended superseded, and a claim of a run that another run replaced under the same fence, publish nothing: each answers false at its start and at a unit of a part, and writes nothing; the new run's publication deletes what the old run staged, which advances the security epoch by one, removes its recorded parts and publishes a root of its own") { MongoFixture { fixture =>
    val seam = new CaseSeam
    val storage = started(fixture, limits = Limits.production.copy(unit = UnitBounds(documents = 40, indexEntries = 400)), seam = seam)
    val outline = (session: UUID) => Outline.root(session, pieces = 90, perPassage = 45, perWindow = 30, "root")
    // A job that ends superseded before the third unit of its pieces, as a newer head's claim ends it.
    val ended = source(storage)
    val superseded = claimed(storage)
    seam.outside { case (Units.PublishPieces, 2) => planted(storage, superseded.jobId)(_.superseded) }
    assertEquals(tried(storage.publishProblems(superseded, rootRows(superseded, outline(ended.session)))), Right(false), "at a unit of a part")
    seam.reset()
    val left = (head(storage), keys(fixture, PieceDocs.collection).size)
    assertEquals((tried(storage.publishProblems(superseded, rootRows(superseded, outline(ended.session)))), head(storage), keys(fixture, PieceDocs.collection).size, publishedOf(storage, ended.session)),
      (Right(false), left._1, left._2, None), "at its start")
    assert(left._2 > 0 && left._2 < 90, s"${left._2} pieces")

    // A job whose run is replaced before the third unit of its pieces: Running under the same fence, of another run.
    val made = source(storage)
    val claim = claimed(storage)
    val run = UUID.randomUUID()
    seam.outside { case (Units.PublishPieces, 2) => planted(storage, claim.jobId)(_.copy(run = run)) }
    assertEquals(tried(storage.publishProblems(claim, rootRows(claim, outline(made.session)))), Right(false), "at a unit of a part")
    seam.reset()
    val old = stagedOf(storage, claim).getOrElse(fail("what the old run staged stays until the new run's start"))
    val kept = (head(storage), keys(fixture, PieceDocs.collection).count(_.startsWith(old.generation.toString)))
    assertEquals((tried(storage.publishProblems(claim, rootRows(claim, outline(made.session)))), head(storage)), (Right(false), kept._1), "at its start")
    assert(kept._2 > 0 && kept._2 < 90, s"${kept._2} pieces")
    // The new run's claim: the lease is ended, and the job is taken again with the run it has now.
    lapse(storage, claim.jobId)
    val next = claimed(storage)
    assertEquals((next.jobId, next.runId), (claim.jobId, run))
    val epoch = security(storage)
    val written = rootRows(next, outline(made.session))
    assert(storage.publishProblems(next, written))
    val view = viewOf(storage, made.session)
    assertEquals((written.asked.toList, security(storage) - epoch, view.generationId.contains(old.generation), read(storage, made.session, view)), (List("passages from 0", "pieces from 0"), 1L, false, outline(made.session).content))
    assertEquals((storage.reading(Generations.get(_, old.generation)), stagedOf(storage, claim), rows(fixture, Leftovers.collection)), (None, None, Vector.empty))
    List(PieceDocs.collection, SearchDocs.words, SearchDocs.vectors, PassageDocs.collection, SpanDocs.collection, TagCounts.deltas.collection).foreach(collection =>
      assertEquals(keys(fixture, collection).count(_.startsWith(old.generation.toString)), 0, s"${collection.name} of the old run's staged generation"))
    assertEquals(keys(fixture, SearchDocs.words).count(_.startsWith(view.generationId.get.toString)), 90)
  }}

  test("a publication that meets a published generation of a newer revision at its switch publishes nothing and its job ends superseded: it answers false, the newer generation stays the source's published one, the job is Failed as superseded, and its staged generation, which is no view, is left to the maintenance, whose sweep deletes it with one step of the security epoch and removes its recorded parts; the claim made again answers false and writes nothing") { MongoFixture { fixture =>
    val seam = new CaseSeam
    val storage = started(fixture, seam = seam)
    val made = source(storage)
    val claim = claimed(storage)
    val outline = Outline.root(made.session, pieces = 40, perPassage = 8, perWindow = 10, "root")
    var newer = Option.empty[UUID]
    // Between the last part and the switch a newer revision is stored and its job publishes: what a job that its
    // owner retries after a newer revision was published meets (the retry is the account plane's). Here the older
    // job's document is set aside while the newer job is claimed and published, and put back as it was.
    seam.outside { case (Units.PublishSwitch, 0) =>
      val kept = jobOf(storage, claim.jobId)
      planted(storage, claim.jobId)(_.copy(state = JobState.Complete, until = None))
      appended(storage, made, 5)
      val head = claimed(storage)
      assertEquals(head.revision, 2)
      publications(storage).storePublication(head, Nil)
      planted(storage, claim.jobId)(_ => kept)
      newer = viewOf(storage, made.session).generationId
      assertEquals((viewOf(storage, made.session).revision, jobOf(storage, claim.jobId).state), (2, JobState.Running))
    }
    assertEquals(tried(storage.publishProblems(claim, rootRows(claim, outline))), Right(false))
    seam.reset()
    val job = jobOf(storage, claim.jobId)
    assertEquals((job.state, job.error, job.until, viewOf(storage, made.session), newer.nonEmpty), (JobState.Failed, Some(Jobs.supersededRevision), None, ContentView(2, newer), true))
    val staged = stagedOf(storage, claim).getOrElse(fail("the staged generation is left to the sweep"))
    assertEquals((staged.abandoned, code(storage.passages("a", made.session, 0, 10, Some(ContentView(1, Some(staged.generation))))), keys(fixture, PieceDocs.collection).size), (false, "not-found", 40))
    val before = head(storage)
    assertEquals((tried(storage.publishProblems(claim, rootRows(claim, outline))), head(storage)), (Right(false), before), "the claim made again")
    val epoch = security(storage)
    storage.maintenance.sweepStaged.unsafeRunSync()
    assertEquals((security(storage) - epoch, stagedOf(storage, claim), storage.reading(Generations.get(_, staged.generation)), rows(fixture, Leftovers.collection), viewOf(storage, made.session)),
      (1L, None, None, Vector.empty, ContentView(2, newer)))
    List(PieceDocs.collection, SearchDocs.words, SearchDocs.vectors, PassageDocs.collection, SpanDocs.collection, TagCounts.deltas.collection).foreach(collection => assertEquals(keys(fixture, collection), Vector.empty, collection.name))
  }}

  test("a version whose parent is no longer the source's published generation at its switch publishes nothing and its staged generation is abandoned: it answers false, the job stays Running under its claim, the generation that took the parent's place stays published, and the abandoned one is no view and no run's to continue; the job's next attempt, which finds no parent, deletes it at its start with one step of the security epoch, removes its recorded parts and publishes a root, whole") { MongoFixture { fixture =>
    val seam = new CaseSeam
    val storage = started(fixture, seam = seam)
    val made = source(storage)
    val first = claimed(storage)
    val root = Outline.root(made.session, pieces = 60, perPassage = 20, perWindow = 20, "root")
    assert(storage.publishProblems(first, rootRows(first, root)))
    val parent = viewOf(storage, made.session)
    appended(storage, made, 5)
    val claim = claimed(storage)
    val written = versionRows(storage, claim, root.continued(pieces = 100, label = "next", relabel = true), root)
    assertEquals(written.parent.map(_.generation), parent.generationId)
    var placed = Option.empty[UUID]
    // Between the version's last part and its switch another generation takes the parent's place, as a rebuild's
    // root would: the fixture's stored publication, with the claim's job put back as it was.
    seam.outside { case (Units.PublishSwitch, 0) =>
      val kept = jobOf(storage, claim.jobId)
      publications(storage).storePublication(claim, Nil)
      planted(storage, claim.jobId)(_ => kept)
      placed = viewOf(storage, made.session).generationId
      assertEquals((placed.nonEmpty, placed == parent.generationId), (true, false), "another generation is the source's published one")
    }
    assertEquals(tried(storage.publishProblems(claim, written)), Right(false))
    seam.reset()
    val abandoned = stagedOf(storage, claim).getOrElse(fail("the abandoned generation stays until the job's next start"))
    assertEquals((abandoned.abandoned, abandoned.parent, publications(storage).staged(claim.jobId), jobOf(storage, claim.jobId).state, viewOf(storage, made.session)),
      (true, parent.generationId, None, JobState.Running, ContentView(2, placed)))
    assertEquals(code(storage.passages("a", made.session, 0, 10, Some(ContentView(2, Some(abandoned.generation))))), "not-found")
    assert(keys(fixture, PieceDocs.collection).exists(_.startsWith(abandoned.generation.toString)) && storage.reading(Generations.get(_, abandoned.generation)).exists(_.version.isEmpty))
    // The lease ends and the job is claimed again: the generation in the parent's place has no cut, so it is no parent.
    lapse(storage, claim.jobId)
    val next = claimed(storage)
    assertEquals((next.jobId, next.runId, storage.publicationParent(next)), (claim.jobId, claim.runId, None))
    val whole = Outline.root(made.session, pieces = 100, perPassage = 20, perWindow = 20, "whole")
    val epoch = security(storage)
    val again = rootRows(next, whole)
    assert(storage.publishProblems(next, again))
    storage.retire(next)
    val view = viewOf(storage, made.session)
    assertEquals((again.asked.toList, security(storage) - epoch, jobOf(storage, next.jobId).state, stagedOf(storage, next), rows(fixture, Leftovers.collection)),
      (List("passages from 0", "pieces from 0"), 1L, JobState.Complete, None, Vector.empty))
    assertEquals((storage.reading(Generations.get(_, abandoned.generation)), keys(fixture, PieceDocs.collection).count(_.startsWith(abandoned.generation.toString))), (None, 0))
    assertEquals((publishedOf(storage, made.session), read(storage, made.session, view), read(storage, made.session, parent)), (Some(PublishedGeneration(view.generationId.get, 2, view.generationId.get, 0)), whole.content, root.content))
    assertEquals((keys(fixture, SearchDocs.words).sorted, selected(fixture, storage).view.mapValues(_.sorted).toMap), (held(storage, made.session).sorted, Map(made.session -> held(storage, made.session).sorted)))
  }}

  for ((by, retiring) <- List[(String, (MongoStorage, Claim) => Unit)]("retire of the port" -> ((storage, claim) => storage.retire(claim)), "the maintenance's retire" -> ((storage, _) => storage.maintenance.retire.unsafeRunSync())))
  test(s"a version whose parent a root replaced while its publication was under way reads nothing of a retired lineage and publishes nothing: before its read of the parent's pieces another job of the source switches to a root and $by removes what made the parent's pieces searchable, their vectors among it; the read, its claim current and its lease intact, finds in its own state that the parent is no longer published and stops the parts; the switch answers false and abandons the staged generation, the job stays Running under its claim, nothing of the version is published or held by a version, and a reader reads the root") { MongoFixture { fixture =>
    val storage = started(fixture)
    val made = source(storage)
    // The first job publishes the parent, a root; its claim is kept: it publishes the replacing root below.
    val first = claimed(storage)
    val root = Outline.root(made.session, pieces = 60, perPassage = 20, perWindow = 20, "root")
    assert(storage.publishProblems(first, rootRows(first, root)))
    val parent = viewOf(storage, made.session)
    appended(storage, made, 5)
    val claim = claimed(storage)
    val written = versionRows(storage, claim, root.continued(pieces = 100, label = "next", relabel = true), root)
    val other = Outline.root(made.session, pieces = 12, perPassage = 4, perWindow = 6, "other")
    val once = new AtomicBoolean(true)
    // Before the version's read of the pieces that it writes again: another job of the source publishes a root, by
    // the port's own switch, and the retirement of the replaced lineage runs. No operation of a port has a second
    // job of one source and profile claimed beside a current claim on this store: the first job's document is made
    // Running again by the case, under the claim it had.
    written.beforeMembers = () => if (once.getAndSet(false)) {
      val end = now(storage).plusSeconds(300)
      planted(storage, first.jobId)(_.copy(state = JobState.Running, until = Some(end)))
      assertEquals(tried(storage.publishProblems(first, rootRows(first, other))), Right(true), "the other job's root switch")
      assertEquals((viewOf(storage, made.session).generationId == parent.generationId, publications(storage).retirements), (false, 1))
      retiring(storage, first)
      assertEquals((publications(storage).retirements, keys(fixture, SearchDocs.vectors).count(_.startsWith(parent.generationId.get.toString)), tagCounts(storage, parent.generationId.get)), (0, 0, Map.empty[String, Long]),
        "the vectors of the parent's pieces are gone")
      val job = jobOf(storage, claim.jobId)
      assertEquals((job.state, job.until.exists(_.isAfter(now(storage)))), (JobState.Running, true), "the version's claim is current and its lease intact")
    }
    assertEquals(tried(storage.publishProblems(claim, written)), Right(false))
    assertEquals((once.get, written.carried.toList, written.rewritten.toList), (false, List(20L), Nil), "the rows had asked for the parent's pieces, and were given none")
    val replacing = viewOf(storage, made.session)
    val staged = stagedOf(storage, claim).getOrElse(fail("the abandoned generation stays until the job's next start"))
    assertEquals((staged.abandoned, staged.last.piece, jobOf(storage, claim.jobId).state, replacing.revision, read(storage, made.session, replacing)), (true, -1L, JobState.Running, 1, other.content))
    assertEquals((storage.reading(Generations.versions(_, parent.generationId.get, 10)).map(_.version), keys(fixture, PieceDocs.collection).count(_.startsWith(staged.generation.toString))), (Vector(0), 0))
    assertEquals((keys(fixture, SearchDocs.words).sorted, read(storage, made.session, parent)), (held(storage, made.session).sorted, root.content))
  }}

  for ((place, at) <- List("its start" -> (Units.PublishStart, 0), "its part of the passages" -> (Units.PublishPassages, 0), "a unit of its pieces" -> (Units.PublishPieces, 2), "its switch" -> (Units.PublishSwitch, 0)))
  test(s"a unit of a publication writes only on the staged generation as its call holds it: of two calls of one claim, the one that is held before $place answers false when it is let go; it records nothing more and nothing is published by it, and no row is written twice; the other call publishes, whole") { MongoFixture { fixture =>
    val seam = new CaseSeam
    val storage = started(fixture, limits = Limits.production.copy(unit = UnitBounds(documents = 40, indexEntries = 400)), seam = seam)
    val made = source(storage)
    val claim = claimed(storage)
    val outline = Outline.root(made.session, pieces = 90, perPassage = 45, perWindow = 30, "root")
    var other = Option.empty[Either[StorageFailureClass, Boolean]]
    seam.outside { case `at` => other = Some(tried(storage.publishProblems(claim, rootRows(claim, outline)))) }
    assertEquals((tried(storage.publishProblems(claim, rootRows(claim, outline))), other), (Right(false), Some(Right(true))))
    seam.reset()
    val view = viewOf(storage, made.session)
    assertEquals((read(storage, made.session, view), rows(fixture, GenerationDocs.collection).size, jobOf(storage, claim.jobId).state, stagedOf(storage, claim)), (outline.content, 1, JobState.Complete, None))
    assertEquals((keys(fixture, PieceDocs.collection).sorted, keys(fixture, SearchDocs.words).sorted, keys(fixture, PassageDocs.collection).size, keys(fixture, SpanDocs.collection).size, tagCounts(storage, view.generationId.get)),
      (held(storage, made.session).sorted, held(storage, made.session).sorted, 2, 6, outline.tagCounts))
  }}

  test("discarded embedding parts make a publication write its staged pieces again: a call that is between two units of its pieces when the parts are discarded records nothing further and answers false; made again it removes the pieces that were recorded, with what made them searchable and their changes of the tag counts, in bounded units, asks its pieces from the first step and no passage, and records them all; discarded again at a stop at its switch, every part recorded, it does so again and switches to the staged generation, which reads as a whole publication; and a part that an attempt recorded is progress of that attempt alone") { MongoFixture { fixture =>
    val seam = new CaseSeam
    val storage = started(fixture, limits = Limits.production.copy(unit = UnitBounds(documents = 40, indexEntries = 400), publications = PublicationLimits.production.copy(maintenanceRows = 25)), seam = seam)
    val made = source(storage)
    val claim = claimed(storage)
    val outline = Outline.root(made.session, pieces = 90, perPassage = 45, perWindow = 30, "root")
    def discard(): Unit = storage.writing(Publication.invalidate(_, claim.jobId, claim.runId))
    assert(!MongoAttempt.of(claim).progressed)
    seam.outside { case (Units.PublishPieces, 2) => discard() }
    assertEquals(tried(storage.publishProblems(claim, rootRows(claim, outline))), Right(false))
    val first = stagedOf(storage, claim).getOrElse(fail("the staged generation stays"))
    val recorded = keys(fixture, PieceDocs.collection).size
    assert(first.invalid && first.step == 0 && recorded > 0 && recorded < 90 && MongoAttempt.of(claim).progressed, s"$first with $recorded pieces")
    // Made again, and stopped at its switch as a process ends.
    seam.outside { case (Units.PublishSwitch, 0) => throw new Abandoned }
    val again = rootRows(claim, outline)
    intercept[Abandoned](storage.publishProblems(claim, again))
    val rewrites = seam.units.count(_ == Units.PublishRewrite)
    val whole = stagedOf(storage, claim).getOrElse(fail("the staged generation stays"))
    assertEquals((again.asked.toList, whole.generation, whole.invalid, whole.step, whole.last.piece, keys(fixture, PieceDocs.collection).size, keys(fixture, SearchDocs.words).size, keys(fixture, SearchDocs.vectors).size),
      (List("pieces from 0"), first.generation, false, 4, 89L, 90, 90, 90))
    assert(rewrites >= 2 && rewrites <= recorded, s"$rewrites units removed $recorded pieces")
    assertEquals(storage.reading(TagCounts.deltas.under(_, whole.generation, 100)).toMap, outline.tagCounts)
    // A later attempt of the run that stops at the switch has recorded nothing: no progress of its own.
    lapse(storage, claim.jobId)
    val next = claimed(storage)
    val third = rootRows(next, outline)
    seam.outside { case (Units.PublishSwitch, 0) => throw new Abandoned }
    intercept[Abandoned](storage.publishProblems(next, third))
    assertEquals((third.asked.toList, MongoAttempt.of(next).progressed, MongoAttempt.of(claim).progressed), (Nil, false, true))
    // Discarded at the stop at the switch.
    discard()
    seam.reset()
    val last = rootRows(next, outline)
    assert(storage.publishProblems(next, last))
    val view = viewOf(storage, made.session)
    // 13 pieces a unit, three documents each beside the staged generation's own, and the unit that finds no more.
    assertEquals((last.asked.toList, seam.units.count(_ == Units.PublishRewrite), view, read(storage, made.session, view), MongoAttempt.of(next).progressed),
      (List("pieces from 0"), 8, ContentView(1, Some(first.generation)), outline.content, true))
    assertEquals((keys(fixture, SearchDocs.words).sorted, keys(fixture, SearchDocs.vectors).sorted, keys(fixture, PieceDocs.collection).sorted, tagCounts(storage, first.generation), rows(fixture, TagCounts.deltas.collection)),
      (held(storage, made.session).sorted, held(storage, made.session).sorted, held(storage, made.session).sorted, outline.tagCounts, Vector.empty))
  }}

  test("the maintenance deletes in bounded units: a staged generation whose job ended, and one that a publication abandoned, are deleted by sweepStaged, each with a step of the security epoch, and their recorded parts are removed in units of at most the bound; a second pass changes nothing; the staged generation of a run that continues, the published generations and every row that a view reads stay") { MongoFixture { fixture =>
    val seam = new CaseSeam
    val storage = started(fixture, limits = Limits.production.copy(publications = PublicationLimits.production.copy(maintenanceRows = 40)), seam = seam)
    def outline(session: UUID): Outline = Outline.root(session, pieces = 90, perPassage = 45, perWindow = 30, "root")
    /** A source whose publication stops at its switch, every part recorded. */
    def stopped(): (Ingested, Claim, StoredStaging) = {
      val made = source(storage)
      val claim = claimed(storage)
      seam.outside { case (Units.PublishSwitch, 0) => throw new Abandoned }
      intercept[Abandoned](storage.publishProblems(claim, rootRows(claim, outline(made.session))))
      seam.reset()
      (made, claim, stagedOf(storage, claim).getOrElse(fail("the publication staged its generation")))
    }
    val published = source(storage)
    val done = claimed(storage)
    assert(storage.publishProblems(done, rootRows(done, outline(published.session))))
    val view = viewOf(storage, published.session)
    val (_, continuing, kept) = stopped()
    val (_, failed, ended) = stopped()
    val (_, running, abandoned) = stopped()
    planted(storage, failed.jobId)(_.copy(state = JobState.Failed, until = None, error = Some("model-timeout")))
    storage.writing(unit => StagedDocs.advance(unit, abandoned.copy(abandoned = true)))
    def under(collection: Collection, generation: UUID): Int = keys(fixture, collection).count(_.startsWith(generation.toString))
    val every = List(PieceDocs.collection, SearchDocs.words, SearchDocs.vectors, PassageDocs.collection, SpanDocs.collection, TagCounts.deltas.collection)
    val epoch = security(storage)
    seam.reset()
    storage.maintenance.sweepStaged.unsafeRunSync()
    // Of each: 90 pieces with their words and vectors in units of 40 keys, and in the third unit the 2 passages, the
    // 6 spans and the 4 changes of the tag counts too.
    assertEquals((seam.units.count(_ == Units.SweepStaged), seam.units.count(_ == Units.Retire), security(storage) - epoch), (2, 6, 2L))
    List(ended, abandoned).foreach(gone => every.foreach(collection => assertEquals(under(collection, gone.generation), 0, s"${collection.name} of a swept generation")))
    assertEquals((stagedOf(storage, failed), stagedOf(storage, running), stagedOf(storage, continuing), rows(fixture, Leftovers.collection)), (None, None, Some(kept), Vector.empty))
    assertEquals(every.map(under(_, kept.generation)), List(90, 90, 90, 2, 6, 4), "the staged generation of a run that continues")
    assertEquals((storage.reading(Generations.get(_, ended.generation)), storage.reading(Generations.get(_, abandoned.generation)), storage.reading(Generations.get(_, kept.generation)).map(_.version)), (None, None, Some(None)))
    assertEquals((read(storage, published.session, view), keys(fixture, SearchDocs.words).count(_.startsWith(view.generationId.get.toString))), (outline(published.session).content, 90))
    // A second pass changes nothing; the run that continues switches to what it staged.
    val before = (head(storage), security(storage))
    storage.maintenance.sweepStaged.unsafeRunSync(); storage.maintenance.retire.unsafeRunSync()
    assertEquals((head(storage), security(storage)), before)
    assert(storage.publishProblems(continuing, rootRows(continuing, outline(kept.source))))
    assertEquals(read(storage, kept.source, viewOf(storage, kept.source)), outline(kept.source).content)
  }}

  test("a publication beyond a bound of this store is refused before the unit that would write beyond it, a failure of the store of the class unit-too-large with a state of its own, and as often as it is made; the parts that were recorded stay, nothing is published and the source's view is as before; under the production's bounds the same publication goes on from those parts: a cut beyond what a generation's document holds, more changed tags than a switch changes, tags beyond what a scope document holds, and more runs than a generation holds") { MongoFixture { fixture =>
    def limited(change: PublicationLimits => PublicationLimits): MongoStorage = beside(fixture, limits = Limits.production.copy(publications = change(PublicationLimits.production)))
    val storage = started(fixture)
    def refused(body: => Any): (StorageFailureClass, Option[String]) = { val failure = intercept[StorageFailure](body); (failure.failureClass, failure.state) }
    /** A root that `narrow` refuses with `state`, every time and without a write, and that the production's bounds publish from the parts that were recorded. */
    def root(narrow: MongoStorage, state: String, phase: StagedPhase, asked: List[String]): Unit = {
      val made = source(storage)
      val claim = claimed(storage)
      val outline = Outline.root(made.session, pieces = 40, perPassage = 8, perWindow = 10, "root")
      assertEquals(refused(narrow.publishProblems(claim, rootRows(claim, outline))), (StorageFailureClass.UnitTooLarge, Some(state)))
      val staged = stagedOf(storage, claim).getOrElse(fail("the parts that were recorded stay staged"))
      val before = head(storage)
      assertEquals((refused(narrow.publishProblems(claim, rootRows(claim, outline))), head(storage), staged.phase, publishedOf(storage, made.session), jobOf(storage, claim.jobId).state),
        ((StorageFailureClass.UnitTooLarge, Some(state)), before, phase, None, JobState.Running))
      val again = rootRows(claim, outline)
      assert(storage.publishProblems(claim, again))
      assertEquals((again.asked.toList, viewOf(storage, made.session), read(storage, made.session, viewOf(storage, made.session))), (asked, ContentView(1, Some(staged.generation)), outline.content))
    }
    root(limited(_.copy(cutBytes = 100)), Publication.Beyond.CutBytes, StagedPhase.Passages, List("passages from 0", "pieces from 0"))
    root(limited(_.copy(tags = 6)), Publication.Beyond.Tags, StagedPhase.Pieces, Nil)
    root(limited(_.copy(tagBytes = 40)), Publication.Beyond.TagBytes, StagedPhase.Pieces, Nil)
    // A version holds two runs of each kind: beyond a bound of three, which a root reaches.
    val narrow = limited(_.copy(runs = 3))
    val made = source(storage)
    val first = claimed(storage)
    val outline = Outline.root(made.session, pieces = 60, perPassage = 20, perWindow = 20, "root")
    assert(narrow.publishProblems(first, rootRows(first, outline)))
    val parent = viewOf(storage, made.session)
    appended(storage, made, 5)
    val claim = claimed(storage)
    val grown = outline.continued(pieces = 100, label = "next", relabel = true)
    assertEquals(refused(narrow.publishProblems(claim, versionRows(narrow, claim, grown, outline))), (StorageFailureClass.UnitTooLarge, Some(Publication.Beyond.Runs)))
    val before = head(storage)
    assertEquals((refused(narrow.publishProblems(claim, versionRows(narrow, claim, grown, outline))), head(storage), viewOf(storage, made.session), read(storage, made.session, parent)),
      ((StorageFailureClass.UnitTooLarge, Some(Publication.Beyond.Runs)), before, parent, outline.content))
    val again = versionRows(storage, claim, grown, outline)
    assert(storage.publishProblems(claim, again))
    assertEquals((again.asked.toList, publishedOf(storage, made.session).map(_.version), read(storage, made.session, viewOf(storage, made.session))), (Nil, Some(1), grown.content))
  }}

  test("discarded embedding parts make the staged pieces of their run be written again from the first step: the staged generation of that run, while its pieces are being staged, is marked invalid at step 0 under a new revision, each time; one whose passages are being staged, an abandoned one and another run's are left as they are, and their unit writes nothing") { MongoFixture { fixture =>
    val storage = started(fixture)
    def staging(job: UUID, run: UUID): StoredStaging = StoredStaging(job, run, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), None, Int.MaxValue, StagedPhase.Passages, 0, None,
      invalid = false, Last.none, Vector.empty, Vector.empty, rows = false, described = false, abandoned = false, 0L)
    val (job, run, other) = (UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID())
    val pieces = staging(job, run).copy(phase = StagedPhase.Pieces, step = 7, counts = Some(ProblemRows.Counts(9, 2, 300)), last = Last(1L, 1, 3L, 240L), rewritten = Vector(10L), rows = true, described = true, rev = 4L)
    val passages = staging(job, other).copy(step = 3, rev = 2L)
    val abandoned = staging(UUID.randomUUID(), run).copy(phase = StagedPhase.Pieces, step = 5, abandoned = true)
    storage.writing { unit => List(pieces, passages, abandoned).foreach(StagedDocs.insert(unit, _)) }
    def kept(of: StoredStaging): Option[StoredStaging] = storage.reading(StagedDocs.get(_, of.job, of.run))
    val before = head(storage)
    storage.writing(Publication.invalidate(_, job, run))
    assertEquals((kept(pieces), head(storage)), (Some(pieces.copy(step = 0, invalid = true, rev = 5L)), before + 1))
    storage.writing(Publication.invalidate(_, job, run))
    assertEquals((kept(pieces), head(storage)), (Some(pieces.copy(step = 0, invalid = true, rev = 6L)), before + 2), "a second time, where the pieces are invalid already")
    storage.writing { unit => Publication.invalidate(unit, job, other); Publication.invalidate(unit, abandoned.job, run); Publication.invalidate(unit, UUID.randomUUID(), run) }
    assertEquals((kept(passages), kept(abandoned), head(storage)), (Some(passages), Some(abandoned), before + 2))
  }}
}
