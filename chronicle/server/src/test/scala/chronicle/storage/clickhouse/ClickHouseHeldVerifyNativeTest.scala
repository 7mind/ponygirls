package chronicle.storage.clickhouse

import chronicle.*
import ponygirls.auth.IndexingChoice

final class ClickHouseHeldVerifyNativeTest extends munit.FunSuite {
  import ClickHouseHeldInstallFixture.{Earlier, world}
  import ClickHousePiecesFillFixtures.choice
  import ClickHouseSearchFillFixture.load

  override val munitTimeout = ClickHouseAdapter.LegBound

  private def check(name: String)(run: ClickHouseFixture => Unit): Unit = test(name) {
    val before = load
    try ClickHouseFixture(run) finally println(s"held verify: $name (load $before to $load)")
  }

  check("read installed earlier content after returning to its original space") { f =>
    val w = world(f)
    val (key, _) = w.root(2)
    val e = new Earlier(f, w)
    val earlier = IndexProfileCatalog.current(e.config)
    e.storage.start(ArchiveDeclaration.of(e.config, earlier), _ => ())
    choice(w.storage, IndexingChoice.Disable)
    val prepared = e.seal(key.session)
    val receipt = new HeldRestoreSwitch(e.lane()).install(prepared)
    w.storage.start(ArchiveDeclaration.of(w.config, w.catalog), _ => ())
    val subject = w.units.readSnapshot { (view, _, pieces, _) =>
      ClickHouseHeldInstallRead(view, pieces, w.storage, w.catalog.preferred, key.session)(_.source.subject())
    }
    subject match {
      case HeldPiecesWork.Subject.Ready(binding, _, _) =>
        assertEquals(binding.source, receipt.binding.source)
        assertEquals(binding.profile, receipt.binding.profile)
        assertEquals(binding.count, receipt.binding.count)
      case other => fail(s"installed original-space evidence is not inspectable: $other")
    }
  }
}
