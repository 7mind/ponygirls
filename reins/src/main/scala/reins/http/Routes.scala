package reins.http

import cats.effect.IO
import izumi.functional.bio.Error2
import org.http4s.{Header, HttpApp, MediaType, Method, Request, Response, Status}
import org.http4s.server.websocket.WebSocketBuilder2
import org.typelevel.ci.CIString
import reins.{NetworkError, Owner, Side, Tailnets, Wire}
import reins.accounts.{Access, Accounts, Use}
import reins.api.{NetworkRequest, NetworkStatus, VersionInfo}

import java.net.URI
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets.UTF_8
import scala.concurrent.duration.*
import scala.util.Try

trait Routes {
  def app(ws: WebSocketBuilder2[IO]): HttpApp[IO]
}
object Routes {
  private val NoStore = Header.Raw(CIString("Cache-Control"), "no-store")
  private val Json = Header.Raw(CIString("Content-Type"), "application/json")
  private val Host = CIString("Host")
  private val MaxEnrollmentBytes = 4096
  private val ReadTimeout = 10.seconds

  final class Live[F[+_, +_]: Error2](accounts: Accounts, sockets: Sockets, tailnets: Tailnets[F], boundary: Boundary[F], pages: Pages) extends Routes {
    private val authority = URI.create(accounts.origin).getRawAuthority
    private def empty(status: Status) = Response[IO](status).putHeaders(NoStore)
    private def json(body: String) = empty(Status.Ok).withEntity(body).putHeaders(Json)

    private def authorized(request: Request[IO], use: Use)(run: Access => IO[Response[IO]]): IO[Response[IO]] =
      accounts.authorize(request, use).flatMap {
        case Left(status) => IO.pure(empty(status))
        case Right(access) => run(access)
      }

    private def network(request: Request[IO], access: Access): IO[Response[IO]] = {
      val invalid = empty(Status.BadRequest)
      if (!request.contentType.exists(_.mediaType == MediaType.application.json) || request.contentLength.exists(_ > MaxEnrollmentBytes)) IO.pure(invalid)
      else request.body.take(MaxEnrollmentBytes + 1L).compile.to(Array).timeout(ReadTimeout).flatMap { bytes =>
        val input = Option.when(bytes.length <= MaxEnrollmentBytes)(bytes)
          .flatMap(b => Try(UTF_8.newDecoder().decode(ByteBuffer.wrap(b)).toString).toOption)
          .flatMap(s => Wire.decode(NetworkRequest.codecJson, s).toOption)
        input match {
          case None => IO.pure(invalid)
          case Some(value) => access.current.flatMap {
            case false => IO.pure(empty(Status.Unauthorized))
            case true => boundary.serve(tailnets.change(Owner(access.actor), value).attempt).flatMap { result =>
              access.current.map {
                case false => empty(Status.Unauthorized)
                case true => result match {
                  case Right(status) => json(Wire.encode(NetworkStatus.codecJson, status))
                  case Left(NetworkError.Invalid) => invalid
                  case Left(NetworkError.Conflict) => empty(Status.Conflict)
                  case Left(NetworkError.Unavailable) => empty(Status.ServiceUnavailable)
                  case Left(NetworkError.Uncertain) => empty(Status.GatewayTimeout)
                }
              }
            }
          }
        }
      }
    }

    def app(ws: WebSocketBuilder2[IO]): HttpApp[IO] = HttpApp[IO] { r => IO.defer {
      val path = r.uri.path.renderString
      if (r.headers.headers.filter(_.name == Host).map(_.value) != List(authority)) IO.pure(empty(Status.BadRequest))
      else if (path.startsWith("/api/account/")) accounts.account(r)
      else if (r.uri.query.nonEmpty) IO.pure(empty(Status.BadRequest))
      else (r.method, path) match {
        case (Method.GET, "/api/versions") => IO.pure(json(Wire.encode(VersionInfo.codecJson, Wire.Versions)))
        case (Method.GET, "/api/v1/browser") => authorized(r, Use.Browser)(a => sockets.upgrade(r, ws, Side.Browser, Owner(a.actor), a.current))
        case (Method.GET, "/api/v1/bridge") => authorized(r, Use.Bridge)(a => sockets.upgrade(r, ws, Side.Bridge, Owner(a.actor), a.current))
        case (Method.POST, "/api/v1/network") => authorized(r, Use.Network)(network(r, _))
        case (Method.GET, _) if !path.startsWith("/api/") => pages.serve(path)
        case _ => IO.pure(empty(Status.NotFound))
      }
    }.handleError(_ => empty(Status.ServiceUnavailable)) }
  }
}
