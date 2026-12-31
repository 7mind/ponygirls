package ponygirls.auth.http4s

import cats.effect.IO
import io.circe.Json
import java.nio.charset.StandardCharsets.UTF_8
import org.http4s.{Header, Headers, Method, Request, Response, Status, Uri}
import org.typelevel.ci.CIString
import ponygirls.auth.{AccountFailure, AccountJson}
import ponygirls.wire.Ueba

/** Keep the contract's input vocabulary; only the network representation changes. Negative
  * fixtures that are not a request DTO go to the server as malformed frames, never as defaults. */
object AccountFrames {
  def bytes(method: String, path: String, text: String): Array[Byte] = {
    val raw = text.getBytes(UTF_8)
    if (method == "GET" || raw.length > AccountJson.maxBodyBytes) raw
    else try AccountWire.encodeRequest(method, path, AccountJson.parse(text))
    catch { case _: AccountFailure => raw }
  }

  def request(method: Method, path: String, body: Option[String], headers: (String, String)*): Request[IO] = {
    val uri = Uri.unsafeFromString(path)
    val request = Request[IO](method, uri)
    val fields: Seq[Header.ToRaw] = headers.map { (name, value) =>
      Header.Raw(CIString(name), if (name.equalsIgnoreCase("Content-Type") && value == "application/json") Ueba.MediaType else value)
    }
    body.fold(request)(value => request.withEntity(bytes(method.name, uri.path.renderString, value)))
      .withHeaders(Headers(fields*)).putHeaders(Header.Raw(CIString("Accept"), Ueba.MediaType))
  }

  def result(request: Request[IO], response: Response[IO]): IO[Json] = response.body.compile.to(Array).map { bytes =>
    if (response.status == Status.SeeOther) {
      require(bytes.isEmpty)
      Json.Null
    } else {
      require(response.headers.get(CIString("Content-Type")).exists(_.head.value == Ueba.MediaType), s"${request.uri.path}: ${response.status}")
      AccountWire.decodeResponse(request.method.name, request.uri.path.renderString, response.status.code, bytes).fold(throw _, identity)
    }
  }
}
