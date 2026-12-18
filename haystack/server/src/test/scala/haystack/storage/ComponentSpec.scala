package haystack.storage

import cats.effect.IO
import cats.effect.unsafe.IORuntime
import distage.{DIKey, ModuleDef}
import haystack.storage.mongodb.{MongoAdapter, MongoStorageAdapter}
import izumi.distage.testkit.model.TestConfig
import ponygirls.auth.UnitsOpen
import ponygirls.storage.Store
import ponygirls.testkit.BackendSpec
import scala.concurrent.duration.FiniteDuration
import zio.{Task, ZIO}

private object ContractAdapters extends ModuleDef {
  private def bind(choice: Store.AxisChoiceDef, items: RepositoryAdapter, storage: StorageAdapter): Unit = {
    make[RepositoryAdapter].tagged(choice).fromValue(items)
    make[StorageAdapter].tagged(choice).fromValue(storage)
  }
  bind(Store.Memory, MemoryAdapter, MemoryStorageAdapter)
  bind(Store.Postgres, PostgresAdapter, PostgresStorageAdapter)
  bind(Store.Mongo, MongoAdapter, MongoStorageAdapter)
  bind(Store.ClickHouse, ClickHouseAdapter, ClickHouseStorageAdapter)
}

private[haystack] abstract class ComponentSpec(choice: Store.AxisChoiceDef, timeout: FiniteDuration) extends BackendSpec {
  override protected def config: TestConfig = {
    val base = super.config
    base.copy(
      activation = base.activation ++ Store.activation(choice),
      moduleOverrides = base.moduleOverrides ++ ContractAdapters,
      memoizationRoots = base.memoizationRoots + DIKey[IORuntime]
    )
  }

  protected final def caseName(name: String): String = s"$name [${choice.value}]"

  // The synchronous derivation probe must enclose acquisition, the case and all its finalizers, not just IO construction.
  protected final def guarded(runtime: IORuntime)(program: => IO[Unit]): Task[Unit] = ZIO.attemptBlocking {
    UnitsOpen.guarded(TestSupport.runSync(IO.defer(program).timeout(timeout))(using runtime))
  }
}
