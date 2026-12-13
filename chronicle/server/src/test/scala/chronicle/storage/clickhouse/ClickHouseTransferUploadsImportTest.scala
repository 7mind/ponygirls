package chronicle.storage.clickhouse

import chronicle.PostgresLifecycle
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.{Kind as Logical, *}
import java.time.Instant
import java.util.UUID
import ponygirls.clickhouse.{Columns, Engines, Row, RuntimeInventory as Physical}

final class ClickHouseTransferUploadsImportTest extends munit.FunSuite with ClickHouseContentFixtures {
  override val munitTimeout = ClickHouseAdapter.LegBound

  test("empty upload readback cannot hide a native intent or a marker outside every upload prefix") {
    ClickHouseFixture { fixture =>
      val storage = started(fixture)
      val config = Engines.config(fixture.db, Engines.Units)
      val physical = new Physical(fixture.db.direct, fixture.db.name, Engines.Units)
      val target = TargetId(physical.identity(), fixture.db.name, Backend.ClickHouse)
      val freeze = FreezeId(UUID.randomUUID())
      val hash = Digest.hash(Vector.empty)
      val declaration = Header(PostgresLifecycle.searchFillSchema._2, UUID.randomUUID(), freeze.value, Instant.EPOCH, Placement.Store,
        hash, hash, hash, hash)
      val reservation = Reservation(Frozen(FreezeRequest(freeze, target, Placement.Store), declaration), hash)
      val importer = new ClickHouseTransferUploadsImport(config, Bounds.Production)
      def readback(): Option[Bytes] = {
        val current = physical.current().get
        val at: ExportWitness.Target = ExportWitness.Target(reservation, NativeHead(target, current.sequence, utf8(current.id)))
        storage.reading(importer.checkProducts(_, at, None, Bounds.Production))
      }
      assertEquals(readback(), None)
      val id = UUID.randomUUID()
      val intent = ChronicleKinds.Intent
      val marker = ChronicleKinds.Part
      val rogue = Row(intent.name, intent.key("a", hash.hex, UUID.randomUUID(), 1), id.toString, Columns.empty.copy(s1 = hash.hex))
      storage.writing(_.put(rogue))
      val unexpected = intercept[TransferFailure](readback())
      assertEquals((unexpected.code, unexpected.kind), (Refusal.Duplicate, Some(Logical.TerminalUpload)))
      storage.writing { view =>
        view.delete(rogue.kind, rogue.key)
        view.put(Row(marker.name, "z" + marker.key(id, 0).tail, "", Columns.empty))
      }
      val outside = intercept[TransferFailure](readback())
      assertEquals((outside.code, outside.kind), (Refusal.InvalidRecord, Some(Logical.UploadPart)))
    }
  }
}
