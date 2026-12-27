package manure

import io.circe.Json
import izumi.functional.bio.{Error2,F}
import java.time.Duration
import ponygirls.auth.{AccountFailure,AccountIssued,AccountJson,AccountReply,AccountRequest,AccountScopes,AccountView,CookieEffect,CredentialLimits,LoginAttempt,SignedIn}
import ponygirls.auth.boundary.PresentedCallback
import ponygirls.auth.sso.{SignInAnswer,SignInDispatch,SignInReturn,SignInStart,SignInStarted}

private[manure] trait AccountInput[F[+_,+_]] extends RequestHead[F]:
  def method: String
  def path: String
  def actors: Vector[String]
  def cookieOnly: F[DomainError,Option[String]]
  def body: F[DomainError | AccountFailure,Json]
  def optionalBody: F[DomainError | AccountFailure,Option[Json]]
  def tokenId: F[DomainError,String]
  /** `configured`, an origin of the configuration, as the listener serves it: [[origin]] is of that form. */
  def served(configured: ApiOrigin): ApiOrigin
  /** What a callback of provider sign-in presents, for a request that passed the first part of that boundary: the
    * rest of the boundary refuses here. */
  def callback: F[DomainError | AccountFailure,PresentedCallback]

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
  /** `POST /sso/{provider}/start`, for a request that passed the boundary of an account `POST`. */
  def signInStart(r: AccountInput[F],provider: String): F[AccountProblem,SignInStarted]
  /** `GET /sso/{provider}/callback`, for a request that passed the first part of the callback's boundary. */
  def signInReturn(r: AccountInput[F],provider: String): F[AccountProblem,SignInAnswer]
  /** `GET /admin/sign-in`. */
  def signInMethods(r: AccountInput[F]): F[AccountProblem,AccountReply]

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

    /** The sign-in origin as the listener serves it; none while provider sign-in is off. It is the origin of the
      * configuration that the loaded settings name, and the loader takes no other. */
    private def signInOrigin(r: AccountInput[F]): Option[ApiOrigin] = for
      signIn <- directory.imperative.flatMap(_.sso)
      configured <- config.origins.find(_.value == signIn.origin.toString)
    yield r.served(configured)
    /** No session is needed and none is read. In this order: no bearer credential; `not-found` unless the provider
      * is configured and switched on, before the body is read; the body; then the request's `Origin` is the sign-in
      * origin, or the start is `forbidden` before the dispatcher is asked, which does not see the origin and counts
      * the start in the client's window: the flow cookie is set for the host at which the callback is accepted, and a
      * start from another of the service's origins would leave it where the callback never arrives. */
    def signInStart(r: AccountInput[F],provider: String): F[AccountProblem,SignInStarted] = for
      _ <- r.cookieOnly
      origin <- F.fromOption(DomainError("not-found"))(signInOrigin(r).filter(_ => SignInDispatch.served(directory.imperative,provider).nonEmpty))
      body <- r.body
      _ <- r.checkOrigin(origin.value,optional = false)
      started <- endpoints.signInStart(Some(origin),SignInStart(provider,Some(body),r.client))
    yield started
    /** The callback is a navigation that another site started: it brings no `Origin`, no proof of the same origin
      * and no session, and none is asked for. What stands in their place is the `state` of the query, which must be
      * the one sealed in the flow cookie that only a browser that made `start` at this origin holds; the dispatcher
      * judges it. Here: `not-found` unless the provider is configured and switched on and the request arrived at
      * the sign-in origin; then the rest of the boundary ([[AccountInput.callback]]). */
    def signInReturn(r: AccountInput[F],provider: String): F[AccountProblem,SignInAnswer] = for
      origin <- F.fromOption(DomainError("not-found"))(signInOrigin(r).filter(at => at == r.origin && SignInDispatch.served(directory.imperative,provider).nonEmpty))
      presented <- r.callback
      query = presented.query
      answer <- endpoints.signInReturn(Some(origin),SignInReturn(provider,query.code,query.state,query.error,query.issuer,presented.flow,presented.session,r.client))
    yield answer
    /** As every dispatched request of the plane: with the master switch off there is no such path. */
    def signInMethods(r: AccountInput[F]): F[AccountProblem,AccountReply] =
      if directory.imperative.nonEmpty then operation(r).flatMap(endpoints.signInMethods(signInOrigin(r),_))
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
