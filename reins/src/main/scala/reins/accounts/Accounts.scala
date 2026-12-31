package reins.accounts

import cats.effect.{IO, Resource}
import io.circe.Json
import java.nio.file.Path
import java.sql.Connection
import java.time.Clock
import java.util.concurrent.atomic.AtomicReference
import org.http4s.{Header, Method, Request, Response, Status}
import org.http4s.dsl.io.{->, /, Root}
import org.typelevel.ci.CIString
import ponygirls.auth.{AccountEvent, AccountEventKind, AccountFailure, AccountJson, AccountLifecycle, AccountOrigin, AccountReads, AccountRefusal, AccountRefused,
  AccountSql, AccountStorage, AccountStore, BearerSecretPasswords, CallerReads, CallerRefusal, CallerRefused, Captured, ClientAddress, ConnectionTransactions,
  DeclarativeAccountService, DeclaredInstallation, IdentityHistory, ImperativeAccountSql, ImperativeRuntime, IndexingAccountEndpoint, IndexingPolicy,
  IndexingService, MemoryAccountStorage, PasswordHasher, SharedAccountStorage}
import ponygirls.auth.boundary.{BoundaryRefused, CookieValue, CredentialAccept, Refusal, SecureAttribute, SessionCookie, SessionCookies}
import ponygirls.auth.http4s.{AccountPlane, AccountPlaneSettings, ActorRule, CallerRoute, RequestAmbiguity, RouteCredential, ServiceCallerSettings, ServiceCallers}
import ponygirls.auth.sso.{IdentityProviders, SignInProviders}
import ponygirls.runtime.{CheckedIO, JdbcConfig, JdbcDatabase, JdbcLimits, JdbcPoolSizing}
import scala.concurrent.duration.*
import scala.util.Using

trait Accounts {
  def account(request: Request[IO]): IO[Response[IO]]
  def authorize(request: Request[IO], use: Use): IO[Either[Status, Access]]
  def origin: String
}

enum Use { case Browser, Bridge, Network }

/** A public actor binding and a fresh check of the captured credential, not a cached grant. */
final case class Access(actor: String, current: IO[Boolean])

object Accounts {
  // The registry of a production command has no `dummy` kind, in either mode.
  def memory(config: AccountsConfig, audit: String => IO[Unit]): Resource[IO, Accounts] =
    IdentityProviders.resource.flatMap(memory(config, audit, _))
  def postgres(config: AccountsConfig, audit: String => IO[Unit]): Resource[IO, Accounts] =
    IdentityProviders.resource.flatMap(postgres(config, audit, _))

  /** `providers`: the provider kinds a block of provider sign-in may name. */
  def memory(config: AccountsConfig, audit: String => IO[Unit], providers: SignInProviders[CheckedIO]): Resource[IO, Accounts] =
    Resource.eval(IO(new MemoryRows)).flatMap(memory(config, audit, providers, _))

  /** On `rows`, which outlive the service: a start on what an earlier one left. */
  private[accounts] def memory(config: AccountsConfig, audit: String => IO[Unit], providers: SignInProviders[CheckedIO],
      rows: MemoryRows): Resource[IO, Accounts] = for {
    snapshot <- Resource.eval(Snapshot.memory(config, providers))
    adapter <- open(snapshot, rows.storage(snapshot), Clock.systemUTC(), audit, providers)
  } yield adapter

  /** The identities Reins retains beside the library's own: the id of every account that is not an application.
    * Reins keeps resources by the owner it derives from an account's id, the tailnet node first, and no row says
    * whether an account has one. So no account is ever deleted, by a reconciliation or by an administrator, whether
    * or not anybody signed in to it: one that nobody can sign in to any more is disabled and keeps its row, and its
    * id is never given to another account. An applicant has no session and can hold no resource: an application is
    * deleted, and its id is not retained. */
  private def retaining(connection: Connection, fingerprints: IdentityHistory): IdentityHistory = id =>
    fingerprints.retained(id) || Using.resource(connection.prepareStatement(
      "SELECT EXISTS(SELECT 1 FROM ponygirls_imperative_users WHERE id=? AND status<>'pending')")) { statement =>
      statement.setString(1, id)
      Using.resource(statement.executeQuery())(found => found.next() && found.getBoolean(1))
    }

  /** The demo's account rows, with what `retaining` states over PostgreSQL. The in-memory rows show a history no
    * disabled account, so the ids are noted here, beside the rows and for as long as they last: every unit of work
    * that may write first notes the accounts that are active, and an account is active when the unit that disables
    * it begins. No account that was active is ever removed, so the noted ids are those of the rows that are not
    * applications, as on PostgreSQL, but for an account in the rest of the unit that made it active, which asks no
    * more about its name. */
  private[accounts] final class MemoryRows {
    private val retained = new AtomicReference(Set.empty[String])
    private val rows = new MemoryAccountStorage(Clock.systemUTC(), fingerprints => id => fingerprints.retained(id) || retained.get.contains(id))
    /** The storage of a service under `snapshot`. */
    def storage(snapshot: Snapshot): AccountStorage = new AccountStorage {
      def transaction[A](work: AccountStore => A): IO[A] = rows.transaction { store =>
        val active = store.directory(snapshot.imperative, snapshot.declared).filter(_.origin == AccountOrigin.Imperative).map(_.id)
        retained.updateAndGet(_ ++ active)
        work(store)
      }
      def read[A](work: AccountReads => A): IO[A] = rows.read(work)
      def afterCommit(failure: Throwable): Boolean = rows.afterCommit(failure)
    }
  }

  private val DatabaseLimits = JdbcLimits(maxConnections = 4, maxQueued = 64, queueTimeout = 5.seconds, connectTimeout = 5.seconds,
    statementTimeout = 10.seconds, lockTimeout = 5.seconds, idleTransactionTimeout = 15.seconds, socketTimeout = 20.seconds)

  def postgres(config: AccountsConfig, audit: String => IO[Unit], providers: SignInProviders[CheckedIO]): Resource[IO, Accounts] = for {
    snapshot <- Resource.eval(Snapshot.postgres(config, providers))
    jdbc = JdbcConfig(config.jdbcUrl, config.databaseUser, Path.of(config.databasePasswordFile), DatabaseLimits)
    database <- JdbcDatabase.service(jdbc, JdbcPoolSizing.compatible(DatabaseLimits))
    _ <- Resource.eval(database.transaction(initialize).flatMap(IO.fromEither))
    storage = new SharedAccountStorage(ConnectionTransactions.jdbc(database), retaining)
    adapter <- open(snapshot, storage, Clock.systemUTC(), audit, providers)
  } yield adapter

  // Take the same transaction lock as AccountSql.initialize and ImperativeAccountSql.initialize before testing first use.
  private val SharedSchemaLock = 71393723
  private def initialize(connection: Connection): Either[IllegalStateException, Unit] = Using.resource(connection.createStatement()) { statement =>
    statement.execute(s"SELECT pg_advisory_xact_lock($SharedSchemaLock)")
    val (fresh, owned) = Using.resource(statement.executeQuery("""
      SELECT count(*) = 0, bool_or(relname = 'reins_accounts_owner' AND relkind = 'r')
        AND bool_and(nspname = current_schema() AND pg_get_userbyid(relowner) = current_user)
      FROM pg_catalog.pg_class JOIN pg_catalog.pg_namespace ON relnamespace = pg_namespace.oid
      WHERE relname = 'reins_accounts_owner' OR starts_with(relname, 'ponygirls_account_') OR starts_with(relname, 'ponygirls_imperative_')
    """)) { rows =>
      rows.next()
      rows.getBoolean(1) -> rows.getBoolean(2)
    }
    if (!fresh && !owned) Left(new IllegalStateException("refusing an existing account schema not owned by Reins and its database role"))
    else {
      if (fresh) statement.execute("CREATE TABLE reins_accounts_owner ()")
      AccountSql.initialize(connection)
      ImperativeAccountSql.initialize(connection)
      Right(())
    }
  }

  private def open(snapshot: Snapshot, storage: AccountStorage, clock: Clock, audit: String => IO[Unit],
      providers: SignInProviders[CheckedIO]): Resource[IO, Accounts] = for {
    runtime <- ImperativeRuntime.resource(clock, PasswordHasher.Pbkdf2, providers)
    // The one writer of account events. The plane gives it those of a reply. The service, built with it, gives it
    // those of its installation, which at a start ends the accounts that nobody can sign in to any more.
    events = (event: AccountEvent) => audit(written(event))
    // The shared constructor requires a service even with indexing off. No indexing endpoint reaches this service.
    service = new DeclarativeAccountService[Snapshot](storage, () => snapshot, runtime, IndexingService.Blabber,
      IndexingPolicy(defaultEnabled = false, allowOptIn = false, allowOptOut = false), BearerSecretPasswords.Refused,
      DeclaredInstallation.Reconciled, AccountLifecycle.Unobserved, Some(events))
    _ <- Resource.eval(service.install(snapshot))
  } yield new Adapter(snapshot, service, events)

  /** What Reins writes of an account event: its kind alone. An event that ends or deletes an account is written with
    * all its fields, as one JSON object in one line: its kind does not name the account, and nothing else records an
    * account that was deleted. */
  private def written(event: AccountEvent): String = event.kind match {
    case AccountEventKind.SsoSuperseded | AccountEventKind.Deleted =>
      Json.obj(event.fields.map((name, value) => name -> Json.fromString(value))*).noSpaces
    case kind => kind.text
  }

  private val Cookies = SessionCookies("__Host-reins", "reins-dev", CookieValue.Exact)
  private val BodyTimeout = 10.seconds
  private val IndexingPaths = IndexingAccountEndpoint.values.map(endpoint => AccountPlane.AccountRoot + endpoint.path).toSet

  private final case class Door(method: Method, path: String, rule: CallerRoute)
  private val Browser = Door(Method.GET, "/api/v1/browser",
    CallerRoute(CredentialAccept.BearerOrCookie, RouteCredential.BrowserSession, mutate = true, ActorRule.NotRequired))
  private val Network = Door(Method.POST, "/api/v1/network",
    CallerRoute(CredentialAccept.BearerOrCookie, RouteCredential.BrowserSession, mutate = true, ActorRule.Required))
  private val Bridge = Door(Method.GET, "/api/v1/bridge",
    CallerRoute(CredentialAccept.BearerOnly, RouteCredential.Bearer, mutate = false, ActorRule.NotRequired))

  private def values(request: Request[IO], name: String): List[String] =
    request.headers.headers.filter(_.name == CIString(name)).map(_.value)

  private def respond(status: Status, body: Json): Response[IO] =
    Response[IO](status).withEntity(body.noSpaces).putHeaders(Header.Raw(CIString("Content-Type"), "application/json"),
      Header.Raw(CIString("Cache-Control"), "no-store"))

  private def code(failure: Throwable): String = failure match {
    case AccountFailure(value) => AccountJson.code(value)
    case AccountRefused(AccountRefusal.InvalidTokenScopes | AccountRefusal.ConfiguredTokenImmutable) => "forbidden"
    case AccountRefused(AccountRefusal.InvalidCredentials | AccountRefusal.AuthorityChanged | AccountRefusal.BrowserSessionRequired) => "unauthorized"
    case CallerRefused(CallerRefusal.CredentialKindNotServed) => "unauthorized"
    case CallerRefused(CallerRefusal.ActorRequired) => "invalid"
    case CallerRefused(CallerRefusal.ActorMismatch) => "conflict"
    case BoundaryRefused(reason) => reason match {
      case Refusal.DisallowedHost | Refusal.AmbiguousHost | Refusal.DisallowedOrigin | Refusal.AmbiguousOrigin |
           Refusal.OriginHostMismatch | Refusal.OriginRequired | Refusal.SameOriginProofMissing => "forbidden"
      case Refusal.InvalidCredentials | Refusal.AmbiguousCredentials | Refusal.CookieNotAccepted | Refusal.BrowserSessionRequired |
           Refusal.DuplicateSessionCookie => "unauthorized"
      case Refusal.QueryParameters | Refusal.JsonRequired | Refusal.OneContentTypeRequired | Refusal.BodyOnGet | Refusal.EmptyObjectRequired => "invalid"
      case Refusal.BodyTooLarge => "too-large"
    }
    case _ => "unavailable"
  }

  private def status(code: String): Status = code match {
    case "unauthorized" | "totp-required" => Status.Unauthorized
    case "forbidden" | "pending-approval" | "proof-rejected" => Status.Forbidden
    case "not-found" => Status.NotFound
    case "conflict" | "username-unavailable" => Status.Conflict
    case "rate-limited" => Status.TooManyRequests
    case "too-large" => Status.PayloadTooLarge
    case "unavailable" => Status.ServiceUnavailable
    case _ => Status.BadRequest
  }

  private final class Adapter(snapshot: Snapshot, service: DeclarativeAccountService[Snapshot], audit: AccountEvent => IO[Unit]) extends Accounts {
    override val origin: String = snapshot.origin.toString
    private val secure = snapshot.origin.getScheme == "https"
    private val callers = new ServiceCallers[Snapshot, Captured](service, ServiceCallerSettings(_.policy, Cookies, SecureAttribute.Last,
      RequestAmbiguity.OneHostAnyCookie, CallerReads.CredentialOnly))
    private val plane = new AccountPlane[Snapshot](service, AccountPlaneSettings(
      current = () => snapshot, origins = _.policy, cookies = Cookies, cookieOrder = SecureAttribute.Last,
      respond = respond, failureCode = code, status = status, audit = audit, endSession = _ => IO.unit,
      clientAddress = request => ClientAddress.resolve(request.remoteAddr.fold("unknown")(_.toString), values(request, "X-Forwarded-For").toVector,
        peer => secure && (peer == "127.0.0.1" || peer == "::1")),
      admitted = _ => (), delivered = (response, _) => response, bodyTimeout = BodyTimeout, retryAfterOn503 = true))

    private def pinnedHost(request: Request[IO]): Boolean =
      values(request, "Host") == List(snapshot.origin.getRawAuthority) && request.uri.authority.isEmpty && request.uri.scheme.isEmpty &&
        request.uri.fragment.isEmpty
    private def pinned(request: Request[IO]): Boolean = pinnedHost(request) && (values(request, "Sec-Fetch-Site") match {
      case Nil | List("same-origin") => true
      case _ => false
    })
    // A provider sends the browser back by a navigation from its own site. The plane's boundary of the callback judges it.
    private def callback(request: Request[IO]): Boolean = request match {
      case Method.GET -> Root / "api" / "account" / "v1" / "sso" / _ / "callback" => true
      case _ => false
    }

    override def account(request: Request[IO]): IO[Response[IO]] = {
      def reject(reason: String): IO[Response[IO]] = IO.pure(respond(status(reason), AccountJson.failure(reason)))
      if (!(if (callback(request)) pinnedHost(request) else pinned(request))) reject("forbidden")
      else if (IndexingPaths(request.uri.path.renderString)) reject("not-found")
      // A same-origin GET can omit Origin; the shared plane verifies its Fetch Metadata or demo header proof.
      else if (request.method != Method.GET && values(request, "Origin") != List(origin)) reject("forbidden")
      else plane.routes.applyOrElse(request, _ => reject("not-found"))
    }

    override def authorize(request: Request[IO], use: Use): IO[Either[Status, Access]] = {
      val door = use match {
        case Use.Browser => Browser
        case Use.Network => Network
        case Use.Bridge => Bridge
      }
      val headers = AccountPlane.headers(request)
      val bridge = use == Use.Bridge
      val mixed = if (bridge) headers.cookie.nonEmpty else headers.authorization.nonEmpty || SessionCookie.present(headers.cookie, Cookies.name(!secure))
      if (request.method != door.method || request.uri.path.renderString != door.path) IO.pure(Left(Status.NotFound))
      else if (request.uri.query.nonEmpty) IO.pure(Left(Status.BadRequest))
      else if (!pinned(request) || headers.origin != (if (bridge) Vector.empty else Vector(origin))) IO.pure(Left(Status.Forbidden))
      else if (mixed) IO.pure(Left(Status.Unauthorized))
      else callers.admit(request, door.rule).attempt.map {
        case Left(error) => Left(status(code(error)))
        case Right(captured) => Right(Access(AccountJson.actor(captured.authority.userId), service.live(captured).handleError(_ => false)))
      }
    }
  }
}
