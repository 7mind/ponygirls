package ponygirls.auth.http4s

import distage.{ModuleDef, Tag, TagKK}
import io.circe.Json
import izumi.functional.bio.{Applicative2, Error2, F}
import java.time.Duration
import ponygirls.auth.{AccountEvent, AccountFailure, AccountIssued, AccountJson, AccountRefusal, AccountRefused, AccountReply, AccountScopes,
  AccountSnapshot, AccountView, Captured, CookieEffect, ImperativeSettings, LoginAttempt, SignedIn}
import ponygirls.auth.boundary.{BoundaryRefused, OriginPolicy, Presented, Refusal}

/** A bounded HTTP request. Checking its envelope and consuming the stream are separate: login takes a window slot
  * between them. Credential selection also runs synchronously inside the account service's snapshot callback. */
private[http4s] trait PlaneRequest[F[+_, +_]] {
  def method: String
  def path: String
  def actors: Vector[String]
  def post: Boolean
  def hasEntity: Boolean
  def client: F[Nothing, String]
  def boundary(policy: => OriginPolicy, indexing: Boolean): F[TransportRefusal, Unit]
  def bodyHeaders: F[BoundaryRefused, Unit]
  def readBody: F[BoundaryRefused | AccountFailure, Json]
  def emptyGet: F[BoundaryRefused, Unit]
  def credential(policy: OriginPolicy): Presented
  def session(policy: OriginPolicy): (Boolean, Option[String])
}

/** The service owns the snapshot type and its transactions. Passing the snapshot back, rather than asking for the
  * current one implicitly, keeps the boundary and the dispatch on the same side of each wait. */
private[http4s] trait PlaneAccounts[F[+_, +_]] {
  type Snapshot <: AccountSnapshot[Snapshot]
  def current: F[AccessFailure, Snapshot]
  def origins(s: Snapshot): OriginPolicy
  def resolve(select: Snapshot => Presented): F[AccessFailure, Captured]
  def account(caller: Captured): F[AccessFailure, AccountView]
  def issue(caller: Captured, name: String, scopes: Vector[String], actors: Vector[String]): F[AccessFailure, AccountIssued]
  def revoke(caller: Captured, id: String, actors: Vector[String]): F[AccessFailure, Unit]
  def logout(caller: Captured, actors: Vector[String]): F[AccessFailure, Unit]
  def admitting[A](client: String)(attempt: LoginAttempt => F[AccessFailure, A])(established: A => Boolean): F[AccessFailure, Either[Duration, A]]
  def login(attempt: LoginAttempt, login: String, password: String, previous: Option[String]): F[AccessFailure, Option[SignedIn]]
  def imperativeLogin(attempt: LoginAttempt, s: Snapshot, active: ImperativeSettings, raw: Json, previous: Option[String], client: String): F[AccessFailure, AccountReply]
  def imperative(s: Snapshot, active: ImperativeSettings, method: String, path: String, body: Option[Json], actors: Vector[String],
    previous: Option[String], client: String): F[AccessFailure, AccountReply]
  def indexing(s: Snapshot, method: String, path: String, body: Option[Json], actors: Vector[String], previous: Option[String], client: String): F[AccessFailure, AccountReply]
}

/** A service's response representation, admission and post-commit callbacks. */
private[http4s] trait PlaneResponses[F[+_, +_], R] {
  def admitted(caller: Captured): F[AccessFailure, Unit]
  def delivered(response: R, current: Captured): R
  def audit(event: AccountEvent): F[Nothing, Unit]
  def endSession(secret: String): F[Nothing, Unit]
  def ok(body: Json): R
  def notFound: R
  def unavailable: R
  def limited(wait: Duration): R
  def render(reply: AccountReply): R
  def cookie(response: R, secret: Option[String], secure: Boolean): R
  def handled(dispatch: => F[AccessFailure, R]): F[Nothing, R]
}

/** The same post-commit order for the shared plane and for services with their own account boundary. */
private[http4s] object ReplyEffects {
  def write[F[+_, +_]: Applicative2, R](reply: AccountReply, response: R, audit: AccountEvent => F[Nothing, Unit], setCookie: String => R,
      replaced: => F[Nothing, Unit]): F[Nothing, R] = {
    val events = F.traverse_(reply.events)(audit)
    val delivery = reply.cookie match {
      case CookieEffect.Keep => F.pure(response)
      case CookieEffect.Set(secret) => replaced.as(setCookie(secret))
    }
    events *> delivery
  }
}

private[http4s] trait AccountFlow[F[+_, +_], R] {
  def login(r: PlaneRequest[F]): F[AccessFailure, R]
  def account(r: PlaneRequest[F]): F[AccessFailure, R]
  def issue(r: PlaneRequest[F]): F[AccessFailure, R]
  def revoke(r: PlaneRequest[F], id: String): F[AccessFailure, R]
  def logout(r: PlaneRequest[F]): F[AccessFailure, R]
  def indexing(r: PlaneRequest[F]): F[AccessFailure, R]
  def imperative(r: PlaneRequest[F]): F[AccessFailure, R]
  def unknown(r: PlaneRequest[F]): F[AccessFailure, R]
}
private[http4s] object AccountFlow {
  /** A sign-in's response, and whether it established a session. */
  private final case class SignInAnswer[R](response: R, established: Boolean)

  final class Impl[F[+_, +_]: Error2, R](accounts: PlaneAccounts[F], responses: PlaneResponses[F, R]) extends AccountFlow[F, R] {
    private val ok = Json.obj("ok" -> Json.True)
    private def decode[A](value: => A): F[TransportRefusal | AccountFailure, A] = F.fromEither {
      try Right(value) catch { case refused: (TransportRefusal | AccountFailure) => Left(refused) }
    }
    private def boundary(r: PlaneRequest[F]): F[AccessFailure, Unit] =
      accounts.current.flatMap(s => r.boundary(accounts.origins(s), indexing = false))
    private def accountBody(r: PlaneRequest[F]): F[AccessFailure, Json] = r.bodyHeaders *> r.readBody
    private def resolve(r: PlaneRequest[F]): F[AccessFailure, Captured] = accounts.resolve(s => r.credential(accounts.origins(s)))

    /** Initial auth admits bounded body work only. Dispatch must use the same still-current identity after that read. */
    private def revalidate(r: PlaneRequest[F], captured: Captured): F[AccessFailure, Captured] = resolve(r).flatMap { current =>
      if (CallerPolicy.sameCaller(current, captured)) F.pure(current)
      else F.fail(AccountRefused(AccountRefusal.AuthorityChanged))
    }
    private def authed(r: PlaneRequest[F], renew: Boolean)(use: Captured => F[AccessFailure, R]): F[AccessFailure, R] =
      boundary(r) *> resolve(r).flatMap { captured =>
        if (!captured.presented.cookie) F.fail(AccountRefused(AccountRefusal.BrowserSessionRequired))
        else responses.admitted(captured) *> use(captured).flatMap { response =>
          if (!renew) F.pure(response)
          else boundary(r) *> revalidate(r, captured).map(current => responses.cookie(responses.delivered(response, current),
            Some(current.presented.secret), current.presented.secureCookie))
        }
      }

    /** After a mutation body, check boundary and credential under one current snapshot. With the same credential the
      * mutation looks the session up itself in its transaction before any effect. A change requires the full check. */
    private def mutationBoundary(r: PlaneRequest[F], captured: Captured): F[AccessFailure, Unit] = for {
      s <- accounts.current
      _ <- r.boundary(accounts.origins(s), indexing = false)
      offered <- decode(r.credential(accounts.origins(s)))
      _ <- F.unless(CallerPolicy.sameCredential(offered, captured.presented))(revalidate(r, captured).void)
    } yield ()
    private def emptyBody(r: PlaneRequest[F], captured: Captured): F[AccessFailure, Unit] = accountBody(r).flatMap { raw =>
      if (!raw.asObject.exists(_.isEmpty)) F.fail(BoundaryRefused(Refusal.EmptyObjectRequired))
      else mutationBoundary(r, captured)
    }

    def account(r: PlaneRequest[F]): F[AccessFailure, R] = authed(r, renew = true) { caller =>
      accounts.account(caller).map(view => responses.ok(AccountJson.account(view.user, view.tokens, AccountScopes.Api)))
    }
    def issue(r: PlaneRequest[F]): F[AccessFailure, R] = authed(r, renew = true) { caller => for {
      raw <- accountBody(r)
      issue <- decode(AccountJson.decodeIssue(raw))
      _ <- mutationBoundary(r, caller)
      issued <- accounts.issue(caller, issue._1, issue._2, r.actors)
    } yield responses.ok(AccountJson.issued(issued)) }
    def revoke(r: PlaneRequest[F], id: String): F[AccessFailure, R] = authed(r, renew = true) { caller =>
      emptyBody(r, caller) *> accounts.revoke(caller, id, r.actors).as(responses.ok(ok))
    }
    def logout(r: PlaneRequest[F]): F[AccessFailure, R] = authed(r, renew = false) { caller =>
      emptyBody(r, caller) *> accounts.logout(caller, r.actors) *> responses.endSession(caller.presented.secret)
        .as(responses.cookie(responses.ok(ok), None, caller.presented.secureCookie))
    }

    private def replaced(previous: Option[String]): F[Nothing, Unit] = previous.fold(F.unit)(responses.endSession)
    private def reply(answer: AccountReply, secure: Boolean, previous: Option[String]): F[Nothing, R] = {
      val response = responses.render(answer)
      ReplyEffects.write[F, R](answer, response, responses.audit, secret => responses.cookie(response, Some(secret), secure), replaced(previous))
    }

    /** The configuration is taken again after the body: availability, cookie selection and dispatch never use a
      * snapshot older than the body. */
    private def dispatch(r: PlaneRequest[F]): F[AccessFailure, R] = for {
      value <- if (r.hasEntity) accountBody(r).map(Some(_)) else F.pure(None)
      _ <- boundary(r)
      s <- accounts.current
      response <- s.imperative match {
        case None => F.pure(responses.notFound)
        case Some(active) => for {
          session <- decode(r.session(accounts.origins(s)))
          client <- r.client
          answer <- accounts.imperative(s, active, r.method, r.path, value, r.actors, session._2, client)
          result <- reply(answer, session._1, session._2)
        } yield result
      }
    } yield response
    def imperative(r: PlaneRequest[F]): F[AccessFailure, R] = boundary(r) *> accounts.current.flatMap { s =>
      if (s.imperative.isEmpty) F.pure(responses.notFound) else responses.handled(dispatch(r))
    }
    def unknown(r: PlaneRequest[F]): F[AccessFailure, R] = boundary(r).map(_ => responses.notFound)
    def indexing(r: PlaneRequest[F]): F[AccessFailure, R] = for {
      initial <- accounts.current
      _ <- r.boundary(accounts.origins(initial), indexing = true)
      value <- if (r.post) accountBody(r).map(Some(_)) else r.emptyGet.as(None)
      s <- accounts.current
      _ <- r.boundary(accounts.origins(s), indexing = true)
      session <- decode(r.session(accounts.origins(s)))
      client <- r.client
      answer <- accounts.indexing(s, r.method, r.path, value, r.actors, session._2, client)
      response <- reply(answer, session._1, session._2)
    } yield response

    /** The window brackets the body, verification, session replacement and response. Only a completed response
      * establishing a session can return its slot. */
    def login(r: PlaneRequest[F]): F[AccessFailure, R] = for {
      _ <- boundary(r)
      _ <- r.bodyHeaders
      client <- r.client
      answer <- accounts.admitting(client)(signIn(r, client, _))(_.established)
    } yield answer.fold(responses.limited, _.response)
    private def signIn(r: PlaneRequest[F], client: String, attempt: LoginAttempt): F[AccessFailure, SignInAnswer[R]] = for {
      raw <- r.readBody
      s <- accounts.current
      result <- s.imperative match {
        case Some(active) => for {
          _ <- boundary(r)
          session <- decode(r.session(accounts.origins(s)))
          answer <- accounts.imperativeLogin(attempt, s, active, raw, session._2, client)
          response <- reply(answer, session._1, session._2)
        } yield SignInAnswer(response, answer.cookie match {
          case CookieEffect.Set(_) => true
          case CookieEffect.Keep => false
        })
        case None => for {
          login <- decode(AccountJson.decodeLogin(raw))
          _ <- boundary(r)
          now <- accounts.current
          session <- decode(r.session(accounts.origins(now)))
          signed <- accounts.login(attempt, login._1, login._2, session._2)
          response <- signed match {
            case None => F.pure(SignInAnswer(responses.unavailable, established = false))
            case Some(signed) => replaced(session._2).as(SignInAnswer(responses.cookie(
              responses.ok(Json.obj("user" -> AccountJson.user(signed.user))), Some(signed.session.secret), session._1), established = true))
          }
        } yield response
      }
    } yield result
  }

  def logic[F[+_, +_]: TagKK, R: Tag]: ModuleDef = new ModuleDef {
    make[AccountFlow[F, R]].from[Impl[F, R]]
  }
}
