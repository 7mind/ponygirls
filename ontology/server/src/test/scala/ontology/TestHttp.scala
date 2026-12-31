package ontology

import baboon.runtime.shared.BaboonBinCodec
import cats.effect.IO
import io.circe.Json
import org.http4s.{Header, Method, Request, Response}
import org.typelevel.ci.CIString
import ponygirls.wire.Ueba

private[ontology] object TestHttp {
  def accept(request: Request[IO]): Request[IO] =
    request.putHeaders(Header.Raw(CIString("Accept"), Ueba.MediaType))

  def post[A](request: Request[IO], codec: BaboonBinCodec[A], value: A): Request[IO] =
    accept(request).withMethod(Method.POST).withEntity(Ueba.encode(codec, value))
      .putHeaders(Header.Raw(CIString("Content-Type"), Ueba.MediaType))

  def mcp(request: Request[IO], body: Json): Request[IO] =
    request.withMethod(Method.POST).withEntity(body.noSpaces).putHeaders(
      Header.Raw(CIString("Accept"), "application/json, text/event-stream"), Header.Raw(CIString("Content-Type"), "application/json"))

  def decode[A](response: Response[IO], codec: BaboonBinCodec[A]): IO[A] = {
    def header(name: String): List[String] = response.headers.headers.filter(_.name == CIString(name)).map(_.value)
    response.body.take(Wire.MaxBodyBytes.toLong + 1).compile.to(Array).map { bytes =>
      if (header("Content-Type") != List(Ueba.MediaType) || header("X-Ontology-Version") != List(Wire.versions.current) || bytes.length > Wire.MaxBodyBytes)
        throw new AssertionError("invalid Ontology response envelope")
      Ueba.decode(codec, bytes).fold(_ => throw new AssertionError("invalid Ontology response body"), identity)
    }
  }
}
