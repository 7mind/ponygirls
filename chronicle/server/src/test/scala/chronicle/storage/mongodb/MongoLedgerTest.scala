package chronicle.storage.mongodb

import chronicle.*
import java.util.UUID
import org.bson.{BsonDocument, BsonNull, BsonValue}
import ponygirls.mongodb.{Doc, MongoFailure}

/** The annotation ledger and the windows' partial answers on the MongoDB storage (Attempts, Windows, Ledger and the
  * operations of CheckpointPorts over them), under claims that the cases make of jobs they plant: what a document of
  * the ledger and of a window holds, with the type of each field, and that one which was not written so cannot be
  * read; that a ledger is a window's, a run's and a budget epoch's own, dense, and that an exhausted one writes
  * nothing; a kept answer's parts as a value beside the window's document, replaced by the next and removed with the
  * partial answer, with the window's acceptance for every run and budget epoch, and with a job that ends superseded;
  * what a claim of an older revision than the head may still write; the bounds of a unit; and two processes at one
  * window. What every store has of the ledger is AnnotationAttemptsContract's and AnnotationContinuationContract's. */
final class MongoLedgerTest extends MongoCheckpointCases {
  private val reason = "annotation-partition-incomplete"
  private val continued = AnnotationAttempts.continuedReason
  private val nothing: BsonValue = BsonNull.VALUE
  private def reserved(attempt: Int): AnnotationReservation = AnnotationReservation.Reserved(attempt)
  /** The kept parts of a window of eight fragments after the kept answers that stopped at `stops`, of the chain
    * `chain`: one problem up to the last stop, whose summary sizes the value. */
  private def partial(stops: Vector[Int], chain: UUID, summary: String = "synthetic goal"): AnnotationPartial =
    AnnotationPartial(ProblemPassages.Decision(Vector(ProblemPassages.Part(ProblemPassages.Point(0, 0), ProblemPassages.Point(stops.last, 0), false, summary, Nil))), 8, stops.last, stops.size, stops, chain)
  private def epoch(claim: Claim): Long = MongoAttempt.epoch(claim)
  private def ledgerKey(claim: Claim, window: Int, attempt: Int): String = s"${claim.jobId}/${claim.runId}/${nineteen(epoch(claim))}/${ten(window)}/${ten(attempt)}"
  private def windowKey(claim: Claim, window: Int): String = s"${claim.jobId}/${claim.runId}/${nineteen(epoch(claim))}/${ten(window)}"
  private def ledger(storage: MongoStorage, claim: Claim, window: Int): Vector[StoredAttempt] = storage.reading(Attempts.window(_, claim.jobId, claim.runId, epoch(claim), window))
  private def windowOf(storage: MongoStorage, claim: Claim, window: Int): Option[StoredWindow] = storage.reading(Windows.get(_, claim.jobId, claim.runId, epoch(claim), window))
  /** The text of the kept parts that the store keeps for the window, read from the documents of its chunks. */
  private def keptText(fixture: MongoFixture, claim: Claim, window: Int): String = {
    val under = s"${claim.jobId}/kept/${claim.runId}/${nineteen(epoch(claim))}/${ten(window)}/"
    rows(fixture, Values.collection).filter(_.getString("_id").getValue.startsWith(under)).map(_.getString("text").getValue).mkString
  }
  private def unreadable(body: => Any)(using munit.Location): Unit = assertEquals(intercept[MongoFailure](body).code, "stored-row")
  /** A window's kept answer under `claim`: its reservation, and the answer kept as `kept`. */
  private def keep(storage: MongoStorage, claim: Claim, key: CheckpointKey, kept: AnnotationPartial): Unit = storage.reserveAnnotation(claim, key, kept.continuations > 1) match {
    case AnnotationReservation.Reserved(attempt) => storage.continueAnnotation(claim, key, attempt, kept); ()
    case other => fail(s"a reservation was to be made: $other")
  }

  test("the collections of the ledger and of accepted work are the catalogue's: the ledger, the windows, the values and the lists of what ended jobs left with no index beside the key's, and the accepted work retains lookup by content hash, source and key alongside the retirement indexes") { MongoFixture { fixture =>
    started(fixture)
    assertEquals(CheckpointPorts.collections.map(_.name), Vector("ch_ledger", "ch_windows", "ch_work", "ch_values", "ch_window_leftovers", "ch_ended_windows"))
    assert(CheckpointPorts.collections.forall(collection => Catalogue.all.contains(collection) && JobPorts.collections.contains(collection)))
    assertEquals(List("ch_ledger", "ch_windows", "ch_values", "ch_window_leftovers", "ch_ended_windows").map(fixture.indexes), List.fill(5)(Set.empty[(String, BsonDocument, Boolean)]))
    val content = ("content", Doc("content" -> Doc.int(1), "source" -> Doc.int(1), "_id" -> Doc.int(1)), false)
    val retirement = Set(Work.EmbeddingOwn, Work.NamedKey).map(index => (index.name, index.keys.toBsonDocument, index.unique))
    val installed = fixture.indexes("ch_work")
    assertEquals(installed, retirement + content)
    assertEquals(CheckpointPorts.collections.map(_.entries), Vector(1, 1, 1 + installed.size, 1, 1, 1))
  }}

  test("a ledger's document holds one authorization under <job>/<run>/<budget epoch>/<window>/<attempt>, each value with the type the layout names and what it lacks as null: as it was reserved, with a rejection's reason, with a kept answer's hash and chain, and with the kept answers before its acceptance; read back it is the authorization") { MongoFixture { fixture =>
    val storage = started(fixture)
    val claim = claimed(storage).claim
    val key = decision(claim, 3)
    val chain = UUID.randomUUID()
    def document(attempt: Int, answered: BsonValue, kept: BsonValue, chained: BsonValue, accepted: BsonValue): BsonDocument = Doc("_id" -> Doc.text(ledgerKey(claim, 3, attempt)),
      "attempt" -> Doc.int(attempt), "input" -> Doc.text(key.inputHash), "fence" -> Doc.long(claim.fence), "reason" -> answered, "kept" -> kept, "chain" -> chained, "accepted" -> accepted)
    assertEquals(storage.reserveAnnotation(claim, key, false), reserved(1))
    assertEquals(rows(fixture, Attempts.collection), Vector(document(1, nothing, nothing, nothing, nothing)))
    assertEquals(storage.rejectAnnotation(claim, key, 1, reason, false), 1)
    assertEquals(storage.reserveAnnotation(claim, key, false), reserved(2))
    val kept = partial(Vector(2), chain)
    assertEquals(storage.continueAnnotation(claim, key, 2, kept), 2)
    assertEquals(storage.reserveAnnotation(claim, key, true), reserved(3))
    storage.acceptAnnotation(claim, key, 3, 1, value("decision"))
    assertEquals(rows(fixture, Attempts.collection), Vector(document(1, Doc.text(reason), nothing, nothing, nothing),
      document(2, Doc.text(continued), Doc.text(kept.keptHash), Doc.text(chain.toString), nothing), document(3, nothing, nothing, nothing, Doc.int(1))))
    val stored = ledger(storage, claim, 3)
    assertEquals(stored, Vector(StoredAttempt(claim.jobId, claim.runId, 0L, 3, 1, key.inputHash, claim.fence, Some(reason), None, None, None),
      StoredAttempt(claim.jobId, claim.runId, 0L, 3, 2, key.inputHash, claim.fence, Some(continued), Some(kept.keptHash), Some(chain), None),
      StoredAttempt(claim.jobId, claim.runId, 0L, 3, 3, key.inputHash, claim.fence, None, None, None, Some(1))))
    assertEquals(stored.map(_.ledger), Vector(AnnotationLedgerRow(1, Some(reason), None, None), AnnotationLedgerRow(2, Some(continued), Some(kept.keptHash), Some(chain)),
      AnnotationLedgerRow(3, None, None, None)))
    assertEquals(stored.map(Attempts.document), rows(fixture, Attempts.collection))
  }}

  test("a window's document holds its partial answer and its chain marker under <job>/<run>/<budget epoch>/<window>: the window's number, the chain that may resume or null, and the partial answer as a document of its own or null; read back it is the window") { MongoFixture { fixture =>
    val storage = started(fixture)
    val claim = claimed(storage).claim
    val key = decision(claim, 5)
    val chain = UUID.randomUUID()
    keep(storage, claim, key, partial(Vector(2), chain))
    val kept = partial(Vector(2, 6), chain)
    keep(storage, claim, key, kept)
    val chunks = Values.cut(kept.keptJson.noSpaces, CheckpointLimits.production.chunkChars).size
    assertEquals(rows(fixture, Windows.collection), Vector(Doc("_id" -> Doc.text(windowKey(claim, 5)), "window" -> Doc.int(5), "active" -> Doc.text(chain.toString),
      "partial" -> Doc("profile" -> Doc.text(profile), "content" -> Doc.text(key.contentHash.get), "input" -> Doc.text(key.inputHash), "chain" -> Doc.text(chain.toString),
        "format" -> Doc.text("annotation-partial-v1"), "keptHash" -> Doc.text(kept.keptHash), "attempt" -> Doc.int(2), "fragments" -> Doc.int(8), "covered" -> Doc.int(6),
        "continuations" -> Doc.int(2), "stops" -> Doc.array(List(Doc.int(2), Doc.int(6))), "chunks" -> Doc.int(chunks)))))
    val stored = StoredWindow(claim.jobId, claim.runId, 0L, 5, Some(KeptPartial(profile, key.contentHash.get, key.inputHash, 2, 8, 6, 2, Vector(2, 6), chain, "annotation-partial-v1", kept.keptHash, chunks)),
      Some(chain))
    assertEquals((chunks, windowOf(storage, claim, 5)), (1, Some(stored)))
    assertEquals((stored.key, stored.chunks, stored.copy(partial = None).chunks), (windowKey(claim, 5), 1, 0))
    storage.discardPartial(claim, key)
    assertEquals(rows(fixture, Windows.collection), Vector(Doc("_id" -> Doc.text(windowKey(claim, 5)), "window" -> Doc.int(5), "active" -> nothing, "partial" -> nothing)))
    assertEquals(windowOf(storage, claim, 5), Some(StoredWindow(claim.jobId, claim.runId, 0L, 5, None, None)))
  }}

  test("a document of the ledger or of a window that the storage did not write so is a fault of the store, stored-row, never a default: a field that is missing or of another type, a number that is not the key's, an id that is not in its canonical form, and a key that is not of the components the keys are written with; through a unit it reaches its caller as a storage failure of the class Fault") { MongoFixture { fixture =>
    val storage = started(fixture)
    val (job, run, chain) = (UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID())
    val attempt = Attempts.document(StoredAttempt(job, run, 2L, 7, 4, "input", 9L, Some(reason), Some("kept"), Some(chain), Some(3)))
    assertEquals(Attempts.attempt(attempt), StoredAttempt(job, run, 2L, 7, 4, "input", 9L, Some(reason), Some("kept"), Some(chain), Some(3)))
    def changed(written: BsonDocument)(change: BsonDocument => Any): BsonDocument = { val other = written.clone(); change(other); other }
    List("attempt", "input", "fence", "reason", "kept", "chain", "accepted").foreach(field => unreadable(Attempts.attempt(changed(attempt)(_.remove(field)))))
    List[BsonDocument => Any](_.put("attempt", Doc.int(5)), _.put("attempt", Doc.long(4L)), _.put("fence", Doc.int(9)), _.put("chain", Doc.text("no id")), _.put("accepted", Doc.text("3")),
      _.put("reason", Doc.int(1)), _.put("_id", Doc.text(s"$job/$run/${nineteen(2L)}/${ten(7)}")), _.put("_id", Doc.text(s"$job/$run/${nineteen(2L)}/${ten(7)}/${ten(4)}/${ten(0)}")),
      _.put("_id", Doc.text(s"$job/$run/${nineteen(2L)}/${ten(7)}/4")), _.put("_id", Doc.text(s"$job/$run/2/${ten(7)}/${ten(4)}")),
      _.put("_id", Doc.text(s"${job.toString.toUpperCase}/$run/${nineteen(2L)}/${ten(7)}/${ten(4)}")), _.put("_id", Doc.text(s"$job/$run/${nineteen(2L)}/${"9" * 10}/${ten(4)}")))
      .foreach(change => unreadable(Attempts.attempt(changed(attempt)(change))))

    val whole = StoredWindow(job, run, 2L, 7, Some(KeptPartial(profile, "content", "input", 4, 8, 6, 2, Vector(2, 6), chain, "annotation-partial-v1", "hash", 3)), Some(chain))
    val window = Windows.document(whole)
    val cleared = whole.copy(partial = None, marker = ChainMarker.Cleared)
    assertEquals((Windows.window(window), Windows.window(Windows.document(cleared))), (whole, cleared))
    List("window", "partial").foreach(field => unreadable(Windows.window(changed(window)(_.remove(field)))))
    unreadable(Windows.window(changed(Windows.document(cleared))(_.remove("active"))))
    List("profile", "content", "input", "chain", "format", "keptHash", "attempt", "fragments", "covered", "continuations", "stops", "chunks")
      .foreach(field => unreadable(Windows.window(changed(window)(_.getDocument("partial").remove(field)))))
    List[BsonDocument => Any](_.put("window", Doc.int(8)), _.put("active", Doc.text("no id")), _.put("partial", Doc.text("kept")), _.getDocument("partial").put("stops", Doc.array(List(Doc.long(2L)))),
      _.getDocument("partial").put("chunks", Doc.long(3L)), _.getDocument("partial").put("chain", Doc.text("no id")), _.put("_id", Doc.text(s"$job/$run/${nineteen(2L)}")),
      _.put("_id", Doc.text(s"$job/$run/${nineteen(2L)}/${ten(7)}/${ten(0)}")), _.put("_id", Doc.text(s"$job/$run/${nineteen(2L)}/7")))
      .foreach(change => unreadable(Windows.window(changed(window)(change))))

    val claim = claimed(storage).claim
    val key = decision(claim, 0)
    assertEquals(storage.reserveAnnotation(claim, key, false), reserved(1))
    storage.writing(_.in("ch_ledger").put(changed(rows(fixture, Attempts.collection).head)(_.remove("fence"))))
    assertEquals(failed(storage.reserveAnnotation(claim, key, false)), (StorageFailureClass.Fault, Some("stored-row")))
    assertEquals(failed(storage.loadPartial(claim, key)), (StorageFailureClass.Fault, Some("stored-row")))
    storage.writing(_.in("ch_windows").put(Doc("_id" -> Doc.text(windowKey(claim, 1)), "window" -> Doc.int(1), "active" -> nothing)))
    assertEquals(failed(storage.loadPartial(claim, decision(claim, 1))), (StorageFailureClass.Fault, Some("stored-row")))
    assertEquals(failed(storage.checkpoint(claim, decision(claim, 1), value("decision"))), (StorageFailureClass.Fault, Some("stored-row")))
  }}

  test("a ledger is a window's, a run's and a budget epoch's own, its authorizations numbered densely from 1: another window of the run, the job under another run and the job in its next budget epoch each begin at 1, the job's earlier ledgers stay, and a claim of the job's earlier fence reserves nothing") { MongoFixture { fixture =>
    val storage = started(fixture)
    val first = claimed(storage)
    (1 to 3).foreach(attempt => assertEquals(storage.reserveAnnotation(first.claim, decision(first.claim, 0)), reserved(attempt)))
    assertEquals(storage.reserveAnnotation(first.claim, decision(first.claim, 1)), reserved(1))
    // The job under another run, as a retry of a Complete job or a rebuild gives it one.
    val rerun = replanted(storage, first.job)(job => job.copy(run = UUID.randomUUID(), fence = job.fence + 1))
    assertEquals(storage.reserveAnnotation(rerun.claim, decision(rerun.claim, 0)), reserved(1))
    // The job in its next budget epoch, as an owner's retry leaves it.
    val retried = replanted(storage, rerun.job)(job => job.copy(retryEpoch = 1L, fence = job.fence + 1))
    (1 to 2).foreach(attempt => assertEquals(storage.reserveAnnotation(retried.claim, decision(retried.claim, 0)), reserved(attempt)))
    assertEquals(keys(fixture, Attempts.collection).toSet, (1 to 3).map(ledgerKey(first.claim, 0, _)).toSet + ledgerKey(first.claim, 1, 1) + ledgerKey(rerun.claim, 0, 1) ++
      (1 to 2).map(ledgerKey(retried.claim, 0, _)))
    assertEquals((ledgerKey(rerun.claim, 0, 1) == ledgerKey(retried.claim, 0, 1), epoch(retried.claim)), (false, 1L))
    val before = (kept(fixture), head(storage))
    List(first.claim, rerun.claim).foreach(earlier => assertEquals(refusal(storage.reserveAnnotation(earlier, decision(earlier, 0))), stale))
    // A claim that names another budget epoch than its job's was not handed out by this archive.
    assertEquals(refusal(storage.reserveAnnotation(retried.claim.copy(attempt = new MongoAttempt(0L)), decision(retried.claim, 0))),
      DomainError("internal", "the claim's attempt was not handed out by this archive"))
    assertEquals((kept(fixture), head(storage)), before)
  }}

  test("a ledger that is exhausted reserves nothing: after the fifth rejection, and after the tenth reservation, the next request is answered with the exhaustion, as the read of the window's partial answer is, and writes nothing; an answer's record is written once, and a repeat with the same reason writes nothing either: no head moves") { MongoFixture { fixture =>
    val storage = started(fixture)
    val claim = claimed(storage).claim
    val key = decision(claim, 0)
    (1 to AnnotationAttempts.rejectionLimit).foreach { attempt =>
      assertEquals(storage.reserveAnnotation(claim, key), reserved(attempt))
      assertEquals(storage.rejectAnnotation(claim, key, attempt, reason), attempt)
    }
    val rejected = (kept(fixture), head(storage))
    assertEquals(storage.rejectAnnotation(claim, key, 5, reason), 5)
    assertEquals(code(storage.rejectAnnotation(claim, key, 5, "annotation-token-limit")), "internal")
    assertEquals(storage.reserveAnnotation(claim, key), AnnotationReservation.Exhausted(reason, 5))
    assertEquals(storage.reserveAnnotation(claim, key, false), AnnotationReservation.Exhausted(reason, 5))
    assertEquals(storage.loadPartial(claim, key), PartialLoad.Exhausted(reason, 5))
    assertEquals((kept(fixture), head(storage)), rejected)
    val other = decision(claim, 1)
    (1 to AnnotationAttempts.reservationLimit).foreach(attempt => assertEquals(storage.reserveAnnotation(claim, other, false), reserved(attempt)))
    val spent = (kept(fixture), head(storage))
    assertEquals(storage.reserveAnnotation(claim, other, false), AnnotationReservation.Exhausted(AnnotationAttempts.callLimitReason, 10))
    assertEquals(storage.loadPartial(claim, other), PartialLoad.Exhausted(AnnotationAttempts.callLimitReason, 10))
    assertEquals((kept(fixture), head(storage)), spent)
    // A ledger beyond its limit, which no unit of this storage writes, is told and not cut.
    storage.writing(Attempts.putting(StoredAttempt(claim.jobId, claim.runId, 0L, 1, 11, other.inputHash, claim.fence, None, None, None, None)).write)
    assertEquals(refusal(storage.reserveAnnotation(claim, other, false)), DomainError("internal", "annotation attempt input identity mismatch"))
  }}

  test("a kept answer is recorded in the ledger, and the window's kept parts are its partial answer: a value of its own beside the window's document, written by the unit that names it; the chain's next kept answer takes their place and the chunks of the earlier ones are gone; the partial answer is loaded with the window's ledger and its chain; and each is progress of the attempt") { MongoFixture { fixture =>
    val storage = started(fixture, bounded(CheckpointLimits(chunkChars = 16, valueChunks = 64, windowParts = 10, candidates = 10, superseded = 4096)))
    val claim = claimed(storage).claim
    val key = decision(claim, 0)
    val chain = UUID.randomUUID()
    def chunksOf(kept: AnnotationPartial): Int = Values.cut(kept.keptJson.noSpaces, 16).size
    def loaded(kept: AnnotationPartial, attempt: Int, rows: Vector[AnnotationLedgerRow]): PartialLoad = PartialLoad.Found(StoredPartial(Some("annotation-partial-v1"), Some(profile), key.contentHash,
      Some(key.inputHash), Some(attempt.toString), Some("8"), Some(kept.covered.toString), Some(kept.continuations.toString), Some(kept.stops.mkString("{", ",", "}")), Some(chain.toString),
      Some(kept.keptJson.noSpaces), Some(kept.keptHash)), rows, Some(chain))
    assertEquals(storage.loadPartial(claim, key), PartialLoad.Missing(0))
    assertEquals(storage.reserveAnnotation(claim, key, false), reserved(1))
    assertEquals((rows(fixture, Windows.collection), MongoAttempt.of(claim).progressed), (Vector.empty, false), "a window has a document from its first kept answer")
    val first = partial(Vector(2), chain, "a goal of some length, so that its kept parts are several chunks")
    val before = head(storage)
    assertEquals(storage.continueAnnotation(claim, key, 1, first), 1)
    assertEquals((head(storage), MongoAttempt.of(claim).progressed), (before + 1, true))
    assert(chunksOf(first) > 3, chunksOf(first).toString)
    assertEquals(keys(fixture, Values.collection), (0 until chunksOf(first)).toVector.map(number => s"${claim.jobId}/kept/${claim.runId}/${nineteen(0L)}/${ten(0)}/${ten(number)}"))
    assertEquals((keptText(fixture, claim, 0), windowOf(storage, claim, 0).map(_.chunks)), (first.keptJson.noSpaces, Some(chunksOf(first))))
    val one = Vector(AnnotationLedgerRow(1, Some(continued), Some(first.keptHash), Some(chain)))
    assertEquals(storage.loadPartial(claim, key), loaded(first, 1, one))
    // The same answer kept again is recorded already, and its parts do not extend the chain: nothing changes.
    val kept = (this.kept(fixture), head(storage))
    assertEquals(refusal(storage.continueAnnotation(claim, key, 1, first)), DomainError("internal", "annotation partial does not extend its chain"))
    assertEquals((this.kept(fixture), head(storage)), kept)
    // The next kept answer of the chain: fewer chunks than the first had, and none of the first is left.
    assertEquals(storage.reserveAnnotation(claim, key, true), reserved(2))
    val second = partial(Vector(2, 5), chain, "short")
    assert(chunksOf(second) < chunksOf(first), s"${chunksOf(second)} ${chunksOf(first)}")
    assertEquals(storage.continueAnnotation(claim, key, 2, second), 2)
    assertEquals(keys(fixture, Values.collection).size, chunksOf(second))
    assertEquals((keptText(fixture, claim, 0), windowOf(storage, claim, 0).map(_.chunks)), (second.keptJson.noSpaces, Some(chunksOf(second))))
    val two = one :+ AnnotationLedgerRow(2, Some(continued), Some(second.keptHash), Some(chain))
    assertEquals(storage.loadPartial(claim, key), loaded(second, 2, two))
    // And one of more chunks again.
    assertEquals(storage.reserveAnnotation(claim, key, true), reserved(3))
    val third = partial(Vector(2, 5, 7), chain, "a goal that is longer than both of the goals that were kept before it, by some chunks")
    assertEquals(storage.continueAnnotation(claim, key, 3, third), 3)
    assertEquals((keys(fixture, Values.collection).size, keptText(fixture, claim, 0)), (chunksOf(third), third.keptJson.noSpaces))
    assertEquals(storage.loadPartial(claim, key), loaded(third, 3, two :+ AnnotationLedgerRow(3, Some(continued), Some(third.keptHash), Some(chain))))
    // A reservation that was answered otherwise keeps no answer, and a key without a content hash no parts.
    assertEquals(storage.reserveAnnotation(claim, key, true), reserved(4))
    assertEquals(refusal(storage.continueAnnotation(claim, key, 3, partial(Vector(2, 5, 7, 8), chain))), DomainError("internal", "annotation continuation reservation mismatch"))
    assertEquals(refusal(storage.continueAnnotation(claim, key.copy(contentHash = None), 4, partial(Vector(2, 5, 7, 8), chain))), DomainError("internal", "annotation partial requires a content hash"))
  }}

  test("a request for the whole window ends the window's earlier chain: its marker names no chain from then on, and its partial answer stays until it is discarded; a request for the rest of the window, and one of a run without continuations, leave the marker; a discard removes the partial answer with its kept parts and clears the marker, the window's document stays, and a discard that finds neither writes nothing") { MongoFixture { fixture =>
    val storage = started(fixture)
    val claim = claimed(storage).claim
    val key = decision(claim, 0)
    val chain = UUID.randomUUID()
    val kept = partial(Vector(3), chain)
    keep(storage, claim, key, kept)
    def marker: Option[UUID] = windowOf(storage, claim, 0).flatMap(_.active)
    assertEquals(marker, Some(chain))
    assertEquals(storage.reserveAnnotation(claim, key, true), reserved(2))
    assertEquals(storage.reserveAnnotation(claim, key), reserved(3))
    assertEquals(marker, Some(chain))
    assertEquals(storage.reserveAnnotation(claim, key, false), reserved(4))
    assertEquals((marker, windowOf(storage, claim, 0).map(_.chunks), keptText(fixture, claim, 0)), (None, Some(1), kept.keptJson.noSpaces))
    storage.loadPartial(claim, key) match {
      case PartialLoad.Found(partial, ledger, active) => assertEquals((partial.kept, ledger.map(_.attempt), active), (Some(kept.keptJson.noSpaces), Vector(1, 2, 3, 4), None))
      case other => fail(s"the partial answer stays until it is discarded: $other")
    }
    // A whole-window request of a window whose marker is clear writes its authorization alone.
    val cleared = rows(fixture, Windows.collection)
    assertEquals(storage.reserveAnnotation(claim, key, false), reserved(5))
    assertEquals(rows(fixture, Windows.collection), cleared)
    val before = head(storage)
    storage.discardPartial(claim, key)
    assertEquals((head(storage), windowOf(storage, claim, 0), rows(fixture, Values.collection)), (before + 1, Some(StoredWindow(claim.jobId, claim.runId, 0L, 0, None, None)), Vector.empty))
    assertEquals(storage.loadPartial(claim, key), PartialLoad.Missing(1))
    storage.discardPartial(claim, key)
    storage.discardPartial(claim, decision(claim, 1))
    assertEquals((head(storage), keys(fixture, Windows.collection)), (before + 1, Vector(windowKey(claim, 0))))
    assertEquals(code(storage.discardPartial(claim, part(claim, 0, 0))), "internal")
    // A new chain of the window begins where the earlier one was discarded.
    val next = UUID.randomUUID()
    assertEquals(storage.continueAnnotation(claim, key, 5, partial(Vector(4), next)), 2)
    assertEquals(marker, Some(next))
  }}

  test("an acceptance removes what the store keeps of the window for every run and budget epoch of the job, each window's document with its kept parts, and nothing of another window or of another job; it keeps the decision and records the acceptance, all in one unit; the acceptance of a run without continuations removes the same") { MongoFixture { fixture =>
    val storage = started(fixture)
    val first = claimed(storage)
    val other = claimed(storage)
    // Kept answers of windows 0 and 1 under the job's first run, of window 0 under its second run and in its next
    // budget epoch, and of window 0 of another job.
    keep(storage, first.claim, decision(first.claim, 0), partial(Vector(2), UUID.randomUUID()))
    keep(storage, first.claim, decision(first.claim, 1), partial(Vector(3), UUID.randomUUID()))
    val rerun = replanted(storage, first.job)(job => job.copy(run = UUID.randomUUID(), fence = job.fence + 1))
    keep(storage, rerun.claim, decision(rerun.claim, 0), partial(Vector(4), UUID.randomUUID()))
    keep(storage, rerun.claim, decision(rerun.claim, 1), partial(Vector(4), UUID.randomUUID()))
    val retried = replanted(storage, rerun.job)(job => job.copy(retryEpoch = 1L, fence = job.fence + 1))
    val chain = UUID.randomUUID()
    keep(storage, retried.claim, decision(retried.claim, 0), partial(Vector(5), chain))
    keep(storage, other.claim, decision(other.claim, 0), partial(Vector(6), UUID.randomUUID()))
    val windows = Set(windowKey(first.claim, 0), windowKey(first.claim, 1), windowKey(rerun.claim, 0), windowKey(rerun.claim, 1), windowKey(retried.claim, 0), windowKey(other.claim, 0))
    assertEquals((keys(fixture, Windows.collection).toSet, keys(fixture, Values.collection).size), (windows, 6))
    val key = decision(retried.claim, 0)
    assertEquals(storage.reserveAnnotation(retried.claim, key, true), reserved(2))
    val before = head(storage)
    storage.acceptAnnotation(retried.claim, key, 2, 1, value("window 0"))
    assertEquals(head(storage), before + 1, "one unit")
    assertEquals(keys(fixture, Windows.collection).toSet, Set(windowKey(first.claim, 1), windowKey(rerun.claim, 1), windowKey(other.claim, 0)))
    val at = Coordinates(retried.claim.jobId, retried.claim.runId, IndexingStage.Annotation, 0, 0)
    assertEquals(keys(fixture, Values.collection).toSet, Set(Values.ofWindow(first.claim.jobId, first.claim.runId, 0L, 1).key(0), Values.ofWindow(rerun.claim.jobId, rerun.claim.runId, 0L, 1).key(0),
      Values.ofWindow(other.claim.jobId, other.claim.runId, 0L, 0).key(0), Values.ofWork(at).key(0)))
    assertEquals((storage.checkpoint(retried.claim, key), ledger(storage, retried.claim, 0).map(stored => (stored.reason, stored.accepted))),
      (Some(value("window 0")), Vector((Some(continued), None), (None, Some(1)))))
    // Recorded once: the same acceptance again finds its work and its record, and writes nothing.
    storage.acceptAnnotation(retried.claim, key, 2, 1, value("window 0"))
    assertEquals(head(storage), before + 1)
    assertEquals(refusal(storage.acceptAnnotation(retried.claim, key, 2, 0, value("window 0"))), DomainError("internal", "annotation acceptance reservation mismatch"))
    assertEquals(refusal(storage.acceptAnnotation(retried.claim, key, 1, 1, value("window 0"))), DomainError("internal", "annotation acceptance reservation mismatch"))
    // A run without continuations accepts by a checkpoint, which removes the same.
    storage.checkpoint(retried.claim, decision(retried.claim, 1), value("window 1"))
    assertEquals(keys(fixture, Windows.collection), Vector(windowKey(other.claim, 0)))
    assertEquals(keys(fixture, Values.collection).toSet, Set(Values.ofWindow(other.claim.jobId, other.claim.runId, 0L, 0).key(0), Values.ofWork(at).key(0), Values.ofWork(at.copy(window = 1)).key(0)))
    // An embedding part removes nothing of a window.
    storage.checkpoint(other.claim, part(other.claim, 0, 0), value("vectors"))
    assertEquals(keys(fixture, Windows.collection), Vector(windowKey(other.claim, 0)))
  }}

  test("a job that ends superseded loses what the store keeps of its windows, each window's document with its kept parts, counted before anything is written; its ledger and its accepted work stay, and so does everything of another job; more jobs than one statement asks for are all read, and a job that kept no part adds nothing") { MongoFixture { fixture =>
    val storage = started(fixture, bounded(CheckpointLimits(chunkChars = 16, valueChunks = 64, windowParts = 10, candidates = 10, superseded = 4096)))
    val ended = claimed(storage)
    val other = claimed(storage)
    val plain = claimed(storage)
    keep(storage, ended.claim, decision(ended.claim, 0), partial(Vector(2), UUID.randomUUID()))
    keep(storage, ended.claim, decision(ended.claim, 1), partial(Vector(3), UUID.randomUUID()))
    storage.discardPartial(ended.claim, decision(ended.claim, 1))
    storage.checkpoint(ended.claim, decision(ended.claim, 2), value("accepted"))
    keep(storage, other.claim, decision(other.claim, 0), partial(Vector(4), UUID.randomUUID()))
    assertEquals(storage.reserveAnnotation(plain.claim, decision(plain.claim, 0)), reserved(1))
    val chunks = windowOf(storage, ended.claim, 0).map(_.chunks).getOrElse(fail("the window keeps a partial answer"))
    assert(chunks > 1, chunks.toString)
    val before = kept(fixture)
    val bounds = storage.limits.jobs.checkpoints
    val (counted, alone, none) = storage.reading(unit => (CheckpointPorts.superseding(unit, List(ended.job.id, plain.job.id), bounds), JobDocs.superseding(unit, List(ended.job), bounds),
      CheckpointPorts.superseding(unit, List(plain.job.id, UUID.randomUUID()), bounds)))
    assertEquals((counted.documents, counted.indexEntries), (2L + chunks, 2L + chunks), "two windows, one of them with kept parts")
    assertEquals((alone.documents, alone.indexEntries), (3L + chunks, JobDocs.collection.entries + 2L + chunks), "and the job")
    assertEquals(none, JobWrites.none)
    assertEquals(kept(fixture), before, "counted, and nothing written")
    val headBefore = head(storage)
    storage.writing(storage.supersede(_, List(ended.job, plain.job)))
    assertEquals(head(storage), headBefore + 1)
    val gone = Set("ch_windows" -> windowKey(ended.claim, 0), "ch_windows" -> windowKey(ended.claim, 1)) ++
      (0 until chunks).map(number => "ch_values" -> Values.ofWindow(ended.claim.jobId, ended.claim.runId, 0L, 0).key(number))
    assertEquals((before.keySet -- kept(fixture).keySet, kept(fixture)), (gone, before -- gone))
    assertEquals(storage.reading(unit => List(ended.job, plain.job, other.job).map(job => JobDocs.get(unit, job.id))), List(Some(ended.job.superseded), Some(plain.job.superseded), Some(other.job)))
    // More jobs than one statement asks for, of which the first, one in the middle and the last kept a part.
    val many = Vector.fill(2 * Windows.JobsAsked + 5)(UUID.randomUUID())
    val keeping = Vector(many.head, many(Windows.JobsAsked), many.last)
    storage.writing { unit =>
      keeping.foreach { job =>
        val window = StoredWindow(job, UUID.randomUUID(), 0L, 0, Some(KeptPartial(profile, "content", "input", 1, 8, 2, 1, Vector(2), UUID.randomUUID(), "annotation-partial-v1", "hash", 2)), None)
        Windows.putting(window).and(Values.writing(window.place, Vector("kept", "parts"))).write(unit)
      }
    }
    val all = storage.reading(CheckpointPorts.superseding(_, many ++ many, bounds))
    assertEquals((all.documents, all.indexEntries), (9L, 9L))
    storage.writing(all.write)
    assertEquals(kept(fixture), before -- gone)
  }}

  test("a claim of a revision that is no longer its source's head keeps the writes of a whole window and never reads, extends, accepts or discards kept parts: those are refused stale-claim and change nothing, while its reservations, its rejections and its acceptance of a whole window's answer go on") { MongoFixture { fixture =>
    val storage = started(fixture)
    val held = claimed(storage)
    val claim = held.claim
    val key = decision(claim, 0)
    val chain = UUID.randomUUID()
    keep(storage, claim, key, partial(Vector(2), chain))
    assertEquals(storage.reserveAnnotation(claim, key, true), reserved(2))
    storage.writing(Sources.advance(_, held.job.source, 2))
    val before = (kept(fixture), head(storage))
    assertEquals(refusal(storage.loadPartial(claim, key)), stale)
    assertEquals(refusal(storage.reserveAnnotation(claim, key, true)), stale)
    assertEquals(refusal(storage.rejectAnnotation(claim, key, 2, reason, true)), stale)
    assertEquals(refusal(storage.continueAnnotation(claim, key, 2, partial(Vector(2, 5), chain))), stale)
    assertEquals(refusal(storage.acceptAnnotation(claim, key, 2, 1, value("decision"))), stale)
    assertEquals(refusal(storage.discardPartial(claim, key)), stale)
    assertEquals((kept(fixture), head(storage)), before)
    // A window without a partial answer is read, and whole windows are written, as before.
    assertEquals(storage.loadPartial(claim, decision(claim, 1)), PartialLoad.Missing(0))
    assertEquals(storage.rejectAnnotation(claim, key, 2, reason, false), 2)
    assertEquals(storage.reserveAnnotation(claim, key, false), reserved(3))
    assertEquals(windowOf(storage, claim, 0).map(_.active), Some(None))
    storage.acceptAnnotation(claim, key, 3, 0, value("decision"))
    assertEquals((storage.checkpoint(claim, key), keys(fixture, Windows.collection)), (Some(value("decision")), Vector.empty))
  }}

  test("a claim whose attempt this storage did not hand out is taken by no operation of the ledger or of accepted work: each refuses it internal, while its job is Running under its fence and once the job has ended, and writes nothing; the same claim with the attempt that the take handed out is served") { MongoFixture { fixture =>
    val storage = started(fixture)
    val held = claimed(storage)
    val key = decision(held.claim, 0)
    keep(storage, held.claim, key, partial(Vector(2), UUID.randomUUID()))
    storage.checkpoint(held.claim, part(held.claim, 0, 0), value("vectors"))
    val foreign = held.claim.copy(attempt = ClaimAttempt.unclaimed())
    val refused = DomainError("internal", "the claim's attempt was not handed out by this archive")
    val operations = List[(String, Claim => Any)](
      "reserveAnnotation" -> (storage.reserveAnnotation(_, key)), "reserveAnnotation, a prefix" -> (storage.reserveAnnotation(_, key, true)),
      "rejectAnnotation" -> (storage.rejectAnnotation(_, key, 1, reason)), "rejectAnnotation, a prefix" -> (storage.rejectAnnotation(_, key, 1, reason, true)),
      "loadPartial" -> (storage.loadPartial(_, key)), "discardPartial" -> (storage.discardPartial(_, key)),
      "continueAnnotation" -> (storage.continueAnnotation(_, key, 1, partial(Vector(2, 5), UUID.randomUUID()))), "acceptAnnotation" -> (storage.acceptAnnotation(_, key, 1, 1, value("decision"))),
      "checkpoint, read" -> (claim => storage.checkpoint(claim, part(claim, 0, 0))), "checkpoint" -> (claim => storage.checkpoint(claim, part(claim, 0, 1), value("vectors"))),
      "windowWork" -> (storage.windowWork(_, key)), "windowDecision" -> (storage.windowDecision(_, key, false)), "publishedContent" -> (storage.publishedContent(_)),
      "discardCheckpoints" -> (storage.discardCheckpoints(_, IndexingStage.Embedding, 0)), "discardCheckpoints, no stage of accepted work" -> (storage.discardCheckpoints(_, IndexingStage.Publication, 0)))
    def all(): Unit = {
      val before = (kept(fixture), head(storage))
      operations.foreach((name, operation) => assertEquals(refusal(operation(foreign)), refused, name))
      assertEquals((kept(fixture), head(storage)), before)
    }
    all()
    assert(storage.loadPartial(held.claim, key).isInstanceOf[PartialLoad.Found])
    assertEquals(storage.checkpoint(held.claim, part(held.claim, 0, 0)), Some(value("vectors")))
    storage.writing(storage.supersede(_, List(held.job)))
    all()
    assertEquals(refusal(storage.loadPartial(held.claim, key)), stale)
  }}

  test("what a unit of the ledger writes is admitted under the bounds of a unit before its first write: a kept answer whose documents are more than a unit holds is refused unit-too-large and nothing of it exists; within the bounds it is kept") { MongoFixture { fixture =>
    val checkpoints = CheckpointLimits(chunkChars = 16, valueChunks = 64, windowParts = 10, candidates = 10, superseded = 4096)
    val storage = started(fixture, bounded(checkpoints))
    val claim = claimed(storage).claim
    val key = decision(claim, 0)
    val kept = partial(Vector(2), UUID.randomUUID(), "a goal of some length, so that its kept parts are several chunks")
    val chunks = Values.cut(kept.keptJson.noSpaces, 16).size
    assertEquals(storage.reserveAnnotation(claim, key, false), reserved(1))
    // The reservation's document, the window's and the chunks.
    def under(unit: UnitBounds): MongoStorage = fixture.storage(fixture.store(), config, bounded(checkpoints).copy(unit = unit), UnitSeam.none)
    val before = (this.kept(fixture), head(storage))
    List(UnitBounds(chunks + 1, chunks + 2), UnitBounds(chunks + 2, chunks + 1)).foreach { narrow =>
      val refused = intercept[StorageFailure](under(narrow).continueAnnotation(claim, key, 1, kept))
      assertEquals((refused.failureClass, refused.state, refused.origin.getMessage), (StorageFailureClass.UnitTooLarge, Some("unit-bounds"),
        s"a unit would write ${chunks + 2} documents and ${chunks + 2} index entries, and one unit of this store writes at most ${narrow.documents} and ${narrow.indexEntries}"))
    }
    assertEquals((this.kept(fixture), head(storage)), before)
    assertEquals(under(UnitBounds(chunks + 2, chunks + 2)).continueAnnotation(claim, key, 1, kept), 1)
    assertEquals(keptText(fixture, claim, 0), kept.keptJson.noSpaces)
    // The next kept answer removes those chunks and writes its own: both count.
    assertEquals(storage.reserveAnnotation(claim, key, true), reserved(2))
    val next = partial(Vector(2, 5), kept.chain, "short")
    val fewer = Values.cut(next.keptJson.noSpaces, 16).size
    assertEquals(failed(under(UnitBounds(chunks + fewer + 1, chunks + fewer + 2)).continueAnnotation(claim, key, 2, next)), (StorageFailureClass.UnitTooLarge, Some("unit-bounds")))
    assertEquals(under(UnitBounds(chunks + fewer + 2, chunks + fewer + 2)).continueAnnotation(claim, key, 2, next), 2)
    assertEquals(keptText(fixture, claim, 0), next.keptJson.noSpaces)
  }}

  test("the ledger's numbers stay dense between two processes: a reservation whose unit read the window's ledger before another process reserved for the window is refused for the other writer where it writes, and nothing of it exists; made again it reserves the next number; and a reservation made while another process's unit holds the window's next authorization is refused there") { MongoFixture { fixture =>
    val seam = new Around
    val storage = started(fixture, Limits.production, seam)
    val other = fixture.storage(config)
    val claim = claimed(storage).claim
    val key = decision(claim, 0)
    // The other process's reservation is committed after this unit's state was taken and before its work.
    seam.before = name => if (name == Units.ReserveAnnotation) { seam.before = _ => (); assertEquals(other.reserveAnnotation(claim, key), reserved(1)) }
    assertEquals(failed(storage.reserveAnnotation(claim, key))._1, StorageFailureClass.ConflictWithWriter)
    assertEquals(ledger(storage, claim, 0).map(_.attempt), Vector(1))
    assertEquals(storage.reserveAnnotation(claim, key), reserved(2))
    // This unit has written the window's third authorization and is open: the other process's is refused.
    seam.after = name => if (name == Units.ReserveAnnotation) { seam.after = _ => (); assertEquals(failed(other.reserveAnnotation(claim, key))._1, StorageFailureClass.ConflictWithWriter) }
    assertEquals(storage.reserveAnnotation(claim, key), reserved(3))
    assertEquals(other.reserveAnnotation(claim, key), reserved(4))
    assertEquals(ledger(storage, claim, 0).map(_.attempt), Vector(1, 2, 3, 4))
  }}
}
