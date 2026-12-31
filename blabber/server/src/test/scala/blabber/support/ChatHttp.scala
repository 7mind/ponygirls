package blabber.support

import baboon.runtime.shared.BaboonBinCodec
import blabber.api
import java.net.URI
import java.net.http.{HttpClient, HttpRequest, HttpResponse}
import java.time.Duration
import ponygirls.retrieval.ModelsWire
import ponygirls.wire.Ueba

/** Chat requests to the child JVMs, with each suite's own client and deadline. */
object ChatHttp {
  type Response = HttpResponse[Array[Byte]]

  def request(port: Int, token: String, operation: String, body: Array[Byte], timeout: Duration): HttpRequest =
    HttpRequest.newBuilder(URI.create(s"http://127.0.0.1:$port/api/v1/$operation")).timeout(timeout)
      .header("Accept", Ueba.MediaType).header("Content-Type", Ueba.MediaType).header("Authorization", "Bearer " + token)
      .POST(HttpRequest.BodyPublishers.ofByteArray(body)).build()

  def checked(response: Response): Response = {
    require(response.headers.allValues("Content-Type") == java.util.List.of(Ueba.MediaType), s"expected UEBA on ${response.statusCode}")
    response
  }
  def post(client: HttpClient, port: Int, token: String, operation: String, body: Array[Byte], timeout: Duration): Response =
    checked(client.send(request(port, token, operation, body, timeout), HttpResponse.BodyHandlers.ofByteArray()))
  def decode[A](codec: BaboonBinCodec[A], bytes: Array[Byte]): A = Ueba.decode(codec, bytes).fold(throw _, identity)
  def failure(answer: (Int, Array[Byte])): (Int, api.Failure) = answer._1 -> decode(api.Failure.codecUeba, answer._2)
  def modelsFailure(path: String, answer: Response): api.Failure = {
    val json = ModelsWire.decodeResponse(path, answer.statusCode, checked(answer).body).fold(throw _, identity)
    api.Failure.codecJson.decode(baboon.runtime.shared.BaboonCodecContext.Default, json).fold(throw _, identity)
  }
}
