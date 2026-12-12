package chronicle.storage.mongodb

import cats.effect.unsafe.implicits.global
import chronicle.Wire
import chronicle.api.OwnerReindexResult
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import chronicle.storage.transfer.{Fixtures as F, TransferPairSupport as Pair}
import java.util.UUID
import ponygirls.mongodb.ServerSuite

final class MongoTransferWorkImportCohortsTest extends ServerSuite {
  database.test("the default entrance imports immutable requests and their historical members") { db =>
    val base = MongoTransferRegistryImportFixtures.basic(MongoTransferRegistryImportFixtures.config)
    val target = base.records.collectFirst { case r: Record.OwnerTarget => r }.get
    val id = UUID.randomUUID()
    val result = OwnerReindexResult(id, "historical receipt profile", 3L, 1L, 2L, 5L)
    val request = Record.CohortRequest(target.owner, id, target.profile, F.hash.hex,
      Value.SemanticJson(Wire.encode(OwnerReindexResult.codecJson, result)), F.now)
    val member = Record.CohortMember(target.owner, id, UUID.randomUUID(), 1, Run(UUID.randomUUID(), UUID.randomUUID()), 7L,
      Some(UUID.randomUUID()), None, Some(UUID.randomUUID()))
    val seed = base.copy(records = base.records ++ Vector(request, member))
    F.memory(seed, F.Options()).use { pair =>
      MongoTransferProtocolTest.open(db, seed).use { importer => for {
        slice <- MongoTransferWorkImportFixtures.capture(pair.source, importer, seed)
        staged <- Pair.copy(importer, slice, Pair.Single)
        _ <- Pair.fill(importer, slice.reservation, Pair.Single, staged)
        _ <- Pair.verify(importer, slice, Pair.Wide)
      } yield () }
    }.unsafeRunSync()
  }
}
