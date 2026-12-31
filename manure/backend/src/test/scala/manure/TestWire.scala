package manure

import baboon.runtime.shared.BaboonBinCodec
import cats.effect.IO
import java.util.UUID
import manure.{api => wire}
import org.http4s.{Header,Request,Response}
import org.typelevel.ci.CIString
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
  private def read[A](response: Response[IO],codec: BaboonBinCodec[A]): IO[A] = response.body.compile.to(Array).map { bytes =>
    require(response.headers.headers.filter(_.name == contentType).map(_.value) == List(Ueba.MediaType),s"not UEBA: ${response.status}")
    decode(codec,bytes)
  }
  def answer(response: Response[IO]): IO[wire.ServerEnvelope] = read(response,wire.ServerEnvelope.codecUeba)
  def receipt(response: Response[IO]): IO[wire.ChunkReceipt] = read(response,wire.ChunkReceipt.codecUeba)
