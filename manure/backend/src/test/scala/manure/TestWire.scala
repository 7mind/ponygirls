package manure

import baboon.runtime.shared.BaboonBinCodec
import cats.effect.IO
import java.util.UUID
import manure.{api => wire}
import org.http4s.{Header,Method,Request,Response,Uri}
import org.typelevel.ci.CIString
import ponygirls.auth.http4s.AccountFrames
import ponygirls.retrieval.ModelsWire
import ponygirls.wire.Ueba

/** Client side of the artifact API for the in-process and loopback HTTP contracts. */
private[manure] object TestWire:
  val accept = Header.Raw(CIString("Accept"),Ueba.MediaType)
  private val contentType = CIString("Content-Type")
  def command(id: UUID,c: wire.Command,version: String = wire.ClientEnvelope.baboonDomainVersion): Array[Byte] =
    Ueba.encode(wire.ClientEnvelope.codecUeba,wire.ClientEnvelope(id,version,c))
  def content(id: UUID,c: wire.ContentCommand,version: String = wire.ContentEnvelope.baboonDomainVersion): Array[Byte] =
    Ueba.encode(wire.ContentEnvelope.codecUeba,wire.ContentEnvelope(id,version,c))
  def post(req: Request[IO],body: Array[Byte]): Request[IO] =
    req.withEntity(body).putHeaders(accept,Header.Raw(contentType,Ueba.MediaType))
  def decode[A](codec: BaboonBinCodec[A],bytes: Array[Byte]): A = Ueba.decode(codec,bytes).fold(throw _,identity)
  private def read(response: Response[IO]): IO[Array[Byte]] = response.body.compile.to(Array).map { bytes =>
    require(response.headers.headers.filter(_.name == contentType).map(_.value) == List(Ueba.MediaType),s"not UEBA: ${response.status}")
    bytes
  }
  def answer(response: Response[IO]): IO[wire.ServerEnvelope] = read(response).map(decode(wire.ServerEnvelope.codecUeba,_))
  def receipt(response: Response[IO]): IO[wire.ChunkReceipt] = read(response).map(decode(wire.ChunkReceipt.codecUeba,_))

  def account(req: Request[IO],text: String): Request[IO] =
    if req.method == Method.GET && text.isEmpty then req.putHeaders(accept)
    else post(req,AccountFrames.bytes(req.method.name,req.uri.path.renderString,text))
  def readAccount(response: Response[IO],method: Method = Method.GET,suffix: String = ""): IO[io.circe.Json] =
    AccountFrames.result(Request[IO](method,Uri.unsafeFromString("/api/account/v1" + suffix)),response)
  def readModels(response: Response[IO],path: String): IO[io.circe.Json] =
    read(response).flatMap(bytes => IO.fromEither(ModelsWire.decodeResponse(path,response.status.code,bytes)))
