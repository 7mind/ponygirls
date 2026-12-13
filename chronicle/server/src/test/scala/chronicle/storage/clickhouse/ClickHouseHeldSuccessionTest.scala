package chronicle.storage.clickhouse

import chronicle.*
import chronicle.PiecesPreparationJournal.{Detached, Reason, Receipt}
import ponygirls.retrieval.Incarnation

final class ClickHouseHeldSuccessionTest extends munit.FunSuite with ClickHouseContentFixtures {
  import ClickHouseHeldInstallFixture.*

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
    val detached = Receipt.NotIndexed(Some(Detached(s.receipt.life, Some(s.receipt.head.pin))), remaining)
    assertEquals(seen.history.last.reason, Some(Reason.Count))
    assertEquals(seen.history.last.receipt, Some(detached))
    assertEquals(seen.point, PiecesSwitch.IndexPoint(remaining, None))
    assertEquals(s.w.storage.session(ClickHousePiecesFillFixtures.Owner, key.session).view.generationId, Some(key.candidate))
    val (next, fit) = s.next(claim, 1, "fitting publication")
    assert(s.ordinary(next, fit, limit = 1))
    val latest = s.w.seen(s.w.key(next.sessionId))
    assertEquals(latest.history.last.receipt, latest.point.head.map(h => Receipt.Installed(h.pin)))
    assert(latest.point.head.nonEmpty)
  }
}
