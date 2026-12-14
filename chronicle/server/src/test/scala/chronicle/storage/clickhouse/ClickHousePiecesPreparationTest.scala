package chronicle.storage.clickhouse

import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.PiecesPreparationJournal.*
import chronicle.PublicationFixtures.{dense, request}
import chronicle.api.{JobState, SourceIdentity}
import java.util.UUID
import ponygirls.clickhouse.{ClickHouseEngine, WriteView}
import ponygirls.retrieval.*

final class ClickHousePiecesPreparationTest extends munit.FunSuite with ClickHouseContentFixtures {
  import ChronicleKinds.{Job, SGen, Src}
  override val munitTimeout: scala.concurrent.duration.Duration = ClickHouseAdapter.LegBound
  private val settings = PiecesCarryFixture.config
  private val catalog = IndexProfileCatalog.current(settings)
  private val owner = "a"
  private val checkpoint = ClickHousePiecesPreparation.Checkpoint
  private val parentRows = PiecesPreparation.WorkingRows + 1

  private def interrupted(kind: StorageFailureClass): Nothing = throw StorageFailure(kind, None, new java.io.IOException("test interruption"))
  private def staging(view: ponygirls.clickhouse.ReadView, claim: Claim): Option[StoredStaging] =
    view.get(SGen.name, SGenRow.key(claim.jobId, claim.runId)).map(SGenRow.value)

  private final class Seam extends UnitSeam {
    var before: String => Unit = _ => ()
    var returning: (String, WriteView) => Unit = (_, _) => ()
    var committed: String => Unit = _ => ()
    def unit[A](name: String, work: WriteView => A): WriteView => A = {
      before(name)
      view => { val answer = work(view); returning(name, view); answer }
    }
    def left(name: String): Unit = committed(name)
  }
  private final class World(val fixture: ClickHouseFixture, engine: ClickHouseEngine) {
    val seam = new Seam
    def opened(engine: ClickHouseEngine, hook: UnitSeam): ClickHouseStorage =
      ClickHouseStorage.withHeadWrites(engine, settings, catalog, global, fixture.limits, hook, None, () => ())
    val writer = opened(engine, seam)
    writer.start(declared(settings), _ => ())
    private val units = writer.searchUnits.get
    engine.createTables(units.tables).unsafeRunSync()
    writer.writing(units.initialize)
    val reader = fixture.storage(fixture.engine(), settings)
    val index = new ClickHouseSearchUnits(reader, catalog.preferred)
    private var line = Option.empty[SourceIdentity]
    private var revisions = 0

    def claim(count: Int): Claim = {
      val next = request(dense(count), line, revisions)
      writer.ingest(owner, next)
      line = Some(next.source)
      revisions += 1
      writer.claim(catalog.knownProfiles, ClaimScope.Owner(owner), 300).get
    }
    def publish(claim: Claim, rows: ProblemRows): Boolean = writer.publishWithPieces(claim, rows)
    def stagedKey(claim: Claim): Key = reader.reading(view => Key(claim.sessionId, staging(view, claim).get.generation))
    def installed(claim: Claim): (Key, ManifestPin) = {
      val key = Key(claim.sessionId, source(reader, claim.sessionId).published.get.generation)
      val seen = observe(key, claim)
      val pin = seen.pieces.get.pin
      assertEquals((seen.job, seen.staged, seen.attempt.flatMap(_.receipt)), (JobState.Complete, false, Some(Receipt.Installed(pin))))
      key -> pin
    }
    def observe(key: Key, claim: Claim): Seen = index.readSnapshot { (view, _, pieces, heads) =>
      val session = key.session.toString
      val current = SrcRow.value(view.get(Src.name, Src.key(key.session)).get).published.map(_.generation)
      val job = JobRows.value(Job, view.get(Job.name, Job.key(claim.jobId)).get.body).state
      val attempt = ClickHousePiecesJournal.read(view).latest(key)
      Seen(current, job, staging(view, claim).nonEmpty, attempt, pieces.incarnation(session), pieces.manifestHead(session), heads.manifestHead(session))
    }
    def status(token: StageToken): StageStatus = index.readSnapshot((_, _, pieces, _) => pieces.stageStatus(token))
  }
  private final case class Seen(pointer: Option[UUID], job: JobState, staged: Boolean, attempt: Option[Attempt], life: Incarnation,
    pieces: Option[ManifestHead], metadata: Option[ManifestHead])

  private def rows(claim: Claim, predecessor: Option[PublicationParent], count: Int, cut: Vector[Int], start: Int,
    vector: List[Double] = PiecesCarryFixture.OrdinaryVector): ProblemRows = new ProblemRows {
    private val dense = new PiecesCarryFixture.Rows(claim, predecessor, count, cut, Vector(start until count), vector, PiecesCarryFixture.Horizon, faithful = true)
    def parent: Option[PublicationParent] = predecessor
    // The synthetic fixture closes its only passage before offering its span batches. In native input all of those
    // notifications must belong to the same step as the closure, not to a later step of a closed passage.
    def passages(from: Int)(write: (Int, ProblemRows.Passages) => Unit): ProblemRows.Replayed =
      dense.passages(from)((_, part) => write(0, part))
    def pieces(from: Int, stored: ProblemRows.Stored)(write: (Int, Vector[ProblemRows.Piece]) => Unit): Unit =
      dense.pieces(from, stored)(write)
  }

  /** A replacement which carries must actually name the same staged chunk and vector blocks, not rewrite equivalent payloads. */
  private def leaves(fixture: ClickHouseFixture, pin: ManifestPin): Vector[(Int, Int, String, String)] =
    fixture.db.rows(s"SELECT n1, n2, s1, s2 FROM control WHERE kind='retrieval.stage-range' AND deleted=0 " +
      s"AND JSONExtractString(body, 'root')='${UUID.fromString(pin.id)}' ORDER BY n1")
      .map(row => (row.whole("n1").toInt, row.whole("n2").toInt, row.text("s1"), row.text("s2")))

  test("a fresh root installs; its child commits a nonfinal seal page, reopens on the same token, and switches once with actual carried leaves") { ClickHouseFixture { fixture =>
    val w = new World(fixture, fixture.engine())
    val root = w.claim(parentRows)
    val cut = Vector(0, parentRows - 1)
    val stages = scala.collection.mutable.ArrayBuffer.empty[String]
    w.seam.before = stages += _
    assert(w.publish(root, rows(root, None, parentRows, cut, 0)))
    val (rootKey, rootPin) = w.installed(root)
    assertEquals(stages.count(_ == Units.PublishStart), 1)
    assertEquals(stages.count(_ == Units.PublishSwitch), 1)
    assert(stages.lastIndexOf(Units.PublishPieces) < stages.indexOf(checkpoint))
    val rootLeaves = leaves(fixture, rootPin)

    val count = parentRows + 2
    val child = w.claim(count)
    val parent = w.writer.publicationParent(child).get
    val replay = rows(child, Some(parent), count, cut :+ (count - 1), parentRows - 1)
    w.seam.committed = name => if (name == checkpoint) {
      val saved = w.observe(w.stagedKey(child), child).attempt.get
      if (saved.state == State.Preparing && saved.checked > 0) interrupted(StorageFailureClass.OutcomeUnknown)
    }
    stages.clear()
    assertEquals(failure(w.publish(child, replay))._1, Some(StorageFailureClass.OutcomeUnknown))
    assert(!stages.contains(Units.PublishSwitch))
    val key = w.stagedKey(child)
    val seen = w.observe(key, child)
    val saved = seen.attempt.get
    val token = saved.stage.get
    assertEquals((seen.pointer, seen.job, seen.staged, seen.pieces.map(_.pin), saved.receipt), (Some(rootKey.candidate), JobState.Running, true, Some(rootPin), None))
    assertEquals(saved.binding.indexed.flatMap(_.carryParent), Some(rootPin))
    assert(saved.checked > 0 && saved.checked < saved.appended.next)
    assertEquals(w.status(token), StageStatus(saved.appended, Some(SealProgress(saved.checked, false)), None))

    val reopen = new Seam
    val submitted = scala.collection.mutable.ArrayBuffer.empty[String]
    val sealedFrom = scala.collection.mutable.ArrayBuffer.empty[Attempt]
    reopen.before = submitted += _
    reopen.committed = name => if (name == checkpoint) sealedFrom += w.observe(key, child).attempt.get
    assert(w.opened(fixture.engine(), reopen).publishWithPieces(child, replay))
    assertEquals(submitted.count(_ == Units.PublishStart), 1)
    assertEquals(submitted.count(_ == Units.PublishSwitch), 1)
    assert(!submitted.exists(Set(Units.PublishPassages, Units.PublishPieces)))
    val next = sealedFrom.head
    assertEquals((next.number, next.stage, next.appended), (saved.number, Some(token), saved.appended))
    assert(next.checked > saved.checked)
    val (installedKey, pin) = w.installed(child)
    assertEquals((installedKey, pin), (key, ManifestPin(token.version, token.id)))
    val childLeaves = leaves(fixture, pin)
    val inherited = childLeaves.dropRight(1)
    assertEquals(inherited.map(_._2).sum, parentRows - 1)
    assert(inherited.forall { case (first, size, chunks, vectors) => rootLeaves.exists { case (at, length, cs, vs) =>
      first >= at && first + size <= at + length && chunks == cs && vectors == vs
    } })
    assert(!rootLeaves.exists(_._3 == childLeaves.last._3))
    val actual = w.index.readSnapshot { (_, _, pieces, _) =>
      (0 until count by PiecesPreparation.WorkingRows).toVector.flatMap { first =>
        pieces.manifestPieces(child.sessionId.toString, pin, first, PiecesPreparation.WorkingRows.min(count - first))
      }
    }
    val expected = w.reader.reading { view =>
      val reader = new ClickHousePublicationPieces(view, w.reader.indexingPolicy, w.reader.knownProfiles)
      val plan = reader.plan(PublicationPieces.Target.Verify(child.sessionId, key.candidate))
      (0 until count by PiecesPreparation.WorkingRows).toVector.flatMap { first =>
        reader.pieces(plan, first, PiecesPreparation.WorkingRows, PublicationPieces.Selection.Whole).map { p =>
          ManifestPiece(p.slot, p.id.toString, StageProgress.pieceDigest(SessionProjection.pieceChunk(p.value.chunk), Some(p.vector.widened.map(_.toDouble).toList)), true)
        }
      }
    }
    assertEquals(actual.size, count)
    assertEquals(actual, expected)
  }}

  test("a failed checkpoint leaves both the journal and the native index at the previous seal page; replay uses the same token") { ClickHouseFixture { fixture =>
    val w = new World(fixture, fixture.engine())
    val claim = w.claim(parentRows)
    val replay = new SyntheticRows(claim, 1, parentRows, settings.embedding.dimensions)
    var prior = Option.empty[Attempt]
    w.seam.committed = name => if (name == checkpoint) prior = w.observe(w.stagedKey(claim), claim).attempt
    var refused = Option.empty[Attempt]
    w.seam.returning = (name, view) => if (name == checkpoint && prior.exists(_.checked > 0)) {
      val key = Key(claim.sessionId, staging(view, claim).get.generation)
      refused = ClickHousePiecesJournal.read(view).latest(key)
      interrupted(StorageFailureClass.Unavailable)
    }
    assertEquals(failure(w.publish(claim, replay))._1, Some(StorageFailureClass.Unavailable))
    val key = w.stagedKey(claim)
    val saved = prior.get
    assert(refused.exists(a => a.stage == saved.stage && a.state == State.Sealed && a.checked > saved.checked))
    val seen = w.observe(key, claim)
    assertEquals((seen.attempt, seen.pointer, seen.pieces, seen.job), (Some(saved), None, None, JobState.Running))
    val token = saved.stage.get
    assertEquals(w.status(token), StageStatus(saved.appended, Some(SealProgress(saved.checked, false)), None))
    assert(w.opened(fixture.engine(), UnitSeam.none).publishWithPieces(claim, replay))
    val (landed, pin) = w.installed(claim)
    assertEquals((landed, pin), (key, ManifestPin(token.version, token.id)))
    assertEquals(w.observe(key, claim).attempt.map(_.copy(receipt = None)), refused)
  }}

  test("a seal checkpoint one row over the measured unit envelope is refused whole") { ClickHouseFixture { fixture =>
    val w = new World(fixture, fixture.engine())
    var blocks = Vector.empty[Int]
    w.seam.committed = name => if (name == checkpoint) {
      val slot = fixture.db.rows("SELECT max(seq) AS slot FROM control WHERE kind='commit'").head.whole("slot")
      blocks :+= block(fixture, slot).valuesIterator.map(_.size).sum + 1
    }
    val first = w.claim(parentRows)
    val (accepted, elapsed) = timed(w.publish(first, new SyntheticRows(first, 1, parentRows, settings.embedding.dimensions)))
    assert(accepted)
    val (firstKey, firstPin) = w.installed(first)
    val envelope = blocks.max
    assert(blocks.head < envelope)
    val bound = envelope - 1
    val second = w.claim(parentRows + 1)
    val (engine, limits) = fixture.configured(c => c.copy(units = c.units.copy(rows = bound)))
    val small = ClickHouseStorage.withHeadWrites(engine, settings, catalog, global, limits, UnitSeam.none, None, () => ())
    val (refused, refusedIn) = timed(failure(small.publishWithPieces(second, new SyntheticRows(second, 1, parentRows, settings.embedding.dimensions))))
    assertEquals(refused._1, Some(StorageFailureClass.UnitTooLarge))
    val seen = w.observe(w.stagedKey(second), second)
    val saved = seen.attempt.get
    assertEquals((seen.pointer, seen.job, seen.pieces.map(_.pin), saved.checked, saved.receipt), (Some(firstKey.candidate), JobState.Running, Some(firstPin), 0, None))
    assertEquals(w.status(saved.stage.get), StageStatus(saved.appended, None, None))
    println(s"chronicle-clickhouse time: fresh publication of $parentRows pieces: $elapsed ms, largest checkpoint $envelope row versions including header; same seal page refused at $bound rows after $refusedIn ms (load $load)")
  }}

  test("invalidating the sealed candidate before the switch conflicts without consuming it") { ClickHouseFixture { fixture =>
    val w = new World(fixture, fixture.engine())
    val claim = w.claim(1)
    val replay = new SyntheticRows(claim, 1, 1, settings.embedding.dimensions)
    var sealedBefore = Option.empty[Seen]
    w.seam.before = name => if (name == Units.PublishSwitch) {
      val key = w.stagedKey(claim)
      val before = w.observe(key, claim)
      assertEquals(before.job, JobState.Running)
      assertEquals(before.attempt.map(_.state), Some(State.Sealed))
      assertEquals(before.attempt.flatMap(_.receipt), None)
      sealedBefore = Some(before)
      assertEquals(w.writer.discardCheckpoints(claim, IndexingStage.Embedding, 0), 0)
      assertEquals(w.stagedKey(claim), key)
    }
    val verdict = scala.util.Try(w.publish(claim, replay)).toEither.left.map(StorageFailure.classOf)
    assertEquals(verdict, Left(Some(StorageFailureClass.ConflictWithWriter)))
    val key = w.stagedKey(claim)
    val before = sealedBefore.get
    assertEquals(w.observe(key, claim), before)
    val terminal = before.attempt.get
    val sealedStatus = StageStatus(terminal.appended, Some(SealProgress(terminal.checked, true)), None)
    assertEquals(w.status(terminal.stage.get), sealedStatus)

    // The ordinary entry repeats the legacy parts and encounters the same invalidation, without taking this seal.
    assertEquals(w.writer.publishProblems(claim, replay), false)
    assertEquals(w.observe(key, claim), before)
    assertEquals(w.status(terminal.stage.get), sealedStatus)
  }}

  test("a parent metadata change after preflight leaves neither a candidate checkpoint nor a switch") { ClickHouseFixture { fixture =>
    val w = new World(fixture, fixture.engine())
    val root = w.claim(2)
    assert(w.publish(root, rows(root, None, 2, Vector(0, 1), 0)))
    val (rootKey, pin) = w.installed(root)
    val child = w.claim(3)
    val parent = w.writer.publicationParent(child).get
    var changed = Option.empty[ManifestHead]
    w.seam.before = name => if (name == checkpoint && changed.isEmpty) {
      val source = child.sessionId.toString
      changed = w.index.writeJoined { (_, _, pieces, _) =>
        val record = pieces.manifestRecords(None, 1).head
        assertEquals(record.head.pin, pin)
        pieces.describeManifest(source, record.head, record.description.copy(audience = Set("different audience")))
        val next = pieces.manifestHead(source)
        assertNotEquals(next, Some(record.head))
        next
      }
    }
    val replay = rows(child, Some(parent), 3, Vector(0, 1, 2), 1)
    assertEquals(failure(w.publish(child, replay))._1, Some(StorageFailureClass.ConflictWithWriter))
    val seen = w.observe(w.stagedKey(child), child)
    assertEquals((seen.pointer, seen.job, seen.attempt, seen.pieces), (Some(rootKey.candidate), JobState.Running, None, changed))
    assertEquals(changed.map(_.pin), Some(pin))
  }}

  test("an invalid stored vector makes a genuine omission: legacy and metadata stay visible and the next fitting publication installs") { ClickHouseFixture { fixture =>
    val w = new World(fixture, fixture.engine())
    val first = w.claim(1)
    assert(w.publish(first, rows(first, None, 1, Vector(0), 0)))
    val (firstKey, pin) = w.installed(first)
    val live = w.observe(firstKey, first).life
    val second = w.claim(2)
    val metadata = w.index.readSnapshot((_, _, _, heads) => heads.manifestHead(second.sessionId.toString))
    assert(metadata.nonEmpty)
    assert(w.publish(second, rows(second, None, 2, Vector(0), 0, List.fill(settings.embedding.dimensions)(0.0))))
    val key = Key(second.sessionId, source(w.reader, second.sessionId).published.get.generation)
    val seen = w.observe(key, second)
    assertEquals((seen.pointer, seen.job, seen.staged, seen.pieces, seen.metadata), (Some(key.candidate), JobState.Complete, false, None, metadata))
    assertEquals(seen.attempt.flatMap(_.reason), Some(Reason.Vector))
    val remaining = Incarnation(live.epoch + 1L, false)
    val detached = Receipt.NotIndexed(Some(Detached(live, Some(pin))), remaining)
    assertEquals((seen.attempt.flatMap(_.receipt), seen.life), (Some(detached), remaining))
    val fitting = w.claim(3)
    assert(w.publish(fitting, rows(fitting, None, 3, Vector(0), 0)))
    val (_, replacement) = w.installed(fitting)
    assertEquals(w.index.readSnapshot((_, _, pieces, _) => pieces.manifestPieces(fitting.sessionId.toString, replacement, 0, 3)).size, 3)
  }}
}
