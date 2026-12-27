package ponygirls.auth.clickhouse

import distage.ModuleDef
import distage.StandardAxis.Repo
import ponygirls.auth.{ImperativeFixture, ProviderSignInContract}

/** The provider sign-in's contract on ClickHouse: every unit of a case one unit of work of the engine, the sessions
  * the library's own over the unit's rows ([[ClickHouseAccounts.writing]]). */
final class ClickHouseProviderSignInSuite extends ProviderSignInContract(Repo.Prod) {
  protected def production: ModuleDef = new ModuleDef {
    make[ImperativeFixture].tagged(Repo.Prod).from[ClickHouseLibraryFixture]
  }
}
