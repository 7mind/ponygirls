package chronicle

import cats.effect.IO
import chronicle.api.LoginRequest
import distage.{Lifecycle,ModuleDef,TagKK}
import java.time.Clock
import ponygirls.auth.{AccountCredential,AccountModule,AccountProblem,AccountReply,AccountRequest,AccountUser,AttemptLimiter,CredentialGate,ImperativeAccountApi,LoginAttempt,PasswordDerivations,SignInApi}
import ponygirls.auth.sso.SignInProviders
import ponygirls.runtime.CheckedIO

private[chronicle] object BrowserAccessModule extends ModuleDef {
  def logic[F[+_,+_]: TagKK]: ModuleDef = new ModuleDef {
    make[BrowserAccess[F]].from[BrowserAccess.Impl[F]]
  }
  include(logic[CheckedIO])
  include(AccountModule.checkedCredentials)
  make[Option[ImperativeAccess]].from((auth: Auth) => auth.accounts)
  make[Clock].from((auth: Auth) => auth.clock)
  make[AttemptLimiter].from((clock: Clock) => new AttemptLimiter(AttemptLimiter.Capacity,AttemptLimiter.RequestsPerAddress,clock))
  make[CredentialGate].fromResource(Lifecycle.makePair(CredentialGate.resource.allocated))
  make[PasswordDerivations].fromValue(Auth.derivations)
  make[ImperativeAccountApi]
  // Provider sign-in: the shared dispatcher over the registry in which `Auth` built the configured providers.
  include(AccountModule.signIn[CheckedIO])
  make[SignInProviders[CheckedIO]].from((auth: Auth) => auth.providers)
  make[SignInApi]
  make[BrowserCredentials[CheckedIO]].from[ChronicleBrowserCredentials]

  /** A transaction has already committed or rolled back before a refusal crosses this boundary. */
  def checked[A](work: => IO[A]): CheckedIO[BrowserAccessFailure,A] =
    ArchiveIO.checked(IO.defer(work)).recover[Either[BrowserAccessFailure,A]] { case failure: AccountProblem => Left(failure) }
}

private final class ChronicleBrowserCredentials(auth: Auth,api: ImperativeAccountApi) extends BrowserCredentials[CheckedIO] {
  import BrowserAccessModule.checked

  def session(secret: => String): CheckedIO[BrowserAccessFailure,Option[AccountCredential]] = checked(IO.blocking(auth.accountSession(secret)))
  def requireBrowser(secret: => String): CheckedIO[ArchiveFailure,Unit] = ArchiveIO.blocking { auth.browser(secret); () }
  def dispatched(attempt: LoginAttempt,access: ImperativeAccess,request: AccountRequest): CheckedIO[BrowserAccessFailure,AccountReply] =
    checked(auth.dispatchedLogin(api,attempt,access,request))
  def configured(attempt: LoginAttempt,login: String,password: String): CheckedIO[BrowserAccessFailure,(AccountUser,String)] =
    checked(IO.blocking(auth.accountLogin(attempt,login,password)))
  def legacy(attempt: LoginAttempt,request: LoginRequest,previous: => Option[String]): CheckedIO[BrowserAccessFailure | Auth.DerivationsUsedUp,LegacyLogin] =
    checked(IO.blocking(auth.legacyLogin(attempt,request,previous))).recover { case exhausted: Auth.DerivationsUsedUp => Left(exhausted) }
}
