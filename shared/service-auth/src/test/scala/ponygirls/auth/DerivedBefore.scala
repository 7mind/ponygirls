package ponygirls.auth

/** Password derivations for a suite that calls the account logic inside a unit of work it holds open itself (the
  * row-level contracts, the suites that hold a connection or a unit of an engine): made here, by the module's
  * `PasswordDerivations`, before that unit begins (owner decision Q266: nothing is derived while a unit is open). The
  * logic finds a result by its material, or ends `DerivationRequired`. At most `PasswordDerivations.Maximum` of them. */
object DerivedBefore {
  /** The declared sign-in's checks (PBKDF2) of `password` against each of `hashes`. */
  def signIn(password: String, hashes: String*): Derived = new PasswordDerivations(PasswordHasher.Pbkdf2).blocking { derived =>
    hashes.foreach(derived.signIn(password, _))
    derived
  }
  /** By `hasher`, as the imperative core asks: the hash of each of `fresh`, and the checks of the pairs of a password
    * and an encoded hash in `checks`. */
  def imperative(hasher: PasswordHasher, fresh: Vector[String], checks: Vector[(String, String)]): Derived = new PasswordDerivations(hasher).blocking { derived =>
    fresh.foreach(derived.hashed)
    checks.foreach(derived.verified(_, _))
    derived
  }
}
