package rites

import baboon.runtime.shared.BaboonBinCodec
import cats.effect.IO
import cats.effect.std.Semaphore
import java.nio.file.{Files, LinkOption, Path}
import java.util.UUID
import org.http4s.*
import org.http4s.dsl.io.*
import org.typelevel.ci.CIString
import ponygirls.runtime.UebaHttp
import ponygirls.wire.Ueba
import rites.api.*
import scala.concurrent.duration.*

final class HttpApi(config: Config, control: ControlService, store: RitesStore, logger: logstage.IzLogger) {
  private val cookieName = if (config.secureCookies) "__Host-rites_session" else "rites_session"
  private def header(request: Request[IO], name: String): Option[String] = request.headers.get(CIString(name)).map(_.head.value)
  private def noQuery(request: Request[IO]): Unit = { Check(request.uri.query.isEmpty, "invalid", "query parameters are not supported"); Check(header(request, "X-Rites-Version").forall(_ == "0.2.0"), "version-mismatch", "unsupported API version") }
  private def origin(request: Request[IO]): Unit = Check(header(request, "Origin").contains(config.allowedOrigin), "forbidden", "Origin not allowed")
  private def cookie(request: Request[IO]): String = request.cookies.find(_.name == cookieName).map(_.content).getOrElse("")
  private def encoded[A](codec: BaboonBinCodec[A], value: A): Response[IO] = UebaHttp.response(Status.Ok, codec, value)
  private def failure(error: DomainError): Response[IO] = {
    val status = error.code match {
      case "unauthorized" => Status.Unauthorized; case "forbidden" => Status.Forbidden; case "not-found" => Status.NotFound
      case "conflict" => Status.Conflict; case "too-large" => Status.PayloadTooLarge; case "unavailable" | "credential-unavailable" => Status.ServiceUnavailable
      case _ => Status.BadRequest
    }
    UebaHttp.response(status, Failure.codecUeba, Failure(error.code))
  }
  private def sessionCookie(secret: String, age: Long): ResponseCookie = ResponseCookie(cookieName, secret, path = Some("/"), maxAge = Some(age), secure = config.secureCookies, httpOnly = true, sameSite = Some(SameSite.Strict))
  private def body[A](request: Request[IO], codec: BaboonBinCodec[A])(use: A => IO[Response[IO]]): IO[Response[IO]] = {
    Check(request.contentLength.forall(_ <= config.maxBodyBytes), "too-large", "request body too large")
    request.body.take(config.maxBodyBytes.toLong + 1).compile.to(Array).timeout(30.seconds).flatMap { bytes =>
      Check(bytes.length <= config.maxBodyBytes, "too-large", "request body too large")
      use(Ueba.decode(codec, bytes).fold(_ => throw DomainError("invalid"), value => value))
    }
  }
  private def write(request: Request[IO], empty: Boolean = false)(io: => IO[Response[IO]]): IO[Response[IO]] = handle(request) {
    origin(request)
    Check(header(request, "Authorization").isEmpty, "forbidden", "browser cookie transport only")
    if (!empty) {
      if (UebaHttp.hasBodyType(request)) io else IO.pure(UebaHttp.unsupportedMediaType)
    } else if (header(request, "Content-Type").nonEmpty || request.contentLength.exists(_ != 0)) IO.pure(UebaHttp.unsupportedMediaType)
    else request.body.take(1).compile.last.timeout(30.seconds).flatMap {
      case Some(_) => IO.pure(UebaHttp.unsupportedMediaType)
      case None => io
    }
  }
  private def principalHeader(identity: Identity): Header.Raw = Header.Raw(CIString("X-Rites-User"), identity.userId)
  private def expectPrincipal(request: Request[IO], identity: Identity): Identity = {
    Check(header(request, "X-Rites-User").contains(identity.userId), "forbidden", "session principal changed"); identity
  }

  def routes(loginGate: Semaphore[IO]): HttpRoutes[IO] = HttpRoutes.of[IO] {
    case request @ GET -> Root / "api" / "version" => handle(request)(IO.pure(encoded(VersionInfo.codecUeba, control.versions)))
    case request @ POST -> Root / "api" / "login" => write(request) {
      loginGate.permit.use(_ => body(request, LoginRequest.codecUeba)(input => IO.blocking(control.login(input)).map(result => encoded(LoginResponse.codecUeba, result.response).addCookie(sessionCookie(result.secret, config.sessionTtlSeconds.toLong)))))
    }
    case request @ GET -> Root / "api" / "me" => authenticated(request)(i => encoded(UserInfo.codecUeba, control.me(i)))
    case request @ POST -> Root / "api" / "logout" => write(request, empty = true)(IO.blocking {
      val current = scala.util.Try(store.authenticate(cookie(request))).toOption
      current.foreach { identity => expectPrincipal(request, identity); control.logout(identity) }
      val base = encoded(Ack.codecUeba, Ack(true)).addCookie(sessionCookie("", 0))
      current.map(identity => base.putHeaders(principalHeader(identity))).getOrElse(base)
    })
    case request @ GET -> Root / "api" / "credentials" => authenticated(request)(i => encoded(CredentialsResult.codecUeba, control.credentials(i)))
    case request @ PUT -> Root / "api" / "credentials" => withMutation(request, SaveCredentialRequest.codecUeba)(input => i => encoded(CredentialResult.codecUeba, control.saveCredential(i, input)))
    case request @ POST -> Root / "api" / "credentials" / "delete" => withMutation(request, DeleteCredentialRequest.codecUeba)(input => i => encoded(Ack.codecUeba, control.deleteCredential(i, input)))
    case request @ GET -> Root / "api" / "repositories" => authenticated(request)(i => encoded(RepositoriesResult.codecUeba, control.repositories(i)))
    case request @ PUT -> Root / "api" / "repositories" => withMutation(request, SaveRepositoryRequest.codecUeba)(input => i => encoded(RepositoryResult.codecUeba, control.saveRepository(i, input)))
    case request @ POST -> Root / "api" / "repositories" / "delete" => withMutation(request, DeleteRepositoryRequest.codecUeba)(input => i => encoded(Ack.codecUeba, control.deleteRepository(i, input)))
    case request @ POST -> Root / "api" / "grants" => withMutation(request, SetGrantRequest.codecUeba)(input => i => encoded(RepositoryResult.codecUeba, control.setGrant(i, input)))
    case request @ GET -> Root / "api" / "repositories" / repository / "rites" => authenticated(request)(i => encoded(RitesResult.codecUeba, control.rites(i, repository)))
    case request @ PUT -> Root / "api" / "rites" => withMutation(request, SaveRiteRequest.codecUeba)(input => i => encoded(RiteResult.codecUeba, control.saveRite(i, input)))
    case request @ POST -> Root / "api" / "rites" / "delete" => withMutation(request, DeleteRiteRequest.codecUeba)(input => i => encoded(Ack.codecUeba, control.deleteRite(i, input)))
    case request @ GET -> Root / "api" / "models" => authenticated(request)(_ => encoded(ModelsResult.codecUeba, control.modelList))
    case request @ GET -> Root / "api" / "oauth-clients" => authenticated(request)(_ => encoded(OAuthClientsResult.codecUeba, control.oauthClients))
    case request @ GET -> Root / "api" / "users" => authenticated(request)(i => encoded(UsersResult.codecUeba, control.users(i)))
    case request @ GET -> Root / "api" / "status" => authenticated(request)(i => encoded(StatusInfo.codecUeba, control.status(i)))
    case request @ POST -> Root / "api" / "runs" => withMutation(request, ManualRunRequest.codecUeba)(input => i => encoded(RunResult.codecUeba, control.manualRun(i, input)))
    case request @ GET -> Root / "api" / "runs" / id => authenticated(request)(i => encoded(RunResult.codecUeba, control.run(i, UUID.fromString(id))))
    case request @ GET -> Root / "api" / "repositories" / repository / "rites" / rite / "runs" => authenticated(request)(i => encoded(RunsResult.codecUeba, control.runs(i, repository, rite)))
    case request if request.method == Method.GET && !request.uri.path.renderString.startsWith("/api/") => static(request)
  }
  private def authenticated(request: Request[IO])(produce: Identity => Response[IO]): IO[Response[IO]] = handle(request)(IO.blocking {
    Check(header(request, "Origin").forall(_ == config.allowedOrigin), "forbidden", "Origin not allowed")
    val identity = store.authenticate(cookie(request))
    produce(identity).putHeaders(principalHeader(identity))
  })
  private def withMutation[A](request: Request[IO], codec: BaboonBinCodec[A])(produce: A => Identity => Response[IO]): IO[Response[IO]] = write(request) {
    IO.blocking(expectPrincipal(request, store.authenticate(cookie(request)))).flatMap { admitted =>
      body(request, codec)(input => IO.blocking {
        val current = expectPrincipal(request, store.current(admitted))
        produce(input)(current).putHeaders(principalHeader(current))
      })
    }
  }
  private def handle(request: Request[IO])(io: => IO[Response[IO]]): IO[Response[IO]] = IO.defer {
    if (!UebaHttp.accepts(request)) IO.pure(UebaHttp.notAcceptable)
    else { noQuery(request); io }
  }.handleErrorWith {
    case error: DomainError => IO.pure(failure(error))
    case _: IllegalArgumentException => IO.pure(failure(DomainError("invalid")))
    case _ => IO(logger.error("request failed")) *> IO.pure(failure(DomainError("unavailable")))
  }.map(_.putHeaders(Header.Raw(CIString("X-Content-Type-Options"), "nosniff"), Header.Raw(CIString("Referrer-Policy"), "no-referrer")))
  private def static(request: Request[IO]): IO[Response[IO]] = config.webRoot match {
    case None => NotFound()
    case Some(root) => IO.blocking {
      noQuery(request)
      val base = Path.of(root).toRealPath(); val relative = request.uri.path.renderString.stripPrefix("/")
      val candidate = base.resolve(if (relative.isEmpty) "index.html" else relative).normalize()
      if (!candidate.startsWith(base) || !Files.isRegularFile(candidate, LinkOption.NOFOLLOW_LINKS)) None else Some(candidate.toRealPath())
        .filter(_.startsWith(base))
    }.flatMap {
      case None => NotFound()
      case Some(file) => StaticFile.fromPath(fs2.io.file.Path.fromNioPath(file), Some(request)).getOrElseF(NotFound()).map { result =>
        val name = file.getFileName.toString.toLowerCase(java.util.Locale.ROOT); val html = name.endsWith(".html") || name.endsWith(".htm")
        result.putHeaders(Header.Raw(CIString("Cache-Control"), if (html) "no-store" else "public, max-age=3600"), Header.Raw(CIString("Content-Security-Policy"), "default-src 'self'; connect-src 'self'; style-src 'self' 'unsafe-inline'; img-src 'self' data:; object-src 'none'; base-uri 'none'; frame-ancestors 'none'"), Header.Raw(CIString("X-Content-Type-Options"), "nosniff"), Header.Raw(CIString("Referrer-Policy"), "no-referrer"))
      }
    }
  }
}
