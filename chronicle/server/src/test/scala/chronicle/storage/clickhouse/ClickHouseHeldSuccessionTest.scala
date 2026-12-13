package chronicle.storage.clickhouse

import chronicle.*
import chronicle.api.JobState
import java.util.UUID
import ponygirls.clickhouse.WriteView
import scala.util.{Success, Try}
import chronicle.PiecesPreparationJournal.{Detached, Reason, Receipt}
import ponygirls.retrieval.Incarnation

final class ClickHouseHeldSuccessionTest extends munit.FunSuite with ClickHouseContentFixtures {
  import ClickHouseHeldInstallFixture.*
  override val munitTimeout = ClickHouseAdapter.LegBound

  private def check(name: String)(run: ClickHouseFixture => Unit): Unit = test(name) {
    val before = load
    try ClickHouseFixture(run) finally println(s"held succession: $name (load $before to $load)")
  }

  check("a count omission withdraws the exact restored predecessor and the next fitting publication installs") { f =>
    val s = new Succession(f)
    val (claim, rows) = s.next(s.first, 2, "metadata of omitted content")
    assert(s.ordinary(claim, rows, limit = 1))
    val key = s.w.key(claim.sessionId)
    val seen = s.w.seen(key)
    val remaining = Incarnation(s.receipt.life.epoch + 1, false)
    val detached: Receipt.NotIndexed = Receipt.NotIndexed(Some(Detached(s.receipt.life, Some(s.receipt.head.pin))), remaining)
    assertEquals(seen.history.last.reason, Some(Reason.Count))
    assertEquals(seen.history.last.receipt, Some(detached))
    assertEquals(seen.point, PiecesSwitch.IndexPoint(remaining, None))
    val info = s.w.storage.session(ClickHousePiecesFillFixtures.Owner, key.session)
    assertEquals(info.view.generationId, Some(key.candidate))
    assertEquals(info.metadata, claim.snapshot.metadata)
    assertEquals(s.job(claim), JobState.Complete)
    val settle = new ClickHouseHeldOmissionReconcile(s.w.storage, s.w.units)
    val before = slots(f)
    assertEquals(settle.settle(key), HeldOmissionReconcile.Outcome.Settled(key, Reason.Count, Some(s.old.candidate), detached))
    assertEquals(slots(f), before)
    val (next, fit) = s.next(claim, 1, "fitting publication")
    assert(s.ordinary(next, fit, limit = 1))
    val latest = s.w.seen(s.w.key(next.sessionId))
    assertEquals(latest.history.last.receipt, latest.point.head.map(h => Receipt.Installed(h.pin)))
    assert(latest.point.head.nonEmpty)
  }

  check("a fitting ordinary publication replaces the installed restore without an omission") { f =>
    val s = new Succession(f)
    val (claim, rows) = s.next(s.first, 2, "ordinary replacement")
    assert(s.ordinary(claim, rows, limit = 2))
    val key = s.w.key(claim.sessionId); val found = s.w.seen(key)
    val pin = found.point.head.get.pin
    assertNotEquals(pin, s.receipt.head.pin)
    assertEquals(found.point.life, s.receipt.life)
    assertEquals(found.history.last.receipt, Some(Receipt.Installed(pin)))
    val before = slots(f)
    assertEquals(intercept[DomainError](new HeldRestoreSwitch(s.e.lane()).install(s.handoff)).code, "stale-publication")
    assertEquals(slots(f), before)
  }

  check("an anchor substitution forbids the count omission before detach or legacy completion") { f =>
    val s = new Succession(f)
    val token = s.handoff.token.stage
    s.w.storage.writing(_.put(ClickHouseHeldRestoreRows.anchorEntry(s.old.session, token.copy(id = UUID.randomUUID().toString))))
    val (claim, rows) = s.next(s.first, 2, "never switched")
    val failure = intercept[StorageFailure](s.ordinary(claim, rows, limit = 1))
    assertEquals(failure.failureClass, StorageFailureClass.ConflictWithWriter)
    assertEquals(failure.origin.asInstanceOf[HeldOmissionReconcile.Refusal].problem, HeldOmissionReconcile.ReceiptProblem.Conflicting)
    assertEquals(s.w.key(claim.sessionId), s.old)
    assertEquals(s.e.point(claim.sessionId), PiecesSwitch.IndexPoint(s.receipt.life, Some(s.receipt.head)))
    assertEquals(s.job(claim), JobState.Running)
    assertEquals(s.w.seen(s.candidate(claim)).history.last.receipt, None)
  }

  for (mutation <- List("none", "attempt", "anchor")) check(s"lost count-omission reply with readback change: $mutation") { f =>
      // Each attempt has its own source and life; none indeterminately resubmits the earlier omission.
      val s = new Succession(f)
      val (claim, rows) = s.next(s.first, 2, s"count omission: $mutation")
      val lost = StorageFailure(StorageFailureClass.OutcomeUnknown, None, new java.io.IOException("omission reply lost"))
      val seam = new UnitSeam {
        def unit[A](name: String, work: WriteView => A): WriteView => A = work
        def left(name: String): Unit = if (name == Units.PublishSwitch) {
          val key = s.w.key(claim.sessionId)
          if (mutation == "attempt") s.w.units.writeJoined { (view, _, _, _) =>
            val journal = ClickHousePiecesJournal.write(view)
            val old = journal.latest(key).get
            journal.record(PiecesPreparationJournal.pending(key, old.number + 1, old.binding).notIndexable(Reason.Count), None)
          }
          if (mutation == "anchor") {
            val t = s.handoff.token.stage
            s.w.storage.writing(_.delete(ChronicleKinds.HeldRestoreAnchor.name, ClickHouseHeldRestoreRows.anchorKey(key.session, t.incarnation, t.version)))
          }
          throw lost
        }
      }
      val result = Try(s.ordinary(claim, rows, limit = 1, on = s.w.another(seam)))
      val key = s.w.key(claim.sessionId); val seen = s.w.seen(key)
      assertNotEquals(key, s.old)
      assertEquals(s.job(claim), JobState.Complete)
      assertEquals(seen.point, PiecesSwitch.IndexPoint(Incarnation(s.receipt.life.epoch + 1, false), None))
      assertEquals(seen.history.flatMap(_.receipt).size, 1)
      if (mutation == "none") assertEquals(result, Success(true))
      else assert(result.failed.toOption.contains(lost))
  }
}
