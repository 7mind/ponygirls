package ponygirls.auth

import cats.effect.IO
import izumi.functional.bio.Error2
import izumi.functional.bio.impl.BioEither
import ponygirls.runtime.{CheckedIO, CheckedIOError}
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
  * they are inside the unit, and no result is ever used as the answer for material other than its own: where a yes or
  * no decides, a result made against another hash is not found. Every decision other than the derivation's yes or no
  * is taken by the unit itself.
  *
  * '''A sign-in costs one derivation, whatever starts or ends between its units.''' A sign-in is two units of work
  * with its derivation between them, and its rules choose the material from what the first unit finds: the account's
  * hash, or the dummy hash where the attempt is refused whatever the password (a name without an account that stands,
  * an account in its lock), and the password itself, or a random secret in its place where the service refuses it as a
  * credential. If every change between the two units asked for a derivation of its own, the attempt's cost would tell
  * what its reply hides: that the password was right, that the name has an account, that a lock holds. So a sign-in
  * asks with [[discarded]] and [[attempted]] (the declared one with [[signInDiscarded]] and [[signInAttempted]]), by
  * three rules, the same for the service's hasher and for the declared rule:
  *
  *  - '''Rule 1.''' Where the rules discard the result (the attempt is refused whatever the password), any check of
  *    this password that the operation already made stands for it, whatever hash it was made against and whatever the
  *    refusal: its result is not read. Only an operation that made no check of the password is asked for one, against
  *    the dummy hash.
  *  - '''Rule 2.''' Where the rules need the result against the hash `encoded`, a check made against exactly that hash
  *    under exactly the refusal the unit finds answers. An operation that holds none, and holds a check of the
  *    password against the dummy hash, or against `encoded` under the other refusal (the password ceased or came to
  *    be one the service refuses as a credential after the check), is answered `None`: the attempt is refused as it
  *    was verified, as one to be refused (against the dummy hash; as a refused password, a random secret checked in
  *    its place), or as the refused password it has become. The caller refuses it as it refuses an unknown name,
  *    judges no factor, counts nothing, spends no step, and no second derivation is made.
  *  - '''Rule 3.''' An operation that holds checks of the password against other hashes only (the hash was replaced)
  *    is asked for the derivation against `encoded`: [[DerivationRequired]]. A replaced hash is the one change that
  *    costs a sign-in a second derivation: no lock is such a change, and no change of the refusal.
  *
  * A proof of the current password by a caller who is signed in ([[verified]]) and a new password's hash ([[hashed]])
  * ask no dummy and stand for nothing: they are answered for exactly their material, or raise [[DerivationRequired]].
  *
  * A question that is answered is answered from memory; one that is not ends the unit. Nothing here blocks, reads the
  * store or computes a hash. */
final class Derived private (checks: Map[Derivation, Boolean], hashes: Map[String, String], refused: String => Boolean, offered: () => Unit) {
  private def check(derivation: Derivation): Boolean = checks.getOrElse(derivation, throw new DerivationRequired(derivation))
  /** The hashes this operation checked the password of `asked` against by the rule of `asked` (the service's hasher or
    * the declared rule), whatever the refusal each was made under. */
  private def against(asked: Derivation): Iterator[String] = asked match {
    case Derivation.Check(password, _, _) => checks.keysIterator.collect { case Derivation.Check(`password`, encoded, _) => encoded }
    case Derivation.SignIn(password, _, _) => checks.keysIterator.collect { case Derivation.SignIn(`password`, encoded, _) => encoded }
    case Derivation.Hash(_) => Iterator.empty
  }
  /** Rule 1. `asked` is the check against the dummy hash, which an operation without any check of the password needs. */
  private def discard(asked: Derivation): Unit = if (against(asked).isEmpty) throw new DerivationRequired(asked)
  /** Rules 2 and 3. `encoded` is the hash of `asked`: a check of the password against it that is not the one asked
    * was made under the other refusal. */
  private def attempt(asked: Derivation, encoded: String): Option[Boolean] = checks.get(asked) match {
    case None if against(asked).exists(made => made == Password.dummyHash || made == encoded) => None
    case None => throw new DerivationRequired(asked)
    case found => found
  }
  /** Whether the declared sign-in's derivation found `password` to be the password of `encoded` ([[Derivation.SignIn]]),
    * for exactly this material; otherwise [[DerivationRequired]]. The declared sign-in itself asks [[signInDiscarded]]
    * and [[signInAttempted]]. */
  def signIn(password: String, encoded: String): Boolean = check(Derivation.SignIn(password, encoded, refused(password)))
  /** Whether the service's hasher found `password` to be the password of `encoded` ([[Derivation.Check]]): the proof of
    * a caller who is signed in. Answered for exactly this material, or [[DerivationRequired]]. */
  def verified(password: String, encoded: String): Boolean = check(Derivation.Check(password, encoded, refused(password)))
  /** A sign-in that is refused whatever `password` is (rule 1 of the class): it returns when the operation made a check
    * of `password` by the service's hasher, against any hash, and raises [[DerivationRequired]] for the check against
    * the dummy hash when it made none. It answers nothing: the result is not read. */
  def discarded(password: String): Unit = discard(Derivation.Check(password, Password.dummyHash, refused(password)))
  /** A sign-in that is judged against `encoded` (rules 2 and 3 of the class). `Some(result)`: the service's hasher
    * found, for exactly `encoded` and this refusal, whether `password` is its password. `None`: the operation holds no
    * such check and holds one of `password` against the dummy hash, or against `encoded` under the other refusal; the
    * attempt is refused as it was verified, nothing of it judged or counted. Otherwise (it holds checks of `password`
    * against other hashes only, or none) [[DerivationRequired]] for the check against `encoded`. */
  def attempted(password: String, encoded: String): Option[Boolean] = attempt(Derivation.Check(password, encoded, refused(password)), encoded)
  /** [[discarded]] by the declared sign-in's rule ([[Derivation.SignIn]]): a login that selects nobody. */
  def signInDiscarded(password: String): Unit = discard(Derivation.SignIn(password, Password.dummyHash, refused(password)))
  /** [[attempted]] by the declared sign-in's rule ([[Derivation.SignIn]]): a login that selects the user whose hash is
    * `encoded`. */
  def signInAttempted(password: String, encoded: String): Option[Boolean] = attempt(Derivation.SignIn(password, encoded, refused(password)), encoded)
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
  /** Whether no derivation was made: what the first unit of an operation is given. A sign-in that holds none decides
    * nothing and writes nothing: once its form is admitted it names its material from the directory it is given and
    * ends [[DerivationRequired]]. So a service whose units bring the store up to date before they judge (a
    * reconciliation of the declared directory) may leave that to the units that hold a derivation, and give the one
    * that holds none what names the material and nothing else (owner decision Q304). */
  def isEmpty: Boolean = made == 0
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
  * A caller that bounds its operations as wholes (the credential gate's `run`, for callers without a session) brackets
  * the call: the units of the operation and its derivations are then inside the bracket together. A caller that
  * bounds the derivations alone (the gate's `signedIn`, for callers with a session) passes the bound to
  * `derivingWithin`: each derivation is then made inside it, and no unit of work is. */
final class PasswordDerivations private[auth] (hasher: PasswordHasher, declared: PasswordHasher) extends PasswordWork[CheckedIO] {
  def this(hasher: PasswordHasher) = this(hasher, PasswordHasher.Pbkdf2)

  private def chars[A](text: String)(use: Array[Char] => A): A = {
    val array = text.toCharArray
    try use(array) finally java.util.Arrays.fill(array, '\u0000')
  }
  /** What is checked in the place of a refused password: a fresh random secret. */
  private def presented(password: String, refused: Boolean): String = if (refused) Secrets.generate() else password
  /** `derived` with the derivation `required` names, made now, on the calling thread. */
  private def next(derived: Derived, required: DerivationRequired): Derived =
    required.derivation match {
      case asked @ Derivation.SignIn(password, encoded, refused) => derived.checked(asked, chars(presented(password, refused))(declared.verify(_, encoded)))
      case asked @ Derivation.Check(password, encoded, refused) => derived.checked(asked, chars(presented(password, refused))(hasher.verify(_, encoded)))
      case Derivation.Hash(password) => derived.hashedAs(password, chars(password)(hasher.hash))
    }

  protected def make(derived: Derived, required: DerivationRequired): CheckedIO[AccountFailure, Derived] =
    IO.blocking(next(derived, required)).map[Either[AccountFailure, Derived]](Right(_)).recover { case refused: AccountFailure => Left(refused) }

  /** The Cats entrypoints for services that run units of their own use the same bounded BIO loop. */
  def deriving[A](unit: Derived => IO[A]): IO[A] = derivingWithin(_.map(Some(_)))(unit)
  /** [[deriving]] with each derivation made inside `bound`, which brackets that derivation and nothing else: the unit
    * that asked for it has ended, and the next begins when `bound` has returned. A derivation that `bound` turns away
    * (`None`) was not made, and the operation fails `AccountFailure("unavailable")`, as one that would need more than
    * [[PasswordDerivations.Maximum]] does: nothing of it was written, and the caller may send it again. An operation
    * that used up its derivations asks `bound` for no place. */
  def derivingWithin[A](bound: IO[Derived] => IO[Option[Derived]])(unit: Derived => IO[A]): IO[A] = {
    given Error2[CheckedIO] = new CheckedIOError
    runWithin(work => bound(work.rethrow).map(Right(_)))(derived => AccountIO.password(unit(derived))).rethrow
  }
  private val synchronous = new PasswordWork[Either] {
    protected def make(derived: Derived, required: DerivationRequired): Either[AccountFailure, Derived] =
      try Right(next(derived, required)) catch { case refused: AccountFailure => Left(refused) }
  }

  /** Use the same bounded program inside a single blocking region. The caller must see a unit's original failure. */
  def blocking[A](unit: Derived => A): A = synchronous.run { derived =>
    try Right(unit(derived)) catch { case abort: AccountAbort => Left(abort) }
  }(using BioEither).fold(throw _, identity)
}
object PasswordDerivations {
  /** The derivations one operation is given at most. A password change needs two (the proof of the current password,
    * the hash of the new one); every other operation one; each change of the material under an operation one more (for
    * a sign-in: each replacement of the hash it is judged against; no lock that starts or ends, and no change of
    * whether the service refuses its password). */
  val Maximum = 4
  private[auth] val Unavailable = "unavailable"
}
