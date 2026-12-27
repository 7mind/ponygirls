package ponygirls.auth

import distage.ModuleDef
import distage.StandardAxis.Repo

/** The provider sign-in's contract over the in-memory rows ([[MemoryAccountRows]]). */
final class MemoryProviderSignInSuite extends ProviderSignInContract(Repo.Dummy) {
  protected def production: ModuleDef = new ModuleDef {}
}
