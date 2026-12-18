package manure

import io.circe.Json
import izumi.functional.bio.{Error2,F}
import java.time.Duration
import ponygirls.auth.{AccountFailure,AccountIssued,AccountJson,AccountReply,AccountRequest,AccountScopes,AccountView,CookieEffect,CredentialLimits,LoginAttempt,SignedIn}

private[manure] trait AccountInput[F[+_,+_]] extends RequestHead[F]:
  def method: String
  def path: String
  def actors: Vector[String]
  def cookieOnly: F[DomainError,Option[String]]
  def body: F[DomainError | AccountFailure,Json]
  def optionalBody: F[DomainError | AccountFailure,Option[Json]]
  def tokenId: F[DomainError,String]

private[manure] enum SignInResult:
  case Dispatched(reply: AccountReply)
  case Declared(signed: SignedIn)
  case Busy
  def established: Boolean = this match
    case Dispatched(reply) => reply.cookie match
      case CookieEffect.Set(_) => true
      case CookieEffect.Keep => false
    case Declared(_) => true
    case Busy => false

private[manure] trait AccountRequests[F[+_,+_]]:
  def login[A](r: AccountInput[F])(write: SignInResult => F[Nothing,A]): F[AccountProblem,Either[Duration,A]]
  def indexing(r: AccountInput[F]): F[AccountProblem,AccountReply]
  def other(r: AccountInput[F]): F[AccountProblem,AccountReply]
  def read(r: AccountInput[F]): F[AccountProblem,(AccountView,RequestSecret)]
  def logout(r: AccountInput[F]): F[AccountProblem,Unit]
  def issue(r: AccountInput[F]): F[AccountProblem,(AccountIssued,RequestSecret)]
  def revoke(r: AccountInput[F]): F[AccountProblem,RequestSecret]

private[manure] object AccountRequests:
  final class Impl[F[+_,+_]: Error2](access: RequestAccess[F],accounts: AccountService[F],endpoints: AccountEndpoints[F],
    directory: AccountDirectory,limits: CredentialLimits[F],config: Config) extends AccountRequests[F]:
    private def decode[A](work: => A): F[AccountFailure,A] = F.fromEither {
      try Right(work) catch case refused: AccountFailure => Left(refused)
    }

    /** The window precedes the body, the database and any derivation. Only a completed response that established
      * a session returns its slot. In particular neither an audit failure nor cancellation can refund it. */
    def login[A](r: AccountInput[F])(write: SignInResult => F[Nothing,A]): F[AccountProblem,Either[Duration,A]] =
      r.cookieOnly.flatMap { previous =>
        limits.signIn[AccountProblem,(A,Boolean)](r.client) { attempt => for
          body <- r.body
          result <- signIn(r,attempt,previous,body)
          response <- write(result)
        yield (response,result.established) }(_._2).map(_.map(_._1))
      }
    private def signIn(r: AccountInput[F],attempt: LoginAttempt,previous: Option[String],body: Json): F[AccountProblem,SignInResult] =
      directory.imperative match
        case Some(settings) =>
          val request = AccountRequest(r.method,r.path,Some(body),r.actors,None,previous,r.client)
          endpoints.login(attempt,settings,request).map(SignInResult.Dispatched.apply)
        case None => decode(AccountJson.decodeLogin(body)).flatMap { (login,password) =>
          endpoints.declaredLogin(attempt,login,password,previous).map {
            case Some((user,session)) => SignInResult.Declared(SignedIn(user,session))
            case None => SignInResult.Busy
          }
        }

    /** The independent indexing routes and the imperative routes share the same cookie-only boundary. */
    private def operation(r: AccountInput[F]): F[AccountProblem,AccountRequest] = for
      secret <- r.cookieOnly
      body <- r.optionalBody
      session <- secret.fold(F.pure(None))(accounts.session)
    yield AccountRequest(r.method,r.path,body,r.actors,session,secret,r.client)
    def indexing(r: AccountInput[F]): F[AccountProblem,AccountReply] =
      operation(r).flatMap(endpoints.handleIndexing(config.indexingPolicy,_))
    def other(r: AccountInput[F]): F[AccountProblem,AccountReply] =
      if directory.imperative.nonEmpty then operation(r).flatMap(endpoints.handle)
      else access.browser(r) *> F.fail(DomainError("not-found"))

    /** The read authenticates the cookie in its own transaction. A bearer is looked up and then refused. */
    def read(r: AccountInput[F]): F[AccountProblem,(AccountView,RequestSecret)] = r.credential.flatMap {
      case Some(secret) if secret.cookie => accounts.read(secret.value).map((user,tokens) => (AccountView(user,tokens),secret))
      case _ => access.browser(r) *> F.fail(DomainError("unauthorized"))
    }
    /** Resolve the cookie before reading the body to charge the user's window. The account unit checks it again
      * together with the actor before any mutation. */
    private def editing(r: AccountInput[F]): F[AccountProblem,RequestSecret] =
      access.browser(r).flatMap(c => access.mutation(r,c).as(c.secret))
    private def empty(r: AccountInput[F]): F[AccountProblem,Unit] =
      r.body.flatMap(value => F.unless(value.asObject.exists(_.isEmpty))(F.fail(DomainError("bad-envelope"))))
    def logout(r: AccountInput[F]): F[AccountProblem,Unit] = for
      session <- editing(r)
      _ <- empty(r)
      _ <- accounts.logoutAccount(session.value,r.actors)
    yield ()
    def issue(r: AccountInput[F]): F[AccountProblem,(AccountIssued,RequestSecret)] = for
      session <- editing(r)
      body <- r.body
      issue <- decode(AccountJson.decodeIssue(body))
      _ <- F.unless(issue._2 == AccountScopes.Api)(F.fail(DomainError("forbidden")))
      issued <- accounts.issue(session.value,issue._1,r.actors)
    yield (issued,session)
    def revoke(r: AccountInput[F]): F[AccountProblem,RequestSecret] = for
      session <- editing(r)
      _ <- empty(r)
      id <- r.tokenId
      _ <- accounts.revoke(session.value,id,r.actors)
    yield session
