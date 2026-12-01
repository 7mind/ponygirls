package ponygirls.auth

import cats.effect.IO
import scala.util.control.NoStackTrace

/** One password derivation that an account operation needs: what is derived, and from what. A verification names the
  * exact stored material it is made against (the encoded hash, salt and rounds included, or the dummy hash of an account
  * that does not exist), so that its result is the result for that material and for no other. Never printed: it holds a
  * password. */
sealed trait Derivation {
  override def toString: String = "Derivation(<redacted>)"
}
object Derivation {
  /** The declared sign-in's check of `password` against `encoded`: the hash of the declared user the login selects, or
    * the dummy hash when it selects none. Always PBKDF2 (`Password.verify`), whatever hasher the service passes.
    * `refused`: the service refuses the password as a credential (`BearerSecretPasswords.Refused`); a fresh 256-bit
    * random secret is then derived in its place, at the cost of a check, and no stored hash verifies it (except with
    * probability 2^-256). */
  final case class SignIn(password: String, encoded: String, refused: Boolean) extends Derivation
  /** A check of `password` against `encoded` by the service's hasher: every verification of the imperative core (a
    * sign-in, the dummy hash of an unknown account, a proof of the current password). `refused` as for [[SignIn]]. */
  final case class Check(password: String, encoded: String, refused: Boolean) extends Derivation
  /** The hash of a new password by the service's hasher. It depends on no stored material. */
  final case class Hash(password: String) extends Derivation
}

/** Raised inside a unit of work that needs a password derivation it was not given. It is raised through the unit's
  * work, so the unit ends without writing anything, as a unit ends whose work threw; [[PasswordDerivations]] then makes
  * the derivation, with no unit open, and runs the operation's unit again. No account refusal and no failure of the
  * store: a caller that sees it ran a unit outside [[PasswordDerivations]]. */
final class DerivationRequired private[auth] (private[auth] val derivation: Derivation)
  extends RuntimeException("a password derivation is required before this unit of work") with NoStackTrace

/** What a unit of work of the account storage knows of password derivations: the results of those made before the unit
  * began, each bound to what it was computed from. It derives nothing and holds no hasher: code inside a unit of work
  * has only this to ask.
  *
  * '''Compare-and-set.''' A result answers only the question it was computed for: the same password against the same
  * encoded hash, by the same rule, with the same refusal. The unit asks with the material its rules name on the rows as
  * they are inside the unit; a result made against other material (the hash changed, the account appeared or
  * disappeared, a lock started so that the rules now name the dummy hash, the password became or ceased to be a refused
  * bearer secret) is not found, and the question raises [[DerivationRequired]]. So no result is ever used against
  * material other than its own, and every decision other than the derivation's yes or no is taken by the unit itself.
  *
  * A question that is answered is answered from memory; one that is not ends the unit. Nothing here blocks, reads the
  * store or computes a hash. */
final class Derived private (checks: Map[Derivation, Boolean], hashes: Map[String, String], refused: String => Boolean, offered: () => Unit) {
  private def check(derivation: Derivation): Boolean = checks.getOrElse(derivation, throw new DerivationRequired(derivation))
  /** Whether the declared sign-in's derivation found `password` to be the password of `encoded` ([[Derivation.SignIn]]). */
  def signIn(password: String, encoded: String): Boolean = check(Derivation.SignIn(password, encoded, refused(password)))
  /** Whether the service's hasher found `password` to be the password of `encoded` ([[Derivation.Check]]). */
  def verified(password: String, encoded: String): Boolean = check(Derivation.Check(password, encoded, refused(password)))
  /** The hash of the new password `password` ([[Derivation.Hash]]). A password the service refuses is reported to the
    * service first (`refusing`), and hashed like any other. */
  def hashed(password: String): String = {
    if (refused(password)) offered()
    hashes.getOrElse(password, throw new DerivationRequired(Derivation.Hash(password)))
  }
  /** These results under a service's rule for passwords it refuses as credentials. `refused` is asked inside the unit,
    * for each question, so it may read the unit's rows: a refused password is checked as [[Derivation.SignIn]] and
    * [[Derivation.Check]] say, and `offered` runs when one is offered as a new password. */
  def refusing(refused: String => Boolean, offered: () => Unit): Derived = new Derived(checks, hashes, refused, offered)
  def refusing(refused: String => Boolean): Derived = refusing(refused, () => ())
  private[auth] def checked(derivation: Derivation, result: Boolean): Derived = new Derived(checks.updated(derivation, result), hashes, refused, offered)
  private[auth] def hashedAs(password: String, encoded: String): Derived = new Derived(checks, hashes.updated(password, encoded), refused, offered)
  /** The derivations made so far. */
  private[auth] def made: Int = checks.size + hashes.size
  override def toString: String = s"Derived($made)"
}
object Derived {
  /** No derivation was made: a unit that needs one ends [[DerivationRequired]]. */
  val none: Derived = new Derived(Map.empty, Map.empty, _ => false, () => ())
}

/** The password derivations of the account operations (owner decision Q266): made here, while no unit of work of the
  * account storage is open, and handed to the units as values ([[Derived]]). `hasher` is the service's (the imperative
  * core's checks and hashes); a declared sign-in is always checked by PBKDF2.
  *
  * `deriving(unit)` runs one operation. `unit(derived)` is one unit of work of the storage that is given the
  * derivations made so far, none at first. When it ends [[DerivationRequired]] it wrote nothing; the derivation it
  * named is made here, outside it, and `unit` runs again, as a new unit of work, with that result added. The unit that
  * needs nothing more is the one that decides and writes: on the rows as they are then, under the store's exclusion.
  * So `unit` must be repeatable up to its writes: what it does outside the store before the last derivation it asks
  * for happens once for each run.
  *
  * '''Bound.''' One operation is given at most [[PasswordDerivations.Maximum]] derivations, so it runs at most one unit
  * more than that. An operation that would need another (the material changed under it each time) fails
  * `AccountFailure("unavailable")`: nothing of it was written, and the caller may send it again.
  *
  * A caller that bounds concurrent derivations (the credential gate) brackets the call: the units of the operation and
  * its derivations are then inside the bracket together. */
final class PasswordDerivations private[auth] (hasher: PasswordHasher, declared: PasswordHasher) {
  def this(hasher: PasswordHasher) = this(hasher, PasswordHasher.Pbkdf2)
  import PasswordDerivations.{Maximum, Unavailable}

  private def chars[A](text: String)(use: Array[Char] => A): A = {
    val array = text.toCharArray
    try use(array) finally java.util.Arrays.fill(array, '\u0000')
  }
  /** What is checked in the place of a refused password: a fresh random secret. */
  private def presented(password: String, refused: Boolean): String = if (refused) Secrets.generate() else password
  /** `derived` with the derivation `required` names, made now, on the calling thread. */
  private def next(derived: Derived, required: DerivationRequired): Derived =
    if (derived.made >= Maximum) throw AccountFailure(Unavailable)
    else required.derivation match {
      case asked @ Derivation.SignIn(password, encoded, refused) => derived.checked(asked, chars(presented(password, refused))(declared.verify(_, encoded)))
      case asked @ Derivation.Check(password, encoded, refused) => derived.checked(asked, chars(presented(password, refused))(hasher.verify(_, encoded)))
      case Derivation.Hash(password) => derived.hashedAs(password, chars(password)(hasher.hash))
    }

  /** One operation whose units of work are effects: see the class. The derivations run on the blocking pool. */
  def deriving[A](unit: Derived => IO[A]): IO[A] = {
    def attempt(derived: Derived): IO[A] = IO.defer(unit(derived)).recoverWith {
      case required: DerivationRequired => IO.blocking(next(derived, required)).flatMap(attempt)
    }
    attempt(Derived.none)
  }
  /** One operation whose units of work block the calling thread, on which the derivations are then made too. */
  def blocking[A](unit: Derived => A): A = {
    @annotation.tailrec def attempt(derived: Derived): A = (try Right(unit(derived)) catch { case required: DerivationRequired => Left(required) }) match {
      case Right(result) => result
      case Left(required) => attempt(next(derived, required))
    }
    attempt(Derived.none)
  }
}
object PasswordDerivations {
  /** The derivations one operation is given at most. A password change needs two (the proof of the current password,
    * the hash of the new one); every other operation one; each change of the material under an operation one more. */
  val Maximum = 4
  private val Unavailable = "unavailable"
}
