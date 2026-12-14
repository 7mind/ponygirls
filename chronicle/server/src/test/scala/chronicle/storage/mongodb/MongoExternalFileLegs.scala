package chronicle.storage.mongodb

import chronicle.*

final class RawStoreExternalMongoTest extends RawStoreContract(MongoExternalFileAdapter) with MongoEmptyFileRegression {
  override protected val storeAdapter: StoreAdapter = MongoExternalFileAdapter
}
final class UploadStoreExternalMongoTest extends UploadStoreContract(MongoExternalFileAdapter)
final class StorageMaintenanceExternalMongoTest extends StorageMaintenanceContract(MongoExternalFileAdapter)
final class OwnerMutationsExternalMongoTest extends OwnerMutationsContract(MongoExternalFileAdapter)

private[mongodb] trait MongoEmptyFileRegression extends munit.FunSuite {
  protected def storeAdapter: StoreAdapter
  test("an empty raw file has a manifest entry and reads as an empty file") {
    storeAdapter.store(Fixtures.config()) { s =>
      val empty = chronicle.api.RawFile("empty.jsonl", Wire.hash(""), "")
      val request = Fixtures.snapshot().copy(files = List(empty), messages = Nil, digest = empty.sha256)
      val written = s.archive.ingest("a", request)
      val raw = s.raws(8)
      val manifest = raw.manifest("a", _ => (), written.sessionId, Some(written.revision))
      assertEquals(manifest.files, List(chronicle.api.RawFileInfo(0, empty.path, empty.sha256, 0L)))
      assertEquals(raw.raw("a", written.sessionId, Some(written.revision)).files, List(empty))
    }
  }
}
