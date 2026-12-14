package chronicle.storage.clickhouse

import chronicle.*
import chronicle.HeldPiecesJournal.{Cursor, Phase}
import chronicle.HeldPiecesProof.{Outcome, Reading, Reason, Seal}
import chronicle.HeldPiecesProof.Outcome.*
import chronicle.PiecesPreparationJournal.Key
import chronicle.api.SearchFilter
import java.util.UUID
import java.util.concurrent.{CountDownLatch, TimeUnit}
import ponygirls.clickhouse.{ClickHouseEngine, Engines, Fault, FaultProxy, Held as HeldRequest, WireCall}
import ponygirls.retrieval.*
import scala.concurrent.duration.*
import scala.util.Try

final class ClickHouseHeldPiecesProofTest extends munit.FunSuite with ClickHouseContentFixtures {
  import ClickHousePiecesFillFixtures.{Owner, World}
  import ChronicleKinds.{Gen, HeldPieces, Pub, Rev, Target, User}
  override val munitTimeout = ClickHouseAdapter.LegBound

  private def check(name: String)(run: ClickHouseFixture => Unit): Unit = test(name) {
    val before = load
    try ClickHouseFixture(run) finally println(s"held proof: $name (load $before to $load)")
  }
  private final class Earlier(f: ClickHouseFixture, val w: World) {
    val config = w.config.copy(embedding = w.config.embedding.copy(model = "another embedding space"))
    val catalog = IndexProfileCatalog.current(config)
    w.storage.registerProfiles(catalog.profiles)
    def handle(engine: ClickHouseEngine, seam: UnitSeam): ClickHouseStorage = f.storage(engine, config, f.limits, seam)
    def units(storage: ClickHouseStorage): ClickHouseSearchUnits = new ClickHouseSearchUnits(storage, catalog.preferred)
    def proof(on: ClickHouseStorage): ClickHouseHeldPiecesProof = new ClickHouseHeldPiecesProof(on, units(on), catalog.preferred)
    /** A proof whose checkpoint unit runs on `writing` and whose reads, the observation that settles an uncertain
      * checkpoint among them, run on `reading`. */
    def proof(writing: ClickHouseStorage, reading: ClickHouseStorage): ClickHouseHeldPiecesProof =
      new ClickHouseHeldPiecesProof(writing, units(reading), catalog.preferred)
    def reopen(): ClickHouseHeldPiecesProof = proof(handle(f.engine(), UnitSeam.none))
    def row(id: UUID): Option[ponygirls.clickhouse.Row] = w.storage.reading(_.get(HeldPieces.name, HeldPieces.key(id)))
  }
  private def world(f: ClickHouseFixture): World = new World(f, f.engine(), new UnitGate)
  /** How long a unit of the engine whose reply a case loses lasts. */
  private val ShortUnit = 2.seconds
  /** A statement of a unit's reads of data, as opposed to the engine's own reads of its log. */
  private def dataRead(call: WireCall): Boolean =
    FaultProxy.pointRead(call) || FaultProxy.allRead(call) || call.text.startsWith("WITH ") || call.parameter("param_kind").nonEmpty
  private def more(r: Outcome): Cursor = r match {
    case More(c) => c
    case other => fail(s"expected progress, got $other")
  }
  private def content(p: HeldPiecesProof, id: UUID): Cursor = {
    val intervals = more(p.open(id))
    val c = more(p.advance(intervals, 1))
    assertEquals(c.phase, Phase.Content)
    c
  }
  private def finish(proof: HeldPiecesProof, from: Outcome, rows: Int): Seal = {
    var result = from
    var steps = 0
    while (result.isInstanceOf[More] && steps < 40) {
      result = proof.advance(more(result), rows)
      steps += 1
    }
    result match { case Proven(seal) => seal; case other => fail(s"expected seal, got $other") }
  }

  check("measured whole carried publication survives reopening and reads the published, not ingested, description") { f =>
    val meter = new ClickHouseHeldPiecesProofMeasurement.Meter(f.db.wire())
    val engine = f.over(_ => meter)
    val w = new World(f, engine, new UnitGate)
    val shape = w.carried()
    val id = shape.key.session
    val earlier = new Earlier(f, w)
    val units = earlier.units(w.storage)
    val before = w.seen(shape.key)
    val first = earlier.proof(earlier.handle(engine, UnitSeam.none))
    meter.clear()
    val start = System.nanoTime()
    val cursor = more(first.advance(content(first, id), 128))
    val reopened = earlier.proof(earlier.handle(engine, UnitSeam.none))
    assertEquals(reopened.open(id), More(cursor))
    val seal = finish(reopened, More(cursor), 128)
    meter.report(System.nanoTime() - start)
    assertEquals(seal.binding.source.firstRevision, shape.root.revisionBinding.id)
    assertEquals(seal.binding.source.revisionBinding, shape.child.revisionBinding.id)
    assertEquals(seal.binding.count, ClickHousePiecesFillFixtures.EnvelopePieces)
    val segments = reopened.withSeal(seal)(_.pieces(8, 4))
    val ids = (8 until 12).map(slot => ProblemPassages.pieceId(if (slot < 10) shape.root.runId else shape.child.runId, slot.toLong).toString)
    assertEquals(segments.map(_.chunk.id), ids.toVector)
    assertEquals(segments.map(_.ordinal), (8 until 12).map(i => HeldOrdinal.Legacy(Some(i))).toVector)
    val fields = units.writeJoined { (view, _, index, _) =>
      reopened.withJoinedSeal(view, index, seal)(_.attributes(None, 20))
    }
    val journal = earlier.row(id).get.body
    assert(!journal.contains(shape.metadata.title) && !journal.contains("r1") && !journal.contains("r2"))
    assert(fields.contains(SessionProjection.Keys.publishedProject.pair(shape.metadata.project.get)))
    val publishedTags = shape.metadata.tags.toSet ++ Set(s"r${shape.root.revision}", s"r${shape.child.revision}")
    assertEquals(fields.filter(_.key == SessionProjection.Keys.publishedTag.key).map(_.value.value).toSet, publishedTags)
    var borrowed = Option.empty[Reading]
    reopened.withSeal(seal) { r =>
      borrowed = Some(r)
      val (_, result) = UploadHooks.started("foreign-proof-borrow")(Try(r.verify(HeldAccess.Import(seal.request))).failed.get)
      assert(result.get(60, TimeUnit.SECONDS).isInstanceOf[IllegalStateException])
      assertEquals(r.pieces(0, 1).size, 1)
      assertEquals(intercept[DomainError](r.attributes(None, 1)).code, "invalid")
    }
    intercept[IllegalStateException](borrowed.get.pieces(0, 1))
    assertEquals(w.seen(shape.key), before)
    w.storage.writing { view =>
      val r = RevRow.value(view.get(Rev.name, Rev.key(id, shape.child.revision)).get)
      view.put(RevRow.row(r.copy(binding = UUID.randomUUID())))
    }
    assertEquals(intercept[DomainError](reopened.withSeal(seal)(_.pieces(0, 1))).code, "stale-publication")
  }

  check("changing only the parent or published binding invalidates a reopened content checkpoint") { f =>
    val w = world(f)
    val shape = w.carried()
    val id = shape.key.session
    val earlier = new Earlier(f, w)
    val first = earlier.reopen()
    val cursor = more(first.advance(content(first, id), 2))
    val second = earlier.reopen()
    assertEquals(second.open(id), More(cursor))
    val before = earlier.row(id)
    val key = Gen.key(id, shape.key.candidate)
    val gen = w.storage.reading(v => GenRow.value(v.get(Gen.name, key).get))
    w.storage.writing(_.put(GenRow.row(gen.copy(parent = None))))
    assertEquals(second.advance(cursor, 1), Stale)
    assertEquals(earlier.row(id), before)
    w.storage.writing(_.put(GenRow.row(gen)))
    w.storage.writing { view =>
      val r = RevRow.value(view.get(Rev.name, Rev.key(id, shape.child.revision)).get)
      view.put(RevRow.row(r.copy(binding = UUID.randomUUID())))
    }
    assertEquals(second.advance(cursor, 1), Stale)
    assertNotEquals(more(second.open(id)).attempt, cursor.attempt)
  }

  check("a sealed import sees a live retarget even from an older joined view with the owner disabled") { f =>
    val w = world(f)
    val (key, _) = w.root(2)
    val id = key.session.toString
    val earlier = new Earlier(f, w)
    val on = earlier.handle(f.engine(), UnitSeam.none)
    val units = earlier.units(on)
    units.writeJoined { (view, _, pieces, _) =>
      val user = UserRow.value(view.get(User.name, User.key(Owner)).get)
      view.put(UserRow.row(user.copy(enabled = false)))
      pieces.createIncarnation(id, pieces.incarnation(id))(true)
    }
    val proof = earlier.proof(on)
    val seal = finish(proof, proof.open(key.session), 10)
    assert(!seal.binding.fence.enabled)
    val other = earlier.handle(f.engine(), UnitSeam.none)
    units.writeJoined { (joined, _, index, _) => proof.withJoinedSeal(joined, index, seal) { r =>
      val access = HeldAccess.Import(seal.request)
      assert(r.verify(access))
      other.writing { view =>
        val (owner, target) = TargetRow.checked(view.get(Target.name, Target.key(Owner)).get)
        view.put(TargetRow.row(owner -> target.copy(epoch = target.epoch + 1)))
      }
      assert(!r.verify(access))
    }}
    assertEquals(intercept[DomainError](proof.withSeal(seal)(_.pieces(0, 1))).code, "stale-publication")
  }

  private def pub(w: World, key: Key): PublishedScope =
    w.storage.reading(v => PubRow.value(v.get(Pub.name, PubRow.key(Owner, key.session)).get))

  check("the shared lexical complement can contain a foreign namespace while every forward slot is intact") { f =>
    val w = world(f)
    val (key, _) = w.root(2)
    val earlier = new Earlier(f, w)
    def forward() = w.storage.reading { view => ClickHousePublicationPieces.read(view, w.storage) { r =>
      r.pieces(r.plan(PublicationPieces.Target.Published(key.session, key.candidate)), 0, 2, PublicationPieces.Selection.Whole)
    }}
    val good = forward()
    val row = pub(w, key)
    val table = ChronicleTables.Pieces.name
    f.db.command(s"INSERT INTO $table SELECT * REPLACE('foreign' AS namespace,'foreignwitness' AS words) FROM $table " +
      s"WHERE source='${key.session}' AND stage='${row.runs.head.stage}' AND ordinal=0 SETTINGS insert_deduplicate=0")
    assertEquals(forward(), good)
    val admitted = OwnerAccess.Relation(Owner, true, OwnerAccess.indexing(None, w.storage.indexingPolicy), w.storage.indexingPolicy)
    val (query, decode) = SearchStatements.lexical(SearchStatements.Corpus(admitted, SearchFilter(None, None, None, None, Nil), None), "foreignwitness", 0, 1, None)
    assertEquals(w.storage.reading(_.select(query)(decode)).head.hits.map(_.source), Vector(key.session))
    assertEquals(earlier.reopen().open(key.session), Omitted(key.session, key.candidate, Reason.Posting))
  }

  check("a foreign vector alias alone is surplus even though all required vectors exist") { f =>
    val w = world(f)
    val (key, _) = w.root(2)
    val earlier = new Earlier(f, w)
    val stage = pub(w, key).runs.head.vectors
    val table = ChronicleTables.vectors(w.config.embedding.dimensions).name
    f.db.command(s"INSERT INTO $table SELECT * REPLACE('foreign' AS namespace) FROM $table " +
      s"WHERE source='${key.session}' AND stage='$stage' AND ordinal=0 SETTINGS insert_deduplicate=0")
    assertEquals(earlier.reopen().open(key.session), Omitted(key.session, key.candidate, Reason.Posting))
  }

  check("a changed earlier vector cannot inherit the commitment of an already checked prefix") { f =>
    val w = world(f)
    val (key, _) = w.root(3)
    val earlier = new Earlier(f, w)
    val proof = earlier.reopen()
    val cursor = more(proof.advance(content(proof, key.session), 1))
    val stage = pub(w, key).runs.head.vectors
    val table = ChronicleTables.vectors(w.config.embedding.dimensions).name
    f.db.command(s"ALTER TABLE $table UPDATE embedding=[toFloat32(-0.75),toFloat32(0.0),toFloat32(0.5)] " +
      s"WHERE source='${key.session}' AND stage='$stage' AND ordinal=0 SETTINGS mutations_sync=2")
    assertEquals(earlier.reopen().advance(cursor, 2), Stale)
    val next = more(proof.open(key.session))
    assertNotEquals(next.attempt, cursor.attempt)
    val seal = finish(proof, More(next), 10)
    assertEquals(proof.withSeal(seal)(_.pieces(0, 1).head.components), Some(List(-0.75, 0.0, 0.5)))
  }

  check("a zero-piece publication has no admitted runs, while an annotation-only change is not earlier space") { f =>
    val w = world(f)
    val (key, _) = w.root(0)
    val earlier = new Earlier(f, w)
    val proof = earlier.reopen()
    val seal = finish(proof, proof.open(key.session), 8)
    assertEquals(proof.withSeal(seal)(_.pieces(0, 1)), Vector.empty)
    val config = w.config.copy(annotation = w.config.annotation.copy(model = "another annotation policy"))
    val deployed = IndexProfileCatalog.current(config).preferred
    w.storage.registerProfiles(List(deployed))
    val annotation = new ClickHouseHeldPiecesProof(w.storage, new ClickHouseSearchUnits(w.storage, deployed), deployed)
    assertEquals(annotation.open(key.session), SameSpace)
    assertEquals(intercept[DomainError](proof.withSeal(seal)(_.pieces(0, 1))).code, "stale-publication")
  }

  check("the first whole publication over the envelope refuses without a checkpoint") { f =>
    val w = world(f)
    val (key, _) = w.root(ClickHousePiecesFillFixtures.EnvelopePieces + 1)
    val earlier = new Earlier(f, w)
    assertEquals(intercept[DomainError](earlier.reopen().open(key.session)).code, "read-budget")
    assertEquals(earlier.row(key.session), None)
  }

  private val lostReply = "a lost reply confirms only the exact committed checkpoint, without a second logical submission"
  check(lostReply)(replyLost(_, delayed = false))
  check(s"$lostReply: the read that confirms it took longer than the short unit lasts")(replyLost(_, delayed = true))

  private def replyLost(f: ClickHouseFixture, delayed: Boolean): Unit = {
    val w = world(f)
    val (key, _) = w.root(1)
    val earlier = new Earlier(f, w)
    val (engine, proxy) = f.proxied(Engines.Units.copy(duration = ShortUnit))
    // Only the checkpoint unit, whose reply is lost, runs on the short engine; the proof's reads, the observation that
    // confirms the checkpoint among them, run under the store's ordinary limits, over a proxy of their own.
    val (ordinary, reads) = f.proxied()
    val client = earlier.proof(earlier.handle(engine, UnitSeam.none), earlier.handle(ordinary, UnitSeam.none))
    val parked = new CountDownLatch(1); val release = new CountDownLatch(1); val landed = new CountDownLatch(1)
    // Once the block has landed, the proof reads only to confirm a checkpoint whose unit ended unknown; one that the engine
    // resolved itself is answered without a read. Its first data read passes a gate that is open, or with `delayed` one
    // that opens only after the read has waited there longer than the short unit lasts.
    val confirming = new CountDownLatch(1)
    val (opens, held) = (new CountDownLatch(if (delayed) 1 else 0), new java.util.concurrent.atomic.AtomicBoolean(!delayed))
    proxy.arm(FaultProxy.commit, Fault.DropAnswer(() => { reads.arm(dataRead, Fault.Pause(confirming, opens)); landed.countDown() }))
    proxy.arm(FaultProxy.commit, Fault.Pause(parked, release))
    if (delayed) Thread.ofPlatform().daemon().start { () =>
      try if (confirming.await(munitTimeout.toMillis, TimeUnit.MILLISECONDS)) { Thread.sleep((ShortUnit + 500.millis).toMillis); held.set(true) }
      finally opens.countDown()
    }
    val (_, result) = UploadHooks.started("held-checkpoint-landed")(client.open(key.session))
    try {
      ClickHouseFixture.arriving(landed, result, munitTimeout); ClickHouseFixture.arriving(parked, result, munitTimeout)
      val at = slots(f)
      val answer = ClickHouseFixture.ended(result, munitTimeout)
      assert(held.get, "the confirming read was held longer than the short unit lasts")
      assertEquals(answer, earlier.reopen().open(key.session))
      assertEquals(slots(f), at)
      assertEquals(confirming.getCount, 0L, "the checkpoint ended unknown and a read confirmed it")
    } finally release.countDown()
  }

  for (deliver <- List(false, true)) check(s"a still held native block is unknown before ${if (deliver) "delivery" else "abandonment"}") { f =>
    val w = world(f)
    val (key, _) = w.root(1)
    val earlier = new Earlier(f, w)
    val initial = more(earlier.reopen().open(key.session))
    val before = earlier.row(key.session)
    val (engine, proxy) = f.proxied(Engines.Units.copy(duration = 2.seconds))
    val client = earlier.proof(earlier.handle(engine, UnitSeam.none))
    val held = new HeldRequest; val parked = new CountDownLatch(1); val release = new CountDownLatch(1)
    proxy.arm(FaultProxy.commit, Fault.Hold(held))
    (1 to 2).foreach(_ => proxy.arm(FaultProxy.commit, Fault.Pause(parked, release)))
    val (_, result) = UploadHooks.started("held-checkpoint-pending")(Try(client.advance(initial, 10)).failed.get)
    try {
      Engines.await(held.arrived); Engines.await(parked)
      assertEquals(StorageFailure.classOf(result.get(60, TimeUnit.SECONDS)), Some(StorageFailureClass.OutcomeUnknown))
      assertEquals(earlier.row(key.session), before)
      if (deliver) {
        held.release()
        val reopened = earlier.reopen()
        val at = slots(f)
        val actual = more(reopened.open(key.session))
        assertEquals(actual.phase, Phase.Content)
        assertEquals(actual.attempt, initial.attempt)
        assertEquals(reopened.advance(initial, 1), Stale)
        assertEquals(slots(f), at)
      } else {
        held.abandon()
        val reopened = earlier.reopen()
        assertEquals(reopened.open(key.session), More(initial))
        assertEquals(more(reopened.advance(initial, 1)).phase, Phase.Content)
      }
    } finally { held.abandon(); release.countDown() }
  }
}
