package ponygirls.auth.boundary

import ponygirls.auth.AccountSnapshot

/** A service reload takes every credential from its selected source, without changing the prior snapshot. */
abstract class CredentialSnapshotContract extends CredentialInputSpec {
  protected def load(admin: DeclaredUserConfig, keyFile: String, reader: DigestReader): AccountSnapshot[?]
  protected def refusePassword(reload: => AccountSnapshot[?]): Unit
  protected def refuseKey(reload: => AccountSnapshot[?]): Unit

  check("password and vault rotation apply on reload; missing password takes precedence over missing key") { (reader, inputs) =>
    def reload = load(inputs.admin, inputs.key.path, reader)
    val before = reload
    val rotated = passwordHash()
    inputs.password.put(rotated)
    inputs.key.put(token(5))
    val after = reload
    assertEquals(after.configured.authenticate(original).map(_.userId), Some(inputs.admin.id))
    assertEquals(before.users.map(_.passwordHash.contains(initialPassword)), Vector(true))
    assertEquals(after.users.map(_.passwordHash.contains(rotated)), Vector(true))
    assertEquals(before.imperative.map(a => after.imperative.exists(_.vault.keyId != a.vault.keyId)), Some(true))
    inputs.key.remove()
    refuseKey(reload)
    inputs.password.remove()
    refusePassword(reload)
  }
}
