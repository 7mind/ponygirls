package chronicle.storage.clickhouse

import cats.effect.unsafe.implicits.global
import chronicle.PiecesFill
import java.time.Clock

final class ClickHousePiecesSweepNoticesTest extends munit.FunSuite {
  import ClickHousePiecesFillFixtures.{Owner, World}

  private def check(name: String)(work: ClickHouseFixture => Unit): Unit = test(name) {
    def load: String = java.nio.file.Files.readString(java.nio.file.Path.of("/proc/loadavg")).takeWhile(_ != ' ')
    val start = load
    try ClickHouseFixture(work) finally println(s"pieces sweep notices: $name (load $start to $load)")
  }

  check("legacy replacement prunes the filled receipt, not its still-named pin") { f =>
    val engine = f.engine()
    val w = new World(f, engine, new UnitGate)
    val first = w.request(1, None, 0, "first")
    val a = w.claim(first)
    assert(w.storage.publishProblems(a, new SyntheticRows(a, 1, 1, w.config.embedding.dimensions)))
    val old = w.key(a.sessionId)
    assertEquals(w.fill(old), PiecesFill.Outcome.Installed)
    val installed = w.seen(old)
    assert(installed.history.exists(_.receipt.nonEmpty))
    val joined = ClickHouseStorage.withHeadWrites(engine, w.config, w.catalog, global, f.limits, UnitSeam.none, None, () => ())
    joined.start(chronicle.ArchiveDeclaration.of(w.config, w.catalog), _ => ())
    val upkeep = new ClickHousePiecesUpkeep(joined, joined.searchUnits.get,
      ClickHousePiecesUpkeep.Settings(ClickHouseSweepFixture.silent, Clock.systemUTC(), 1))

    w.storage.ingest(Owner, w.request(2, Some(first.source), a.revision, "second"))
    upkeep.run.unsafeRunSync()
    assertEquals(w.seen(old), installed)

    val b = w.storage.claim(w.catalog.knownProfiles, chronicle.ClaimScope.Owner(Owner), 300).get
    assert(w.storage.publishProblems(b, new SyntheticRows(b, 1, 1, w.config.embedding.dimensions)))
    val replacement = w.key(a.sessionId)
    assertNotEquals(replacement, old)
    upkeep.run.unsafeRunSync()
    val after = w.seen(old)
    assertEquals(after.pointer, Some(replacement.candidate))
    assertEquals(after.point, installed.point)
    assertEquals(after.history, Vector.empty)
  }
}
