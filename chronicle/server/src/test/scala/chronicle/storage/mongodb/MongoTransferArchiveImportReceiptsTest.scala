package chronicle.storage.mongodb

import cats.effect.unsafe.implicits.global
import chronicle.{Uploads, UploadFixtures, Wire}
import chronicle.api.IngestReceipt
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import chronicle.storage.transfer.{Fixtures as F}
import java.util.UUID
import ponygirls.mongodb.ServerSuite

final class MongoTransferArchiveImportReceiptsTest extends ServerSuite {
  import MongoTransferRegistryImportFixtures.{basic, config, preflight, One}
  import MongoTransferProtocolTest.open

  database.test("the default entrance admits a receipt whose only surviving source is a tombstone") { db =>
    val source = UploadFixtures.source()
    val request = UploadFixtures.request(source, 0, MongoTransferArchiveReceiptsCases.first)
    val session = UUID.randomUUID()
    val result = IngestReceipt(request.requestId, session, 1, UUID.randomUUID())
    val key = Uploads.sourceKey(source)
    val receipt = Record.IngestReceipt("a", key, request.requestId,
      Wire.hash(Wire.canonical(Wire.encode(chronicle.api.IngestRequest.codecJson, request))),
      Value.SemanticJson(Wire.encode(IngestReceipt.codecJson, result)))
    val base = basic(config)
    val seed = base.copy(records = base.records ++ Vector(Record.Source(session, "a", key, 1, None, true), receipt))
    F.memory(seed, F.Options()).use { pair => open(db, seed, bounds = One).use { target =>
      preflight(pair.source, target, seed, One).flatMap { (admitted, _) =>
        target.reserve(admitted).map(standing => assertEquals(standing, TargetStanding.Reserved(admitted.reservation, Progress.Initial)))
      }
    }}.unsafeRunSync()
  }
}
