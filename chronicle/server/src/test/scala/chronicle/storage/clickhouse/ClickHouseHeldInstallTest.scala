package chronicle.storage.clickhouse

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.*
import java.util.UUID
import java.util.concurrent.{CompletableFuture, CountDownLatch}
import java.util.concurrent.atomic.{AtomicBoolean, AtomicInteger}
import ponygirls.auth.IndexingChoice
import ponygirls.clickhouse.{Engines, ManualPace, Wire, WireAnswer, WireLost, WireRequest, WriteView}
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
}
