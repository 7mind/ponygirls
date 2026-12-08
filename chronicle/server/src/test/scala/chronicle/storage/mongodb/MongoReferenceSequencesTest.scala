package chronicle.storage.mongodb

import chronicle.*
import chronicle.api.{IngestReceipt, JobState}
import io.circe.Json
import java.util.UUID
import scala.concurrent.duration.*

/** Sequences of the ledger and of accepted work that the contract suites do not hold, each run through the ports on
  * the in-memory archive and on this store: this store answers as the archive does, and what a sentence of the port
  * says of the answer is stated of both. They are sequences that a worker does not make (an answer recorded after
  * its window was asked whole again, an older revision's run that accepts beside a publication, a run with hundreds
  * of decisions of one content), so no contract case reaches them; the job of an older revision that a sequence
  * needs at work again is planted so (`ContractStore.plant`), under the fence of the claim that held it. No sequence
  * depends on the ids that the stores draw: where the order of two jobs' ids matters, the jobs take their parts by
  * it. */
final class MongoReferenceSequencesTest extends munit.FunSuite {
  override val munitTimeout: Duration = 5.minutes
  private val lease = 300
  /** What `sequence` answers on the in-memory archive, and what it answers on this store. */
  private def onBoth[A](sequence: ContractStore => A): (A, A) = {
    def on(adapter: StoreAdapter): A = {
      var answer = Option.empty[A]
      adapter.store(Fixtures.config())(store => answer = Some(sequence(store)))
      answer.getOrElse(fail("the sequence did not end"))
    }
    (on(MemoryAdapter), on(MongoAdapter))
  }
  private def value(label: String): Json = Json.obj("accepted" -> Json.fromString(label))
  private def reused(label: String): Option[String] = Some(s"reused ${value(label).noSpaces}")
  private def label(work: Option[WindowWork]): Option[String] = work.map { case WindowWork.Accepted(of) => s"accepted ${of.noSpaces}"; case WindowWork.Reused(of) => s"reused ${of.noSpaces}" }
  private def claim(store: ContractStore): Claim = store.archive.claim(Set(store.config.profile), ClaimScope.Owner("a"), lease).getOrElse(fail("no job to claim"))
  /** The first revision of a session of owner a, and the claim of its job. */
  private def begun(store: ContractStore): (IngestReceipt, Claim) = { val receipt = store.archive.ingest("a", Fixtures.snapshot()); receipt -> claim(store) }
  /** The session's next revision, of the same content, once the leases of the claims before have ended, and the claim
    * of its job. */
  private def next(store: ContractStore, session: UUID, revision: Int): Claim = {
    store.advance((lease + 1).seconds)
    val receipt = store.archive.ingest("a", Fixtures.snapshot().copy(source = store.headSnapshot("a", session).source, expectedRevision = revision))
    val taken = claim(store)
    assertEquals((taken.jobId, taken.revision), (receipt.jobId, revision + 1))
    taken
  }
  /** The job of `held` at work again under that claim, with a lease from the store's clock. */
  private def revived(store: ContractStore, held: Claim): Unit =
    store.plant(held.jobId)(row => row.copy(state = JobState.Running, fence = held.fence, until = Some(store.now.plusSeconds(lease.toLong)), error = None))
  /** A decision's key of the claim at `window`, under the content hash of one input that every window of a case shares. */
  private def shared(of: Claim, window: Int): CheckpointKey =
    IndexCheckpoints.key(of, IndexingStage.Annotation, window, 0, "reference-sequences", Json.fromInt(window)).copy(contentHash = Some(IndexCheckpoints.hash(Json.fromString("one input"))))
  /** The references of the job's run: at its coordinates whether the donor's job holds the named work, and the
    * window and the part of that work. */
  private def taken(store: ContractStore, job: UUID, donor: Claim): Map[(IndexingStage, Int, Int), (Boolean, Int, Int)] =
    store.references(job).map((at, named) => at -> (named._1 == donor.jobId, named._2, named._3))

  test("the order of reusable work prefers what the published lineage's root took by reference, also among the decisions of one run: of two decisions that a donor's run holds for one content, the one that the root's run took is taken, and not the one of the lower window (windowWork: among several the published generation's is taken first, one that the run of that lineage's root took by reference)") {
    val (reference, here) = onBoth { store =>
      // The donor's run accepts B at window 1; the next revision's run takes it by reference and publishes, the root
      // of its lineage.
      val (first, donor) = begun(store)
      store.archive.checkpoint(donor, shared(donor, 1), value("B"))
      val root = next(store, first.sessionId, 1)
      val first1 = label(store.archive.windowWork(root, shared(root, 1)))
      assert(ArchiveStateFixtures.switched(store, root))
      val held = taken(store, root.jobId, donor)
      // The donor's run, at work again, accepts A at window 0 for the same content.
      revived(store, donor)
      store.archive.checkpoint(donor, shared(donor, 0), value("A"))
      val third = next(store, first.sessionId, 2)
      (first1, held, label(store.archive.windowWork(third, shared(third, 1))), taken(store, third.jobId, donor))
    }
    assertEquals(here, reference)
    val window1 = Map((IndexingStage.Annotation, 1, 0) -> (true, 1, 0))
    assertEquals(reference, (reused("B"), window1, reused("B"), window1))
  }

  test("a run whose job's id is before its donor's in the order of the keys takes the donor's decision for a content of which it holds hundreds of decisions itself: its own are no candidates and take no place among them (windowWork: the output another run of the claim's source and profile accepted for the key's content hash)") {
    val (reference, here) = onBoth { store =>
      // Two runs of the session at work at once: the second revision's, and the first revision's again under its
      // claim. Of the two, the one whose job's id is the later in the order of the keys is the donor.
      val (first, older) = begun(store)
      val newer = next(store, first.sessionId, 1)
      revived(store, older)
      val (taking, donor) = if (older.jobId.toString < newer.jobId.toString) (older, newer) else (newer, older)
      store.archive.checkpoint(donor, shared(donor, 0), value("the donor's"))
      (1 to 256).foreach(window => store.archive.checkpoint(taking, shared(taking, window), value(s"own $window")))
      (label(store.archive.windowWork(taking, shared(taking, 300))), taken(store, taking.jobId, donor))
    }
    assertEquals(here, reference)
    assertEquals(reference, (reused("the donor's"), Map((IndexingStage.Annotation, 300, 0) -> (true, 0, 0))))
  }

  test("a kept answer is recorded for its reservation and its parts are the window's partial answer, also where the window was asked whole again between the reservation and the answer; this store keeps the window's chain marker then as the in-memory archive does (continueAnnotation: records the reservation's answer as kept and stores the window's kept parts; returns the epoch's non-final answers)") {
    def partial(stops: Vector[Int], chain: UUID): AnnotationPartial =
      AnnotationPartial(ProblemPassages.Decision(Vector(ProblemPassages.Part(ProblemPassages.Point(0, 0), ProblemPassages.Point(stops.last, 0), false, "synthetic goal", Nil))), 8, stops.last, stops.size, stops, chain)
    val continued = Some(AnnotationAttempts.continuedReason)
    val (reference, here) = onBoth { store =>
      val (_, held) = begun(store)
      val key = IndexCheckpoints.annotation(held, 0, Json.fromString("the window's input"))
      val chain = UUID.randomUUID()
      val first = (store.archive.reserveAnnotation(held, key, false), store.archive.continueAnnotation(held, key, 1, partial(Vector(2), chain)))
      val rest = store.archive.reserveAnnotation(held, key, true)
      val whole = store.archive.reserveAnnotation(held, key, false)
      val cleared = store.chainMarkers(held.jobId)
      val late = store.archive.continueAnnotation(held, key, 2, partial(Vector(2, 5), chain))
      val (loaded, active) = store.archive.loadPartial(held, key) match {
        case PartialLoad.Found(stored, ledger, marker) => Some((stored.attempt, stored.coveredFragments, stored.continuations, stored.stops, ledger.map(row => (row.attempt, row.reason)))) -> marker.map(_ == chain)
        case _ => None -> None
      }
      ((first, rest, whole, cleared, late, loaded, store.ledger(held.jobId, 0)), (active, store.chainMarkers(held.jobId).map(_.map(_ == chain))))
    }
    assertEquals(here, reference)
    assertEquals(reference._1, ((AnnotationReservation.Reserved(1), 1), AnnotationReservation.Reserved(2), AnnotationReservation.Reserved(3), List(None), 2,
      Some((Some("2"), Some("5"), Some("2"), Some("{2,5}"), Vector((1, continued), (2, continued), (3, None)))),
      List(LedgerRecord(continued, true, None), LedgerRecord(continued, true, None), LedgerRecord(None, false, None))))
  }
}
