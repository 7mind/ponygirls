package blabber.application

import blabber.storage.mongodb.MongoAdapter
import blabber.support.*
import cats.effect.IO
import cats.effect.unsafe.IORuntime
import distage.{Activation, Axis, DIKey, ModuleDef}
import izumi.distage.testkit.model.TestConfig
import ponygirls.auth.UnitsOpen
import ponygirls.storage.Store
import ponygirls.testkit.BackendSpec
import scala.concurrent.duration.FiniteDuration
import zio.ZIO

/** Registration needs the label before testkit provisions the adapter. Both come from the same binding. */
final class ChatLeg private (val label: String, val activation: Activation)
object ChatLeg extends ModuleDef {
  /** The memory store runs both on its own and under the adapter that defers acknowledgements. */
  private object Pulls extends Axis {
    case object Native extends AxisChoiceDef
    case object Batching extends AxisChoiceDef
  }
  private def leg(store: Store.AxisChoiceDef, pulls: Pulls.AxisChoiceDef, adapter: StoreAdapter): ChatLeg = {
    make[StoreAdapter].tagged(store, pulls).fromValue(adapter)
    new ChatLeg(adapter.label, Store.activation(store) ++ Activation(Pulls -> pulls))
  }
  val Memory = leg(Store.Memory, Pulls.Native, MemoryAdapter)
  val Batching = leg(Store.Memory, Pulls.Batching, BatchingAdapter)
  val Postgres = leg(Store.Postgres, Pulls.Native, PostgresAdapter)
  val ClickHouse = leg(Store.ClickHouse, Pulls.Native, ClickHouseAdapter)
  val Mongo = leg(Store.Mongo, Pulls.Native, MongoAdapter)
}

abstract class ChatSpec(leg: ChatLeg) extends BackendSpec {
  override protected def config: TestConfig = {
    val base = super.config
    base.copy(activation = base.activation ++ leg.activation, moduleOverrides = base.moduleOverrides ++ ChatLeg,
      memoizationRoots = base.memoizationRoots + DIKey[IORuntime])
  }
  private val checks = new ChatChecks((actual, expected, clue) => assertEquals(actual, expected, clue), message => fail(message))
  export checks.{eventually, expectFault, expectRefusal}

  /** The bound of a case is the leg's (owner decision Q297). */
  protected def boundOf(adapter: StoreAdapter, name: String): FiniteDuration = adapter.bound

  protected final def onStore(name: String)(body: StoreAdapter => IO[Unit]): Unit = {
    val fullName = s"$name [${leg.label}]"
    fullName in { (adapter: StoreAdapter, runtime: IORuntime) =>
      val limit = boundOf(adapter, fullName)
      val outer = ChatSuite.outerBound(limit)
      // The guard is synchronous: wait inside it through the store's release, not just the start of a fiber.
      ZIO.attemptBlocking {
        UnitsOpen.guarded(ChatSuite.run(body(adapter), limit)(using runtime))
      }.timeoutFail(new java.util.concurrent.TimeoutException(s"$fullName timed out after $outer"))(zio.Duration.fromScala(outer))
    }
  }
}
