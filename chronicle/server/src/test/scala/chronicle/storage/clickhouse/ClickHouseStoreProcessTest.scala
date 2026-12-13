package chronicle.storage.clickhouse

import cats.effect.unsafe.implicits.global
import chronicle.*
import java.time.Instant
import ponygirls.retrieval.ManifestSource
import ponygirls.retrieval.clickhouse.ClickHouseManifestLedger

final class ClickHouseStoreProcessTest extends munit.FunSuite {
  test("a change to the observed ledger refuses start before the directory and profiles change") {
    ClickHouseFixture { fixture =>
      val config = Fixtures.config()
      val declared = ArchiveDeclaration.of(config, IndexProfileCatalog.current(config))
      val engine = fixture.engine()
      val ledger = new ClickHouseManifestLedger(EmbeddingLedger.namespace)
      engine.createTables(ChronicleTables.all(declared.profiles.profiles.map(_.embedding.dimensions))).unsafeRunSync()
      val saved = engine.read(ledger.current).unsafeRunSync()
      assertEquals(saved, None)
      val manifest = IdentityCases.manifest(config)
      val adopted = engine.write(view => ledger.on(view).adopt(manifest, ManifestSource.Declared, Instant.EPOCH)).unsafeRunSync()
      val before = engine.read(_.head).unsafeRunSync()
      val storage = fixture.storage(engine, config)
      val lines = scala.collection.mutable.ListBuffer.empty[String]
      val refusal = intercept[DomainError](storage.startConfirmed(declared, line => { lines += line; () }) { view =>
        Check(ledger.current(view) == saved, "conflict", "the manifest ledger changed after the probe")
      })
      assertEquals(refusal.code, "conflict")
      assertEquals(lines.toList, Nil)
      engine.read { view =>
        assertEquals(view.head, before)
        assertEquals(ledger.current(view), Some(adopted))
        assertEquals(view.get(ChronicleKinds.Layout.name, ChronicleKinds.LayoutKey), None)
      }.unsafeRunSync()
    }
  }
}
