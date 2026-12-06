package manure.storage.clickhouse

import cats.effect.{IO,Resource}
import java.time.Clock
import manure.*

/** The ClickHouse leg with the start-up port of a serving storage ([[ClickHouseStartup]], through
  * [[ClickHouseStorage]]) where `ClickHouseLeg` has the port over the root's rows alone: the contract of
  * `RootBindingStore` holds for the port a service will start through, with the preparations of the accounts and of
  * the index in its unit and a caller that the unit holds. Everything else of the deployment's store is that leg's,
  * and each port a case asks for is over an engine of its own, as there.
  */
object ClickHouseServingLeg extends StoreLeg:
  val name = "clickhouse-serving"
  val memory = false
  val offers: Set[LegOffer] = ClickHouseLeg.offers
  def resource: Resource[IO,BackendFixture] = ClickHouseLeg.resource
  def deployment: Resource[IO,Deployment] = ClickHouseLeg.owned.map((deployment,store) => deployment.copy(store = new ClickHouseServingStore(store)))

/** The store of a deployment on ClickHouse whose start-up port is the serving storage's. */
final class ClickHouseServingStore(store: ClickHouseDeployment) extends DeploymentStore:
  export store.{binding as _,*}
  def binding(config: Config,files: RootDirectories): Resource[IO,RootBindingStore] =
    ClickHouseLeg.engine(store.database).map(engine => new ClickHouseStorage(engine,files.lease,ClickHouseStorage.index(config,None),Clock.systemUTC()).binding)

final class RootBindingClickHouseServingSuite extends RootBindingContract(ClickHouseServingLeg)
