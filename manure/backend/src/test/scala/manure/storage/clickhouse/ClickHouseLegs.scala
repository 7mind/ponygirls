package manure.storage.clickhouse

import cats.effect.IO
import manure.*
import ponygirls.clickhouse.{ClickHouseEngine,KeyRange}
import ponygirls.retrieval.clickhouse.ClickHouseManifestLedger
import ponygirls.storage.Store

/** The fixture has already migrated and accepted an unbound root. Its configuration variants share that fence,
  * but, like the other fixtures, choose the declared profile without contacting an embedding service. */
private[manure] final class ClickHouseFixtureBackend(engine: ClickHouseEngine,storage: ClickHouseStorage) extends StoreBackend:
  def stores(config: Config): Stores =
    val unprofiled = ClickHouseStorage.index(config,None)
    val ledger = new ClickHouseManifestLedger(unprofiled.namespace)
    val opening = new SearchOpening(config,ledger)
    opening.accept(SearchOpening.Prepared(None,ClickHouseStorage.index(config,BackendFixture.profile(config))))
    val projection = new SearchProjection(config)
    val search = new ClickHouseSearch(engine,storage.units,unprofiled,storage.search.adopted(),opening,projection)
    Stores.counted(Stores(new ClickHouseMetadata(storage.units,projection,search.writing),search))
  def bootstrap(config: Config): IO[Unit] = engine.createTables(ClickHouseStorage.index(config,BackendFixture.profile(config)).tables)
  def binding(config: Config): RootBindingStore = storage.binding

final class AccountHttpClickHouseSuite extends AccountHttpContract(ClickHouseLeg)
final class AccountsClickHouseSuite extends AccountsContract(Store.ClickHouse)
final class ArtifactsClickHouseSuite extends ArtifactsContract(Store.ClickHouse)
final class CatalogueClickHouseSuite extends CatalogueContract(Store.ClickHouse)
final class EmbeddingIdentityClickHouseSuite extends EmbeddingIdentityContract(ClickHouseLeg):
  protected def jobs(sc: Scene): IO[Option[Vector[(String,String,Long,String)]]] = sc.deployment.store match
    case store: ClickHouseDeployment => store.own.read { view =>
      Some(view.range(KeyRange("retrieval.job","",None,Int.MaxValue,false)).map { row =>
        val id = CurrentWire.parse(row.body).hcursor.get[String]("id").fold(_ => throw new IllegalStateException("missing job id"),identity)
        (id,row.columns.s1,row.columns.n2,row.columns.s2.capitalize)
      }.sortBy(_._1))
    }
    case _ => IO.raiseError(new IllegalStateException("expected a ClickHouse deployment"))
final class HttpClickHouseSuite extends HttpContract(ClickHouseLeg)
final class IndexingPreferenceSearchClickHouseSuite extends IndexingPreferenceSearchContract(Store.ClickHouse)
final class RootBindingClickHouseSuite extends RootBindingContract(ClickHouseLeg)
final class RootBindingPolicyClickHouseSuite extends RootBindingPolicyContract(ClickHouseLeg)
final class RootMigrationClickHouseSuite extends RootMigrationContract(ClickHouseLeg)
final class RuntimeClickHouseSuite extends RuntimeContract(ClickHouseLeg)
final class SearchClickHouseSuite extends SearchContract(Store.ClickHouse)
final class ValuesClickHouseSuite extends ValuesContract(Store.ClickHouse)
final class ValuesHttpClickHouseSuite extends ValuesHttpContract(ClickHouseLeg)

final class UploadRestartClickHouseSuite extends UploadRestartContract(ClickHouseLeg)
