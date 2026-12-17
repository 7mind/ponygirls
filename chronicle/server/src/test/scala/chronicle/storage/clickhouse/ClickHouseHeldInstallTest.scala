package chronicle.storage.clickhouse

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.*
import java.util.UUID
import java.util.concurrent.{CompletableFuture, CountDownLatch}
import java.util.concurrent.atomic.{AtomicBoolean, AtomicInteger}
import ponygirls.auth.IndexingChoice
import ponygirls.clickhouse.{Engines, ManualPace, Sent, Wire, WireAnswer, WireLost, WireRequest, WriteView}
import ponygirls.retrieval.*
import scala.concurrent.duration.*
import scala.util.Try

final class ClickHouseHeldInstallTest extends munit.FunSuite with ClickHouseContentFixtures {
  import ClickHouseHeldInstallFixture.*
  override val munitTimeout = ClickHouseAdapter.LegBound

  private def check(name: String)(run: ClickHouseFixture => Unit): Unit = test(name) {
    val before = load
    try ClickHouseFixture(run) finally println(s"held install: $name (load $before to $load)")
  }

  check("install while indexing is off, then replay without the source proof or a block") { f =>
    val w = world(f); val (key, _) = w.root(2); val id = key.session
    ClickHousePiecesFillFixtures.choice(w.storage, IndexingChoice.Disable)
    val e = new Earlier(f, w); val h = e.seal(id); val t = h.token.stage
    val before = state(f)
    val start = slots(f)
    assert(!h.row.seal.binding.fence.consent.enabled)
    // Count only this one inventory, not the independent probes of the subsequent install.
    val (engine, wire) = f.recorded()
    val storage = e.handle(engine)
    val subject = new ClickHouseSearchUnits(storage, e.deployed).readSnapshot { (view, _, index, _) =>
      ClickHouseHeldPiecesInventory(view, index, id, storage, e.deployed).subject
    }
    subject match {
      case HeldPiecesWork.Subject.Ready(binding, _, _) => assertEquals(binding, h.row.seal.binding)
      case other => fail(s"expected a held publication, got $other")
    }
    val points = wire.requests.map(Sent.of).collect {
      case p: Sent.Point if p.kind.startsWith(ChronicleKinds.Prefix) => p
    }
    assert(points.contains(Sent.Point(ChronicleKinds.Src.name, ChronicleKinds.Src.key(id))))
    val receipt = new HeldRestoreSwitch(e.lane()).install(h)
    assertEquals(e.point(id), PiecesSwitch.IndexPoint(t.incarnation, Some(receipt.head)))
    assertEquals(e.status(t), StageStatus(h.row.appended, h.row.verification, Some(receipt.head.pin)))
    assertEquals(e.row(id), Some(h.row.copy(receipt = Some(receipt))))
    val landed = state(f)
    val changed = (landed.keySet ++ before.keySet).filter(k => landed.get(k) != before.get(k))
    assert(changed.exists(_._1 == ChronicleKinds.HeldRestore.name))
    val piecesPrefix = java.util.Base64.getUrlEncoder.withoutPadding().encodeToString(
      SessionProjection.piecesNamespace.getBytes(java.nio.charset.StandardCharsets.UTF_8)) + "/"
    assert(changed.forall { case (kind, key) => kind == ChronicleKinds.HeldRestore.name || key.startsWith(piecesPrefix) })
    assertEquals(slots(f), start + 1)
    e.storage.writing(_.delete(ChronicleKinds.HeldPieces.name, ChronicleKinds.HeldPieces.key(id)))
    val after = slots(f)
    assertEquals(new HeldRestoreSwitch(e.lane(e.handle(f.engine()))).install(h), receipt)
    assertEquals(new HeldRestoreSwitch(new ClickHouseHeldRestoreSwitch(w.storage, w.units, w.catalog.preferred)).install(h), receipt)
    assertEquals(slots(f), after)
    assertEquals(points, points.distinct)
  }

  check("a lost install reply needs the exact native receipt, not a row with a different nonce") { f =>
    val w = world(f); val (key, _) = w.root(1); val e = new Earlier(f, w)
    val id = key.session; val h = e.seal(id)
    val lost = StorageFailure(StorageFailureClass.OutcomeUnknown, None, new java.io.IOException("install reply lost"))
    val seam = new UnitSeam {
      def unit[A](name: String, work: WriteView => A): WriteView => A = work
      def left(name: String): Unit = if (name == ClickHouseHeldRestoreSwitch.Install) {
        e.storage.writing { view =>
          val entry = ClickHouseHeldRestoreJournal.readEntry(view, id).get
          view.put(entry.copy(columns = entry.columns.copy(s1 = UUID.randomUUID().toString)))
        }
        throw lost
      }
    }
    val before = slots(f)
    val lane = e.lane(e.handle(f.engine(), seam))
    val answer = Try(new HeldRestoreSwitch(lane).install(h))
    val receipt = e.row(id).flatMap(_.receipt).get
    assertEquals(e.point(id), PiecesSwitch.IndexPoint(receipt.life, Some(receipt.head)))
    assertEquals(slots(f), before + 2)
    assert(answer.failed.toOption.contains(lost), "a substituted native row acknowledged the failed call")
  }

  check("an unchanged snapshot cannot settle a held install that lands after caller expiry") { f =>
    val w = world(f); val (key, _) = w.root(1); val e = new Earlier(f, w)
    val id = key.session; val h = e.seal(id); val t = h.token.stage
    val before = (e.row(id), e.status(t), e.point(id), slots(f))
    val limits = Engines.Units
    val held = new CompletableFuture[(Wire, WireRequest)]()
    val repeat = new CountDownLatch(1); val discard = new CountDownLatch(1)
    val same = new AtomicBoolean(true)
    val pace = new ManualPace
    val wire = new Wire {
      val real = f.db.wire()
      def send(request: WireRequest): WireAnswer = if (ClickHouseFixture.named(request) != "block") real.send(request) else {
        if (!held.complete(real -> request)) {
          val first = held.join()._2
          if (!java.util.Arrays.equals(request.body, first.body) ||
              request.query.toMap.get("insert_deduplication_token") != first.query.toMap.get("insert_deduplication_token")) same.set(false)
          repeat.countDown()
          Engines.await(discard)
        }
        throw WireLost(WireLost.Reason.Deadline)
      }
    }
    Engines.over(f.db, limits, wire, pace).use { engine => IO.blocking {
      val storage = e.handle(engine)
      val attempts = new AtomicInteger(0)
      val units = new ClickHouseSearchUnits(storage, e.deployed, () => (), (_, op) => if (op == "restore") { attempts.incrementAndGet(); () })
      val lane = new ClickHouseHeldRestoreSwitch(storage, units, e.deployed)
      val start = pace.nanos()
      val (_, result) = UploadHooks.started("held-install-late")(Try(new HeldRestoreSwitch(lane).install(h)).failed.get)
      try {
        val (server, original) = UploadHooks.outcome(held)
        Engines.await(repeat)
        assert(!result.isDone)
        pace.advance(limits.duration - (pace.nanos() - start).nanos)
        // Finish the transport wait without delivering its bytes. The manual clock is now at
        // the production deadline; every repeat still fails locally before it reaches the server.
        discard.countDown()
        val answer = UploadHooks.outcome(result)
        assertEquals((e.row(id), e.status(t), e.point(id), slots(f)), before)
        assertEquals(server.send(original).status, 200)
        val landed = e.row(id).flatMap(_.receipt).getOrElse(fail("the released original block did not land"))
        assertEquals(new HeldRestoreSwitch(e.lane(e.handle(f.engine()))).install(h), landed)
        assertEquals(slots(f), before._4 + 1)
        assertEquals(attempts.get(), 1)
        assertEquals(StorageFailure.classOf(answer), Some(StorageFailureClass.OutcomeUnknown))
      } finally discard.countDown()
    }}.unsafeRunSync()
    assert(same.get(), "the engine offered a second logical block, not a byte-for-byte repeat")
  }

  check("a committed install with a lost reply is confirmed once from a fresh snapshot") { f =>
    val w = world(f); val (key, _) = w.root(1); val e = new Earlier(f, w)
    val id = key.session; val h = e.seal(id)
    val lost = StorageFailure(StorageFailureClass.OutcomeUnknown, None, new java.io.IOException("install reply lost"))
    val invocations = new AtomicInteger(0)
    val seam = new UnitSeam {
      def unit[A](name: String, work: WriteView => A): WriteView => A = raw => {
        if (name == ClickHouseHeldRestoreSwitch.Install) invocations.incrementAndGet()
        work(raw)
      }
      def left(name: String): Unit = if (name == ClickHouseHeldRestoreSwitch.Install) throw lost
    }
    val before = slots(f)
    val receipt = new HeldRestoreSwitch(e.lane(e.handle(f.engine(), seam))).install(h)
    assertEquals(e.row(id).flatMap(_.receipt), Some(receipt))
    assertEquals(e.point(id), PiecesSwitch.IndexPoint(receipt.life, Some(receipt.head)))
    assertEquals(e.status(h.token.stage).installed, Some(receipt.head.pin))
    assertEquals(slots(f), before + 1)
    assertEquals(invocations.get(), 1)
  }

  check("replay refuses a substituted token, a metadata-only change and a recreated life without writing") { f =>
    val w = world(f); val (key, _) = w.root(1); val e = new Earlier(f, w)
    val id = key.session; val h = e.seal(id)
    val lane = new HeldRestoreSwitch(e.lane()); val receipt = lane.install(h)
    val substituted = h.copy(token = RestoreToken(h.token.stage.copy(id = UUID.randomUUID().toString)))
    val before = slots(f)
    assertEquals(intercept[DomainError](lane.install(substituted)).code, "conflict")
    assertEquals(slots(f), before)

    e.units.writeJoined { (_, _, ix, _) =>
      val current = ix.manifestRecords(None, 1).head.description
      ix.describeManifest(id.toString, receipt.head, current.copy(attributes = Vector.empty))
    }
    val refreshed = e.point(id)
    assertEquals(refreshed.head.map(_.pin), Some(receipt.head.pin))
    assertNotEquals(refreshed.head, Some(receipt.head))
    val changed = slots(f)
    assertEquals(intercept[DomainError](lane.install(h)).code, "stale-publication")
    assertEquals(slots(f), changed)

    e.units.writeJoined((_, _, ix, _) => ix.purgeManifest(id.toString, receipt.life))
    e.units.writeJoined((_, _, ix, _) => ix.createIncarnation(id.toString, ix.incarnation(id.toString))(true))
    val reopened = e.point(id); val after = slots(f)
    assert(reopened.life.live && reopened.life != receipt.life)
    assertEquals(reopened.head, None)
    assertEquals(intercept[DomainError](lane.install(h)).code, "stale-publication")
    assertEquals((e.point(id), slots(f)), (reopened, after))
  }

  check("an undersized commit block refuses a valid sealed install whole") { f =>
    val w = world(f); val (key, _) = w.root(1); val e = new Earlier(f, w)
    val id = key.session; val h = e.seal(id); val token = h.token.stage
    val before = (e.point(id), e.status(token), e.row(id), slots(f))
    // The head, installed-version marker and receipt need three control versions, plus the header.
    val (engine, limits) = f.configured(c => c.copy(units = c.units.copy(rows = 3)))
    val small = e.lane(f.storage(engine, e.config, limits))
    val err = intercept[RuntimeException](new HeldRestoreSwitch(small).install(h))
    assertEquals(StorageFailure.classOf(err), Some(StorageFailureClass.UnitTooLarge))
    assertEquals((e.point(id), e.status(token), e.row(id), slots(f)), before)
    val receipt = new HeldRestoreSwitch(e.lane()).install(h)
    assertEquals(e.point(id).head, Some(receipt.head))
    assertEquals(slots(f), before._4 + 1)
  }
}
