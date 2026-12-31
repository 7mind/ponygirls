package haystack.http

import baboon.runtime.shared.{BaboonBinCodec, BaboonJsonCodec}
import cats.effect.IO
import haystack.api
import io.circe.Json
import java.net.URI
import java.net.http.{HttpClient, HttpRequest, HttpResponse}
import java.time.Duration
import org.http4s.{Header, Request, Response}
import org.typelevel.ci.CIString
import ponygirls.wire.Ueba

/** Test client for cases which inspect the generated DTOs' JSON projections (including comparisons across
  * stores). Only compact UEBA goes over the wire. The external MCP and shared routes have their own clients. */
object ApiClient {
  val accept = Header.Raw(CIString("Accept"), Ueba.MediaType)
  val contentType = Header.Raw(CIString("Content-Type"), Ueba.MediaType)

  def domain(path: String): Boolean = path == "/api/versions" || path.startsWith("/api/v1/")

  def bytes(path: String, value: Json): Array[Byte] = {
    def encode[A](json: BaboonJsonCodec[A], binary: BaboonBinCodec[A]): Array[Byte] =
      Ueba.encode(binary, Wire.decode(json, value))
    path.takeWhile(_ != '?') match {
      case "/api/v1/login" => encode(api.LoginRequest.codecJson, api.LoginRequest.codecUeba)
      case "/api/v1/get" => encode(api.GetRequest.codecJson, api.GetRequest.codecUeba)
      case "/api/v1/put" => encode(api.PutRequest.codecJson, api.PutRequest.codecUeba)
      case "/api/v1/history" => encode(api.HistoryRequest.codecJson, api.HistoryRequest.codecUeba)
      case "/api/v1/search" => encode(api.SearchRequest.codecJson, api.SearchRequest.codecUeba)
      case "/api/v1/find" => encode(api.FindRequest.codecJson, api.FindRequest.codecUeba)
      case "/api/v1/find-analyze" | "/api/v1/query/analyze" | "/api/v1/complete" => encode(api.QueryRequest.codecJson, api.QueryRequest.codecUeba)
      case "/api/v1/values" => encode(api.ValuesRequest.codecJson, api.ValuesRequest.codecUeba)
      case "/api/v1/retrieve" => encode(api.RetrieveRequest.codecJson, api.RetrieveRequest.codecUeba)
    }
  }

  private def projected(path: String, status: Int, media: List[String], data: Array[Byte]): Json = {
    require(media == List(Ueba.MediaType), s"$path answered $status with unexpected content type: $media")
    def decode[A](binary: BaboonBinCodec[A], json: BaboonJsonCodec[A]): Json =
      Wire.encode(json, Ueba.decode(binary, data).fold(throw _, identity))
    if (status >= 400) decode(api.Failure.codecUeba, api.Failure.codecJson)
    else path.takeWhile(_ != '?') match {
      case "/api/versions" => decode(api.VersionInfo.codecUeba, api.VersionInfo.codecJson)
      case "/api/v1/health" | "/api/v1/logout" => decode(api.Ack.codecUeba, api.Ack.codecJson)
      case "/api/v1/whoami" => decode(api.Identity.codecUeba, api.Identity.codecJson)
      case "/api/v1/get" => decode(api.Item.codecUeba, api.Item.codecJson)
      case "/api/v1/put" => decode(api.PutResult.codecUeba, api.PutResult.codecJson)
      case "/api/v1/history" => decode(api.HistoryResult.codecUeba, api.HistoryResult.codecJson)
      case "/api/v1/search" => decode(api.SearchResult.codecUeba, api.SearchResult.codecJson)
      case "/api/v1/find" => decode(api.FindResult.codecUeba, api.FindResult.codecJson)
      case "/api/v1/find-analyze" | "/api/v1/query/analyze" => decode(api.AnalyzeResult.codecUeba, api.AnalyzeResult.codecJson)
      case "/api/v1/complete" => decode(api.CompletionResult.codecUeba, api.CompletionResult.codecJson)
      case "/api/v1/values" => decode(api.ValuesResult.codecUeba, api.ValuesResult.codecJson)
      case "/api/v1/capabilities" => decode(api.RetrievalCapabilities.codecUeba, api.RetrievalCapabilities.codecJson)
      case "/api/v1/retrieve" => decode(api.RetrieveResult.codecUeba, api.RetrieveResult.codecJson)
    }
  }

  def request(plain: Request[IO], body: Option[Json]): Request[IO] = {
    val asking = plain.putHeaders(accept)
    body.fold(asking)(json => asking.withEntity(bytes(plain.uri.path.renderString, json)).putHeaders(contentType))
  }

  def read(path: String, response: Response[IO]): IO[Json] = response.body.compile.to(Array).map { data =>
    projected(path, response.status.code, response.headers.headers.filter(_.name == contentType.name).map(_.value), data)
  }

  def text(path: String, response: Response[IO]): IO[String] = read(path, response).map(_.noSpaces)

  def send(client: HttpClient, request: HttpRequest): (Int, Json) = {
    import scala.jdk.CollectionConverters.*
    val answer = client.send(request, HttpResponse.BodyHandlers.ofByteArray())
    answer.statusCode -> projected(request.uri.getPath, answer.statusCode, answer.headers.allValues("Content-Type").asScala.toList, answer.body)
  }

  def post(client: HttpClient, uri: URI, timeout: Duration, token: String, body: Json): (Int, Json) =
    send(client, HttpRequest.newBuilder(uri).timeout(timeout).header("Authorization", "Bearer " + token)
      .header("Accept", Ueba.MediaType).header("Content-Type", Ueba.MediaType)
      .POST(HttpRequest.BodyPublishers.ofByteArray(bytes(uri.getPath, body))).build())
}
