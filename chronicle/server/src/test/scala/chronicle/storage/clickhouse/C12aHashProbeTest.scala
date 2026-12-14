package chronicle.storage.clickhouse

import chronicle.*
import java.util.UUID

// TEMPORARY probe of unit c12a; never committed.
final class C12aHashProbeTest extends munit.FunSuite {
  import ChronicleKinds.{CohortMember as _, *}
  override val munitTimeout = ClickHouseAdapter.LegBound
  test("lineage selection hash probe") { ClickHouseFixture { fixture =>
    val config = ClickHouseFixture.config
    val catalog = IndexProfileCatalog.current(config)
    val storage = fixture.storage()
    storage.start(ArchiveDeclaration.of(config, catalog), _ => ())
    val who = "probe"
    val profile = catalog.preferred.profile
    val prototype = RevRow.largest(Fixtures.snapshot())
    storage.writing { view =>
      view.put(UserRow.row(StoredUser(who, who, true, false, "synthetic")))
      view.put(TargetRow.row(who -> OwnerTarget(profile, 0L)))
      val source = new UUID(1L, 1L); val epoch = new UUID(2L, 1L); val gen = new UUID(6L, 1L)
      view.put(RevRow.row(prototype.copy(source = source, revision = 1, binding = new UUID(3L, 1L), epoch = epoch,
        segments = 0, messages = 0, records = 0, messageBytes = 0L, files = Nil, rawState = None, messageTime = None, described = 0L)))
      view.put(GenRow.row(StoredGeneration(source, gen, 1, profile, GenerationRows.formats.head, new UUID(8L, 1L), Some(3), new UUID(7L, 1L), new UUID(4L, 1L), Some(new UUID(9L, 1L)), 0, 0, None, false, true)))
      view.put(SrcRow.row(StoredSource(source, who, Wire.hash(source.toString), 1, epoch, Some(PublishedGeneration.Lineage(gen, 1, new UUID(8L, 1L), 3)), tombstone = false)))
      view.put(SrcByRow.row(HeadDescription(who, source, 1, 0, None, "")))
    }
    val plan = storage.reading(view => new ClickHouseOwnerReindex(catalog, config.indexingPolicy, (_, _, m) => m.foreach(_ => ())).plan(view, who))
    println(s"C12A-HASH lineage ${plan.selectionHash} heads=${plan.heads}")
  }}
}
