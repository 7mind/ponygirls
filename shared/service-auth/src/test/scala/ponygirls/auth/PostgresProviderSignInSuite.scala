package ponygirls.auth

import distage.{DIKey, ModuleDef}
import distage.StandardAxis.Repo
import izumi.distage.testkit.model.TestConfig

/** The provider sign-in's contract on PostgreSQL: one connection for the suite, every unit of a case committed, the
  * sessions `SharedAccountSessions` on that connection. */
final class PostgresProviderSignInSuite extends ProviderSignInContract(Repo.Prod) {
  protected def production: ModuleDef = new ModuleDef {
    make[PostgresImperativeConnection].fromResource(() => PostgresImperativeConnection.managed)
    make[ImperativeFixture].tagged(Repo.Prod).from[PostgresLibraryFixture]
  }
  override protected def config: TestConfig = {
    val base = super.config
    base.copy(memoizationRoots = base.memoizationRoots + DIKey[PostgresImperativeConnection])
  }
}
