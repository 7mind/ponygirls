package chronicle.storage.clickhouse

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.HeldRestorePreparation.{Cursor, Outcome}
import chronicle.HeldRestoreJournal.{Phase, Row as RestoreRow}
import java.lang.reflect.{InvocationTargetException, Proxy}
import java.util.UUID
import java.util.concurrent.{CountDownLatch, TimeUnit}
import java.util.concurrent.atomic.{AtomicBoolean, AtomicInteger}
import ponygirls.auth.IndexingChoice
import ponygirls.clickhouse.{ClickHouseEngine, Engines, Fault, FaultProxy, Held as HeldRequest, ManualPace, Row as NativeRow, WriteView}
import ponygirls.retrieval.*
import scala.concurrent.duration.*
import scala.util.Try

final class ClickHouseHeldRestorePreparationTest extends munit.FunSuite with ClickHouseContentFixtures {
  import ClickHousePiecesFillFixtures.{EnvelopePieces, Owner, World, choice}
  import ClickHouseHeldRestorePreparationMeasurement.Meter
  override val munitTimeout = ClickHouseAdapter.LegBound

  private def check(name: String)(run: ClickHouseFixture => Unit): Unit = test(name) {
    val before = load
    try ClickHouseFixture(run) finally println(s"held restore: $name (load $before to $load)")
  }
  private def world(f: ClickHouseFixture): World = new World(f, f.engine(), new UnitGate)
  private final class Earlier(f: ClickHouseFixture, val w: World) {
    val config = w.config.copy(embedding = w.config.embedding.copy(model = "restore deployment"))
    val catalog = IndexProfileCatalog.current(config)
    val deployed = catalog.preferred
    w.storage.registerProfiles(List(deployed))
    val storage = f.storage(f.engine(), config)
    val units = new ClickHouseSearchUnits(storage, deployed)
    def handle(engine: ClickHouseEngine, seam: UnitSeam = UnitSeam.none): ClickHouseStorage = f.storage(engine, config, f.limits, seam)
    def lane(on: ClickHouseStorage = storage, after: (String, String) => Unit = (_, _) => ()): ClickHouseHeldRestorePreparation =
      new ClickHouseHeldRestorePreparation(on, new ClickHouseSearchUnits(on, deployed, () => (), after), deployed)
    def reopen(): ClickHouseHeldRestorePreparation = lane(handle(f.engine()))
    def row(id: UUID): Option[RestoreRow] = storage.reading(v => ClickHouseHeldRestoreJournal.read(v, id).current)
    def proof(id: UUID): Option[NativeRow] = storage.reading(_.get(ChronicleKinds.HeldPieces.name, ChronicleKinds.HeldPieces.key(id)))
    def anchor(id: UUID, t: StageToken): Option[StageToken] = storage.reading(v => ClickHouseHeldRestoreJournal.read(v, id).anchor(t.incarnation, t.version))
    def point(id: UUID): PiecesSwitch.IndexPoint = units.readSnapshot((_, _, ix, _) => PiecesSwitch.point(ix, id.toString))
    def status(t: StageToken): StageStatus = units.readSnapshot((_, _, ix, _) => ix.stageStatus(t))
    def retarget(): Unit = w.storage.writing { view =>
      val key = ChronicleKinds.Target
      val (_, target) = TargetRow.checked(view.get(key.name, key.key(Owner)).get)
      view.put(TargetRow.row(Owner -> target.copy(epoch = target.epoch + 1)))
    }
  }
  private def next(o: Outcome): Cursor = o match {
    case Outcome.More(c) => c
    case _ => fail(s"expected progress, got $o")
  }
  private def done(o: Outcome): Outcome.Prepared = o match {
    case p: Outcome.Prepared => p
    case _ => fail(s"expected a prepared token, got $o")
  }
  private def until(start: Outcome)(step: Cursor => Outcome)(stop: Outcome => Boolean): Outcome = {
    var result = start; var remaining = 40
    while (result.isInstanceOf[Outcome.More] && !stop(result) && remaining > 0) {
      result = step(next(result)); remaining -= 1
    }
    assert(remaining > 0)
    result
  }
  private def finish(p: HeldRestorePreparation, from: Outcome): Outcome.Prepared = done(until(from)(p.advance(_, 128))(_ => false))
  private def at(e: Earlier, id: UUID, phase: Phase): RestoreRow = {
    val w = e.lane()
    until(w.open(id))(w.advance(_, 128))(_ => e.row(id).exists(_.phase == phase))
    val r = e.row(id).get
    assertEquals(r.phase, phase)
    r
  }
  private def status(r: RestoreRow): StageStatus = StageStatus(r.appended, r.verification, None)

  // Label the rewritten slots independently of their passage. After an intermediate description
  // page a generated tag (not a fixed metadata pair) is the only legal resume address.
  private def labelled(base: ProblemRows): ProblemRows = new ProblemRows {
    export base.{parent, passages}
    def pieces(from: Int, stored: ProblemRows.Stored)(write: (Int, Vector[ProblemRows.Piece]) => Unit): Unit =
      base.pieces(from, stored)((step, pieces) => write(step, pieces.map(p => p.copy(chunk = p.chunk.copy(tags = p.chunk.tags :+ label(p.ordinal))))))
  }
  private def label(slot: Int): String = f"slot-$slot%03d"

  check("measured carried publication restores old bits and paged pairs, then reopens uninstalled") { f =>
    val w = world(f)
    val seed = w.request(12, None, 0, "first revision")
    val a = w.claim(seed); val inherited = 10
    val av = List(0.125, -0.5, 0.875123456); val bv = List(-0.75, 0.0625, 1.0)
    assert(w.storage.publishProblems(a, new PiecesCarryFixture.Rows(a, None, 12, Vector(0, inherited), Vector(0 until 12),
      av, PiecesCarryFixture.Horizon, faithful = true)))
    val req = w.request(EnvelopePieces, Some(seed.source), a.revision, "published revision")
    val b = w.claim(req)
    val parent = w.storage.publicationParent(b)
    assert(w.storage.publishProblems(b, labelled(new PiecesCarryFixture.Rows(b, parent, EnvelopePieces, Vector(0, EnvelopePieces - 2),
      Vector(inherited until EnvelopePieces), bv, PiecesCarryFixture.Horizon, faithful = true))))
    val id = b.sessionId; val key = w.key(id)
    w.storage.ingest(Owner, w.request(EnvelopePieces + 1, Some(seed.source), b.revision, "later ingest, not published"))
    choice(w.storage, IndexingChoice.Disable)
    val e = new Earlier(f, w)
    val before = w.seen(key)
    def jobAndConsent() = state(f).filter { case ((kind, _), _) => kind == ChronicleKinds.Job.name } ->
      w.storage.reading(OwnerAccess.indexing(_, Owner, w.storage.indexingPolicy))
    val retained = jobAndConsent()
    val meter = new Meter(f.db.wire())
    val worker = e.lane(e.handle(f.over(_ => meter)))
    val start = System.nanoTime()
    val target = next(meter.turn(worker.open(id))).asInstanceOf[Cursor.Target].binding
    assert(!target.fence.incarnation.live && !target.fence.consent.enabled)
    val live = meter.turn(worker.advance(Cursor.Target(target), 128))
    assertEquals(e.point(id), PiecesSwitch.IndexPoint(target.fence.incarnation.copy(live = true), None))
    val prefix = until(live)(c => meter.turn(worker.advance(c, 128)))(_ => e.row(id).exists(r => r.phase == Phase.Pairs && r.pairs.count < r.seal.pairs.count))
    assert(e.row(id).get.seek.exists(_.fixed.isEmpty))
    val mid = until(prefix)(c => meter.turn(worker.advance(c, 128)))(_ => e.row(id).exists(r => r.phase == Phase.Append && r.appended.next > 0))
    val row = e.row(id).get
    assert(row.appended.next < EnvelopePieces)
    assertEquals(e.status(row.stage.get.stage), status(row))
    val again = e.lane(e.handle(f.over(_ => meter)))
    assertEquals(meter.turn(again.open(id)), mid)
    val end = done(until(mid)(c => meter.turn(again.advance(c, 128)))(_ => false))
    meter.report(System.nanoTime() - start)

    val generated = List("r1", "r2") ++ (inherited until EnvelopePieces).iterator.map(label)
    val publication = SessionProjection.Publication(key.candidate, b.revision, end.row.seal.binding.source.lineage, req.metadata, generated)
    val attrs = SessionProjection.publishedAttributes(publication).distinct.sorted(using ProjectionAttribute.ordering)
    val plan = w.storage.reading { view => ClickHousePublicationPieces.read(view, w.storage) { r =>
      val p = r.plan(PublicationPieces.Target.Published(id, key.candidate))
      r.pieces(p, 0, EnvelopePieces, PublicationPieces.Selection.Whole)
    }}
    val wanted = plan.zipWithIndex.foldLeft(StageProgress.Empty) { case (fold, (p, slot)) =>
      val origin = if (slot < inherited) a else b
      assertEquals(p.id, ProblemPassages.pieceId(origin.runId, slot.toLong))
      val bits = (if (slot < inherited) av else bv).map(_.toFloat.toDouble)
      HeldProgress.append(fold, RestorePiece(SessionProjection.pieceChunk(p.value.chunk), HeldOrdinal.Legacy(Some(slot)), Some(bits)))
    }
    assertEquals(end.row.seal.binding.source.revisionBinding, b.revisionBinding.id)
    assertEquals(end.row.seal.binding.source.firstRevision, a.revisionBinding.id)
    assertEquals(end.row.seal.binding.profile, w.catalog.preferred)
    assertEquals(end.row.pairs, attrs.foldLeft(HeldPiecesWork.EmptyPairs)(HeldPiecesWork.pairFold))
    assertEquals(end.row.appended, wanted)
    assertEquals(e.status(end.token.stage), StageStatus(wanted, Some(SealProgress(EnvelopePieces, true)), None))
    assertEquals(e.row(id), Some(end.row))
    assertEquals(end.row.receipt, None)
    assertEquals(e.anchor(id, end.token.stage), Some(end.token.stage))
    assertEquals(w.seen(key), before.copy(point = e.point(id)))
    assertEquals(e.point(id).head, None)
    assertEquals(jobAndConsent(), retained)
  }

  check("a fresh joined handoff rejects substitutions, consent cycles, an in-callback retarget and a new life") { f =>
    val w = world(f); val (key, _) = w.root(2); val id = key.session
    val e = new Earlier(f, w); val worker = e.lane()
    val end = finish(worker, worker.open(id))
    val t = end.token.stage
    val bad = end.copy(token = RestoreToken(t.copy(id = UUID.randomUUID().toString)))
    def borrow[A](p: Outcome.Prepared)(work: (HeldProof, () => Option[ManifestAuthority]) => A): A =
      e.units.writeJoined((view, _, ix, _) => worker.withPrepared(view, ix, p)(work))
    assertEquals(intercept[DomainError](borrow(bad)((_, _) => ())).code, "conflict")
    val request = end.row.effective
    val escaped = borrow(end) { (probe, authority) =>
      assertEquals(authority(), Some(request.target.authority))
      assert(probe.verify(HeldAccess.Import(request)))
      assert(!probe.verify(HeldAccess.Import(request.copy(target = request.target.copy(replaces = Some(bad.token.stage))))))
      probe
    }
    intercept[IllegalStateException](escaped.verify(HeldAccess.Import(request)))
    choice(w.storage, IndexingChoice.Disable); choice(w.storage, IndexingChoice.Enable)
    assertEquals(intercept[DomainError](borrow(end)((_, _) => ())).code, "stale-publication")
    val current = finish(worker, worker.open(id))
    assertEquals(current.row.appended, end.row.appended)
    assertEquals(current.row.effective.target.replaces, Some(t))
    assertNotEquals(current.token, end.token)
    borrow(current) { (probe, authority) =>
      val spec = current.row.effective
      assert(probe.verify(HeldAccess.Import(spec)))
      val other = t.copy(id = bad.token.stage.id)
      assert(!probe.verify(HeldAccess.Import(spec.copy(target = spec.target.copy(replaces = Some(other))))))
      e.retarget()
      assert(!probe.verify(HeldAccess.Import(current.row.effective)))
      assertEquals(authority(), None)
    }
    assert(w.storage.mutations.mutate(Owner)(_.purge(id)))
    e.units.writeJoined { (_, _, ix, _) =>
      val life = ix.incarnation(id.toString); assert(!life.live)
      assertNotEquals(ix.createIncarnation(id.toString, life)(true), t.incarnation)
    }
    val recreated = e.point(id)
    assertEquals(worker.advance(Cursor.Preparing(current.row.cursor), 128), Outcome.Stale)
    assertEquals(intercept[DomainError](borrow(current)((_, _) => ())).code, "stale-publication")
    assertEquals(e.point(id), recreated)
    assertEquals(e.anchor(id, current.token.stage), Some(current.token.stage))
  }

  check("failing a restore checkpoint or catching a port refusal cannot commit either participant") { f =>
    val w = world(f); val (key, _) = w.root(2); val id = key.session
    val e = new Earlier(f, w); val row = at(e, id, Phase.Append); val t = row.stage.get.stage
    val prior = (slots(f), e.row(id), e.status(t))
    val vectorTable = e.units.tables.find(_.name.endsWith("_held_vectors")).get.name
    val priorVectors = count(f, vectorTable)
    val failed = new IllegalStateException("checkpoint not writable")
    val realAppend = new AtomicBoolean(false)
    val seam = new UnitSeam {
      def left(name: String): Unit = ()
      def unit[A](name: String, work: WriteView => A): WriteView => A = raw => {
        val cls = classOf[WriteView]
        work(cls.cast(Proxy.newProxyInstance(cls.getClassLoader, Array(cls), (_, method, args) => {
          val in = Option(args).getOrElse(Array.empty[AnyRef])
          if (method.getName == "put" && in(0).asInstanceOf[NativeRow].kind == ChronicleKinds.HeldRestore.name) {
            // Do not take MUnit's assertion monitor on the engine's writer thread.
            require(realAppend.get()); throw failed
          }
          try method.invoke(raw, in*) catch { case e: InvocationTargetException => throw e.getCause }
        })))
      }
    }
    val on = e.lane(e.handle(f.engine(), seam), (_, op) => if (op == "restorePart") realAppend.set(true))
    val thrown = intercept[IllegalStateException](on.advance(Cursor.Preparing(row.cursor), 128))
    assert(thrown eq failed)
    assertEquals((slots(f), e.row(id), e.status(t)), prior)
    assertEquals(count(f, vectorTable), priorVectors + row.seal.binding.count.toLong)
    assertEquals(e.anchor(id, t), Some(t))
    val writer = e.lane()
    val refusal = intercept[RetrievalError] { e.units.writeJoined { (view, _, ix, _) => writer.joined(view, ix, id) { s =>
      s.journal.save(row.copy(cursor = row.cursor.copy(sequence = row.cursor.sequence + 1L), phase = Phase.Retired))
      try ix.sealRestore(row.stage.get, row.appended, 0)(None, new HeldProof {
        def verify(a: HeldAccess): Boolean = false
      }) catch { case _: RetrievalError => () }
    }}}
    assertEquals(refusal.code, "stale-claim")
    assertEquals((slots(f), e.row(id), e.status(t)), prior)
  }

  check("a changed append fold retires only its exact stage and source proof, keeping the replacement anchor") { f =>
    val w = world(f); val (key, _) = w.root(2); val id = key.session
    val e = new Earlier(f, w); val before = at(e, id, Phase.Append)
    val worker = e.lane(); val token = before.stage.get.stage
    val offer = new HeldRestoreWriter(new HeldRestoreWork.Lane {
      def unit[A](session: UUID, proofWrite: Boolean)(work: HeldRestoreWork.Scope => A): A = worker.unit(session, proofWrite) { s =>
        val real = s.source
        val badLeaf = new HeldPiecesWork.View {
          export real.{subject, checkpoint, erase, save, intervals, tags, afterTag}
          def pieces(b: HeldPiecesProof.Binding, first: Int, limit: Int): Vector[RestorePiece] = {
            val page = real.pieces(b, first, limit)
            page.updated(0, page.head.copy(components = Some(List(-0.75, 0.0, 0.5))))
          }
        }
        work(new HeldRestoreWork.Scope {
          export s.{hasSourceLock, tags, index, ordinary, journal, forgetEndedProof}
          def source: HeldPiecesWork.View = badLeaf
        })
      }
    })
    val toVerify = next(offer.advance(Cursor.Preparing(before.cursor), 128))
    val partial = e.row(id).get
    assertEquals(partial.appended.next, before.seal.binding.count)
    assertNotEquals(partial.appended.digest, before.seal.request.held.contentDigest)
    assertEquals(e.status(token), status(partial))
    val refused = worker.advance(toVerify, 128).asInstanceOf[Outcome.Rejected]
    assertEquals(refused.reason, HeldRestoreJournal.Refusal.ContentChanged)
    assertEquals(e.row(id).map(_.cursor), Some(refused.at))
    assertEquals(intercept[RetrievalError](e.status(token)).code, "stale-claim")
    assertEquals(e.proof(id).flatMap(ClickHouseHeldPiecesRows.checkpoint(id, _)), None)
    assertEquals(e.anchor(id, token), Some(token))
    assertEquals(worker.advance(Cursor.Start(before.seal), 128), Outcome.Stale)
    val fresh = finish(worker, worker.open(id))
    assertEquals(fresh.row.effective.target.replaces, Some(token))
    assertNotEquals(fresh.token, before.stage.get)
    assertEquals(fresh.row.appended.digest, before.seal.request.held.contentDigest)
    assertEquals(e.point(id).head, None)
  }

  check("a held naming block stays unknown before one late delivery, and the next writer resumes exactly there") { f =>
    val w = world(f); val (key, _) = w.root(1); val id = key.session
    val e = new Earlier(f, w); val row = at(e, id, Phase.Append); val t = row.stage.get.stage
    val before = (e.row(id), e.status(t))
    scala.util.Using.resource(new FaultProxy(f.db.server.uri)) { proxy =>
      val clock = new ManualPace
      val limits = Engines.Units
      // Only the client's clock reaches the production deadline before it answers. The server's
      // real clock is still inside its snapshot deadline and can accept the INSERT we held.
      // This is a late delivery after an unknown reply, not server-side expiration.
      Engines.over(f.db, limits, f.db.wire(proxy.uri), clock).use { engine => IO.blocking {
        val offers = new AtomicInteger(0)
        val client = e.lane(e.handle(engine), (_, op) => if (op == "restorePart") { offers.incrementAndGet(); () })
        val held = new HeldRequest; val parked = new CountDownLatch(1); val release = new CountDownLatch(1)
        proxy.arm(FaultProxy.commit, Fault.Hold(held))
        (1 to 2).foreach(_ => proxy.arm(FaultProxy.commit, Fault.Pause(parked, release)))
        val start = clock.nanos()
        val (_, result) = UploadHooks.started("held-restore-late-naming")(Try(client.advance(Cursor.Preparing(row.cursor), 128)).failed.get)
        def expect(latch: CountDownLatch, name: String): Unit = try Engines.await(latch) catch {
          case e: AssertionError if result.isDone =>
            val failed = new AssertionError(s"$name did not arrive", e)
            Try(result.get()).fold(failed.addSuppressed, failed.addSuppressed)
            throw failed
        }
        try {
          expect(held.arrived, "original submission")
          expect(parked, "native repeat")
          assert(!result.isDone)
          clock.advance(limits.duration - (clock.nanos() - start).nanos)
          assertEquals(clock.nanos() - start, limits.duration.toNanos)
          assertEquals(StorageFailure.classOf(result.get(60, TimeUnit.SECONDS)), Some(StorageFailureClass.OutcomeUnknown))
          assertEquals((e.row(id), e.status(t)), before)
          assertEquals(offers.get(), 1)
          val head = slots(f)
          held.release()
          val reopened = e.reopen()
          val landed = e.row(id).get
          assertEquals(landed.cursor.sequence, row.cursor.sequence + 1)
          assertEquals(landed.phase, Phase.Verify)
          assertEquals(e.status(t), status(landed))
          assertEquals(reopened.open(id), Outcome.More(Cursor.Preparing(landed.cursor)))
          assertEquals(reopened.advance(Cursor.Preparing(row.cursor), 128), Outcome.Stale)
          assertEquals(slots(f), head + 1)
        } finally { held.abandon(); release.countDown() }
      }}.unsafeRunSync()
    }
  }

  check("a lost reply can answer an exact seal but not one whose authority moved before read-back") { f =>
    val w = world(f); val e = new Earlier(f, w)
    for (moved <- List(false, true)) {
      val (key, _) = w.root(1); val id = key.session
      val row = at(e, id, Phase.Verify)
      val lost = StorageFailure(StorageFailureClass.OutcomeUnknown, None, new IllegalStateException("commit reply lost"))
      val seam = new UnitSeam {
        def unit[A](name: String, work: WriteView => A): WriteView => A = work
        def left(name: String): Unit = {
          assertEquals(name, ClickHouseHeldRestorePreparation.Checkpoint)
          if (moved) e.retarget()
          throw lost
        }
      }
      val worker = e.lane(e.handle(f.engine(), seam)); val prefix = slots(f)
      def commit() = worker.advance(Cursor.Preparing(row.cursor), 128)
      if (moved) assert(intercept[StorageFailure](commit()) eq lost)
      else assertEquals(commit(), e.reopen().open(id))
      val current = e.row(id).get
      assertEquals(current.phase, Phase.Sealed)
      assertEquals(e.status(current.stage.get.stage), status(current))
      assertEquals(slots(f), prefix + (if (moved) 2L else 1L))
    }
  }

  check("a peer opening another life does not make the publication disappear from open") { f =>
    val w = world(f)
    val (first, _) = w.root(1); val (peer, _) = w.root(1)
    val e = new Earlier(f, w)
    val moved = new AtomicBoolean(false)
    val seam = new UnitSeam {
      def left(name: String): Unit = ()
      def unit[A](name: String, work: WriteView => A): WriteView => A = raw => {
        if (moved.compareAndSet(false, true)) e.units.writeJoined { (_, _, ix, _) =>
          val id = peer.session.toString
          ix.createIncarnation(id, ix.incarnation(id))(true)
        }
        work(raw)
      }
    }
    val worker = e.lane(e.handle(f.engine(), seam))
    assertEquals(worker.open(first.session), Outcome.Stale)
    assert(e.point(peer.session).life.live)
    assert(e.reopen().open(first.session).isInstanceOf[Outcome.More])
    assertEquals(e.proof(first.session), None)
  }

  check("a named page cannot settle a lost reply once its description is retired") { f =>
    val w = world(f); val (key, _) = w.root(1); val id = key.session
    val e = new Earlier(f, w); val before = at(e, id, Phase.Description)
    val lost = StorageFailure(StorageFailureClass.OutcomeUnknown, None, new IllegalStateException("description reply lost"))
    val submissions = new AtomicInteger(0)
    val seam = new UnitSeam {
      def unit[A](name: String, work: WriteView => A): WriteView => A = { submissions.incrementAndGet(); work }
      def left(name: String): Unit = {
        val token = e.row(id).get.description.get
        e.units.writeJoined((_, _, ix, _) => ix.abandonDescription(token))
        throw lost
      }
    }
    val worker = e.lane(e.handle(f.engine(), seam)); val prefix = slots(f)
    val seen = intercept[StorageFailure](worker.advance(Cursor.Preparing(before.cursor), 128))
    assert(seen eq lost)
    assertEquals(submissions.get(), 1)
    assertEquals(slots(f), prefix + 2L)
    val landed = e.row(id).get; val target = landed.effective.target; val token = landed.description.get
    assert(landed.pairs.count > 0)
    val spec = DescriptionSpec(target.source, target.incarnation, DescriptionTarget.Install(target.version, target.expected, target.owners),
      token.request, ManifestDescription(Vector.empty, Set.empty, true, false, None), landed.seal.pairs.count)
    val refused = intercept[RetrievalError](e.units.writeJoined((_, _, ix, _) => ix.beginDescription(spec)))
    assertEquals(refused.code, "stale-claim")
    assertEquals(e.row(id), Some(landed))
  }

  check("missing, same-space, ordinary omission and an occupied life need no held checkpoint") { f =>
    val w = world(f)
    val (omitted, _) = w.root(1)
    assertEquals(w.fill(omitted, limit = 0), PiecesFill.Outcome.NotIndexed(PiecesPreparationJournal.Reason.Count))
    val (occupied, _) = w.root(1)
    assertEquals(w.fill(occupied), PiecesFill.Outcome.Installed)
    val e = new Earlier(f, w); val writer = e.lane()
    val sameSpace = new ClickHouseHeldRestorePreparation(w.storage, w.units, w.catalog.preferred)
    val before = (slots(f), w.seen(occupied), w.seen(omitted))
    assertEquals(writer.open(UUID.randomUUID()), Outcome.Absent)
    assertEquals(sameSpace.open(omitted.session), Outcome.SameSpace)
    assertEquals(writer.open(omitted.session), Outcome.Reconcile(omitted))
    assertEquals(writer.open(occupied.session), Outcome.Occupied)
    assertEquals((slots(f), w.seen(occupied), w.seen(omitted)), before)
    assert(e.proof(occupied.session).isEmpty && e.proof(omitted.session).isEmpty)
  }

  check("one piece over the whole-restore envelope refuses without allocating a life or checkpoint") { f =>
    val w = world(f); val (key, _) = w.root(EnvelopePieces + 1); val id = key.session
    val e = new Earlier(f, w); val meter = new Meter(f.db.wire()); val client = e.lane(e.handle(f.over(_ => meter)))
    val before = (slots(f), e.point(id))
    val start = System.nanoTime()
    assertEquals(intercept[DomainError](meter.turn(client.open(id))).code, "read-budget")
    meter.report(System.nanoTime() - start)
    assertEquals((slots(f), e.point(id)), before)
    assertEquals((e.row(id), e.proof(id)), (None, None))
  }
}
