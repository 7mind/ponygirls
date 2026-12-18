package chronicle

import cats.effect.unsafe.IORuntime
import chronicle.storage.clickhouse.ClickHouseAdapter
import chronicle.storage.mongodb.MongoAdapter
import distage.{DIKey,ModuleDef}
import izumi.distage.testkit.model.TestConfig
import java.util.concurrent.TimeoutException
import org.junit.AssumptionViolatedException
import ponygirls.storage.Store
import ponygirls.testkit.{BackendSpec,CatsFixture}
import scala.concurrent.duration.*
import zio.{Task,ZIO}

abstract class ChronicleStoreSpec(choice: Store.AxisChoiceDef) extends BackendSpec {
  override protected def config: TestConfig = {
    val base=super.config
    // Synchronous store callbacks need the runtime directly, without reaching the CatsFixture root.
    base.copy(activation=base.activation ++ Store.activation(choice),memoizationRoots=base.memoizationRoots + DIKey[IORuntime])
  }

  protected final val defaultBound=30.seconds

  // Keep the entire blocking scope inside the deadline, including the adapter's invariant checks and close.
  protected final def scoped(bound: Duration)(run: => Unit): Task[Unit] = within(bound)(checked(run))

  protected final def configured(bound: Duration,fixture: CatsFixture)(run: Config => Unit): Task[Unit] =
    within(bound)(fixture.managed(Fixtures.scopedConfig).use(config => checked(run(config))))

  private def within(bound: Duration)(work: Task[Unit]): Task[Unit] =
    work.timeoutFail(new TimeoutException(s"case exceeded $bound"))(zio.Duration.fromNanos(bound.toNanos))

  private def checked(run: => Unit): Task[Unit] = ZIO.attemptBlocking {
    try run catch {
      // PostgresAdapter.required distinguishes an absent optional runner from an unowned or required database.
      case skipped: AssumptionViolatedException => cancel(skipped.getMessage,skipped)
    }
  }
}

abstract class StoreAdapterSpec(choice: Store.AxisChoiceDef) extends ChronicleStoreSpec(choice) {
  protected def postgresAdapter: StoreAdapter = PostgresAdapter
  protected def mongoAdapter: StoreAdapter = MongoAdapter
  protected def clickHouseAdapter: StoreAdapter = ClickHouseAdapter

  // Registration needs the same capability metadata as the adapter selected later by the test graph.
  private lazy val adapters=Map[Store.AxisChoiceDef,StoreAdapter](
    Store.Memory -> MemoryAdapter,Store.Postgres -> postgresAdapter,Store.Mongo -> mongoAdapter,Store.ClickHouse -> clickHouseAdapter)
  protected final def supports(needed: StorePart*): Boolean = adapters(choice).has(needed*)

  override protected def config: TestConfig = {
    val base=super.config
    base.copy(moduleOverrides=base.moduleOverrides ++ new ModuleDef {
      adapters.foreach { (backend,adapter) => make[StoreAdapter].tagged(backend).fromValue(adapter) }
    })
  }

  protected final def onStore(name: String)(body: IORuntime ?=> ContractStore => Unit): Unit = name in {
    (adapter: StoreAdapter,runtime: IORuntime,fixture: CatsFixture) => configured(adapter.caseBound(defaultBound),fixture) { config =>
      adapter.store(config)(body(using runtime))
    }
  }
}
