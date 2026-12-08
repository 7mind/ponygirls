package chronicle.storage.mongodb

import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.api.{ContentView, JobState}
import java.util.UUID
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
  private def tagCounts(storage: MongoStorage, lineage: UUID): Map[String, Long] = storage.reading(TagCounts.counts.under(_, lineage, 100000)).toMap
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
      before = Some((publishedOf(storage, made.session), code(storage.passages("a", made.session, 0, 10, Some(pin))), code(storage.reading(PublicationPorts.forView(_, made.session, staged.generation, 1))),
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
    assertEquals(code(publications(storage).storePublication(first, chunks)), "test")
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
