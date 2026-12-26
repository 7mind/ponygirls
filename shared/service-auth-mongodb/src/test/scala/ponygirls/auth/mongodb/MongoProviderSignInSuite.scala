package ponygirls.auth.mongodb

import distage.ModuleDef
import distage.StandardAxis.Repo
import ponygirls.auth.{ImperativeFixture, ProviderSignInContract}

/** The provider sign-in's contract on MongoDB: every unit of a case one unit of work of the store, the sessions the
  * library's own over the unit's rows ([[MongoAccounts.writing]]). */
final class MongoProviderSignInSuite extends ProviderSignInContract(Repo.Prod) {
  protected def production: ModuleDef = new ModuleDef {
    make[ImperativeFixture].tagged(Repo.Prod).from[MongoLibraryFixture]
  }
}
