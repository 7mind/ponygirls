package manure

import cats.effect.IO
import cats.syntax.all.*
import distage.{Id,ModuleDef,TagKK}
import ponygirls.auth.{AccountCredential,AccountEvent,AccountFailure,AccountIssued,AccountReply,AccountRequest,AccountSession,AccountToken,AccountUser,AttemptLimiter,CredentialGate,DeclarativeLogin,DeclaredDirectory,Derived,ImperativeAccountApi,ImperativeAccounts,ImperativeSettings,ImperativeTransactions,IndexingAccountTransactions,IndexingPolicy,IndexingPreferences,LoginAttempt,PasswordDerivations,PasswordHasher,SignInApi,SignedIn}
import ponygirls.auth.sso.{SignInAnswer,SignInReturn,SignInStart,SignInStarted}
import ponygirls.runtime.CheckedIO
import ponygirls.storage.StorageFailure

private[manure] final case class LoginWindow(perMinute: Int)

private[manure] object AccountModule extends ModuleDef:
  def logic[F[+_,+_]: TagKK]: ModuleDef = new ModuleDef {
    make[AccountService[F]].from[AccountServiceImpl[F]]
    make[AccountEndpoints[F]].from[AccountEndpointsImpl[F]]
  }
  include(logic[CheckedIO])
  make[AccountDirectory].using[Auth]
  make[AccountUnits[CheckedIO]].from[MetadataAccountUnits]
  make[CheckedIO[DomainError | AccountFailure,DeclaredDirectory]].from((auth: AccountDirectory) => AccountIO.snapshot(auth))
  // Declared sign-in is always PBKDF2, independently of the imperative core's hasher.
  make[PasswordDerivations].named("declared").from(() => new PasswordDerivations(PasswordHasher.Pbkdf2))
  make[DeclaredPasswords[CheckedIO]].from[DeclaredDerivations]
  make[PasswordDerivations].from((hasher: PasswordHasher) => new PasswordDerivations(hasher))
  make[java.time.Clock].from[AccountClock]
  make[AttemptLimiter].from((limit: LoginWindow,clock: java.time.Clock) => new AttemptLimiter(AttemptLimiter.Capacity,limit.perMinute,clock))
  include(ponygirls.auth.AccountModule.checkedCredentials)
  make[ImperativeAccountApi]
  // The dispatcher of provider sign-in, over the limits above, the clock above and the registry the graph is given.
  include(ponygirls.auth.AccountModule.signIn[CheckedIO])
  make[SignInApi]
  make[AccountEventLog]
  make[AccountDispatcher[CheckedIO]].from[SharedAccountDispatcher]
  make[Accounts]
  make[AccountPlane]

private final class AccountClock(clock: DomainClock) extends java.time.Clock:
  private val NanosPerSecond = 1e9
  def getZone: java.time.ZoneId = java.time.ZoneOffset.UTC
  override def withZone(zone: java.time.ZoneId): java.time.Clock = this
  def instant(): java.time.Instant =
    val now = clock.now
    val seconds = math.floor(now)
    java.time.Instant.ofEpochSecond(seconds.toLong,((now-seconds)*NanosPerSecond).toLong)

private object AccountIO:
  def snapshot(auth: AccountDirectory): CheckedIO[DomainError | AccountFailure,DeclaredDirectory] =
    IO.blocking(auth.declared).map[Either[DomainError | AccountFailure,DeclaredDirectory]](Right(_)).recover {
      case refused: DomainError => Left(refused)
      case refused: AccountFailure => Left(refused)
    }
  def checked[A](work: => IO[A]): CheckedIO[AccountProblem,A] =
    IO.defer(work).map[Either[AccountProblem,A]](Right(_)).recover {
      case refused: DomainError => Left(refused)
      case refused: AccountFailure => Left(refused)
      case failed: StorageFailure => Left(failed)
    }

/** The service's one writer of account events: a security event once the unit of work it is of has ended, as one
  * JSON line on the standard output, with the allowlisted fields only. It has two users: the adapter, for the events
  * of a reply ([[Http]]), and the dispatcher, for those of what a start reconciled, which no reply carries
  * ([[AccountDispatcher.reconcile]]). */
private[manure] final class AccountEventLog:
  def write(event: AccountEvent): IO[Unit] =
    IO.println("MANURE_ACCOUNT_EVENT " + io.circe.Json.fromFields(event.fields.map((k,v) => k -> io.circe.Json.fromString(v))).noSpaces)

/** Lift only after the unit has ended. In particular DerivationRequired must escape the callback, roll the unit
  * back and reach PasswordDerivations itself. */
private final class MetadataAccountUnits(metadata: Metadata,later: LaterParts) extends AccountUnits[CheckedIO]:
  def read[A](work: MetadataReads => A): CheckedIO[DirectoryChanged | AccountProblem,A] =
    AccountIO.checked(metadata.read(work)).recover { case changed: DirectoryChanged => Left(changed) }
  def transaction[A](work: MetadataTxn => A): CheckedIO[AccountProblem,A] = AccountIO.checked(metadata.transaction(work))
  def laterPart[A](work: MetadataTxn => A): CheckedIO[FailedGrantPart[CheckedIO],A] =
    IO.defer(metadata.transaction(work)).map[Either[FailedGrantPart[CheckedIO],A]](Right(_)).recover {
      case error if later.ofStore(error) => Left(new FailedGrantPart[CheckedIO](operation => later.failed(operation,error).as(Right(()))))
    }

private final class DeclaredDerivations(derivations: PasswordDerivations @Id("declared")) extends DeclaredPasswords[CheckedIO]:
  def consume(attempt: LoginAttempt): CheckedIO[Nothing,Unit] = IO(attempt.use()).as(Right(()))
  def deriving[A](unit: Derived => CheckedIO[AccountProblem,A]): CheckedIO[AccountProblem,A] =
    derivations.deriving(unit).recover { case refused: AccountFailure => Left(refused) }

/** Sealed because only the shared dispatcher's admission-consuming login may receive the declared fallback. */
private[manure] sealed trait AccountDispatcher[F[+_,+_]]:
  def handle(settings: Option[ImperativeSettings],declared: DeclaredDirectory,core: AccountCore,request: AccountRequest): F[AccountProblem,AccountReply]
  def handleIndexing(policy: IndexingPolicy,declared: DeclaredDirectory,core: IndexingCore,request: AccountRequest): F[AccountProblem,AccountReply]
  def login(attempt: LoginAttempt,settings: ImperativeSettings,declared: DeclaredDirectory,core: AccountCore,
    fallback: (String,String,Option[String]) => F[AccountProblem,(AccountUser,AccountSession)],request: AccountRequest): F[AccountProblem,AccountReply]
  def gated[A](work: F[AccountProblem,A]): F[AccountProblem,Option[A]]
  def signInStart(settings: Option[ImperativeSettings],request: SignInStart): F[AccountProblem,SignInStarted]
  /** Its unit of work is one of `core`'s. A refusal is never its answer: the answer is the outcome then. */
  def signInReturn(settings: Option[ImperativeSettings],core: AccountCore,request: SignInReturn): F[Nothing,SignInAnswer]
  def signInMethods(settings: Option[ImperativeSettings],core: AccountCore,request: AccountRequest): F[AccountProblem,AccountReply]
  /** The account library's reconciliation for a service that runs its own units of work, made once at a start
    * (`ImperativeAccountApi.reconcile`): units of work of `core` until one leaves no account that nobody can sign in
    * to under `settings`, and no unit while `settings` is empty. What a unit changed is written to the service's
    * log of account events ([[AccountEventLog]]) once the unit has ended and before the next begins: nothing else
    * records it, so no caller is left a way around that log. The failure of a unit ends the reconciliation, and so
    * does a failure to write. */
  def reconcile(settings: Option[ImperativeSettings],core: AccountCore): F[AccountProblem,Unit]

private final class SharedAccountDispatcher(metadata: Metadata,api: ImperativeAccountApi,signIn: SignInApi,gate: CredentialGate,
  events: AccountEventLog) extends AccountDispatcher[CheckedIO]:
  private def transactions(core: AccountCore): ImperativeTransactions = new ImperativeTransactions:
    def run[A](derived: Derived)(work: ImperativeAccounts => A): IO[A] = metadata.transaction(tx => work(core(tx,derived)))
  def handle(settings: Option[ImperativeSettings],declared: DeclaredDirectory,core: AccountCore,request: AccountRequest): CheckedIO[AccountProblem,AccountReply] =
    AccountIO.checked(api.handle(settings,declared,transactions(core),request))
  def handleIndexing(policy: IndexingPolicy,declared: DeclaredDirectory,core: IndexingCore,request: AccountRequest): CheckedIO[AccountProblem,AccountReply] =
    val indexing = new IndexingAccountTransactions:
      def run[A](derived: Derived)(work: (ImperativeAccounts,IndexingPreferences) => A): IO[A] =
        metadata.transaction(tx => work.tupled(core(tx,derived)))
    AccountIO.checked(api.handleIndexing(policy,declared,indexing,request))
  def login(attempt: LoginAttempt,settings: ImperativeSettings,declared: DeclaredDirectory,core: AccountCore,
    fallback: (String,String,Option[String]) => CheckedIO[AccountProblem,(AccountUser,AccountSession)],request: AccountRequest): CheckedIO[AccountProblem,AccountReply] =
    val login: DeclarativeLogin = (name,password,previous) => fallback(name,password,previous).rethrow.map((user,session) => SignedIn(user,session))
    AccountIO.checked(api.login(attempt,settings,declared,transactions(core),login,request))
  def gated[A](work: CheckedIO[AccountProblem,A]): CheckedIO[AccountProblem,Option[A]] = AccountIO.checked(gate.run(work.rethrow))
  def signInStart(settings: Option[ImperativeSettings],request: SignInStart): CheckedIO[AccountProblem,SignInStarted] =
    AccountIO.checked(signIn.start(settings,request))
  def signInReturn(settings: Option[ImperativeSettings],core: AccountCore,request: SignInReturn): CheckedIO[Nothing,SignInAnswer] =
    signIn.complete(settings,transactions(core),request).map(Right(_))
  def signInMethods(settings: Option[ImperativeSettings],core: AccountCore,request: AccountRequest): CheckedIO[AccountProblem,AccountReply] =
    AccountIO.checked(signIn.methods(settings,transactions(core),request))
  def reconcile(settings: Option[ImperativeSettings],core: AccountCore): CheckedIO[AccountProblem,Unit] =
    AccountIO.checked(api.reconcile(settings,transactions(core),events.write))

/** Cats-facing edges of startup and HTTP; restore the original failure objects on the caller's fiber. */
final class Accounts(private[manure] val service: AccountService[CheckedIO]):
  def initialize(): IO[Unit] = service.initialize().rethrow
  def bearer(secret: String): IO[Option[Identity]] = service.bearer(secret).rethrow
  def browser(secret: String): IO[Option[Identity]] = service.browser(secret).rethrow
  def session(secret: String): IO[Option[AccountCredential]] = service.session(secret).rethrow
  def login(attempt: LoginAttempt,login: String,password: String,previous: Option[String]): IO[(AccountUser,AccountSession)] =
    service.login(attempt,login,password,previous).rethrow
  def read(secret: String): IO[(AccountUser,Vector[AccountToken])] = service.read(secret).rethrow
  def issue(secret: String,name: String,actor: Vector[String]): IO[AccountIssued] = service.issue(secret,name,actor).rethrow
  def revoke(secret: String,id: String,actor: Vector[String]): IO[Unit] = service.revoke(secret,id,actor).rethrow
  def logout(secret: String): IO[Unit] = service.logout(secret).rethrow
  def logoutAccount(secret: String,actor: Vector[String]): IO[Unit] = service.logoutAccount(secret,actor).rethrow

final class AccountPlane(endpoints: AccountEndpoints[CheckedIO],limiter: AttemptLimiter):
  def handle(request: AccountRequest): IO[AccountReply] = endpoints.handle(request).rethrow
  def handleIndexing(policy: IndexingPolicy,request: AccountRequest): IO[AccountReply] = endpoints.handleIndexing(policy,request).rethrow
  /** One password sign-in attempt of `clientAddress` in its window (`AttemptLimiter.signIn`): `Left` is the wait of a full
    * window, and `attempt` does not run; the slot is given back when `attempt` completed and `established` holds. */
  def signIn[A](clientAddress: String)(attempt: LoginAttempt => IO[A])(established: A => Boolean): IO[Either[java.time.Duration,A]] =
    limiter.signIn(clientAddress)(attempt)(established)
  def login(attempt: LoginAttempt,settings: ImperativeSettings,request: AccountRequest): IO[AccountReply] =
    endpoints.login(attempt,settings,request).rethrow
  def declaredLogin(attempt: LoginAttempt,login: String,password: String,previous: Option[String]): IO[Option[(AccountUser,AccountSession)]] =
    endpoints.declaredLogin(attempt,login,password,previous).rethrow
