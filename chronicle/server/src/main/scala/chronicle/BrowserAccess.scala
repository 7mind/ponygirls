package chronicle

import chronicle.api.{LoginRequest,LoginResponse}
import io.circe.Json
import izumi.functional.bio.{Error2,F}
import java.time.Duration
import ponygirls.auth.{AccountCredential,AccountEvent,AccountEventKind,AccountFailure,AccountProblem,AccountReply,AccountRequest,AccountUser,CookieEffect,CredentialLimits,ImperativePolicy,LoginAttempt}

private[chronicle] type BrowserAccessFailure = ArchiveFailure | AccountProblem
private[chronicle] type LegacyLogin = LoginOutcome[(LoginResponse,String)]

/** Chronicle's credential units and the shared dispatcher's admission-consuming login. */
private[chronicle] trait BrowserCredentials[F[+_,+_]] {
  def session(secret: => String): F[BrowserAccessFailure,Option[AccountCredential]]
  def requireBrowser(secret: => String): F[ArchiveFailure,Unit]
  def dispatched(attempt: LoginAttempt,access: ImperativeAccess,request: AccountRequest): F[BrowserAccessFailure,AccountReply]
  def configured(attempt: LoginAttempt,login: String,password: String): F[BrowserAccessFailure,(AccountUser,String)]
  def legacy(attempt: LoginAttempt,request: LoginRequest,previous: => Option[String]): F[BrowserAccessFailure | Auth.DerivationsUsedUp,LegacyLogin]
}

private[chronicle] trait BrowserAccess[F[+_,+_]] {
  def operation[R](body: F[BrowserAccessFailure,Option[Json]],secret: => String)(
    dispatch: (Option[Json],Option[AccountCredential]) => F[BrowserAccessFailure,AccountReply],write: AccountReply => F[Nothing,R]): F[BrowserAccessFailure,R]
  def accountLogin[R](address: String,body: F[BrowserAccessFailure,Json])(
    request: Json => AccountRequest,decode: Json => F[AccountFailure,(String,String)])(
    write: AccountReply => F[Nothing,R],configured: Option[(AccountUser,String)] => R): F[BrowserAccessFailure,Either[Duration,R]]
  def legacyLogin[R](address: String,body: F[BrowserAccessFailure,LoginRequest],previous: => Option[String])(
    render: Option[LegacyLogin] => R,audit: AccountEvent => F[Nothing,Unit]): F[BrowserAccessFailure,Either[Duration,R]]
  def modelsAnswer[R](answer: F[ArchiveFailure,R],secret: => String): F[ArchiveFailure,R]
}

private[chronicle] object BrowserAccess {
  private final case class SignInAnswer[R](response: R,established: Boolean)

  final class Impl[F[+_,+_]: Error2](access: Option[ImperativeAccess],credentials: BrowserCredentials[F],limits: CredentialLimits[F]) extends BrowserAccess[F] {
    def operation[R](body: F[BrowserAccessFailure,Option[Json]],secret: => String)(
      dispatch: (Option[Json],Option[AccountCredential]) => F[BrowserAccessFailure,AccountReply],write: AccountReply => F[Nothing,R]): F[BrowserAccessFailure,R] = for {
      value <- body
      session <- credentials.session(secret)
      reply <- dispatch(value,session)
      response <- write(reply)
    } yield response

    /** The client's slot brackets body consumption, verification and delivery. A failed or cancelled delivery
      * keeps the slot even when the transaction already established the session. */
    private def signIn[R](address: String)(attempt: LoginAttempt => F[BrowserAccessFailure,SignInAnswer[R]]): F[BrowserAccessFailure,Either[Duration,R]] =
      limits.signIn(address)(attempt)(_.established).map(_.map(_.response))

    /** Only the configured path needs a gate here: the shared dispatcher takes its own place in the same gate.
      * Sign-in passes the presented secret, never a looked-up session. */
    def accountLogin[R](address: String,body: F[BrowserAccessFailure,Json])(
      request: Json => AccountRequest,decode: Json => F[AccountFailure,(String,String)])(
      write: AccountReply => F[Nothing,R],configured: Option[(AccountUser,String)] => R): F[BrowserAccessFailure,Either[Duration,R]] = signIn(address) { attempt =>
      body.flatMap { raw => access match {
        case Some(active) => credentials.dispatched(attempt,active,request(raw)).flatMap { reply =>
          write(reply).map(response => SignInAnswer(response,reply.cookie match {
            case CookieEffect.Set(_) => true
            case CookieEffect.Keep => false
          }))
        }
        case None => decode(raw).flatMap { (login,password) =>
          limits.run(credentials.configured(attempt,login,password)).map(result => SignInAnswer(configured(result),result.isDefined))
        }
      }}
    }

    /** A legacy attempt cannot supply a TOTP code. Exhausting its derivations left nothing written and is
      * answered as a full gate. Only a committed rejection can carry a lock to audit. */
    def legacyLogin[R](address: String,body: F[BrowserAccessFailure,LoginRequest],previous: => Option[String])(
      render: Option[LegacyLogin] => R,audit: AccountEvent => F[Nothing,Unit]): F[BrowserAccessFailure,Either[Duration,R]] = signIn(address) { attempt =>
      body.flatMap { request =>
        limits.run(credentials.legacy(attempt,request,previous)).catchAll {
          case _: Auth.DerivationsUsedUp => F.pure(None)
          case failed: BrowserAccessFailure => F.fail(failed)
        }.flatMap { result =>
          val response=render(result)
          result match {
            case Some(LoginOutcome.Established(_)) => F.pure(SignInAnswer(response,true))
            case Some(LoginOutcome.Rejected(_,Some(path))) =>
              audit(AccountEvent(AccountEventKind.Locked,None,Some(ImperativePolicy.fold(request.login)),Some(path.text),address)).as(SignInAnswer(response,false))
            case _ => F.pure(SignInAnswer(response,false))
          }
        }
      }
    }

    def modelsAnswer[R](answer: F[ArchiveFailure,R],secret: => String): F[ArchiveFailure,R] =
      answer.flatMap(response => credentials.requireBrowser(secret).as(response))
  }
}
