package ponygirls.retrieval

import cats.effect.IO
import org.http4s.{Request, Response}
import ponygirls.runtime.UebaHttp

/** Encode the final answer, including a refusal from the service's admission or recheck. */
object ModelsHttp {
  def serve(request: Request[IO])(action: => IO[Response[IO]]): IO[Response[IO]] =
    if (!UebaHttp.accepts(request)) IO.pure(UebaHttp.notAcceptable)
    else action.map(deliver(request, _))

  def deliver(request: Request[IO], response: Response[IO]): Response[IO] =
    UebaHttp.deliver(response)(ModelsWire.encodeResponse(request.uri.path.renderString, _, _))
}
