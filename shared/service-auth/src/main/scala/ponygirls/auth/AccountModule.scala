package ponygirls.auth

import cats.effect.IO
import cats.syntax.all.*
import distage.{ModuleDef, Tag, TagKK}
import java.time.{Clock, Duration}
import java.util.concurrent.atomic.AtomicReference
import ponygirls.auth.sso.{SignInDispatch, SignInDispatcher}
import ponygirls.runtime.{CheckedIO, CheckedModule}

/** A service supplies its already selected AccountStorage (including any service-owned effects and retained
  * identities) and owns the gate and clock. A declared service reuses the very same credential program that its
  * imperative API exposes; neither a request nor a reload builds a graph. */
object AccountModule {
  def credentials[F[+_, +_]: TagKK]: ModuleDef = new ModuleDef {
    make[ImperativeDispatch[F]].from[ImperativeDispatcher[F]]
    make[CredentialProgram[F]]
  }
  /** The dispatcher of provider sign-in, a module of its own: a graph that includes it holds `CredentialLimits[F]`,
    * `SignInProviders[F]` and `java.time.Clock`. The graphs of `credentials` need nothing of it. */
  def signIn[F[+_, +_]: TagKK]: ModuleDef = new ModuleDef {
    make[SignInDispatch[F]].from[SignInDispatcher[F]]
  }
  def policy[F[+_, +_]: TagKK, S <: AccountSnapshot[S]: Tag]: ModuleDef = new ModuleDef {
    make[AccountPolicy[F, S]].from[DeclarativeAccountPolicy[F, S]]
  }
  def checkedCredentials: ModuleDef = new ModuleDef {
    include(credentials[CheckedIO])
    make[CredentialLimits[CheckedIO]].from[CredentialBrackets]
    make[PasswordWork[CheckedIO]].from((derivations: PasswordDerivations) => derivations)
  }
  def checkedPolicy[S <: AccountSnapshot[S]: Tag]: ModuleDef = new ModuleDef {
    include(policy[CheckedIO, S])
    make[AccountWork[CheckedIO]].from[StorageUnits]
    make[AccountDirectory[CheckedIO, S]].from[PublishedDirectory[S]]
    make[Option[AccountObserver[CheckedIO]]].from(AccountIO.observer)
  }

  private[auth] def dispatch(limiter: AttemptLimiter, gate: CredentialGate, derivations: PasswordDerivations): CredentialProgram[CheckedIO] =
    CheckedModule.wire[CredentialProgram[CheckedIO]](checkedCredentials ++ new ModuleDef {
      make[AttemptLimiter].fromValue(limiter)
      make[CredentialGate].fromValue(gate)
      make[PasswordDerivations].fromValue(derivations)
    })

  private[auth] def declared[S <: AccountSnapshot[S]: Tag](storage: AccountStorage, current: () => S, runtime: ImperativeRuntime,
      indexing: IndexingService, indexingPolicy: IndexingPolicy, passwords: BearerSecretPasswords, installation: DeclaredInstallation[S],
      lifecycle: AccountLifecycle, events: Option[AccountEvent => IO[Unit]]): AccountPolicy[CheckedIO, S] =
    CheckedModule.wire[AccountPolicy[CheckedIO, S]](checkedPolicy[S] ++ new ModuleDef {
      make[AccountStorage].fromValue(storage)
      make[() => S].fromValue(current)
      make[CredentialProgram[CheckedIO]].fromValue(runtime.api.program)
      make[Option[SignInDispatch[CheckedIO]]].fromValue(runtime.signIn)
      make[Clock].fromValue(runtime.clock)
      make[IndexingService].fromValue(indexing)
      make[IndexingPolicy].fromValue(indexingPolicy)
      make[BearerSecretPasswords].fromValue(passwords)
      make[DeclaredInstallation[S]].fromValue(installation)
      make[AccountLifecycle].fromValue(lifecycle)
      make[Option[AccountEventSink[CheckedIO]]].fromValue(events.map(write => AccountEventSink[CheckedIO](event => AccountIO.sink(write)(event).map(Right(_)))))
    })
}

/** Convert at the Cats boundary only. The original throwable, including any suppressed rollback/close failure,
  * crosses back intact. Unclassified failures stay failed IOs and cancellation is never caught. */
private[auth] object AccountIO {
  def checked[A](work: IO[A]): CheckedIO[AccountProblem, A] =
    work.map[Either[AccountProblem, A]](Right(_)).recover { case problem: AccountProblem => Left(problem) }
  def password[A](work: => IO[A]): CheckedIO[AccountAbort, A] =
    checked(IO.defer(work)).recover[Either[AccountAbort, A]] { case required: DerivationRequired => Left(required) }

  def imperative(transactions: ImperativeTransactions): ImperativeUnit[CheckedIO] = new ImperativeUnit[CheckedIO] {
    def run[A](derived: Derived)(work: ImperativeAccounts => A): CheckedIO[AccountAbort, A] = password(transactions.run(derived)(work))
  }
  def indexing(transactions: IndexingAccountTransactions): IndexingUnit[CheckedIO] = new IndexingUnit[CheckedIO] {
    def run[A](derived: Derived)(work: ((ImperativeAccounts, IndexingPreferences)) => A): CheckedIO[AccountAbort, A] =
      password(transactions.run(derived)((core, preferences) => work((core, preferences))))
  }

  /** The service's sink of account events, for the events of a unit of work that committed. A failure of the sink is
    * the sink's and never the unit's: one that is a refusal the account ports declare (a store's
    * `conflict-with-writer` is one, and a reconciliation answers that by running the unit again) is raised as the
    * cause of a failure that is none. */
  def sink(write: AccountEvent => IO[Unit]): AccountEvent => IO[Unit] = event => IO.defer(write(event)).adaptError {
    case refusal: AccountAbort => new IllegalStateException("the sink of account events refused an event", refusal)
  }

  // Lifecycle delivery is explicitly advisory. Even a synchronous failure to build a callback must not prevent
  // another callback or fail a completed operation. Only the class is passed to the diagnostic formatter.
  def advisory[A](work: IO[A]): CheckedIO[NotificationFailure, A] =
    work.attempt.map(_.left.map(failure => NotificationFailure(failure.getClass.getName)))
  def observer(lifecycle: AccountLifecycle): Option[AccountObserver[CheckedIO]] = lifecycle match {
    case AccountLifecycle.Unobserved => None
    case AccountLifecycle.Observed(ended, changed, log) =>
      def callback(f: String => IO[Unit])(id: String): CheckedIO[NotificationFailure, Unit] = advisory(IO.defer(f(id)))
      Some(AccountObserver[CheckedIO](callback(ended), callback(changed), callback(log)))
  }

  // A reload must publish *every* load or installation failure, including failures specific to a service's own
  // installation. Unlike a notification, publishing itself is mandatory; its failure propagates normally.
  def reload[S](next: IO[S], send: Either[Throwable, S] => IO[Unit]): AccountReload[CheckedIO, S] = new AccountReload[CheckedIO, S] {
    private def result[A](work: IO[A]): CheckedIO[ReloadFailure, A] = work.attempt.map(_.left.map(new ReloadFailure(_)))
    def load: CheckedIO[ReloadFailure, S] = result(next)
    def installing(work: => CheckedIO[AccountProblem, Unit]): CheckedIO[ReloadFailure, Unit] = result(IO.defer(work).rethrow)
    def publish(value: Either[ReloadFailure, S]): CheckedIO[Nothing, Unit] = send(value.left.map(_.cause)).map(Right(_))
    def uncancelable[A](work: => CheckedIO[ReloadFailure, A]): CheckedIO[ReloadFailure, A] = IO.uncancelable(_ => work)
  }
}

private final class PublishedDirectory[S](published: () => S, installation: DeclaredInstallation[S]) extends AccountDirectory[CheckedIO, S] {
  private val last = new AtomicReference[Option[S]](None)
  private val lastCompleted = new AtomicReference[Option[S]](None)
  private val lastReconciled = new AtomicReference[Option[S]](None)
  def current(): S = published()
  def inspect[A](view: S => A): CheckedIO[AccountProblem, A] = AccountIO.checked(IO(view(current())))
  val ownInstallation: Option[S => CheckedIO[AccountProblem, Unit]] = installation match {
    case DeclaredInstallation.Reconciled => None
    case DeclaredInstallation.Own(own) => Some(s => AccountIO.checked(own(s)))
  }
  def lastInstalled(): Option[S] = last.get
  def remember(s: S): CheckedIO[Nothing, Unit] = IO(Right(last.set(Some(s))))
  def completed: CheckedIO[Nothing, Option[S]] = IO(Right(lastCompleted.get))
  def complete(s: S): CheckedIO[Nothing, Unit] = IO(Right(lastCompleted.set(Some(s))))
  def reconciled: CheckedIO[Nothing, Option[S]] = IO(Right(lastReconciled.get))
  def reconciledUnder(s: Option[S]): CheckedIO[Nothing, Unit] = IO(Right(lastReconciled.set(s)))
}

private final class StorageUnits(storage: AccountStorage) extends AccountWork[CheckedIO] {
  def read[A](work: AccountReads => A): CheckedIO[AccountProblem, A] = AccountIO.checked(storage.read(work))
  def advisoryRead[A](work: AccountReads => A): CheckedIO[NotificationFailure, A] = AccountIO.advisory(storage.read(work))
  def write[A](work: (AccountStore, LifecycleRecord) => A, notify: Option[LifecycleRecord => CheckedIO[Nothing, Unit]]): CheckedIO[AccountProblem, A] =
    AccountIO.checked(transaction(work, notify))
  def password[A](work: (AccountStore, LifecycleRecord) => A, notify: Option[LifecycleRecord => CheckedIO[Nothing, Unit]]): CheckedIO[AccountAbort, A] =
    AccountIO.password(transaction(work, notify))

  private def transaction[A](work: (AccountStore, LifecycleRecord) => A, notify: Option[LifecycleRecord => CheckedIO[Nothing, Unit]]): IO[A] = notify match {
    case None => storage.transaction(store => work(store, new LifecycleRecord))
    case Some(tell) => IO.uncancelable { _ =>
      val record = new LifecycleRecord
      storage.transaction(store => work(store, record)).attempt.flatMap {
        case Right(result) => tell(record).as(result)
        case Left(failure) if storage.afterCommit(failure) => tell(record) *> IO.raiseError(failure)
        case Left(failure) => IO.raiseError(failure)
      }
    }
  }
}

private final class CredentialBrackets(limiter: AttemptLimiter, gate: CredentialGate) extends CredentialLimits[CheckedIO] {
  def use(attempt: LoginAttempt): CheckedIO[Nothing, Unit] = IO(Right(attempt.use()))
  def signIn[E, A](address: String)(attempt: LoginAttempt => CheckedIO[E, A])(established: A => Boolean): CheckedIO[E, Either[Duration, A]] =
    limiter.signIn(address)(attempt)(_.exists(established)).map(_.sequence)
  def run[E, A](work: CheckedIO[E, A]): CheckedIO[E, Option[A]] = gate.run(work).map(_.sequence)
  def signedIn[E, A](owner: String)(work: CheckedIO[E, A]): CheckedIO[E, Option[A]] = gate.signedIn(owner)(work).map(_.sequence)
  def provider[E, A](work: CheckedIO[E, A]): CheckedIO[E, Option[A]] = gate.provider(work).map(_.sequence)
  def request(address: String, endpoint: CredentialEndpoint): CheckedIO[Nothing, Option[Duration]] = IO(Right(limiter.request(address, endpoint)))
  def signup[E, A](address: String)(work: AttemptHold => CheckedIO[E, A]): CheckedIO[E, Either[Duration, A]] = holding(limiter.reserveSignup(address))(work)
  def proof[E, A](actor: String)(work: AttemptHold => CheckedIO[E, A]): CheckedIO[E, Either[Duration, A]] = holding(limiter.reserveProof(actor))(work)

  private def holding[E, A](reserve: => Either[Duration, AttemptReservation])(work: AttemptHold => CheckedIO[E, A]): CheckedIO[E, Either[Duration, A]] =
    IO.uncancelable { poll =>
      IO(reserve).flatMap {
        case Left(wait) => IO.pure(Right(Left(wait)))
        case Right(reservation) =>
          val hold = new AttemptHold(() => limiter.refund(reservation))
          poll(work(hold)).guarantee(IO(hold.settle())).map(_.map(Right(_)))
      }
    }
}
