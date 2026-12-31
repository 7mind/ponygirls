package ponygirls.auth

import io.circe.Json
import izumi.functional.bio.{Error2, F}
import java.time.Duration
import java.util.concurrent.atomic.AtomicBoolean
import ponygirls.auth.boundary.{BoundaryRefused, ConfigRefused, Presented}
import ponygirls.auth.sso.{SignInAnswer, SignInReturn, SignInStart, SignInStarted}
import ponygirls.storage.StorageFailure

/** Only refusals declared by the account, selection and storage ports. In particular a failed connection, a
  * service's own exception or an invariant violation is not an account-protocol reply. A missing derivation can
  * escape a single rolled-back unit, never the operation that runs it. */
type AccountProblem = AccountFailure | AccountRefused | BoundaryRefused | ConfigRefused | StorageFailure
type AccountAbort = AccountProblem | DerivationRequired

trait AccountPolicy[F[+_, +_], S <: AccountSnapshot[S]] {
  def install(s: S): F[AccountProblem, Unit]
  def reloaded(reload: AccountReload[F, S]): F[ReloadFailure, S]
  def suspended(s: S): F[AccountProblem, Int]
  def resolve(select: S => Presented): F[AccountProblem, Captured]
  def live(captured: Captured): F[AccountProblem, Boolean]
  def identify(select: S => Presented): F[AccountProblem, Identified]
  def standing(captured: Captured): F[AccountProblem, Option[Identified]]
  def admitting[E, A](clientAddress: String)(attempt: LoginAttempt => F[E, A])(established: A => Boolean): F[E, Either[Duration, A]]
  def login(attempt: LoginAttempt, login: String, password: String, previous: Option[String]): F[AccountProblem, Option[SignedIn]]
  def imperativeLogin(attempt: LoginAttempt, s: S, settings: ImperativeSettings, body: Json, presented: Option[String], clientAddress: String): F[AccountProblem, AccountReply]
  def imperativeRequest(s: S, settings: ImperativeSettings, method: String, path: String, body: Option[Json], actor: Vector[String],
    presented: Option[String], clientAddress: String): F[AccountProblem, AccountReply]
  def indexingRequest(s: S, method: String, path: String, body: Option[Json], actor: Vector[String], presented: Option[String],
    clientAddress: String): F[AccountProblem, AccountReply]
  /** `POST /sso/{provider}/start` under the snapshot `s`; `404 not-found` in a service without the sign-in dispatcher. */
  def signInStart(s: S, request: SignInStart): F[AccountProblem, SignInStarted]
  /** `GET /sso/{provider}/callback` under the snapshot `s`; `AccountFailure("not-found")` in a service without the
    * sign-in dispatcher, and no other refusal. */
  def signInReturn(s: S, request: SignInReturn): F[AccountProblem, SignInAnswer]
  /** `GET /admin/sign-in`; `404 not-found` in a service without the sign-in dispatcher. */
  def signInMethods(s: S, method: String, path: String, body: Option[Json], actor: Vector[String], presented: Option[String],
    clientAddress: String): F[AccountProblem, AccountReply]
  def logout(captured: Captured, actor: Option[Vector[String]]): F[AccountProblem, Unit]
  def account(captured: Captured): F[AccountProblem, AccountView]
  def issue(captured: Captured, name: String, requested: Vector[String], actor: Vector[String]): F[AccountProblem, AccountIssued]
  def revoke(captured: Captured, id: String, actor: Vector[String]): F[AccountProblem, Unit]
}

/** A service publishes a reload failure unchanged, even if it is specific to its own configuration or installation.
  * The policy can only publish it, never inspect, log or translate the underlying exception. */
final class ReloadFailure private[auth] (private[auth] val cause: Throwable)
trait AccountReload[F[+_, +_], S] {
  def load: F[ReloadFailure, S]
  def installing(work: => F[AccountProblem, Unit]): F[ReloadFailure, Unit]
  def publish(result: Either[ReloadFailure, S]): F[Nothing, Unit]
  def uncancelable[A](work: => F[ReloadFailure, A]): F[ReloadFailure, A]
}

/** `current` is synchronous for use in a store callback. Outside a unit `inspect` reads it at execution time.
  * Neither of the three below is necessarily what the service is publishing.
  * `lastInstalled` is the configuration whose installation of the declared directory last committed (`remember`),
  * whether or not what follows that installation has ended: synchronous as `current` is, for a unit of work that
  * compares what it read with it. `completed` is the configuration of the last installation that ended without a
  * failure, the reconciliation of its imperative accounts included (`complete`): what a reload tells its changes
  * against. `reconciled` is the configuration under which a whole reconciliation of the imperative accounts last
  * committed in this process: none when the process starts, and none again from the moment a reconciliation begins
  * until its last unit has committed (`reconciledUnder`), so that one that failed leaves none. */
trait AccountDirectory[F[+_, +_], S] {
  def current(): S
  def inspect[A](view: S => A): F[AccountProblem, A]
  def ownInstallation: Option[S => F[AccountProblem, Unit]]
  def lastInstalled(): Option[S]
  def remember(s: S): F[Nothing, Unit]
  def completed: F[Nothing, Option[S]]
  def complete(s: S): F[Nothing, Unit]
  def reconciled: F[Nothing, Option[S]]
  def reconciledUnder(s: Option[S]): F[Nothing, Unit]
}

/** Where a service's account events go that no reply carries: those of the units of work of an installation, at a
  * start and at a reload. It is the sink the service gives its account plane for the events of a reply. */
final case class AccountEventSink[F[+_, +_]](write: AccountEvent => F[Nothing, Unit])

/** Advisory operations alone report a class name rather than the cause (which may contain secrets). */
final case class NotificationFailure(kind: String)
final case class AccountObserver[F[+_, +_]](
  credentialEnded: String => F[NotificationFailure, Unit], accountChanged: String => F[NotificationFailure, Unit],
  log: String => F[NotificationFailure, Unit])

/** Each callback runs synchronously inside one storage unit. The storage owner has already rolled it back before
  * an abort reaches the error channel. When requested the owner masks cancellation through the commit and the
  * notification, also when the connection failed to close after commit. */
trait AccountWork[F[+_, +_]] {
  def read[A](work: AccountReads => A): F[AccountProblem, A]
  def advisoryRead[A](work: AccountReads => A): F[NotificationFailure, A]
  def write[A](work: (AccountStore, LifecycleRecord) => A, notify: Option[LifecycleRecord => F[Nothing, Unit]]): F[AccountProblem, A]
  def password[A](work: (AccountStore, LifecycleRecord) => A, notify: Option[LifecycleRecord => F[Nothing, Unit]]): F[AccountAbort, A]
}

/** The same units for the shared service and for services with their own transaction owner. */
trait PasswordUnit[F[+_, +_], C] {
  def run[A](derived: Derived)(work: C => A): F[AccountAbort, A]
}
type ImperativeUnit[F[+_, +_]] = PasswordUnit[F, ImperativeAccounts]
type IndexingUnit[F[+_, +_]] = PasswordUnit[F, (ImperativeAccounts, IndexingPreferences)]
type DeclaredSignIn[F[+_, +_]] = (String, String, Option[String]) => F[AccountProblem, SignedIn]

trait ImperativeDispatch[F[+_, +_]] {
  def handle(settings: Option[ImperativeSettings], declared: DeclaredDirectory, transactions: ImperativeUnit[F], request: AccountRequest): F[AccountProblem, AccountReply]
  def handleIndexing(policy: IndexingPolicy, declared: DeclaredDirectory, transactions: IndexingUnit[F], request: AccountRequest): F[AccountProblem, AccountReply]
  def login(attempt: LoginAttempt, settings: ImperativeSettings, declared: DeclaredDirectory, transactions: ImperativeUnit[F],
    declarative: DeclaredSignIn[F], request: AccountRequest): F[AccountProblem, AccountReply]
  def admitLogin(clientAddress: String)(signIn: LoginAttempt => F[AccountProblem, AccountReply]): F[AccountProblem, AccountReply]
  /** The whole reconciliation of the accounts that nobody can sign in to, at an installation: units of `transactions`
    * until one leaves nothing to change. Whoever gives the units hands over the events of what each changed. */
  def reconcile(settings: Option[ImperativeSettings], transactions: ImperativeUnit[F]): F[AccountProblem, Unit]
}

/** A reservation is decided inside the transaction, before the reply can be cancelled, and refunded at most once. */
final class AttemptHold private[auth] (refund: () => Unit) {
  private val decided = new AtomicBoolean(false)
  def keepWhen[A](outcome: AccountOutcome[A])(counts: AccountOutcome[A] => Boolean): AccountOutcome[A] = {
    if (counts(outcome)) decided.set(true)
    outcome
  }
  private[auth] def settle(): Unit = if (decided.compareAndSet(false, true)) refund()
}

/** The credential runtime's cancellation-safe brackets. A denied place is a normal result, distinct from a
  * failure of the work. Neither a failure nor a cancellation counts as an established session. */
trait CredentialLimits[F[+_, +_]] {
  def use(attempt: LoginAttempt): F[Nothing, Unit]
  def signIn[E, A](address: String)(attempt: LoginAttempt => F[E, A])(established: A => Boolean): F[E, Either[Duration, A]]
  def request(address: String, endpoint: CredentialEndpoint): F[Nothing, Option[Duration]]
  def signup[E, A](address: String)(work: AttemptHold => F[E, A]): F[E, Either[Duration, A]]
  def proof[E, A](actor: String)(work: AttemptHold => F[E, A]): F[E, Either[Duration, A]]
  def run[E, A](work: F[E, A]): F[E, Option[A]]
  def signedIn[E, A](owner: String)(work: F[E, A]): F[E, Option[A]]
  /** One operation of provider sign-in that asks a provider, in the bound of such operations: none when the bound
    * refused it, and when its deadline ended it. */
  def provider[E, A](work: F[E, A]): F[E, Option[A]]
}

/** The only integration step here is making one derivation on the blocking pool. A unit that needs another
  * derivation has already rolled back; the next unit starts only after the bound has released its place. */
trait PasswordWork[F[+_, +_]] {
  protected def make(derived: Derived, required: DerivationRequired): F[AccountFailure, Derived]

  final def run[A](unit: Derived => F[AccountAbort, A])(using Error2[F]): F[AccountProblem, A] =
    runWithin(_.map(Some(_)))(unit)

  final def runWithin[A](bound: F[AccountFailure, Derived] => F[AccountFailure, Option[Derived]])(
      unit: Derived => F[AccountAbort, A])(using Error2[F]): F[AccountProblem, A] = {
    def unavailable = AccountFailure(PasswordDerivations.Unavailable)
    def attempt(derived: Derived): F[AccountProblem, A] = unit(derived).catchAll {
      case required: DerivationRequired =>
        if (derived.made >= PasswordDerivations.Maximum) F.fail(unavailable)
        else bound(make(derived, required)).fromOption(unavailable).flatMap(attempt)
      case failure: AccountProblem => F.fail(failure)
    }
    attempt(Derived.none)
  }
}

/** Long-lived and shared by both modes of one service, including when a reload switches modes. */
final case class CredentialProgram[F[+_, +_]](api: ImperativeDispatch[F], limits: CredentialLimits[F], derivations: PasswordWork[F])
