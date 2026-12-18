package haystack.storage.mongodb

import haystack.{ControlledEmbedding, EmbeddingStartContract}
import haystack.application.ServiceContract
import haystack.auth.{AccountHttpContract, AccountPlaneLegContract, HttpAuthenticationCountContract, HttpAuthorityLifetimeContract, LoginAttemptsHttpContract, QueryRequestHttpContract, StaticAssetsHttpContract}
import haystack.http.{FindHttpContract, RetrievalSurfaceContract, StoreFailureHttpContract}
import haystack.storage.*
import ponygirls.storage.Store

final class MongoRepositoryContractTest extends RepositoryContract(MongoAdapter)
final class MongoSearchRepositoryTest extends SearchRepositoryContractTest(MongoAdapter)
final class MongoReviewedQueryTest extends ReviewedQueryContract(MongoAdapter)
final class MongoServiceContractTest extends ServiceContract(Store.Mongo)
final class MongoStorageContractTest extends StorageContract(MongoStorageAdapter)
final class MongoPointerDomainTest extends PointerDomainContract(MongoStorageAdapter)
final class MongoIndexingPreferencesTest extends IndexingPreferencesContract(MongoStorageAdapter)
final class MongoFindTest extends FindContract(MongoStorageAdapter)
final class MongoFindHttpTest extends FindHttpContract(MongoStorageAdapter)
final class MongoRetrievalCorpusTest extends RetrievalCorpusContract(MongoStorageAdapter)
final class MongoRetrievalSurfaceTest extends RetrievalSurfaceContract(MongoStorageAdapter)
final class MongoEmbeddingStartTest extends EmbeddingStartContract(Store.Mongo)
final class MongoAccountHttpTest extends AccountHttpContract(MongoStorageAdapter)
final class MongoAccountPlaneLegTest extends AccountPlaneLegContract(MongoStorageAdapter)
final class MongoHttpAuthenticationCountTest extends HttpAuthenticationCountContract(MongoStorageAdapter)
final class MongoHttpAuthorityLifetimeTest extends HttpAuthorityLifetimeContract(MongoStorageAdapter)
final class MongoLoginAttemptsHttpTest extends LoginAttemptsHttpContract(MongoStorageAdapter)
final class MongoQueryRequestHttpTest extends QueryRequestHttpContract(MongoStorageAdapter)
final class MongoStaticAssetsHttpTest extends StaticAssetsHttpContract(MongoStorageAdapter)
final class MongoStoreFailureHttpTest extends StoreFailureHttpContract(MongoStorageAdapter)
final class MongoStoreExportTest extends StoreExportContract(MongoStorageAdapter)
final class MongoStoreImportTest extends StoreImportContract(MongoStorageAdapter)
final class MongoFromMemoryTransferTest extends StoreTransferContract(MemoryStorageAdapter, MongoStorageAdapter)
final class MongoFromPostgresTransferTest extends StoreTransferContract(PostgresStorageAdapter, MongoStorageAdapter)
final class MongoFromMemoryRetirementTest extends StoreRetirementContract(MemoryStorageAdapter, MongoStorageAdapter)
final class MongoFromPostgresRetirementTest extends StoreRetirementContract(PostgresStorageAdapter, MongoStorageAdapter)

final class MongoImportOccupancyTest extends ContractSuite {
  test("an adoption alone prevents import, without modifying the adoption") {
    import ponygirls.auth.IndexingPolicy
    import ponygirls.retrieval.{AdoptedManifest, ManifestSource}
    import haystack.retrieval.ProjectionPolicy
    val policy = ProjectionPolicy("import-test", true, Vector.empty, 4096)
    val source = ImportSource("postgresql://source.test:5432/haystack", "content-of-the-source")
    val adoption = AdoptedManifest(ControlledEmbedding.manifest("revision-1", 3), ManifestSource.Reported, TestSupport.Now)
    run(MongoStorageAdapter.store.use { store =>
      val target = store.target(policy, None, IndexingPolicy.defaults)
      for {
        empty <- target.importState
        _ = assertEquals(empty, ImportState.Empty)
        _ <- store.adopt(adoption.manifest, adoption.source, adoption.adoptedAt)
        state <- target.importState
        _ = assertEquals(state, ImportState.Occupied)
        begun <- target.beginImport(TestSupport.Activity, source, "start").attempt
        _ = assertEquals(begun.left.toOption, Some(TransferRefused(TransferRefusal.TargetOccupied)))
        saved <- store.adoptions
      } yield assertEquals(saved, List(adoption))
    })
  }
}
