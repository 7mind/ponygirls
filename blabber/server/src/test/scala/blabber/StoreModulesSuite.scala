package blabber

import cats.effect.IO
import distage.*
import izumi.distage.planning.solver.PlanVerifier
import izumi.distage.model.plan.Roots
import ponygirls.runtime.CatsIOInjector
import ponygirls.storage.Store

/** The graph of the store modules plans for each store `Main` can select, with the dependencies the modules do not
  * make themselves (`StoreInputs`) given by the process. */
final class StoreModulesSuite extends munit.FunSuite {
  test("the graph of the store modules is complete and has no conflict under each store activation") {
    val result = PlanVerifier().verify[IO](StoreModules.stores, Roots(DIKey[Opened]), Set(DIKey[StoreInputs]), Set.empty)
    result match {
      case failed: PlanVerifier.PlanVerifierResult.Incorrect => fail(failed.toString)
      case _ => ()
    }
  }

  test("the plan of each activation holds the resources of its own store and of no other") {
    def planned(choice: Store.AxisChoiceDef): Set[String] =
      CatsIOInjector().plan(PlannerInput(StoreModules.stores ++ inputs, Roots(DIKey[Opened]), Store.activation(choice))).fold(failure => fail(failure.toString), _.keys.map(_.tpe.tag.shortName))
    val resources = Set("JdbcDatabase", "ClickHouseEngine", "MongoStore")
    assertEquals(planned(Store.Postgres).intersect(resources), Set("JdbcDatabase"))
    assertEquals(planned(Store.ClickHouse).intersect(resources), Set("ClickHouseEngine"))
    assertEquals(planned(Store.Mongo).intersect(resources), Set("MongoStore"))
    assertEquals(planned(Store.Memory).intersect(resources), Set.empty[String])
  }
  private def inputs = new ModuleDef { make[StoreInputs].fromValue(null) }
}
