package chronicle.storage.mongodb

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.storage.transfer.{Backend, ExportView, ExportWitness, FreezeId, FreezeRequest, Frozen, NativeHead, Refusal, Reservation, TargetId, TransferFailure}
import chronicle.storage.transfer.ImportClosure
import chronicle.storage.transfer.Manifest.*
import io.circe.Json
import java.time.Instant
import java.util.UUID
import org.bson.RawBsonDocument

final class MongoTransferWorkAcceptedTest extends MongoCheckpointCases {
  import MongoTransferWorkAcceptedCodec.*
  private val limits = CheckpointLimits.production
  private val scopeOwner = ClaimScope.Owner("a")
  private val digest = Digest.hash(utf8("accepted work fixture"))
  private val clock = Instant.parse("2026-03-04T05:06:07Z")

  private def witness(storage: MongoStorage, fixture: MongoFixture): ExportWitness.Target = {
    val target = TargetId(UUID.randomUUID(), fixture.db.name, Backend.MongoDB)
    val request = FreezeRequest(FreezeId(UUID.randomUUID()), target, Placement.Store)
    val frozen = Frozen(request, Header(PostgresLifecycle.searchFillSchema._2, UUID.randomUUID(), request.id.value, clock, Placement.Store, digest, digest, digest, digest))
    ExportWitness.Target(Reservation(frozen, digest), NativeHead(target, head(storage), digest.bytes))
  }
  private def page(store: MongoStorage, at: ExportWitness.Target, kind: Kind, after: Option[Cursor] = None, bounds: Bounds = Bounds.Production): Page =
    store.reading(MongoTransferWorkAccepted.page(_, at, kind, after, bounds))
  private def all(store: MongoStorage, at: ExportWitness.Target, kind: Kind, bounds: Bounds = Bounds.Production): Vector[Record] = {
    var result = Vector.empty[Record]
    var more = true
    var next = Option.empty[Cursor]
    while (more) {
      val current = page(store, at, kind, next, bounds)
      result ++= current.records
      next = current.next
      more = next.nonEmpty
    }
    result
  }
  private def closure(store: MongoStorage, at: ExportWitness.Target): Unit = {
    var more = true
    var next = Option.empty[Bytes]
    while (more) {
      next = store.reading(MongoTransferWorkAccepted.checkProducts(_, at, next, Bounds(2, Bounds.Production.bytes)))
      more = next.nonEmpty
    }
  }
  private def ordered(rows: Record*): Vector[Record] = rows.toVector.sortBy(key)(using keyOrder)
  private def refused(expected: Refusal, record: Record)(work: => Any): Unit = {
    val failure = intercept[TransferFailure](work)
    assertEquals((failure.code, failure.kind, failure.range), (expected, Some(record.kind), Some(rangeOf(key(record)))))
  }
  private def loadNow: String = java.nio.file.Files.readString(java.nio.file.Path.of("/proc/loadavg")).takeWhile(_ != ' ')
  private def allocated[A](label: String)(read: => A): A = {
    val bean = java.lang.management.ManagementFactory.getThreadMXBean.asInstanceOf[com.sun.management.ThreadMXBean]
    val thread = Thread.currentThread().threadId()
    val before = bean.getThreadAllocatedBytes(thread)
    val answer = read
    println(s"WORK accepted $label: ${bean.getThreadAllocatedBytes(thread) - before} cumulative bytes allocated on the read thread")
    answer
  }
  private def measured(name: String)(run: => Unit): Unit = {
    val start = System.nanoTime()
    val load = loadNow
    try run finally println(f"WORK accepted: $name ${(System.nanoTime() - start) / 1e6}%.1f ms at load $load -> $loadNow")
  }
  private def accepted(claim: Claim, key: CheckpointKey, stage: Stage, json: Json): Record.Checkpoint =
    Record.Checkpoint(CheckpointId(Run(claim.jobId, claim.runId), stage, key.window, key.part), key.inputHash, IndexCheckpoints.hash(json), key.contentHash, Value.Opaque(utf8(json.noSpaces)))
  private def windowOf(claim: Claim, ordinal: Int): AttemptWindow = AttemptWindow(Run(claim.jobId, claim.runId), MongoAttempt.epoch(claim), ordinal)
  private def recorded(claim: Claim, window: Int, k: CheckpointKey, kept: AnnotationPartial): Record.Partial =
    Record.Partial(windowOf(claim, window), claim.profile, k.contentHash.get, k.inputHash, 1, kept.windowFragments, kept.covered,
      kept.continuations, kept.stops, kept.chain, AnnotationPartials.format, Value.SemanticJson(kept.keptJson), kept.keptHash)
  private def partial(chain: UUID, summary: String): AnnotationPartial = {
    import ProblemPassages.{Decision, Part, Point}
    AnnotationPartial(Decision(Vector(Part(Point(0, 0), Point(2, 0), false, summary, Nil))), 8, 2, 1, Vector(2), chain)
  }

  test("a kept partial without a marker remains readable but never resumes as an active chain") { measured("absent marker") { MongoFixture { fixture =>
    val storage = started(fixture)
    val claim = claimed(storage).claim
    val key = decision(claim, 0)
    val kept = partial(UUID.randomUUID(), "kept evidence")
    assertEquals(storage.reserveAnnotation(claim, key, false), AnnotationReservation.Reserved(1))
    assertEquals(storage.continueAnnotation(claim, key, 1, kept), 1)
    val native = rows(fixture, Windows.collection).head
    native.remove("active")
    storage.writing(Windows.collection.in(_).put(native))
    storage.loadPartial(claim, key) match {
      case PartialLoad.Found(row, ledger, marker) =>
        assertEquals((row.kept, row.keptHash, ledger.last.keptHash, marker), (Some(kept.keptJson.noSpaces), Some(kept.keptHash), Some(kept.keptHash), None))
      case other => fail(s"the kept evidence was lost: $other")
    }
    assertEquals(storage.reserveAnnotation(claim, key, false), AnnotationReservation.Reserved(2))
    assertEquals(rows(fixture, Windows.collection), Vector(native))
    storage.discardPartial(claim, key)
    assertEquals(storage.loadPartial(claim, key), PartialLoad.Missing(1))
    assertEquals(rows(fixture, Windows.collection), Vector.empty)
    assertEquals(rows(fixture, Values.collection), Vector.empty)
  }}}

  test("twice-retargeted receiving runs and a taken checkpoint retain their ended donors and distinct hashes after reopen") { measured("retarget and reference") { MongoFixture { fixture =>
    def start(of: Config): MongoStorage = {
      val storage = fixture.storage(of)
      storage.start(declared(of), _ => ())
      storage
    }
    def claim(storage: MongoStorage): Claim = storage.claim(storage.knownProfiles, scopeOwner, lease).get
    val first = start(config)
    first.ingest("a", Fixtures.snapshot())
    val donor = claim(first)
    val input = Json.obj("source" -> Json.fromString("same input"))
    val donorKey = IndexCheckpoints.annotation(donor, 0, input).copy(contentHash = None)
    val value = Json.fromString("accepted decision")
    first.checkpoint(donor, donorKey, value)
    val vectorKey = part(donor, 7, 0)
    val vector = Json.arr(Json.arr(Json.fromDoubleOrNull(-0.0), Json.fromDoubleOrNull(1e-10)))
    first.checkpoint(donor, vectorKey, vector)
    val second = start(EmbeddingSpaceCases.space(config, "accepted-second"))
    val middle = claim(second)
    val thirdConfig = EmbeddingSpaceCases.space(config, "accepted-third")
    val third = start(thirdConfig)
    val receiving = claim(third)
    val key = IndexCheckpoints.annotation(receiving, 0, input).copy(contentHash = None)
    assertEquals(third.windowDecision(receiving, key, false), WindowDecision.Reused(value))
    assertEquals(third.checkpoint(receiving, key), Some(value))
    third.fail(receiving, AnnotationAttempts.exhaustedCode, IndexingStage.Annotation)
    val at = witness(third, fixture)
    val reopened = fixture.storage(thirdConfig)
    def run(c: Claim): Run = Run(c.jobId, c.runId)
    val edges = ordered(Record.Continuation(run(middle), run(donor)), Record.Continuation(run(receiving), run(middle)))
    val own = accepted(donor, donorKey, Stage.Annotation, value)
    val ref = Record.CheckpointRef(CheckpointId(run(receiving), Stage.Annotation, 0, 0), own.id, key.inputHash, own.outputHash)
    assertNotEquals(key.inputHash, donorKey.inputHash)
    val late = Bounds(1, Bounds.Production.bytes)
    val startPage = page(third, at, Kind.Continuation, bounds = late)
    assertEquals(startPage.records, edges.take(1))
    val tail = page(reopened, at, Kind.Continuation, startPage.next, late)
    assertEquals(tail, Page(edges.drop(1), None))
    assertEquals(all(reopened, at, Kind.Checkpoint, late), ordered(own, accepted(donor, vectorKey, Stage.Embedding, vector)))
    assertEquals(all(reopened, at, Kind.CheckpointRef), Vector(ref))
    closure(reopened, at)
    assertEquals(intercept[TransferFailure](page(reopened, at, Kind.CheckpointRef, startPage.next)).code, Refusal.InvalidCursor)
    val changed = witness(third, fixture)
    assertEquals(intercept[TransferFailure](page(reopened, changed, Kind.Continuation, startPage.next)).code, Refusal.InvalidCursor)
  }}}

  test("admitted kept and marker siblings round-trip independently, including older ledgers and accepted zero") { measured("window joins/old budget") { MongoFixture { fixture =>
    val store = started(fixture)
    val initial = claimed(store)
    val held = replanted(store, initial.job)(job => job.copy(retryEpoch = 2L, fence = job.fence + 2L))
    val claim = held.claim
    val binding = JobBinding.of(held.job)
    val reserved = decision(claim, 0)
    val value = partial(UUID.randomUUID(), "older retained parts")
    val p = recorded(claim, 0, reserved, value)
    val clear = recorded(claim, 1, decision(claim, 1), value.copy(chain = UUID.randomUUID()))
    val live = recorded(claim, 2, decision(claim, 2), value.copy(chain = UUID.randomUUID()))
    val clearMarker: Record.ActiveChain = Record.ActiveChain(clear.window, None)
    val liveMarker: Record.ActiveChain = Record.ActiveChain(live.window, Some(live.chain))
    val markerOnly: Record.ActiveChain = Record.ActiveChain(p.window.copy(retry = 1L, window = 3), Some(UUID.randomUUID()))
    val canonical = canonicalJson(value.keptJson)
    def committed(row: Record.Partial): Record.Attempt = Record.Attempt(row.window, row.attempt, row.inputHash, claim.fence,
      Some(AnnotationAttempts.continuedReason), None, Some(row.keptHash), Some(row.chain))
    val older: Record.Attempt = committed(p).copy(window = p.window.copy(retry = 0L), fence = initial.claim.fence)
    val zero: Record.Attempt = Record.Attempt(markerOnly.window, 1, reserved.inputHash, initial.claim.fence + 1L, None, Some(0), None, None)
    val attempts = Vector(p, clear, live).map(committed) ++ Vector(older, zero)
    val donorAbsent: Record.Continuation = Record.Continuation(Run(claim.jobId, UUID.randomUUID()), Run(UUID.randomUUID(), UUID.randomUUID()))
    val oldClaim = claim.copy(runId = UUID.randomUUID())
    val donorKey = decision(oldClaim, 9)
    val receivedKey = decision(claim, 9)
    val output = value.keptJson
    val own = accepted(oldClaim, donorKey, Stage.Annotation, output)
    val receiver: Record.CheckpointRef = Record.CheckpointRef(CheckpointId(Run(claim.jobId, claim.runId), Stage.Annotation, 9, 0), own.id, receivedKey.inputHash, own.outputHash)
    refused(Refusal.MissingLink, receiver)(prepareReference(receiver, binding, own, binding.copy(source = UUID.randomUUID()), ownAtSameKey = false))
    refused(Refusal.Duplicate, receiver)(prepareReference(receiver, binding, own, binding, ownAtSameKey = true))
    val plans = Vector(prepareWindow(Some(p -> canonical), None, binding, limits), prepareWindow(Some(clear -> canonical), Some(clearMarker), binding, limits),
      prepareWindow(Some(live -> canonical), Some(liveMarker), binding, limits), prepareWindow(None, Some(markerOnly), binding, limits),
      prepareContinuation(donorAbsent, binding), prepareCheckpoint(own, binding, utf8(output.noSpaces), referenceAtSameKey = false, limits),
      prepareReference(receiver, binding, own, binding, ownAtSameKey = false)) ++ attempts.map(prepareAttempt(_, binding))
    store.writing(unit => plans.foreach(_.writes.write(unit)))
    assertEquals(store.checkpoint(claim, receivedKey), Some(output))
    val actualCosts = Vector(Windows.collection, Values.collection, Attempts.collection, ContinuedRuns.collection, Work.collection).flatMap(rows(fixture, _)).map { d =>
      new RawBsonDocument(d, new org.bson.codecs.BsonDocumentCodec()).getByteBuffer.remaining().toLong
    }
    assertEquals((plans.map(_.documents).sum, plans.map(_.bsonBytes).sum, plans.map(_.largestDocument).max),
      (actualCosts.size.toLong, actualCosts.sum, actualCosts.max))
    assertEquals(store.loadPartial(claim, reserved).asInstanceOf[PartialLoad.Found].activeChain, None)
    // Canonical rendering is immaterial to resumption: the product recomputes its hash from the parsed text.
    val read = store.loadPartial(claim, reserved).asInstanceOf[PartialLoad.Found]
    assertEquals(IndexCheckpoints.hash(io.circe.parser.parse(read.partial.kept.get).toOption.get), value.keptHash)
    val at = witness(store, fixture)
    val reopen = fixture.storage(config)
    assertEquals(all(reopen, at, Kind.Partial, Bounds(1, Bounds.Production.bytes)), ordered(p, clear, live))
    assertEquals(all(reopen, at, Kind.ActiveChain), ordered(clearMarker, liveMarker, markerOnly))
    assertEquals(all(reopen, at, Kind.Attempt), ordered(attempts*))
    assertEquals(page(reopen, at, Kind.Continuation).records, Vector(donorAbsent))
    assertEquals(page(reopen, at, Kind.CheckpointRef).records, Vector(receiver))
    closure(reopen, at)
    refused(Refusal.InvalidRecord, p)(prepareWindow(Some(p -> canonical), Some(clearMarker), binding, limits))
    store.mutations.mutate("a")(_.retryJob(claim.jobId))
    val next = store.claim(store.knownProfiles, scopeOwner, lease).get
    assertEquals((next.runId, store.loadPartial(next, decision(next, 0))), (claim.runId, PartialLoad.Missing(0)))
    val retried = witness(store, fixture)
    assertEquals(all(store, retried, Kind.ActiveChain), Vector.empty)
    assertEquals(all(store, retried, Kind.Attempt), ordered(attempts*))
  }}}

  test("blocked checkpoint windows preserve the original UTF-8 grid and reject a different same-length tail") { measured("opaque fit and block reopen") { MongoFixture { fixture =>
    val storage = started(fixture)
    val held = claimed(storage)
    val claim = held.claim
    val binding = JobBinding.of(held.job)
    val k = decision(claim, 2)
    val one = CheckpointJson.decision(partial(UUID.randomUUID(), "𐐷").kept).noSpaces
      .replaceFirst("\"scalarOffset\":0", "\"scalarOffset\":-0").replaceFirst("\"fragmentIndex\":2", "\"fragmentIndex\":2e0")
    val split = one.indexOf("𐐷")
    // JSON whitespace exercises the exact opaque admission ceiling without manufacturing an over-limit summary.
    val raw = (" " * (BlockBytes - split - 1)) + one
    val rawBytes = utf8(raw)
    val atLimit = rawBytes ++ Vector.fill(ValueBytes - rawBytes.size)(32.toByte)
    val json = io.circe.parser.parse(one).toOption.get
    val own = accepted(claim, k, Stage.Annotation, json).copy(payload = Value.Blocked(ValueForm.Opaque, ValueRef(atLimit.size.toLong, Digest.hash(atLimit))))
    val limitsPlusOne = atLimit :+ 32.toByte
    val tooLarge = own.copy(payload = Value.Blocked(ValueForm.Opaque, ValueRef(limitsPlusOne.size.toLong, Digest.hash(limitsPlusOne))))
    refused(Refusal.Limit, tooLarge)(prepareCheckpoint(tooLarge, binding, limitsPlusOne, referenceAtSameKey = false, limits))
    refused(Refusal.Limit, tooLarge)(assemble(tooLarge, ValueField.Payload)(_ => IO.raiseError(new AssertionError("over-limit block read"))).unsafeRunSync())
    refused(Refusal.Duplicate, own)(prepareCheckpoint(own, binding, atLimit, referenceAtSameKey = true, limits))
    assertEquals(rows(fixture, Work.collection), Vector.empty)
    val joined = assemble(own, ValueField.Payload) { offset =>
      IO.pure(Record.ValueBlock(key(own), ValueField.Payload, offset, atLimit.slice(offset.toInt, offset.toInt + BlockBytes)))
    }.unsafeRunSync()
    val plan = prepareCheckpoint(own, binding, joined, referenceAtSameKey = false, limits)
    storage.writing(plan.writes.write)
    assertEquals(storage.checkpoint(claim, k), Some(json))
    val at = witness(storage, fixture)
    val reopened = fixture.storage(config)
    assertEquals(page(reopened, at, Kind.Checkpoint).records, Vector(own))
    val obligation = ImportClosure.obligations(at.reservation.binding, own).head
    val beginning = storage.reading(MongoTransferWorkAccepted.productBlock(_, at, obligation, 0L))
    val tail = allocated("opaque tail")(reopened.reading(MongoTransferWorkAccepted.productBlock(_, at, obligation, BlockBytes.toLong)))
    assert(beginning == atLimit.take(BlockBytes) && tail == atLimit.drop(BlockBytes), "a wire block changed original bytes")
    assertEquals((beginning.last & 255, tail.head & 255), (0xf0, 0x90))
    val substitute = obligation.copy(ref = ValueRef(atLimit.size.toLong, Digest.hash(atLimit.updated(atLimit.size - 1, 10.toByte))))
    refused(Refusal.InvalidBytes, own)(reopened.reading(MongoTransferWorkAccepted.productBlock(_, at, substitute, BlockBytes.toLong)))
    refused(Refusal.InvalidBytes, own)(reopened.reading(MongoTransferWorkAccepted.productBlock(_, at, obligation.copy(binding = digest), 0L)))
    val eof = Cursor(Kind.Checkpoint, at.snapshot, CursorPosition.Keyset(key(own)))
    assertEquals(page(reopened, at, Kind.Checkpoint, Some(eof)), Page(Vector.empty, None))
    val nativeTail = rows(fixture, Values.collection).last
    val original = nativeTail.getString("text").getValue
    nativeTail.put("text", new org.bson.BsonString(original.dropRight(1) + "\t"))
    storage.writing(Values.collection.in(_).put(nativeTail))
    assertEquals(storage.checkpoint(claim, k), Some(json)) // Only opaque bytes changed, not the product's value hash.
    assertEquals(intercept[TransferFailure](page(reopened, at, Kind.Checkpoint, Some(eof))).code, Refusal.TargetChanged)
    assertEquals(intercept[TransferFailure](reopened.reading(MongoTransferWorkAccepted.productBlock(_, at, obligation, 0L))).code, Refusal.TargetChanged)
    val changed = witness(storage, fixture)
    refused(Refusal.InvalidBytes, own)(reopened.reading(MongoTransferWorkAccepted.productBlock(_, changed,
      obligation.copy(binding = changed.reservation.binding), BlockBytes.toLong)))
    println(s"WORK accepted opaque fit: ${plan.documents} documents, ${plan.indexEntries} entries, ${plan.bsonBytes} BSON bytes, ${plan.largestDocument} largest")
  }}}

  test("physical cleanup tickets exclude only the windows to be removed; old unmatched histories and adjacent sources survive purge and part retirement") { measured("exact cleanup, purge, retirement") { MongoFixture { fixture =>
    val store = started(fixture)
    val held = claimed(store)
    val gone = claimed(store, planted(store, "b"), 1)
    val legacy = claimed(store)
    val binding = JobBinding.of(held.job)
    val kept = partial(UUID.randomUUID(), "deferred and surviving parts")
    val current = recorded(held.claim, 1, decision(held.claim, 1), kept)
    val prior: Record.Partial = current.copy(window = current.window.copy(run = current.window.run.copy(run = UUID.randomUUID()), retry = 4L))
    val exact: Record.Partial = prior.copy(window = prior.window.copy(retry = 3L))
    val purged = recorded(gone.claim, 1, decision(gone.claim, 1), kept)
    val superseded = recorded(legacy.claim, 1, decision(legacy.claim, 1), kept)
    val raw = canonicalJson(kept.keptJson)
    val endedDoc = held.job.copy(run = exact.window.run.run, retryEpoch = exact.window.retry)
    val endPart = part(held.claim, 4, 0)
    val vector = Json.arr(Json.arr(Json.fromInt(1), Json.fromInt(0)))
    val preservedPart = part(gone.claim, 4, 0)
    val neighbor = part(held.claim, 4, 1)
    store.checkpoint(held.claim, neighbor, vector)
    store.checkpoint(gone.claim, preservedPart, vector)
    val endClaim = held.claim.copy(runId = endedDoc.run)
    val endRow = accepted(endClaim, endPart, Stage.Embedding, vector)
    store.writing { unit =>
      Vector((exact, binding), (prior, binding), (current, binding), (purged, JobBinding.of(gone.job)), (superseded, JobBinding.of(legacy.job)))
        .foreach((row, job) => prepareWindow(Some(row -> raw), None, job, limits).writes.write(unit))
      JobDocs.superseding(unit, Seq(legacy.job), 0).write(unit)
      val old = EndedWindows.ending(unit, Seq(endedDoc), 0)
      old.write(unit)
      prepareCheckpoint(endRow, binding, utf8(vector.noSpaces), referenceAtSameKey = false, limits).writes.write(unit)
    }
    assert(store.mutations.mutate("b")(_.purge(gone.job.source)))
    val frozen = witness(store, fixture)
    val survivor = accepted(held.claim, neighbor, Stage.Embedding, vector)
    assertEquals(all(store, frozen, Kind.Partial, Bounds(1, Bounds.Production.bytes)), ordered(current, prior))
    assertEquals(all(store, frozen, Kind.Checkpoint), ordered(survivor, endRow))
    closure(store, frozen)
    while (store.clearEnded()) {}
    store.maintenance.retire.unsafeRunSync()
    store.maintenance.deletePurged.unsafeRunSync()
    val ready = witness(store, fixture)
    assertEquals(all(store, ready, Kind.Partial), ordered(current, prior))
    assertEquals(all(store, ready, Kind.Checkpoint), Vector(survivor))
    assertEquals((rows(fixture, Windows.collection).size, rows(fixture, Values.collection).size), (2, 3))
    closure(store, ready)
  }}}

  test("reverse coverage finds a chunk no work parent asked for, and canonical frames expose equal-count substitution") { measured("reverse coverage and substitution") { MongoFixture { fixture =>
    val store = started(fixture)
    val held = claimed(store)
    val k = part(held.claim, 3, 0)
    val vector = Json.arr(Json.arr(Json.fromInt(1), Json.fromInt(2)))
    store.checkpoint(held.claim, k, vector)
    val expected = accepted(held.claim, k, Stage.Embedding, vector)
    val earlier = witness(store, fixture)
    assertEquals(page(store, earlier, Kind.Checkpoint).records, Vector(expected))
    val replacement = part(held.claim, 3, 1)
    assertEquals(store.discardCheckpoints(held.claim, IndexingStage.Embedding, k.window), 1)
    store.checkpoint(held.claim, replacement, vector)
    val at = witness(store, fixture)
    val changed = page(store, at, Kind.Checkpoint).records
    val sameCount = new KindAccumulator(Kind.Checkpoint)
    val original = new KindAccumulator(Kind.Checkpoint)
    original.add(expected)
    changed.foreach(sameCount.add)
    val observed = sameCount.finish()
    val wanted = original.finish()
    assertEquals(observed.count, wanted.count)
    assertNotEquals(observed, wanted)
    closure(store, at)
    // Values of the deleted original coordinates are not evidence of a checkpoint at the replacement key.
    store.writing(Values.writing(Values.ofWork(Coordinates.of(held.claim, k)), Vector(vector.noSpaces)).write)
    val corrupted = witness(store, fixture)
    assertEquals(page(store, corrupted, Kind.Checkpoint).records, changed)
    refused(Refusal.MissingLink, expected)(closure(store, corrupted))
  }}}

  test("late variant and stage seeks do not examine a long prefix or an opposite-variant suffix") { measured("late compound-index seeks") { MongoFixture { fixture =>
    val store = started(fixture)
    val held = claimed(store)
    val claim = held.claim
    val earlier = new UUID(0L, 1L)
    val later = new UUID(-1L, -1L)
    val pos = 19
    val vector = Json.arr(Json.arr(Json.fromInt(1)))
    val checkpoint = (n: Int, run: UUID, kind: IndexingStage) => StoredCheckpoint(Coordinates(claim.jobId, run, kind, pos, n),
      "input hash", IndexCheckpoints.hash(vector), claim.sessionId, claim.profile, claim.revision, None, 1)
    val sampled = checkpoint(1, later, IndexingStage.Embedding)
    val threshold: Record.Checkpoint = Record.Checkpoint(CheckpointId(Run(claim.jobId, later), Stage.Embedding, pos, 0), "before", "before", None, Value.Opaque(utf8("null")))
    def write(own: StoredCheckpoint): JobWrites = Work.inserting(own).and(Values.writing(own.place, Vector(vector.noSpaces)))
    store.writing(write(sampled).write)
    val log = new StatementLog(fixture)
    def late(at: ExportWitness.Target): Vector[Statement] = log.during {
      val c = Cursor(Kind.Checkpoint, at.snapshot, CursorPosition.Keyset(key(threshold)))
      val out = page(store, at, Kind.Checkpoint, Some(c))
      assertEquals(out.records.map(key), Vector(key(threshold.copy(id = threshold.id.copy(part = 1)))))
      assertEquals(out.next, None)
    }.filter(p => p.collection == Work.collection.name && p.operation == "query" && p.plan.exists(_.contains("stage: 1, kind: 1, _id: 1")))
    try {
      val baseline = late(witness(store, fixture))
      val n = MongoTransferWorkAcceptedNative.Inspected
      val otherKind = Vector.tabulate(n) { i =>
        val own = checkpoint(i, earlier, IndexingStage.Embedding)
        StoredReference(own.at.copy(run = later, window = pos + 1), s"reference input $i", own.output, claim.sessionId, claim.profile, claim.revision, own.at)
      }
      store.writing { unit =>
        Vector.tabulate(n)(i => checkpoint(i, earlier, IndexingStage.Embedding)).foreach(write(_).write(unit))
        otherKind.foreach(ref => Work.inserting(ref).write(unit))
      }
      val withPrefix = late(witness(store, fixture))
      assertEquals(withPrefix.size, 2)
      assertEquals(withPrefix.map(p => (p.keys, p.documents, p.answered)), baseline.map(p => (p.keys, p.documents, p.answered)))
      assert(withPrefix.forall(p => p.keys <= 2 && p.documents <= 1))
      println(s"WORK accepted seek actual: ${withPrefix.mkString("; ")}")
    } finally log.close()
  }}}

  test("a product-kept semantic block reads through its canonical bytes before and after the marker is cleared") { measured("semantic kept block") { MongoFixture { fixture =>
    import ProblemPassages.{Decision, Part, Point}
    val store = started(fixture)
    val claim = claimed(store).claim
    val k = decision(claim, 12)
    val count = 1400
    val kept = AnnotationPartial(Decision(Vector.tabulate(count) { i =>
      val next = if (i + 1 == count) Point(1, 0) else Point(0, i + 1)
      Part(Point(0, i), next, false, ("a" * 660) + "𐐷", Nil)
    }), 2, 1, 1, Vector(1), UUID.randomUUID())
    assertEquals(store.reserveAnnotation(claim, k, false), AnnotationReservation.Reserved(1))
    assertEquals(store.continueAnnotation(claim, k, 1, kept), 1)
    val whole = canonicalJson(kept.keptJson)
    val expected = recorded(claim, 12, k, kept).copy(kept = Value.Blocked(ValueForm.SemanticJson, ValueRef(whole.size.toLong, Digest.hash(whole))))
    val at = witness(store, fixture)
    assert(page(store, at, Kind.Partial).records == Vector(expected))
    assertEquals(page(store, at, Kind.ActiveChain).records, Vector(Record.ActiveChain(windowOf(claim, 12), Some(kept.chain))))
    assertEquals(store.reserveAnnotation(claim, k, false), AnnotationReservation.Reserved(2))
    val cleared = witness(store, fixture)
    val reopened = fixture.storage(config)
    assert(page(reopened, cleared, Kind.Partial).records == Vector(expected))
    assertEquals(page(reopened, cleared, Kind.ActiveChain).records, Vector(Record.ActiveChain(windowOf(claim, 12), None)))
    val obligation = ImportClosure.obligations(cleared.reservation.binding, expected).head
    val observed = allocated("semantic tail")(reopened.reading(MongoTransferWorkAccepted.productBlock(_, cleared, obligation, BlockBytes.toLong)))
    assert(observed == whole.drop(BlockBytes), "kept bytes changed after clearing the marker")
    println(s"WORK accepted semantic value: ${whole.size} canonical bytes; ${observed.size} bytes in reopened tail")
  }}}

  test("a nonemitting window tail is inspected to EOF or refused, never advanced without a parent") { measured("sparse marker tail") { MongoFixture { fixture =>
    val store = started(fixture)
    val held = claimed(store)
    val current = held.claim
    val kept = partial(UUID.randomUUID(), "partial without a marker")
    val raw = canonicalJson(kept.keptJson)
    val named = JobBinding.of(held.job)
    val cap = MongoTransferWorkAcceptedNative.Inspected
    val mark: Record.ActiveChain = Record.ActiveChain(windowOf(current, 0), Some(UUID.randomUUID()))
    store.writing { unit =>
      Windows.collection.in(unit).insertAll(Vector.tabulate(cap)(i => {
        val row = recorded(current, i + 1, decision(current, i + 1), kept)
        val meta = KeptPartial(row.profile, row.contentHash, row.inputHash, row.attempt, row.windowFragments, row.coveredFragments, row.continuations,
          row.stops, row.chain, row.format, row.keptHash, 1)
        val window = StoredWindow(current.jobId, current.runId, row.window.retry, row.window.window, Some(meta), ChainMarker.Absent)
        Values.writing(window.place, Vector(new String(raw.toArray, java.nio.charset.StandardCharsets.UTF_8))).write(unit)
        Windows.document(window)
      }))
      prepareWindow(None, Some(mark), named, limits).writes.write(unit)
    }
    def after(at: ExportWitness.Target) = Cursor(Kind.ActiveChain, at.snapshot, CursorPosition.Keyset(key(mark)))
    val exact = witness(store, fixture)
    assertEquals(page(store, exact, Kind.ActiveChain, Some(after(exact))), Page(Vector.empty, None))
    val oneMore = recorded(current, cap + 1, decision(current, cap + 1), kept)
    store.writing(prepareWindow(Some(oneMore -> raw), None, named, limits).writes.write)
    val over = witness(store, fixture)
    refused(Refusal.Limit, Record.ActiveChain(oneMore.window, None))(page(store, over, Kind.ActiveChain, Some(after(over))))
  }}}

  test("source-first continuation census has a measured complete order boundary before reservation") { measured("continuation order ceiling") { MongoFixture { fixture =>
    val store = started(fixture)
    val held = claimed(store)
    val job = JobBinding.of(held.job)
    val sizes = MongoTransferWorkAcceptedNative
    val count = sizes.Continuations
    def row(n: Int): Record.Continuation = Record.Continuation(Run(job.id, new UUID(0L, n.toLong)), Run(UUID.randomUUID(), UUID.randomUUID()))
    val input = Vector.tabulate(count)(row)
    val charged = input.foldLeft(sizes.ContinuationCost())((cost, edge) => cost.add(edge, job))
    val extra = row(count)
    refused(Refusal.Limit, extra)(charged.add(extra, job))
    val native = input.map(r => ContinuedRuns.document(job.source, (job.id, r.run.run), (r.ended.job, r.ended.run)))
    store.writing(ContinuedRuns.collection.in(_).insertAll(native))
    val at = witness(store, fixture)
    val cursor = Cursor(Kind.Continuation, at.snapshot, CursorPosition.Keyset(key(input(count - 2))))
    val start = System.nanoTime()
    assertEquals(page(store, at, Kind.Continuation, Some(cursor)), Page(Vector(input.last), None))
    println(f"WORK accepted order fit: ${charged.rows} locators, ${charged.bytes} charged bytes, ${((System.nanoTime() - start) / 1e6)}%.1f ms")
    store.writing(prepareContinuation(extra, job).writes.write)
    val over = witness(store, fixture)
    refused(Refusal.Limit, extra)(page(store, over, Kind.Continuation))
  }}}

  test("compact kept exponents share a cumulative allocation budget within a page") { measured("canonical expansion budget") { MongoFixture { fixture =>
    val store = started(fixture)
    val held = claimed(store)
    val compact = "1e1400000"
    val hash = IndexCheckpoints.hash(io.circe.parser.parse(compact).toOption.get)
    val expectedBytes = utf8("1" + "0" * 1400000)
    val expected = Vector.tabulate(2) { n =>
      val p = recorded(held.claim, n, decision(held.claim, n), partial(UUID.randomUUID(), "kept fixture"))
      val meta = KeptPartial(p.profile, p.contentHash, p.inputHash, p.attempt, p.windowFragments, p.coveredFragments, p.continuations,
        p.stops, p.chain, p.format, hash, 1)
      val native = StoredWindow(held.job.id, held.job.run, p.window.retry, n, Some(meta), ChainMarker.Absent)
      store.writing(Windows.inserting(native).and(Values.writing(native.place, Vector(compact))).write)
      p.copy(kept = Value.Blocked(ValueForm.SemanticJson, ValueRef(expectedBytes.size.toLong, Digest.hash(expectedBytes))), keptHash = hash)
    }
    val at = witness(store, fixture)
    val first = page(store, at, Kind.Partial)
    assertEquals(first.records, expected.take(1))
    val reopened = fixture.storage(config)
    assertEquals(page(reopened, at, Kind.Partial, first.next), Page(expected.drop(1), None))
  }}}

  test("a product discard and an admitted marker without a partial both retain a present null marker") { measured("cleared standalone markers") { MongoFixture { fixture =>
    val store = started(fixture)
    val held = claimed(store)
    val k = decision(held.claim, 0)
    val kept = partial(UUID.randomUUID(), "discarded kept answer")
    assertEquals(store.reserveAnnotation(held.claim, k, false), AnnotationReservation.Reserved(1))
    assertEquals(store.continueAnnotation(held.claim, k, 1, kept), 1)
    store.discardPartial(held.claim, k)
    val cleared = witness(store, fixture)
    val product: Record.ActiveChain = Record.ActiveChain(windowOf(held.claim, 0), None)
    assertEquals(page(store, cleared, Kind.ActiveChain).records, Vector(product))
    assertEquals(page(store, cleared, Kind.Partial).records, Vector.empty)
    val supplied: Record.ActiveChain = Record.ActiveChain(windowOf(held.claim, 1), None)
    store.writing(prepareWindow(None, Some(supplied), JobBinding.of(held.job), limits).writes.write)
    val reopen = fixture.storage(config)
    val at = witness(store, fixture)
    assertEquals(page(reopen, at, Kind.ActiveChain).records, ordered(product, supplied))
    assertEquals(page(reopen, at, Kind.Partial).records, Vector.empty)
  }}}


  /** A paginated frozen input for the prewrite check, built independently of the combined window codec. */
  private def windowInput(at: ExportWitness, records: Vector[Record], bounds: Bounds): ExportView = new ExportView {
    def witness: ExportWitness = at
    def requireUnchanged: IO[Unit] = IO.unit
    def validateClosure: IO[Unit] = IO.unit
    def fileWindow(file: FileId, offset: Long, length: Int): IO[Bytes] = IO.raiseError(new AssertionError("unexpected file read"))
    def page(kind: Kind, after: Option[Cursor]): IO[Page] = IO {
      val tail = after.map(_.position.asInstanceOf[CursorPosition.Keyset].last)
      val next = ordered(records.filter(_.kind == kind)*).iterator.filter(r => tail.forall(keyOrder.lt(_, key(r)))).take(bounds.records + 1).toVector
      val emitted = next.take(bounds.records)
      Page(emitted, Option.when(next.size > emitted.size)(Cursor(kind, at.snapshot, CursorPosition.Keyset(key(emitted.last)))))
    }
  }

  for (missing <- Vector(Kind.Partial, Kind.ActiveChain)) {
    test(s"$missing leading and trailing nonemitting windows are checked before preparing any write") { measured(s"prewrite $missing gap") { MongoFixture { fixture =>
      val store = started(fixture)
      val held = claimed(store)
      val kept = partial(UUID.randomUUID(), "gap fixture")
      val raw = canonicalJson(kept.keptJson)
      val job = JobBinding.of(held.job)
      val cap = MongoTransferWorkAcceptedNative.Inspected
      val bounds = Bounds(37, Bounds.Production.bytes)
      val before = witness(store, fixture)
      def p(n: Int): Record.Partial = recorded(held.claim, n, decision(held.claim, n), kept)
      def m(n: Int): Record.ActiveChain = Record.ActiveChain(windowOf(held.claim, n), None)
      def skipped(n: Int): Record = if (missing == Kind.Partial) m(n) else p(n)
      def emitted(n: Int): Record = if (missing == Kind.Partial) p(n) else m(n)
      def check(rows: Vector[Record]): Unit = MongoTransferWorkAcceptedGaps.check(windowInput(before, rows, bounds), bounds).unsafeRunSync()
      val prefix = Vector.tabulate(cap - 1)(skipped)
      val joined = Vector(p(cap), m(cap))
      val suffix = Vector.tabulate(cap)(n => skipped(cap + n + 1))
      val fit = prefix ++ joined ++ suffix
      check(suffix) // The sparse kind can also start and end at EOF without emitting any record.
      check(fit)
      refused(Refusal.Limit, emitted(cap))(check((prefix :+ skipped(cap - 1)) ++ joined))
      refused(Refusal.Limit, emitted(2 * cap + 1))(check(fit :+ skipped(2 * cap + 1)))
      refused(Refusal.Limit, emitted(2 * cap + 1))(check(suffix :+ skipped(2 * cap + 1)))
      assertEquals((head(store), rows(fixture, Windows.collection)), (before.head.generation, Vector.empty))

      def plan(n: Int, both: Boolean): Insertion = prepareWindow(
        Option.when(both || missing == Kind.ActiveChain)(p(n) -> raw), Option.when(both || missing == Kind.Partial)(m(n)), job, limits)
      store.writing { unit =>
        (0 until cap - 1).foreach(n => plan(n, both = false).writes.write(unit))
        plan(cap, both = true).writes.write(unit)
        (cap + 1 to 2 * cap).foreach(n => plan(n, both = false).writes.write(unit))
      }
      val after = witness(store, fixture)
      val first = page(store, after, missing)
      assertEquals(first.records, Vector(emitted(cap)))
      assert(first.next.nonEmpty, "the admitted tail has not yet been inspected")
      assertEquals(page(fixture.storage(config), after, missing, first.next), Page(Vector.empty, None))
    }}}
  }

}
