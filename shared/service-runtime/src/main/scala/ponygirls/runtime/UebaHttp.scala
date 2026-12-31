package ponygirls.runtime

import baboon.runtime.shared.BaboonBinCodec
import cats.effect.{IO, SyncIO}
import io.circe.Json
import org.typelevel.vault.Key
import org.http4s.{Header, Request, Response, Status}
import org.typelevel.ci.CIString
import ponygirls.wire.Ueba

/** Opt in on reads as well: old clients must not perform an operation whose receipt they cannot read. */
object UebaHttp {
  private val Accept = CIString("Accept")
  private val ContentType = CIString("Content-Type")
  private val NoStore = Header.Raw(CIString("Cache-Control"), "no-store")

  private def declares(request: Request[IO], name: CIString): Boolean =
    request.headers.headers.filter(_.name == name).map(_.value.trim) match {
      case List(value) => value.equalsIgnoreCase(Ueba.MediaType)
      case _ => false
    }

  def accepts(request: Request[IO]): Boolean = declares(request, Accept)
  def hasBodyType(request: Request[IO]): Boolean = declares(request, ContentType)
  def notAcceptable: Response[IO] = Response[IO](Status.NotAcceptable).putHeaders(NoStore)
  def unsupportedMediaType: Response[IO] = Response[IO](Status.UnsupportedMediaType).putHeaders(NoStore)

  def bytes(status: Status, value: Array[Byte]): Response[IO] =
    Response[IO](status).withEntity(value).putHeaders(Header.Raw(ContentType, Ueba.MediaType), NoStore)

  def response[A](status: Status, codec: BaboonBinCodec[A], value: A): Response[IO] =
    bytes(status, Ueba.encode(codec, value))

  // The account and models dispatchers select a result before the outer route knows the final
  // status (e.g. delivery-time reauthorization). Keep the projection in memory, never in the body.
  private val Projection = Key.newKey[SyncIO, Json].unsafeRunSync()

  def projected(status: Status, value: Json): Response[IO] =
    Response[IO](status).putHeaders(NoStore).withAttribute(Projection, value)

  def deliver(response: Response[IO])(encode: (Int, Json) => Array[Byte]): Response[IO] = {
    val value = response.attributes.lookup(Projection).getOrElse(throw new IllegalStateException("missing structured response"))
    val outgoing = response.withAttributes(response.attributes.delete(Projection))
    if (response.status == Status.SeeOther) outgoing
    else outgoing.withEntity(encode(response.status.code, value)).putHeaders(Header.Raw(ContentType, Ueba.MediaType))
  }
}
