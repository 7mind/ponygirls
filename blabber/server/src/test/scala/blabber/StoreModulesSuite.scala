package blabber

import cats.effect.IO
import distage.*
import izumi.distage.planning.solver.PlanVerifier
import izumi.fundamentals.collections.nonempty.NESet
import izumi.distage.model.plan.Roots
import ponygirls.runtime.CatsIOInjector
import ponygirls.storage.Store

/** The graph of the store modules plans for each store `Main` can select, with the dependencies the modules do not
  * make themselves (`StoreInputs`) given by the process. The choice Mongo has no module in this service. */
final class StoreModulesSuite extends munit.FunSuite {
  private val Mongo = NESet(Store.Mongo.toAxisPoint)

  test("the graph of the store modules is complete and has no conflict under each of the activations Postgres, ClickHouse and Memory") {
    val result = PlanVerifier().verify[IO](StoreModules.stores, Roots(DIKey[Opened]), Set(DIKey[StoreInputs]), Set(Mongo))
    result match {
      case failed: PlanVerifier.PlanVerifierResult.Incorrect => fail(failed.toString)
      case _ => ()
    }
  }

  test("the plan of each activation holds the resources of its own store and of no other") {
    def planned(choice: Store.AxisChoiceDef): Set[String] =
      CatsIOInjector().plan(PlannerInput(StoreModules.stores ++ inputs, Roots(DIKey[Opened]), Store.activation(choice))).fold(failure => fail(failure.toString), _.keys.map(_.tpe.tag.shortName))
    assert(planned(Store.Postgres).contains("JdbcDatabase") && !planned(Store.Postgres).contains("ClickHouseEngine"))
    assert(planned(Store.ClickHouse).contains("ClickHouseEngine") && !planned(Store.ClickHouse).contains("JdbcDatabase"))
    assert(!planned(Store.Memory).contains("JdbcDatabase") && !planned(Store.Memory).contains("ClickHouseEngine"))
  }
  private def inputs = new ModuleDef { make[StoreInputs].fromValue(null) }
}
