package chronicle.storage.clickhouse

import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.PiecesFill.{Hold, Outcome}
import chronicle.PiecesFill.Outcome.*
import chronicle.PiecesPreparationJournal.*
import chronicle.api.{IngestRequest, Metadata}
import java.util.UUID
import java.util.concurrent.{CountDownLatch, TimeUnit}
import java.util.concurrent.atomic.AtomicBoolean
import ponygirls.auth.{IndexingChoice, IndexingService}
import ponygirls.clickhouse.{ClickHouseEngine, Engines, Fault, FaultProxy, Held as HeldRequest, WireCall}
import ponygirls.retrieval.*
import scala.concurrent.duration.*

final class ClickHousePiecesFillTest extends munit.FunSuite with ClickHouseContentFixtures {
  import ClickHousePiecesFillFixtures.*
  override val munitTimeout = ClickHouseAdapter.LegBound

  private def check(name: String)(work: ClickHouseFixture => Unit): Unit = test(name) {
    val start = load
    try ClickHouseFixture(work) finally println(s"pieces fill: $name (load $start to $load)")
  }
  private def world(f: ClickHouseFixture): World = new World(f, f.engine(), new UnitGate)
  /** How long a unit of the held engine of `troubled` lasts. */
  private val ShortUnit = 2.seconds

  check("native multipage fill preserves inherited slots, Float32 bits and the published revision's metadata") { f =>
    val w = world(f)
    val shape = w.carried()
    assertEquals(w.fill(shape.key), Installed)
    proveShape(w, shape)
    assertEquals(w.fill(shape.key), AlreadyInstalled)
  }

  check("overlapping fills share the seal and commit only one pin and receipt") { f =>
    val w = world(f)
    val (key, _) = w.root(1)
    val parked = new CountDownLatch(1)
    val release = new CountDownLatch(1)
    val lane = w.lane(key)
    val wrapped = new Borrow(lane) {
      override def finish[A](work: PiecesFill.Scope => A): A = {
        parked.countDown()
        Engines.await(release)
        super.finish(work)
      }
    }
    val (_, result) = UploadHooks.started("first-published-fill")(PiecesFill.run(key.session, wrapped, Limit))
    try {
      ClickHouseFixture.arriving(parked, result, munitTimeout)
      val before = sealedAttempt(w, key)
      val other = w.another(new UnitGate)
      assertEquals(w.fill(key, other), Installed)
      release.countDown()
      assertEquals(ClickHouseFixture.ended(result, munitTimeout), AlreadyInstalled)
      installedOnce(w, key, before)
    } finally release.countDown()
  }

  check("a consent change between borrows and a target change inside the finish both exclude stale authority") { f =>
    val w = world(f)
    val (key, _) = w.root(1)
    val other = w.another(new UnitGate)
    val readOnce = new AtomicBoolean(false)
    val lane = new Borrow(w.lane(key)) {
      override def read[A](work: PiecesFill.Entrance => A): A = {
        val answer = super.read(work)
        if (readOnce.compareAndSet(false, true)) choice(other, IndexingChoice.Disable)
        answer
      }
    }
    assertEquals(PiecesFill.run(key.session, lane, Limit), Stale)
    assertEquals(w.seen(key).history, Vector.empty)
    assertEquals(w.fill(key), Held(Hold.IndexingDisabled))
    choice(other, IndexingChoice.Enable)
    w.gate.inside = name => if (name == ClickHousePiecesFill.Finish) other.writing { view =>
      val (_, target) = TargetRow.checked(view.get(ChronicleKinds.Target.name, ChronicleKinds.Target.key(Owner)).get)
      view.put(TargetRow.row(Owner -> target.copy(epoch = target.epoch + 1L)))
    }
    assertEquals(w.fill(key), Stale)
    sealedAttempt(w, key)
    assertEquals(w.seen(key).point.head, None)
  }

  check("a count omission settles without changing the legacy publication or creating a pin; a store fault does not settle it") { f =>
    val w = world(f)
    val (key, _) = w.root(EnvelopePieces + 1)
    val legacy = w.storage.session(Owner, key.session)
    val refused = StorageFailure(StorageFailureClass.Fault, None, new IllegalStateException("injected finish fault"))
    w.gate.inside = name => if (name == ClickHousePiecesFill.Finish) throw refused
    assert(raised(w.fill(key, w.storage, EnvelopePieces)) eq refused)
    val pending = w.seen(key)
    assertEquals(pending.history.last.reason, Some(Reason.Count))
    assertEquals(pending.history.last.receipt, None)
    w.gate.inside = _ => ()
    assertEquals(w.fill(key, w.storage, EnvelopePieces), NotIndexed(Reason.Count))
    val settled = w.seen(key)
    assertEquals(w.storage.session(Owner, key.session), legacy)
    assertEquals(settled.pointer, Some(key.candidate))
    assertEquals(settled.point, pending.point)
    assertEquals(settled.history, pending.history.init :+ pending.history.last.copy(receipt = Some(Receipt.NotIndexed(None, pending.point.life))))
    assertEquals(w.fill(key), NotIndexed(Reason.Count))
    assertEquals(w.seen(key), settled)
  }

  check("a joined finish one row over the unit budget commits neither a pin nor a receipt") { f =>
    val w = world(f)
    val (key, _) = w.root(1)
    val seal = stopAtSeal(w, key)
    val before = w.seen(key)
    val prefix = slots(f)
    val (engine, limits) = f.configured(c => c.copy(units = c.units.copy(rows = FinishRows - 1)))
    val narrow = f.storage(engine, w.config, limits)
    assertEquals(failure(w.fill(key, narrow))._1, Some(StorageFailureClass.UnitTooLarge))
    assertEquals((slots(f), w.seen(key)), (prefix, before))
    assertEquals(w.fill(key), Installed)
    installedOnce(w, key, seal)
  }

  check("overlapping intervals and pieces past the published end never name a fill pin") { f =>
    val w = world(f)
    val (key, _) = w.root(2)
    import ChronicleKinds.{Batch, LSeg}
    val piece = GenerationRows.Kind.Piece
    val vectors = ChronicleTables.vectors(w.config.embedding.dimensions)
    val (segment, batch, held, last) = w.storage.reading { view =>
      val g = CohortRetirement.generation(view, key.session, key.candidate).get
      val held = Generations.Held.version(Owner, g, piece)
      (LSegRow.value(view.range(LSeg.page(g.lineage, piece.sql)(None, 2)).head),
        BatchRow.value(view.range(Batch.page(g.lineage, piece.sql, key.candidate)(None, 2)).head), held,
        Generations.members(view, held, vectors, 1, 2).head)
    }
    val overlapping = LSegRow.row(segment.copy(lo = (0, 1L)))
    w.storage.writing(_.put(overlapping))
    val pristine = w.seen(key)
    assertEquals(w.fill(key), Held(Hold.StoredForm))
    assertEquals(w.seen(key), pristine)
    w.storage.writing(_.delete(overlapping.kind, overlapping.key))
    val extra = last.copy(ordinal = 2, chunk = last.chunk.copy(id = UUID.randomUUID()))
    val (content, embedding) = w.storage.staging { st =>
      val body = st.open(ChronicleTables.Pieces, Owner, key.session.toString)
      val vector = st.open(vectors, Owner, key.session.toString)
      body.insert(Vector(Generations.pieceRow(extra)))
      vector.insert(Vector(Generations.vectorRow(extra)))
      body -> vector
    }
    w.storage.writing { view =>
      view.put(BatchRow.row(batch.copy(n = batch.n + 1, stage = view.record(content), second = view.record(embedding), lo = (0, 2L), hi = (0, 3L), rows = 1L)))
    }
    assertEquals(w.storage.reading(view => Generations.members(view, held, vectors, 2, 3).map(_.chunk)), Vector(extra.chunk))
    assertEquals(w.fill(key), Held(Hold.StoredForm))
    assertEquals(w.seen(key), pristine)
  }

  check("an interval overlap committed after sealing excludes the finish without changing the seal") { f =>
    val w = world(f)
    val (key, _) = w.root(2)
    val piece = GenerationRows.Kind.Piece.sql
    val segment = w.storage.reading { view =>
      LSegRow.value(view.range(ChronicleKinds.LSeg.page(key.candidate, piece)(None, 2)).head)
    }
    val overlapping = LSegRow.row(segment.copy(lo = (0, 1L)))
    val other = w.another(new UnitGate)
    var sealedBefore = Option.empty[Attempt]
    var prefix = Option.empty[Long]
    w.gate.before = name => if (name == ClickHousePiecesFill.Finish) {
      sealedBefore = Some(sealedAttempt(w, key))
      other.writing(_.put(overlapping))
      prefix = Some(slots(f))
    }
    assertEquals(w.fill(key), Stale)
    assertEquals(slots(f), prefix.get)
    assertEquals(w.seen(key).history, Vector(sealedBefore.get))
    assertEquals(w.seen(key).point.head, None)
  }

  check("a batch overlap committed after sealing excludes the finish without changing the seal") { f =>
    val w = world(f)
    val (key, _) = w.root(2)
    val piece = GenerationRows.Kind.Piece.sql
    val batch = w.storage.reading(v => BatchRow.value(v.range(ChronicleKinds.Batch.page(key.candidate, piece, key.candidate)(None, 2)).last))
    val overlapping = BatchRow.row(batch.copy(n = batch.n + 1))
    val other = w.another(new UnitGate)
    var sealedBefore = Option.empty[Attempt]
    var prefix = Option.empty[Long]
    w.gate.before = name => if (name == ClickHousePiecesFill.Finish) {
      sealedBefore = Some(sealedAttempt(w, key))
      other.writing(_.put(overlapping))
      prefix = Some(slots(f))
    }
    assertEquals(w.fill(key), Stale)
    assertEquals(slots(f), prefix.get)
    assertEquals(w.seen(key).history, Vector(sealedBefore.get))
    assertEquals(w.seen(key).point.head, None)
  }

  check("a finite published tail committed after sealing excludes the finish without changing the seal") { f =>
    val w = world(f)
    val (key, _) = w.root(2)
    val piece = GenerationRows.Kind.Piece.sql
    val segment = w.storage.reading { view =>
      LSegRow.value(view.range(ChronicleKinds.LSeg.page(key.candidate, piece)(None, 2)).head)
    }
    val other = w.another(new UnitGate)
    var sealedBefore = Option.empty[Attempt]
    var prefix = Option.empty[Long]
    w.gate.before = name => if (name == ClickHousePiecesFill.Finish) {
      sealedBefore = Some(sealedAttempt(w, key))
      other.writing(_.put(LSegRow.row(segment.copy(hi = (0, 2L)))))
      other.reading { view => ClickHousePublicationPieces.read(view, other) { reader =>
        intercept[PublicationPieces.NotDense](reader.plan(PublicationPieces.Target.Published(key.session, key.candidate)))
      }}
      prefix = Some(slots(f))
    }
    assertEquals(w.fill(key), Stale)
    assertEquals(slots(f), prefix.get)
    assertEquals(w.seen(key).history, Vector(sealedBefore.get))
    assertEquals(w.seen(key).point.head, None)
  }

  check("a duplicate id across preparation pages committed after sealing excludes the finish without changing the seal") { f =>
    val w = world(f)
    val (key, _) = w.root(257)
    val piece = GenerationRows.Kind.Piece
    val (batch, members, previous) = w.storage.reading { view =>
      val g = CohortRetirement.generation(view, key.session, key.candidate).get
      val held = Generations.Held.version(Owner, g, piece)
      val batch = view.range(ChronicleKinds.Batch.page(g.lineage, piece.sql, key.candidate)(None, 8))
        .map(BatchRow.value).find(b => b.lo._2 <= 256L && 256L < b.hi._2).get
      val vectors = ChronicleTables.vectors(w.config.embedding.dimensions)
      (batch, Generations.members(view, held, vectors, batch.lo._2, batch.hi._2),
        Generations.members(view, held, vectors, 255L, 256L).head.chunk.id)
    }
    val other = w.another(new UnitGate)
    var sealedBefore = Option.empty[Attempt]
    var prefix = Option.empty[Long]
    w.gate.before = name => if (name == ClickHousePiecesFill.Finish) {
      sealedBefore = Some(sealedAttempt(w, key))
      val body = other.staging { st =>
        val stage = st.open(ChronicleTables.Pieces, Owner, key.session.toString)
        stage.insert(members.map { p =>
          Generations.pieceRow(if (p.ordinal == 256) p.copy(chunk = p.chunk.copy(id = previous)) else p)
        })
        stage
      }
      other.writing(view => view.put(BatchRow.row(batch.copy(stage = view.record(body)))))
      other.reading { view => ClickHousePublicationPieces.read(view, other) { reader =>
        val plan = reader.plan(PublicationPieces.Target.Fill(key.session, key.candidate))
        intercept[PublicationPieces.NotDense](reader.pieces(plan, 255, 2, PublicationPieces.Selection.Whole))
      }}
      prefix = Some(slots(f))
    }
    assertEquals(w.fill(key), Stale)
    assertEquals(slots(f), prefix.get)
    assertEquals(w.seen(key).history, Vector(sealedBefore.get))
    assertEquals(w.seen(key).point.head, None)
  }

  check("a target one slot over the reader's page is refused whole at the finish, with no pin or receipt and the seal kept") { f =>
    val w = world(f)
    val (key, _) = w.root(ClickHousePublicationPiecesRows.MaxPageRows)
    val seal = stopAtSeal(w, key)
    val before = w.seen(key)
    val prefix = slots(f)
    assertEquals(intercept[DomainError](w.fill(key)).code, "read-budget")
    assertEquals((slots(f), w.seen(key)), (prefix, before))
    assertEquals(sealedAttempt(w, key), seal)
  }

  check("a registered but unexecutable profile and a claimed preparation are not jobless authority") { f =>
    val w = world(f)
    val stopped = new IllegalStateException("fixture paused legacy switch")
    val claim = w.claim(w.request(1, None, 0, "claim"))
    val rows = new SyntheticRows(claim, 1, 1, 3)
    w.gate.before = name => if (name == Units.PublishSwitch) throw stopped
    assert(intercept[IllegalStateException](w.storage.publishProblems(claim, rows)) eq stopped)
    w.gate.before = _ => ()
    val staging = w.storage.reading(view => SGenRow.value(view.get(ChronicleKinds.SGen.name, SGenRow.key(claim.jobId, claim.runId)).get))
    val key = Key(claim.sessionId, staging.generation)
    val attempt = pending(key, 1, claimed(claim, ClickHousePiecesSwitch.basis(None, staging), 1, None))
    w.units.writeJoined((view, _, _, _) => ClickHousePiecesJournal.write(view).record(attempt, None))
    assert(w.storage.publishProblems(claim, rows))
    val before = w.seen(key)
    assertEquals(w.fill(key), Stale)
    val next = w.config.copy(annotation = w.config.annotation.copy(model = "another annotation profile"))
    val deployed = IndexProfileCatalog.current(next)
    val other = f.storage(f.engine(), next)
    other.registerProfiles(deployed.profiles)
    val lane = new ClickHousePiecesFill(other, new ClickHouseSearchUnits(other, deployed.preferred), deployed, key.session)
    assertEquals(PiecesFill.run(key.session, lane, Limit), Held(Hold.EmbeddingSpace))
    assertEquals(w.seen(key), before)
  }

  private val lostAcknowledgement = "a lost acknowledgement of a landed finish comes back as success without another switch"
  check(lostAcknowledgement)(acknowledgementLost(_, delayed = false))
  check(s"$lostAcknowledgement: the read that resolves it took longer than the short unit lasts")(acknowledgementLost(_, delayed = true))

  private def acknowledgementLost(f: ClickHouseFixture, delayed: Boolean): Unit = {
    val w = world(f)
    val (key, _) = w.root(1)
    val seal = stopAtSeal(w, key)
    val (storage, gate, proxy) = troubled(w)
    val (landed, parked, release) = (new CountDownLatch(1), new CountDownLatch(1), new CountDownLatch(1))
    // Only the finish, whose answer is lost, runs on the short engine; the resolving read runs under the store's ordinary
    // limits, over a proxy of its own. With `delayed`, its first data read is held there once the block has landed.
    val (observing, reads) = w.fixture.proxied()
    val observer = w.fixture.storage(observing, w.config, w.fixture.limits, UnitSeam.none)
    val held = new java.util.concurrent.atomic.AtomicReference(new AtomicBoolean(!delayed))
    gate.before = name => if (name == ClickHousePiecesFill.Finish) {
      proxy.arm(FaultProxy.commit, Fault.DropAnswer(() => { if (delayed) held.set(holdingRead(reads)); landed.countDown() }))
      proxy.arm(FaultProxy.commit, Fault.Pause(parked, release))
    }
    // The lane resolves a finish only when its unit ended unknown; one that the engine resolved itself is never observed.
    val resolving = new java.util.concurrent.atomic.AtomicInteger
    val lane = new Borrow(splitting(w, key, storage, observer)) {
      override def observe(k: Key, attempt: Int): PiecesFill.Observed = { resolving.incrementAndGet(); super.observe(k, attempt) }
    }
    val (_, result) = UploadHooks.started("published-fill-lost-ack")(PiecesFill.run(key.session, lane, Limit))
    try {
      ClickHouseFixture.arriving(landed, result, munitTimeout)
      ClickHouseFixture.arriving(parked, result, munitTimeout)
      val at = slots(f)
      assertEquals(ClickHouseFixture.ended(result, munitTimeout), Installed)
      assert(held.get.get, "the resolving read was held longer than the short unit lasts")
      installedOnce(w, key, seal)
      assertEquals(slots(f), at)
      assertEquals(resolving.get, 1, "the finish ended unknown and the lane's resolving read settled it")
    } finally release.countDown()
  }

  private val movedIncarnation = "a receipt with a moved incarnation does not resolve an unknown outcome"
  check(movedIncarnation)(incarnationMoved(_, delayed = false))
  check(s"$movedIncarnation: the read that resolves it took longer than the short unit lasts")(incarnationMoved(_, delayed = true))

  private def incarnationMoved(f: ClickHouseFixture, delayed: Boolean): Unit = {
    val w = world(f)
    val (key, _) = w.root(1)
    val seal = stopAtSeal(w, key)
    val (storage, gate, proxy) = troubled(w)
    val (landed, parked, release) = (new CountDownLatch(1), new CountDownLatch(1), new CountDownLatch(1))
    // Only the finish, whose answer is lost, runs on the short engine; the resolving read runs under the store's ordinary
    // limits, over a proxy of its own. With `delayed`, its first data read is held there once the block has landed.
    val (observing, reads) = w.fixture.proxied()
    val observer = w.fixture.storage(observing, w.config, w.fixture.limits, UnitSeam.none)
    val held = new java.util.concurrent.atomic.AtomicReference(new AtomicBoolean(!delayed))
    gate.before = name => if (name == ClickHousePiecesFill.Finish) {
      proxy.arm(FaultProxy.commit, Fault.DropAnswer(() => { if (delayed) held.set(holdingRead(reads)); landed.countDown() }))
      proxy.arm(FaultProxy.commit, Fault.Pause(parked, release))
    }
    // What the resolving read ended with: the lane's own refusal of what the store answered, or a failure of the read.
    val refused = new java.util.concurrent.atomic.AtomicReference[Option[Throwable]](None)
    val lane = new Borrow(splitting(w, key, storage, observer)) {
      override def observe(k: Key, attempt: Int): PiecesFill.Observed = {
        w.units.writeJoined((_, _, index, _) => index.purgeManifest(k.session.toString, seal.binding.indexed.get.incarnation))
        try super.observe(k, attempt) catch { case error: Throwable => refused.set(Some(error)); throw error }
      }
    }
    val (_, result) = UploadHooks.started("published-fill-mixed-result")(failure(PiecesFill.run(key.session, lane, Limit))._1)
    try {
      ClickHouseFixture.arriving(landed, result, munitTimeout)
      ClickHouseFixture.arriving(parked, result, munitTimeout)
      assertEquals(ClickHouseFixture.ended(result, munitTimeout), Some(StorageFailureClass.OutcomeUnknown))
      assert(held.get.get, "the resolving read was held longer than the short unit lasts")
      val mixed = w.seen(key)
      assert(mixed.history.last.receipt.exists { case Receipt.Installed(_) => true; case _ => false })
      assert(!mixed.point.life.live)
      assertEquals(mixed.point.head, None)
      assertEquals(refused.get.map(_.getClass.getEnclosingClass), Some(classOf[ClickHousePiecesFill]),
        "the store answered the resolving read, and the lane refused the receipt of the moved incarnation")
    } finally release.countDown()
  }

  check("with the finish still in flight, an unchanged read is unknown; a later ordinary run installs exactly once") { f =>
    val w = world(f)
    val (key, _) = w.root(1)
    val seal = stopAtSeal(w, key)
    val (storage, gate, proxy) = troubled(w)
    val (parked, release) = (new CountDownLatch(1), new CountDownLatch(1))
    gate.before = name => if (name == ClickHousePiecesFill.Finish) {
      // Park the deadline-limited request and the first repeat, whose statement may outlive that deadline.
      (1 to 2).foreach(_ => proxy.arm(FaultProxy.commit, Fault.Pause(parked, release)))
    }
    val before = w.seen(key)
    val (_, result) = UploadHooks.started("published-fill-in-flight")(failure(fillHeld(w, key, storage))._1)
    try {
      ClickHouseFixture.arriving(parked, result, munitTimeout)
      assertEquals(ClickHouseFixture.ended(result, munitTimeout), Some(StorageFailureClass.OutcomeUnknown))
      assertEquals(w.seen(key), before)
      assertEquals(w.fill(key), Installed) // Moves the head before the held request gets through.
      installedOnce(w, key, seal)
    } finally release.countDown()
  }

  private val lateLanding = "a held request can still land after the caller was told unknown: the next fill only reads its receipt"
  check(lateLanding)(landing(_, delayed = false))
  check(s"$lateLanding: its validation took longer than the short unit lasts")(landing(_, delayed = true))

  private def landing(f: ClickHouseFixture, delayed: Boolean): Unit = {
    // With `delayed`, the world's engine, whose units last as long as the store's ordinary ones, passes through a proxy.
    val slowing = Option.when(delayed)(f.proxied())
    val w = slowing.fold(world(f))((engine, _) => new World(f, engine, new UnitGate))
    val (key, _) = w.root(1)
    val seal = stopAtSeal(w, key)
    val (storage, gate, proxy) = troubled(w)
    val (held, parked, release) = (new HeldRequest, new CountDownLatch(1), new CountDownLatch(1))
    gate.before = name => if (name == ClickHousePiecesFill.Finish) {
      proxy.arm(FaultProxy.commit, Fault.Hold(held))
      (1 to 2).foreach(_ => proxy.arm(FaultProxy.commit, Fault.Pause(parked, release)))
    }
    val before = w.seen(key)
    slowing.foreach { (_, ordinary) =>
      // The first statement of the validation after its opening read reaches the server later than the short unit lasts.
      val (slow, open) = (new CountDownLatch(1), new CountDownLatch(1))
      ordinary.arm(call => FaultProxy.pointRead(call) || FaultProxy.allRead(call) || call.text.startsWith("WITH "), Fault.Pause(slow, open))
      Thread.ofPlatform().daemon().start(() => { slow.await(20, TimeUnit.SECONDS); Thread.sleep(2500); open.countDown() })
    }
    val (_, result) = UploadHooks.started("published-fill-late-block")(failure(fillHeld(w, key, storage))._1)
    try {
      ClickHouseFixture.arriving(held.arrived, result, munitTimeout)
      ClickHouseFixture.arriving(parked, result, munitTimeout)
      assertEquals(ClickHouseFixture.ended(result, munitTimeout), Some(StorageFailureClass.OutcomeUnknown))
      assertEquals(w.seen(key), before)
      held.release()
      val at = slots(f)
      assertEquals(w.fill(key), AlreadyInstalled)
      installedOnce(w, key, seal)
      assertEquals(slots(f), at)
    } finally { held.abandon(); release.countDown() }
  }

  check("registration loss proves an unavailable finish rolled back; the retry installs the same seal") { f =>
    val w = world(f)
    val (key, _) = w.root(1)
    val seal = stopAtSeal(w, key)
    val before = w.seen(key)
    val gate = new UnitGate
    val other = w.another(gate)
    gate.inside = name => if (name == ClickHousePiecesFill.Finish) f.db.command("TRUNCATE TABLE incarnation")
    val error = raised(w.fill(key, other))
    assertEquals(StorageFailure.classOf(error), Some(StorageFailureClass.ConflictWithWriter))
    assertEquals(StorageFailure.classOf(error.getCause), Some(StorageFailureClass.Unavailable))
    assertEquals(w.seen(key), before)
    gate.inside = _ => ()
    assertEquals(w.fill(key, other), Installed)
    installedOnce(w, key, seal)
  }

  private def stopAtSeal(w: World, key: Key): Attempt = {
    val stopped = new IllegalStateException("fixture paused fill finish")
    w.gate.before = name => if (name == ClickHousePiecesFill.Finish) throw stopped
    try assert(intercept[IllegalStateException](w.fill(key)) eq stopped) finally w.gate.before = _ => ()
    sealedAttempt(w, key)
  }
  private def sealedAttempt(w: World, key: Key): Attempt = {
    val seen = w.seen(key)
    assertEquals(seen.history.size, 1)
    val seal = seen.history.head
    assertEquals((seal.state, seal.receipt, seen.point.head), (State.Sealed, None, None))
    seal
  }
  private def installedOnce(w: World, key: Key, seal: Attempt): Unit = {
    val after = w.seen(key)
    val pin = after.point.head.get.pin
    assertEquals(after.history, Vector(seal.copy(receipt = Some(Receipt.Installed(pin)))))
    assertEquals(after.point.life, seal.binding.indexed.get.incarnation)
    assertEquals(after.pointer, Some(key.candidate))
  }
  /** A fill whose entrance and preparation run on the world's storage, under the store's ordinary limits, whose finish
    * runs on `held`, a storage over an engine whose units last two seconds, and whose read that resolves an unknown
    * finish runs on `observer` (on the finish's own lane where that is `held`). */
  private def splitting(w: World, key: Key, held: ClickHouseStorage, observer: ClickHouseStorage): PiecesFill.Lane = {
    val (ordinary, short) = (w.lane(key), w.lane(key, held))
    val resolving = if (observer eq held) short else w.lane(key, observer)
    new Borrow(ordinary) {
      override def finish[A](work: PiecesFill.Scope => A): A = short.finish(work)
      override def observe(k: Key, attempt: Int): PiecesFill.Observed = resolving.observe(k, attempt)
    }
  }
  /** A statement of a unit's reads of data, as opposed to the engine's own reads of its log. */
  private def dataRead(call: WireCall): Boolean =
    FaultProxy.pointRead(call) || FaultProxy.allRead(call) || call.text.startsWith("WITH ") || call.parameter("param_kind").nonEmpty
  /** Holds the next data read that `proxy` passes for longer than the short unit lasts, as a slow disk or a cold JVM
    * would; the answer becomes true once that read has waited so long, and only then is it let through. */
  private def holdingRead(proxy: FaultProxy): AtomicBoolean = {
    val (reached, gate, held) = (new CountDownLatch(1), new CountDownLatch(1), new AtomicBoolean(false))
    proxy.arm(dataRead, Fault.Pause(reached, gate))
    Thread.ofPlatform().daemon().start { () =>
      try if (reached.await(munitTimeout.toMillis, TimeUnit.MILLISECONDS)) { Thread.sleep((ShortUnit + 500.millis).toMillis); held.set(true) }
      finally gate.countDown()
    }
    held
  }
  private def fillHeld(w: World, key: Key, held: ClickHouseStorage): Outcome = PiecesFill.run(key.session, splitting(w, key, held, held), Limit)
  private def troubled(w: World): (ClickHouseStorage, UnitGate, FaultProxy) = {
    // As in the completion suite, shorten the test engine's unit, not the table's production stale bound.
    val (engine, proxy) = w.fixture.proxied(Engines.Units.copy(duration = ShortUnit))
    val gate = new UnitGate
    (w.fixture.storage(engine, w.config, w.fixture.limits, gate), gate, proxy)
  }
}

private[clickhouse] object ClickHousePiecesFillFixtures {
  val Owner = "a"
  val Limit = RetrievalUnit.MaxManifestPieces
  val EnvelopePieces = 263
  // Header, manifest head and version, journal receipt and two removed open/replace seeks.
  val FinishRows = 6
  private val RootVector = List(0.125, -0.5, 0.875123456)
  private val ChildVector = List(-0.75, 0.0625, 1.0)
  private val Carried = 10
  private val ParentCount = 12
  final case class Shape(key: Key, lineageRoot: UUID, root: Claim, child: Claim, metadata: Metadata)
  final case class Seen(pointer: Option[UUID], history: Vector[Attempt], point: PiecesSwitch.IndexPoint)

  final class World(val fixture: ClickHouseFixture, engine: ClickHouseEngine, val gate: UnitGate) {
    val config: Config = PiecesCarryFixture.config
    val catalog: IndexProfileCatalog = IndexProfileCatalog.current(config)
    val storage: ClickHouseStorage = fixture.storage(engine, config, fixture.limits, gate)
    storage.start(ArchiveDeclaration.of(config, catalog), _ => ())
    def search(on: ClickHouseStorage): ClickHouseSearchUnits = new ClickHouseSearchUnits(on, catalog.preferred)
    val units = search(storage)
    engine.createTables(units.tables).unsafeRunSync()
    storage.writing(units.initialize)
    val independent = search(fixture.storage(fixture.engine(), config))
    def another(seam: UnitSeam): ClickHouseStorage = fixture.storage(fixture.engine(), config, fixture.limits, seam)
    def lane(key: Key, on: ClickHouseStorage = storage): ClickHousePiecesFill = new ClickHousePiecesFill(on, search(on), catalog, key.session)
    def fill(key: Key, on: ClickHouseStorage = storage, limit: Int = Limit): Outcome = PiecesFill.run(key.session, lane(key, on), limit)
    def seen(key: Key): Seen = independent.readSnapshot { (view, _, pieces, _) =>
      val source = view.get(ChronicleKinds.Src.name, ChronicleKinds.Src.key(key.session)).map(SrcRow.value)
      Seen(source.flatMap(_.published).map(_.generation), ClickHousePiecesJournal.read(view).history(key), PiecesSwitch.point(pieces, key.session.toString))
    }
    def key(session: UUID): Key = Key(session, storage.session(Owner, session).view.generationId.get)
    def request(count: Int, source: Option[chronicle.api.SourceIdentity], previous: Int, title: String): IngestRequest = {
      val base = PublicationFixtures.request(List.tabulate(count)(i => PublicationFixtures.message(s"k$i-dense", i, s"dense finding $i")), source, previous)
      base.copy(metadata = base.metadata.copy(title = title, project = Some(title)))
    }
    def claim(input: IngestRequest): Claim = {
      val r = storage.ingest(Owner, input)
      val claim = storage.claim(catalog.knownProfiles, ClaimScope.Owner(Owner), 300).get
      require(claim.sessionId == r.sessionId && claim.revision == r.revision)
      claim
    }
    def root(count: Int): (Key, Claim) = {
      val c = claim(request(1, None, 0, "legacy root"))
      require(storage.publishProblems(c, new SyntheticRows(c, 1, count, config.embedding.dimensions)))
      key(c.sessionId) -> c
    }
    def carried(): Shape = {
      val input = request(ParentCount, None, 0, "first title")
      val root = claim(input)
      require(storage.publishProblems(root, new PiecesCarryFixture.Rows(root, None, ParentCount, Vector(0, Carried), Vector(0 until ParentCount),
        RootVector, PiecesCarryFixture.Horizon, faithful = true)))
      val lineage = key(root.sessionId).candidate
      val update = request(EnvelopePieces, Some(input.source), root.revision, "published title")
      val child = claim(update)
      val parent = storage.publicationParent(child).get
      require(storage.publishProblems(child, new PiecesCarryFixture.Rows(child, Some(parent), EnvelopePieces, Vector(0, EnvelopePieces - 2),
        Vector(Carried until EnvelopePieces), ChildVector, PiecesCarryFixture.Horizon, faithful = true)))
      val next = request(EnvelopePieces + 1, Some(input.source), child.revision, "only the ingest head")
      val revision = storage.ingest(Owner, next)
      require(revision.revision > child.revision)
      Shape(key(child.sessionId), lineage, root, child, update.metadata)
    }
  }

  class Borrow(lane: PiecesFill.Lane) extends PiecesFill.Lane {
    def read[A](work: PiecesFill.Entrance => A): A = lane.read(work)
    def unit[A](work: PiecesFill.Scope => A): A = lane.unit(work)
    def finish[A](work: PiecesFill.Scope => A): A = lane.finish(work)
    def observe(key: Key, attempt: Int): PiecesFill.Observed = lane.observe(key, attempt)
  }

  def choice(storage: ClickHouseStorage, enabled: IndexingChoice): Unit = storage.accountUnits.write { account =>
    account.accounts.indexing(IndexingService.Chronicle, storage.indexingPolicy).setChoice(Owner, enabled)
    ()
  }

  def proveShape(w: World, shape: Shape): Unit = {
    val key = shape.key
    val seen = w.seen(key)
    val attempt = seen.history.head
    val source = key.session.toString
    require(seen.pointer.contains(key.candidate) && seen.history.size == 1 && attempt.state == State.Sealed)
    require(attempt.binding.revision == shape.child.revision && attempt.binding.revisionBinding == shape.child.revisionBinding.id)
    val pin = seen.point.head.get.pin
    require(attempt.receipt.contains(Receipt.Installed(pin)) && attempt.binding.indexed.exists(_.incarnation == seen.point.life))
    w.independent.readSnapshot { (_, _, index, _) =>
      val manifest = index.manifestRecords(None, 1).head
      require(manifest.chunkCount == EnvelopePieces)
      val attrs = SessionProjection.publishedAttributes(SessionProjection.Publication(key.candidate, shape.child.revision, None, shape.metadata, List(s"r${shape.root.revision}", s"r${shape.child.revision}")))
      require(manifest.description.attributes == attrs.sorted(using ProjectionAttribute.ordering),
        s"published attributes differ: ${manifest.description.attributes} != $attrs")
      val proof = new HeldProof {
        def verify(access: HeldAccess): Boolean = access match {
          case HeldAccess.Export(h) => h.pin == pin && h.incarnation == seen.point.life && h.contentDigest == manifest.digest
          case _ => false
        }
      }
      val samples = (0 until EnvelopePieces by 64).toVector.flatMap { first =>
        val count = 64.min(EnvelopePieces - first)
        val pieces = index.manifestPieces(source, pin, first, count)
        val vectors = index.publishedVectors(source, pin, first, count, ReadDeadline.StoreDefault)(proof).pieces
        require(pieces.size == count && vectors.size == count)
        pieces.zip(vectors)
      }
      samples.zipWithIndex.foreach { case ((piece, vector), slot) =>
        val (claim, want) = if (slot < Carried) (shape.root, RootVector) else (shape.child, ChildVector)
        val id = ProblemPassages.pieceId(claim.runId, slot.toLong).toString
        def bits(values: List[Double]) = values.map(v => java.lang.Float.floatToRawIntBits(v.toFloat))
        require(piece.ordinal == slot && piece.chunkId == id && piece.hasVector, s"piece $slot does not match $id: $piece")
        require(vector.slot == slot && vector.legacyOrdinal.contains(slot) && vector.chunkId == id && bits(vector.components) == bits(want),
          s"vector $slot does not match $id and its Float32 bits: $vector")
      }
    }
  }
}
