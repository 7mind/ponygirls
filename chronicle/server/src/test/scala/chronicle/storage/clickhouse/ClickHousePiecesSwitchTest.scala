package chronicle.storage.clickhouse

import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.PiecesPreparationJournal.*
import chronicle.api.JobState
import java.util.UUID
import java.util.concurrent.{CountDownLatch, TimeUnit}
import ponygirls.clickhouse.{ClickHouseEngine, Engines, Fault, FaultProxy, RecordingWire}
import ponygirls.retrieval.*
import ponygirls.retrieval.clickhouse.ClickHouseRetrieval
import ponygirls.retrieval.lexical.LexicalRule
import scala.concurrent.duration.*

/** The dark completion entry on ClickHouse ([[ClickHousePiecesSwitch]]): a terminal pieces preparation consumed inside
  * the publication switch's own unit. The preparations are built here from the real index and the real journal
  * (`ClickHousePiecesJournal`), not by `PiecesPreparation.prepare`, which this slice does not invoke; what each case
  * reads back it reads through a handle of another engine. */
final class ClickHousePiecesSwitchTest extends munit.FunSuite with ClickHouseContentFixtures {
  import ChronicleKinds.{Job, Src, SGen}
  override val munitTimeout: scala.concurrent.duration.Duration = ClickHouseAdapter.LegBound
  private val catalog = IndexProfileCatalog.current(config)
  private val owner = "a"

  /** A storage that names metadata heads, with its dark entry, over `engine`, and a handle of another engine for reading. */
  private final class World(fixture: ClickHouseFixture, engine: ClickHouseEngine, limits: StorageLimits) {
    val gate = new UnitGate
    val storage: ClickHouseStorage = ClickHouseStorage.withHeadWrites(engine, config, catalog, global, limits, gate, None, () => ())
    storage.start(declared(), _ => ())
    val units: ClickHouseSearchUnits = storage.searchUnits.get
    engine.createTables(units.tables).unsafeRunSync()
    storage.writing(units.initialize)
    val switching = new ClickHousePiecesSwitch(storage, units)
    val other: ClickHouseSearchUnits = new ClickHouseSearchUnits(fixture.storage(fixture.engine(), config), catalog.preferred)
    private val source = identity()
    private var revisions = List.empty[(String, String)]
    /** The next revision of the world's one source, claimed: its job is Running under the claim. */
    def claimed(): Claim = {
      revisions = revisions :+ (s"m${revisions.size}" -> s"message ${revisions.size}")
      storage.ingest(owner, revision(source, revisions.size - 1, revisions))
      storage.claim(storage.knownProfiles, ClaimScope.Owner(owner), 300).getOrElse(fail("a job is claimed"))
    }
    /** The claim's publication, stopped at its switch: every part is recorded and the generation is staged. */
    def staged(claim: Claim): ProblemRows = {
      val rows = new SyntheticRows(claim, 1, 1, 3)
      gate.before = name => if (name == Units.PublishSwitch) throw StorageFailure(StorageFailureClass.Unavailable, None, new java.io.IOException("synthetic"))
      assertEquals(HeldCall.answer(storage.publishProblems(claim, rows)), Left(StorageFailureClass.Unavailable.toString))
      gate.before = _ => ()
      rows
    }
    def staging(claim: Claim): StoredStaging = storage.reading(view => SGenRow.value(view.get(SGen.name, SGenRow.key(claim.jobId, claim.runId)).get))
    def pointer(claim: Claim): Option[UUID] = storage.reading(view => SrcRow.value(view.get(Src.name, Src.key(claim.sessionId)).get).published.map(_.generation))
  }
  private def world(fixture: ClickHouseFixture): World = new World(fixture, fixture.engine(), fixture.limits)

  /** What a reader of another handle finds of a publication: the job's state, the source's pointer, whether the
    * generation is still staged, the journal's receipt, the pieces index's life and pin, the metadata heads. */
  private final case class Seen(job: JobState, pointer: Option[UUID], staged: Boolean, receipt: Option[PiecesPreparationJournal.Receipt], life: Incarnation, pin: Option[ManifestPin], heads: List[ManifestRecord])
  private def seen(on: ClickHouseSearchUnits, claim: Claim, generation: UUID): Seen = on.readSnapshot { (view, _, pieces, heads) =>
    val rows = view.getAll(Vector(Job.name -> Job.key(claim.jobId), Src.name -> Src.key(claim.sessionId), SGen.name -> SGenRow.key(claim.jobId, claim.runId)), Vector.empty).rows
    val source = claim.sessionId.toString
    Seen(JobRows.value(Job, rows(0).get.body).state, SrcRow.value(rows(1).get).published.map(_.generation), rows(2).nonEmpty,
      ClickHousePiecesJournal.read(view).latest(Key(claim.sessionId, generation)).flatMap(_.receipt), pieces.incarnation(source), pieces.manifestHead(source).map(_.pin),
      heads.manifestRecords(None, 10))
  }
  private def tried[A](body: => A): Either[StorageFailureClass, A] = try Right(body) catch { case error: Throwable if StorageFailure.classOf(error).nonEmpty => Left(StorageFailure.classOf(error).get) }

  private val pair = SessionProjection.Keys.publishedTag.pair("fruit")
  /** A terminal preparation of the staged generation, recorded in the journal as `number`: sealed in the real index
    * (a stage of the generation's pieces, described and verified), or, with `omit`, an unindexable piece. Its binding
    * is the claim, the source's prior generation and the hash of the staged generation's row as the store holds it. */
  private def prepared(w: World, claim: Claim, number: Int, omit: Boolean): Attempt = {
    val staging = w.staging(claim)
    val count = staging.counts.get.pieces
    val key = Key(claim.sessionId, staging.generation)
    val source = claim.sessionId.toString
    val owners = Set(owner)
    val chunks = Vector.tabulate(count)(i => InputChunk(s"p$i", s"pineapple $i", ChunkProvenance("text", None, None, None)))
    val done = chunks.foldLeft(StageProgress.Empty)((progress, chunk) => StageProgress.append(progress, chunk, None))
    val basis = PublicationPieces.Basis(w.pointer(claim), Some(Wire.hash(SGenRow.row(staging).body)))
    val first = w.units.writeJoined { (view, _, index, _) =>
      val journal = ClickHousePiecesJournal.write(view)
      val now = index.incarnation(source)
      val life = if (now.live) now else index.createIncarnation(source, now)(true)
      val head = index.manifestHead(source)
      val indexed = Indexed(life, head, ManifestVectorForm.Float32, done.digest, 1, "pair digest", None)
      val a = pending(key, number, PiecesPreparationJournal.claimed(claim, basis, count, Some(indexed)))
      if (omit) { val omitted = a.notIndexable(Reason.Piece); journal.record(omitted, None); omitted } else {
        val description = index.beginDescription(DescriptionSpec(source, life, DescriptionTarget.Install(a.version.get, head, owners), a.request,
          ManifestDescription(Vector.empty, Set.empty, true, false, None), indexed.pairCount))
        val pairs = index.appendDescription(description, 0, Vector(pair))
        val stage = index.beginStage(StageSpec(source, life, a.version.get, head, a.authority, LexicalRule.id, ManifestMode.WordsOnly, count, description, owners, Some(owner), None,
          done.digest, None))(Some(a.authority))
        val checkpoint = a.copy(description = Some(description), stage = Some(stage), pairs = pairs)
        journal.record(checkpoint, None)
        checkpoint
      }
    }
    if (omit) first else w.units.writeJoined { (view, _, index, _) =>
      val journal = ClickHousePiecesJournal.write(view)
      val token = first.stage.get
      val authority = Some(first.authority)
      var progress = StageProgress.Empty
      chunks.zipWithIndex.foreach((chunk, at) => progress = index.stagePart(token, StagePart.Chunks(at, Vector(chunk), Vector(None)))(authority))
      var seal = index.sealStage(token, progress, 0)(authority)
      while (!seal.sealedVersion) seal = index.sealStage(token, progress, seal.checked)(authority)
      val ready = first.copy(appended = progress, checked = seal.checked, state = State.Sealed)
      journal.record(ready, None)
      ready
    }
  }

  private def blockOf(fixture: ClickHouseFixture, claim: Claim): (Long, Map[String, List[String]]) = {
    val slot = state(fixture)((Job.name, Job.key(claim.jobId)))._2
    slot -> block(fixture, slot)
  }

  test("an installed replacement: the generation's pointer, the job Complete, the staged generation's removal, the pieces index's install and the journal's receipt are one block, the metadata head untouched") { ClickHouseFixture { fixture =>
    val (engine, wire) = fixture.recorded()
    val w = new World(fixture, engine, fixture.limits)
    val claim = w.claimed()
    val rows = w.staged(claim)
    val attempt = prepared(w, claim, 1, omit = false)
    val generation = attempt.key.candidate
    val before = seen(w.other, claim, generation)
    assertEquals((before.job, before.pointer, before.staged, before.receipt, before.pin), (JobState.Running, None, true, None, None))
    assertEquals(before.heads.size, 1, "the revision's metadata head is named")
    val (sent, slotsBefore) = (wire.requests.size, slots(fixture))
    val (answer, elapsed) = timed(w.switching.complete(claim, rows, attempt))
    assertEquals(answer, true)
    val after = seen(w.other, claim, generation)
    val pin = after.pin.getOrElse(fail("the pieces index serves the stage"))
    assertEquals((after.job, after.pointer, after.staged, after.receipt, after.heads), (JobState.Complete, Some(generation), false, Some(PiecesPreparationJournal.Receipt.Installed(pin)), before.heads))
    assertEquals(attempt.version, Some(pin.version))
    // One block holds all of it.
    val (slot, rowsOf) = blockOf(fixture, claim)
    val journalKey = ClickHousePiecesJournalRows.key(attempt.key, attempt.number)
    assert(rowsOf(Src.name).contains(Src.key(claim.sessionId)) && rowsOf(Job.name).contains(Job.key(claim.jobId)), "the pointer and the job are in the block")
    assert(rowsOf(ClickHousePiecesJournalRows.kind.name).contains(journalKey), "the receipt is in the block")
    assert(rowsOf(SGen.name).contains(SGenRow.key(claim.jobId, claim.runId)), "the staged generation's deletion is in the block")
    assert(rowsOf.keySet.intersect(ClickHouseRetrieval.Kinds.toSet).nonEmpty, "the index's install is in the block")
    val blocks = wire.requests.drop(sent).filter(ClickHouseFixture.named(_) == "block")
    val versions = rowsOf.values.map(_.size).sum + 1
    println(s"chronicle-clickhouse cost: dark completion of a root of one piece: ${slots(fixture) - slotsBefore} slot(s), the switch's block is $versions row versions with its header in slot $slot, ${blocks.map(_.body.length).mkString("+")} body bytes; kinds ${rowsOf.view.mapValues(_.size).toMap}")
    println(s"chronicle-clickhouse time: dark completion of a root of one piece: $elapsed ms (one run; load $load)")
  }}

  test("a preparation sealed against a staged generation that is then rewritten completes nothing and takes no receipt: the entry answers ConflictWithWriter, a fresh handle sees a Running job, no pointer, no receipt and no head, and the ordinary publication still completes without an index") { ClickHouseFixture { fixture =>
    val w = world(fixture)
    val claim = w.claimed()
    val rows = w.staged(claim)
    val attempt = prepared(w, claim, 1, omit = false)
    val generation = attempt.key.candidate
    val before = seen(w.other, claim, generation)
    assertEquals(w.storage.discardCheckpoints(claim, IndexingStage.Embedding, 0), 0)
    assertEquals(tried(w.switching.complete(claim, rows, attempt)), Left(StorageFailureClass.ConflictWithWriter))
    assertEquals(seen(w.other, claim, generation), before)
    assertEquals(w.other.readSnapshot((view, _, _, _) => ClickHousePiecesJournal.read(view).latest(attempt.key)), Some(attempt))
    assert(w.storage.publishProblems(claim, rows), "the legacy completion is unaffected")
    val after = seen(w.other, claim, generation)
    assertEquals((after.job, after.pointer, after.receipt, after.pin), (JobState.Complete, Some(generation), None, None))
  }}

  test("a preparation whose incarnation moved after it was sealed completes nothing and takes no receipt: ConflictWithWriter, and a fresh handle sees none of it") { ClickHouseFixture { fixture =>
    val w = world(fixture)
    val claim = w.claimed()
    val rows = w.staged(claim)
    val attempt = prepared(w, claim, 1, omit = false)
    val generation = attempt.key.candidate
    val life = attempt.binding.indexed.get.incarnation
    w.units.writeJoined((_, _, index, _) => index.purgeManifest(claim.sessionId.toString, life))
    val before = seen(w.other, claim, generation)
    assertEquals(tried(w.switching.complete(claim, rows, attempt)), Left(StorageFailureClass.ConflictWithWriter))
    assertEquals(seen(w.other, claim, generation), before)
    assertEquals((before.job, before.pointer, before.receipt, before.pin, before.staged), (JobState.Running, None, None, None, true))
  }}
}
