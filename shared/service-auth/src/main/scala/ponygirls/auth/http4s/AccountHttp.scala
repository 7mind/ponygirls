package ponygirls.auth.http4s

import cats.effect.IO
import io.circe.Json
import org.http4s.{Method, Request, Response, Status}
import ponygirls.auth.{AccountFailure, AccountJson}
import ponygirls.runtime.UebaHttp

/** The provider's callback is a browser navigation, not a call from a first-party API client. */
object AccountHttp {
  private val Callback = "/api/account/v1/sso/[^/]+/callback".r

  // http4s matches decoded segments. Use the same names for codec selection only; an escaped
  // slash in a provider name or token ID must not create another path segment.
  private def codecPath(request: Request[IO]): String =
    request.uri.path.segments.map(_.decoded().replace("/", "%2F")).mkString("/", "/", "")

  def refusal(request: Request[IO]): Option[Response[IO]] = {
    val navigation = request.method == Method.GET && Callback.matches(codecPath(request))
    if (!navigation && !UebaHttp.accepts(request)) Some(UebaHttp.notAcceptable)
    else if (request.method == Method.POST && request.contentType.nonEmpty && !UebaHttp.hasBodyType(request)
      && request.headers.headers.count(_.name == org.typelevel.ci.CIString("Content-Type")) == 1) Some(UebaHttp.unsupportedMediaType)
    else None
  }

  def decode(request: Request[IO], bytes: Array[Byte]): Json =
    AccountWire.decodeRequest(request.method.name, codecPath(request), bytes).fold(_ => throw AccountFailure("invalid"), identity)

  def deliver(request: Request[IO], response: Response[IO]): Response[IO] =
    UebaHttp.deliver(response)(AccountWire.encodeResponse(request.method.name, codecPath(request), _, _))

  def serve(request: Request[IO])(action: => IO[Response[IO]]): IO[Response[IO]] =
    refusal(request).fold(action.flatMap { response =>
      IO(deliver(request, response)).handleErrorWith { _ =>
        // Never forward cookies or a success status from a reply that failed to encode.
        IO(System.err.println("account response encoding failed")) *>
          IO(deliver(request, UebaHttp.projected(Status.InternalServerError, AccountJson.failure("unavailable"))))
      }
    })(IO.pure)
}
