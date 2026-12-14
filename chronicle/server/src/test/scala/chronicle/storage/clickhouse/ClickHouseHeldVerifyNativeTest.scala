package chronicle.storage.clickhouse

import cats.effect.IO
import chronicle.*
import ponygirls.auth.IndexingChoice

final class ClickHouseHeldVerifyNativeTest extends munit.FunSuite {
  import ClickHouseHeldInstallFixture.{Earlier, world}
  import ClickHouseHeldVerifyFixture.*
  import ClickHousePiecesFillFixtures.{Owner, choice}
  import ClickHouseSearchFillFixture.load
  import HeldSearchVerify.{Address, Finding, Result, Step}
  import Result.*

  override val munitTimeout = ClickHouseAdapter.LegBound

  private def check(name: String)(run: ClickHouseFixture => Unit): Unit = test(name) {
    val before = load
    try ClickHouseFixture(run) finally println(s"held verify: $name (load $before to $load)")
  }

  check("read installed earlier content after returning to its original space") { f =>
    val w = world(f)
    val (key, _) = w.root(2)
    assertEquals(w.fill(key), PiecesFill.Outcome.Installed)
    val old = w.seen(key).point
    w.units.writeJoined((_, _, ix, _) => assert(PiecesPurge.detach(ix, key.session.toString)))
    val e = new Earlier(f, w)
    start(e)
    choice(w.storage, IndexingChoice.Disable)
    val prepared = e.seal(key.session)
    val receipt = new HeldRestoreSwitch(e.lane()).install(prepared)
    assert(receipt.life.epoch > old.life.epoch)
    w.storage.start(ArchiveDeclaration.of(w.config, w.catalog), _ => ())
    val reading = lane(w.storage, w.catalog)
    val subject = reading.read(Step.Header)(_.borrow(key.session)((source, _) => source.subject()))
    subject match {
      case HeldPiecesWork.Subject.Ready(binding, _, _) =>
        assertEquals(binding.source, receipt.binding.source)
        assertEquals(binding.profile, receipt.binding.profile)
        assertEquals(binding.count, receipt.binding.count)
      case other => fail(s"installed original-space evidence is not inspectable: $other")
    }
    val before = state(f, w)
    assertEquals(run(reading), (false, Vector(named(key.session, 2, HeldResolvedPrefix), named(key.session, 2, MissingPartition))))
    assertEquals(state(f, w), before)
  }

  check("separate a zero-piece held head, an ordinary head and an ordinary omission") { f =>
    val w = world(f)
    val (ordinary, _) = w.root(2)
    assertEquals(w.fill(ordinary), PiecesFill.Outcome.Installed)
    val (omitted, _) = w.root(2)
    assertEquals(w.fill(omitted, limit = 1), PiecesFill.Outcome.NotIndexed(PiecesPreparationJournal.Reason.Count))
    val (empty, _) = w.root(0)
    val e = new Earlier(f, w)
    val catalog = start(e)
    val receipt = new HeldRestoreSwitch(e.lane()).install(e.seal(empty.session))
    assertEquals(receipt.content, ponygirls.retrieval.StageProgress.Empty)
    val before = state(f, w)
    val (clean, findings) = run(lane(e.storage, catalog))
    assert(!clean)
    assertEquals(findings.toSet, Set(named(ordinary.session, 2, OrdinaryInstalled), named(ordinary.session, 2, MissingPartition),
      named(omitted.session, 2, OrdinaryOmission(PiecesPreparationJournal.Reason.Count)),
      named(empty.session, 0, HeldResolvedPrefix), named(empty.session, 0, MissingPartition)))
    assertEquals(state(f, w), before)

    val original = w.seen(ordinary)
    val pin = original.point.head.get.pin
    substituteHeadToken(w, ordinary.session)
    assertEquals(w.seen(ordinary), original)
    val refusal = intercept[ponygirls.retrieval.RetrievalError] {
      w.independent.readSnapshot((_, _, ix, _) => ix.manifestPieces(ordinary.session.toString, pin, 0, 1))
    }
    assertEquals(refusal.reason, Some(ponygirls.retrieval.UnavailableReason.Incomplete))
    val damaged = state(f, w)
    val (_, after) = run(lane(e.storage, catalog))
    assertEquals(after.collect { case Finding(Address.Publication(id, _, _), result) if id == ordinary.session.toString => result }.toSet,
      Set(IndexHeader))
    assertEquals(state(f, w), damaged)
  }

  check("a resolved prefix with an inside-count overlap never certifies the stored partition") { f =>
    val w = world(f)
    val count = 129 // Cross the real restore append page, leaving a separate tail range.
    val (key, _) = w.root(count)
    val e = new Earlier(f, w)
    val catalog = start(e)
    val receipt = new HeldRestoreSwitch(e.lane()).install(e.seal(key.session))
    interiorOverlap(w, receipt.token.stage)
    val before = state(f, w)
    assertEquals(run(lane(e.storage, catalog)), (false, Vector(named(key.session, count, HeldResolvedPrefix), named(key.session, count, MissingPartition))))
    assertEquals(state(f, w), before)
  }

  check("distinguish installed attribute and vector damage from a missing legacy posting") { f =>
    val w = world(f)
    val (key, _) = w.root(2)
    val e = new Earlier(f, w)
    val catalog = start(e)
    val receipt = new HeldRestoreSwitch(e.lane()).install(e.seal(key.session))
    val reading = lane(e.storage, catalog)
    def finding(expected: Finding): Unit = {
      val before = state(f, w)
      assertEquals(run(reading), (false, Vector(expected)))
      assertEquals(state(f, w), before)
    }
    val pairs = installedAttribute(w, receipt)
    finding(named(key.session, 2, IndexAttributes))
    pairs()
    val components = installedComponent(f, w, receipt)
    finding(Finding(Address.Publication(key.session.toString, Some(0), Some(2)), IndexContent))
    components()
    var dropped = false
    val moving = run(reading, IO {
      if (!dropped) { dropPosting(f, w, key); dropped = true }
    })
    assert(dropped && !moving._1 && !moving._2.exists(_.result == HeldResolvedPrefix))
    val before = state(f, w)
    val (clean, damage) = run(reading)
    assert(!clean && damage.nonEmpty)
    assertEquals(damage.map(_.result).toSet, Set(Legacy(HeldPiecesProof.Reason.Posting)))
    assertEquals(state(f, w), before)
  }
}
