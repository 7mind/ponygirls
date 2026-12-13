package chronicle.storage.mongodb

import chronicle.*
import chronicle.api.{JobState, SearchFilter, SearchMode, SearchQuery}
import java.time.Instant
import java.util.UUID
import ponygirls.mongodb.Doc
import ponygirls.retrieval.*

final class MongoPiecesFillTest extends munit.FunSuite {
  import PiecesCarryFixture.{Line, OrdinaryVector, Trace, config}
  import PiecesFill.{Hold, Outcome}
  import Outcome.*
  import PiecesPreparationContract.{Owner, claim, request, rows}
  import PiecesPreparationJournal.*

  private val catalog = IndexProfileCatalog.current(config)
  private val limit = RetrievalUnit.MaxManifestPieces
  private type Fixture = MongoPiecesFixture.Case
  private def fixture(test: Fixture => Unit): Unit = MongoFixture(db => test(new MongoPiecesFixture.Case(db, config, catalog)))
  private def lane(f: Fixture, id: UUID): MongoPiecesFill = new MongoPiecesFill(f.archive, catalog, id)
  private def fill(f: Fixture, id: UUID): Outcome = PiecesFill.run(id, lane(f, id), limit)
  private def key(f: Fixture, id: UUID): Key = Key(id, f.archive.session(Owner, id).view.generationId.get)
  private def history(f: Fixture, key: Key): Vector[Attempt] = f.joined((j, _) => j.history(key))
  private def point(f: Fixture, id: UUID): PiecesSwitch.IndexPoint = f.readIndex((i, _) => PiecesSwitch.point(i, id.toString))
  private def head(f: Fixture, id: UUID): Option[ManifestHead] = point(f, id).head
  private def image(f: Fixture, at: Key) = f.readTransition((j, p, h, drafts) =>
    (j.history(at), PiecesSwitch.point(p, at.session.toString), PiecesSwitch.point(h, at.session.toString), drafts))
  private def unchanged[A](f: Fixture, at: Key)(work: => A): A = {
    val before = image(f, at)
    val version = f.archive.reading(_.head)
    val answer = work
    assertEquals(image(f, at), before)
    assertEquals(f.archive.reading(_.head), version)
    answer
  }
  private def legacy(f: Fixture, count: Int = 1): (Key, Claim) = {
    val id = f.archive.ingest(Owner, request(count, None, 0)).sessionId
    val c = claim(f, config)
    assert(f.withoutPreparation(f.archive.publishProblems(c, rows(c, count + 1, OrdinaryVector))))
    val at = key(f, id)
    assertEquals(history(f, at), Vector.empty)
    assertEquals(head(f, id), None)
    (at, c)
  }
  private def query(f: Fixture, reader: String, id: UUID, mode: SearchMode, vector: Option[List[Double]], project: Option[String] = None) =
    f.shared.search(reader, SearchQuery("firstwinner", mode, SearchFilter(project, None, None, None, Nil), 10, 0),
      SessionScope(List(id), Nil), vector, ReadBudget.unrestricted).hits

  private class Around(base: PiecesFill.Lane) extends PiecesFill.Lane {
    def read[A](work: PiecesFill.Entrance => A): A = base.read(work)
    def unit[A](work: PiecesFill.Scope => A): A = base.unit(work)
    def finish[A](work: PiecesFill.Scope => A): A = base.finish(work)
    def observe(key: Key, attempt: Int): PiecesFill.Observed = base.observe(key, attempt)
  }

  test("fills published words, vectors and metadata, not newer ingest metadata, under admission") { fixture { f =>
    val (at, c) = legacy(f)
    val id = at.session
    val visible = f.legacy(id, "firstwinner")
    assert(visible.nonEmpty)
    assertEquals(query(f, Owner, id, SearchMode.Lexical, None), Nil)
    val newer = request(2, Some(c.snapshot.source), 1)
    assertNotEquals(newer.metadata, c.snapshot.metadata)
    val next = f.archive.ingest(Owner, newer)
    assertEquals(fill(f, id), Installed)
    for ((mode, vector) <- List((SearchMode.Lexical, None), (SearchMode.Semantic, Some(OrdinaryVector)))) {
      val hits = query(f, Owner, id, mode, vector)
      assertEquals(hits.flatMap(hit => hit.chunks.map(chunk => hit.session.view -> chunk.id)), visible)
      assertEquals(hits.map(_.session.metadata), List(c.snapshot.metadata))
      assertEquals(query(f, Owner, id, mode, vector, c.snapshot.metadata.project).map(_.session.view), hits.map(_.session.view))
      assertEquals(query(f, Owner, id, mode, vector, newer.metadata.project), Nil)
      // A broad search bypasses neither the index's admission nor the archive's publication check.
      val broad = SearchQuery("firstwinner", mode, SearchFilter(None, None, None, None, Nil), 10, 0)
      assertEquals(f.shared.search("b", broad, SessionScope(Nil, Nil), vector, ReadBudget.unrestricted).hits, Nil)
    }
    assertEquals(f.job(c.jobId), JobState.Complete)
    f.archive.reading { unit => assertEquals(Sources.get(unit, id).get.head, next.revision) }
    assertEquals(history(f, at).last.receipt, head(f, id).map(h => Receipt.Installed(h.pin)))
    assertEquals(unchanged(f, at)(fill(f, id)), AlreadyInstalled)
  }}

  test("an inherited publication fills every slot, becomes a carry parent, and can be purged") { fixture { f =>
    val line = new Line(f, config, List(0.25, -0.75, 0.125), Vector(12, 15, 18), faithful = true)
    val root = line.next(1)
    assert(f.withoutPreparation(f.archive.publishProblems(root, line.root(root, 12, Vector(0, 10)))))
    val prior = line.key
    val child = line.next(2)
    assert(f.withoutPreparation(f.archive.publishProblems(child, line.child(child, 15, Vector(0, 13), Vector.empty))))
    val at = line.key
    val legacy = f.read { r =>
      val p = r.plan(PublicationPieces.Target.Published(line.session, at.candidate))
      r.pieces(p, 0, 15, PublicationPieces.Selection.Whole)
    }
    assert(legacy.exists(_.value.pin.location.origin == prior.candidate))
    assert(legacy.exists(_.value.pin.location.origin == at.candidate))
    assertEquals(fill(f, line.session), Installed)
    val pin = line.head.get.pin
    val expected = legacy.map { p =>
      val value = SessionProjection.pieceChunk(p.value.chunk)
      ManifestPiece(p.slot, p.id.toString, StageProgress.pieceDigest(value, Some(p.vector.widened.map(_.toDouble).toList)), true)
    }
    f.readIndex { (pieces, _) => assertEquals(pieces.manifestPieces(line.session.toString, pin, 0, 15), expected) }
    val receipt = history(f, at).last
    assertEquals(receipt.appended, expected.foldLeft(StageProgress.Empty)((progress, p) => StageProgress.combine(progress, p.digest)))
    val trace = new Trace(PiecesCarry.WorkingSlots)
    val next = line.next(3)
    assert(f.traceCarry(trace)(f.archive.publishProblems(next, line.child(next, 18, Vector.empty, Vector.empty))))
    assert(trace.parts.exists(_.parentFirst.contains(0)))
    assertEquals(history(f, line.key).last.binding.indexed.flatMap(_.carryParent), Some(pin))
    assertEquals(history(f, at), Vector(receipt))
    val current = line.key
    f.purgeFilled(line.session)
    assertEquals(head(f, line.session), None)
    assertEquals(unchanged(f, current)(fill(f, line.session)), Absent)
  }}

  test("disabled indexing holds without writing, and consent movement inside finish aborts the whole switch") { fixture { f =>
    val (at, _) = legacy(f)
    val id = at.session
    f.indexing(false)
    assertEquals(unchanged(f, at)(fill(f, id)), Held(Hold.IndexingDisabled))
    f.indexing(true)
    val hooks = new PiecesFillFixture.Hooks
    var moved = false
    hooks.afterIndex = Some { op => if (op == "installStage") {
      assert(!moved)
      moved = true
      // A separate store handle commits while the fill transaction is still open, before its common fence.
      f.indexing(false)
    }}
    assertEquals(PiecesFill.run(id, hooks.lane(lane(f, id)), limit), Stale)
    assert(moved)
    val sealedFill = history(f, at).last
    assertEquals((sealedFill.state, sealedFill.receipt), (State.Sealed, None))
    assertEquals(head(f, id), None)
    assertEquals(query(f, Owner, id, SearchMode.Lexical, None), Nil)
    assertEquals(unchanged(f, at)(fill(f, id)), Held(Hold.IndexingDisabled))
  }}

  for (sameSpace <- List(false, true)) test(if (sameSpace) "same-space annotation need not equal the owner's target"
      else "a registered earlier-space publication is held without writes") { MongoFixture { db =>
    val (profiles, earlier) = if (sameSpace) PiecesPreparationContract.alternateAnnotation(config) else PiecesPreparationContract.alternate(config)
    val f = new MongoPiecesFixture.Case(db, config, profiles)
    f.retarget(earlier.profile, 1L)
    val id = f.archive.ingest(Owner, request(1, None, 0)).sessionId
    val c = f.archive.claim(Set(earlier.profile), ClaimScope.Owner(Owner), 300).get
    assert(f.withoutPreparation(f.archive.publishProblems(c, rows(c, 2, OrdinaryVector))))
    val at = key(f, id)
    f.retarget(config.profile, 2L)
    def run() = PiecesFill.run(id, new MongoPiecesFill(f.archive, profiles, id), limit)
    if (sameSpace) {
      assertEquals(run(), Installed)
      assert(query(f, Owner, id, SearchMode.Semantic, Some(OrdinaryVector)).nonEmpty)
    } else assertEquals(unchanged(f, at)(run()), Held(Hold.EmbeddingSpace))
  }}

  for (reason <- List(Reason.Count, Reason.Vector)) test(s"$reason omission retains searchable metadata but serves no pieces") { fixture { f =>
    val (at, c) = legacy(f)
    val id = at.session
    if (reason == Reason.Vector) f.archive.writing { unit =>
      // Native legacy publications borrow the Float32 vector from this row.
      assert(SearchDocs.vectors.in(unit).delete(PieceDocs.key(at.candidate, 0)))
    }
    val linked = f.readIndex((_, heads) => heads.manifestHead(id.toString))
    assert(linked.nonEmpty)
    def run() = PiecesFill.run(id, lane(f, id), if (reason == Reason.Count) 0 else limit)
    assertEquals(run(), NotIndexed(reason))
    assertEquals(head(f, id), None)
    assertEquals(query(f, Owner, id, SearchMode.Lexical, None), Nil)
    assertEquals(query(f, Owner, id, SearchMode.Semantic, Some(OrdinaryVector)), Nil)
    f.readIndex { (_, heads) =>
      assertEquals(heads.manifestHead(id.toString), linked)
      val q = RetrievalQuery(SourceAdmission.Reader(Owner), c.snapshot.metadata.title, RetrievalMode.Lexical,
        Vector.empty, false, 0, 10, EpochSeconds.fromInstant(Instant.EPOCH), None, Some(SourceIds.of(Set(id.toString))))
      assertEquals(heads.search(q, None).total, 1L)
    }
    val omitted = history(f, at).last
    assertEquals(omitted.receipt, Some(Receipt.NotIndexed(None, point(f, id).life)))
    assertEquals((omitted.stage, omitted.description), (None, None))
    assertEquals(unchanged(f, at)(run()), NotIndexed(reason))
  }}

  test("a later ordinary switch overtakes a sealed fill without losing its own pin") { fixture { f =>
    val (at, c) = legacy(f)
    val id = at.session
    f.archive.ingest(Owner, request(2, Some(c.snapshot.source), 1))
    val successor = claim(f, config)
    var ordinary = Option.empty[ManifestHead]
    val base = lane(f, id)
    val racing = new Around(base) {
      override def finish[A](work: PiecesFill.Scope => A): A = {
        assertEquals(history(f, at).last.state, State.Sealed)
        assert(f.archive.publishProblems(successor, rows(successor, 2, OrdinaryVector)))
        ordinary = head(f, id)
        base.finish(work)
      }
    }
    assertEquals(PiecesFill.run(id, racing, limit), Stale)
    assert(ordinary.nonEmpty)
    assertEquals(head(f, id), ordinary)
    assertEquals(history(f, at).last.receipt, None)
    val now = key(f, id)
    assertNotEquals(now, at)
    assertEquals(history(f, now).last.receipt, ordinary.map(h => Receipt.Installed(h.pin)))
    assertEquals(unchanged(f, now)(fill(f, id)), AlreadyInstalled)
  }}

  test("a claimed preparation cannot authorize fill of the same generation") { fixture { f =>
    val id = f.archive.ingest(Owner, request(1, None, 0)).sessionId
    val c = claim(f, config)
    assert(f.withoutIndexInstall(f.archive.publishProblems(c, rows(c, 2, OrdinaryVector))))
    val at = key(f, id)
    assert(history(f, at).last.stage.nonEmpty)
    assertEquals(unchanged(f, at)(fill(f, id)), Stale)
  }}

  test("overlapping fills share the seal and receipt; unchanged write conflict is a fault") { fixture { f =>
    val (at, _) = legacy(f)
    val id = at.session
    val base = lane(f, id)
    val fault = new PiecesFillFixture.Hooks
    fault.beforeIndex = Some(op => if (op == "createIncarnation") throw RetrievalError("conflict", "unexplained write conflict"))
    val refused = unchanged(f, at)(intercept[StorageFailure](PiecesFill.run(id, fault.lane(base), limit)))
    assertEquals(refused.failureClass, StorageFailureClass.Fault)
    val overlapping = new Around(base) {
      override def finish[A](work: PiecesFill.Scope => A): A = {
        val sealedFill = history(f, at).last
        assertEquals(sealedFill.state, State.Sealed)
        assertEquals(PiecesFill.run(id, new MongoPiecesFill(f.competing, catalog, id), limit), Installed)
        assertEquals(history(f, at).map(_.copy(receipt = None)), Vector(sealedFill))
        base.finish(work)
      }
    }
    assertEquals(PiecesFill.run(id, overlapping, limit), AlreadyInstalled)
    assertEquals(history(f, at).map(_.receipt), Vector(head(f, id).map(h => Receipt.Installed(h.pin))))
  }}

  for (effect <- List("rolled back", "committed", "moved")) test(s"a $effect finish with a lost result is observed as one exact tuple") { fixture { f =>
    val (at, _) = legacy(f)
    val id = at.session
    val base = lane(f, id)
    val lost = StorageFailure(StorageFailureClass.OutcomeUnknown, None, new IllegalStateException("lost finish result"))
    var before = Option.empty[(Attempt, PiecesSwitch.IndexPoint)]
    var seen = Vector.empty[PiecesFill.Observed]
    val interrupted = new Around(base) {
      override def finish[A](work: PiecesFill.Scope => A): A = {
        before = Some(history(f, at).last -> point(f, id))
        if (effect == "rolled back") base.finish { scope => work(scope); throw lost }
        else {
          base.finish(work)
          if (effect == "moved") f.purgeFilled(id)
          throw lost
        }
      }
      override def observe(key: Key, attempt: Int): PiecesFill.Observed = {
        val observation = base.observe(key, attempt)
        seen :+= observation
        observation
      }
    }
    def run() = PiecesFill.run(id, interrupted, limit)
    effect match {
      case "rolled back" => assertEquals(intercept[StorageFailure](run()).failureClass, StorageFailureClass.ConflictWithWriter)
      case "committed" => assertEquals(run(), Installed)
      case _ => assert(intercept[StorageFailure](run()) eq lost)
    }
    val (sealedFill, prior) = before.get
    assertEquals((sealedFill.state, sealedFill.receipt), (State.Sealed, None))
    assertEquals(seen.size, 1)
    val witness = seen.head.witness
    assertEquals(witness.job, None)
    assertEquals(witness.attempt, history(f, at).lastOption)
    assertEquals(witness.index, point(f, id))
    assertEquals(witness.attempt.map(_.copy(receipt = None)), Some(sealedFill))
    if (effect == "rolled back") {
      assertEquals(witness.pointer, Some(at.candidate))
      assertEquals(witness.index, prior)
      assertEquals(witness.attempt.flatMap(_.receipt), None)
      assertEquals(fill(f, id), Installed)
      assertEquals(history(f, at).last.copy(receipt = None), sealedFill)
    } else if (effect == "committed") {
      assertEquals(witness.pointer, Some(at.candidate))
      assert(witness.index.head.nonEmpty)
      assertEquals(witness.attempt.flatMap(_.receipt), witness.index.head.map(h => Receipt.Installed(h.pin)))
      assertEquals(unchanged(f, at)(fill(f, id)), AlreadyInstalled)
    } else {
      assertEquals(witness.pointer, None)
      assert(witness.attempt.flatMap(_.receipt).exists(_.isInstanceOf[Receipt.Installed]))
      assertEquals(witness.index.head, None)
    }
  }}

  test("the joint finish fits its exact reservation and refuses whole one document under") { fixture { f =>
    val (at, _) = legacy(f)
    val id = at.session
    val base = lane(f, id)
    final class BeforeFinish extends RuntimeException
    intercept[BeforeFinish] {
      PiecesFill.run(id, new Around(base) {
        override def finish[A](work: PiecesFill.Scope => A): A = throw new BeforeFinish
      }, limit)
    }
    val checkpoint = history(f, at).last
    assertEquals(checkpoint.state, State.Sealed)
    // One adapter switch (including its local guard), one journal row, and changes to both open/replacement keys.
    val documents = 8
    val entries = 13
    def boundedFinish(budget: UnitBounds) = {
      val limited = new MongoPiecesFill(f.opened(config, catalog, budget), catalog, id)
      new Around(base) {
        override def finish[A](work: PiecesFill.Scope => A): A = limited.finish(work)
      }
    }
    val failure = unchanged(f, at) {
      intercept[Throwable](PiecesFill.run(id, boundedFinish(UnitBounds(documents - 1, entries)), limit))
    }
    assertEquals(StorageFailure.classOf(failure), Some(StorageFailureClass.UnitTooLarge))
    var nanos = 0L
    val fit = boundedFinish(UnitBounds(documents, entries))
    val measured = new Around(fit) {
      override def finish[A](work: PiecesFill.Scope => A): A = {
        val start = System.nanoTime()
        val answer = fit.finish(work)
        nanos = System.nanoTime() - start
        answer
      }
    }
    assertEquals(PiecesFill.run(id, measured, limit), Installed)
    val installed = history(f, at).last
    assertEquals(installed.copy(receipt = None), checkpoint)
    assertEquals(installed.receipt, head(f, id).map(h => Receipt.Installed(h.pin)))
    println(s"PIECES FILL FINISH: $documents reserved documents / $entries index entries, ${nanos / 1000000.0} ms; ${documents - 1} documents refused whole")
  }}

  test("the native seal cursor resumes independently of a multi-page legacy piece count") { fixture { f =>
    val count = PiecesPreparation.WorkingRows + 7
    val (at, _) = legacy(f, count)
    val id = at.session
    val base = lane(f, id)
    val trace = new PiecesFillFixture.Hooks
    trace.measureReads = true
    final class Suspended extends RuntimeException
    trace.committed = () => {
      if (history(f, at).lastOption.exists(a => a.state == State.Preparing && a.checked > 0)) throw new Suspended
    }
    intercept[Suspended](PiecesFill.run(id, trace.lane(base), limit))
    val saved = history(f, at).last
    assertEquals(saved.appended.next, count)
    assertEquals(head(f, id), None)
    trace.committed = () => ()
    val reopened = new MongoPiecesFill(f.competing, catalog, id)
    val resuming = new Around(trace.lane(reopened)) {
      override def unit[A](work: PiecesFill.Scope => A): A = super.unit { scope =>
        scope.pieces.journal.latest(at).filter(_.checked == saved.checked).foreach { checkpoint =>
          assertEquals(checkpoint, saved)
          assertEquals(scope.pieces.index.stageStatus(saved.stage.get), StageStatus(saved.appended, Some(SealProgress(saved.checked, false)), None))
        }
        work(scope)
      }
    }
    assertEquals(PiecesFill.run(id, resuming, limit), Installed)
    val done = history(f, at).last
    assertEquals(done.stage, saved.stage)
    assertEquals(done.appended, saved.appended)
    assert(done.checked > saved.checked)
    assertNotEquals(done.checked, done.appended.next)
    val maxRows = trace.readPages.iterator.map((pieces, tags) => pieces + tags).max
    assertEquals(maxRows, PiecesPreparation.WorkingRows)
    assert(trace.readPages.iterator.map(_._1).sum >= count * 2)
    assert(trace.readPages.iterator.map(_._2).sum >= count * 2)
    println(s"PIECES FILL PAGES: $count published pieces, at most $maxRows legacy payload rows a borrow; final seal cursor ${done.checked}")
  }}

  test("overlapping membership of two physical origins is held before pieces are read") { fixture { f =>
    val line = new Line(f, config, OrdinaryVector, Vector(3, 4), faithful = true)
    val first = line.next(1)
    assert(f.withoutPreparation(f.archive.publishProblems(first, line.root(first, 3, Vector(0, 2)))))
    val origin = line.key
    val next = line.next(2)
    assert(f.withoutPreparation(f.archive.publishProblems(next, line.child(next, 4, Vector.empty, Vector.empty))))
    val current = line.key
    f.archive.writing { unit =>
      val gen = Generations.get(unit, current.candidate).get
      val overlap = Run(origin.candidate, Points.First, (0, 3L))
      val changed = gen.holds.copy(piece = overlap +: gen.holds.piece)
      GenerationDocs.publish(unit, gen.id, gen.version.get, changed)
    }
    val trace = new PiecesFillFixture.Hooks
    trace.measureReads = true
    assertEquals(unchanged(f, current)(PiecesFill.run(line.session, trace.lane(lane(f, line.session)), limit)), Held(Hold.StoredForm))
    assert(trace.readPages.nonEmpty && trace.readPages.forall(_ == (0, 0)))
  }}

  test("a physical piece past the published tail holds the entire layout without writing") { fixture { f =>
    val (at, _) = legacy(f)
    f.archive.writing { unit =>
      val rows = PieceDocs.collection.in(unit)
      val extra = rows.get(PieceDocs.key(at.candidate, 0)).get.clone()
      extra.put("_id", Doc.text(PieceDocs.key(at.candidate, 1)))
      rows.insert(extra)
    }
    assertEquals(unchanged(f, at)(fill(f, at.session)), Held(Hold.StoredForm))
  }}
}
