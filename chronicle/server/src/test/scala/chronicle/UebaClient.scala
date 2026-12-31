package chronicle

import baboon.runtime.shared.{BaboonBinCodec,BaboonJsonCodec}
import cats.effect.IO
import chronicle.api.*
import java.io.ByteArrayOutputStream
import java.net.http.{HttpRequest,HttpResponse,WebSocket}
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets.UTF_8
import java.util.concurrent.{CompletableFuture,CompletionStage}
import org.http4s.{Header,Headers,Method,Request,Response}
import org.typelevel.ci.CIString
import ponygirls.auth.{AccountFailure,AccountJson}
import ponygirls.auth.http4s.AccountWire
import ponygirls.retrieval.ModelsWire
import ponygirls.wire.Ueba

/** A test client for the Chronicle routes. Older scenarios express their inputs or assertions as local
  * JSON projections; these cross HTTP only as their generated types. Raw downloads, MCP and the
  * separately mounted account and model planes are not Chronicle DTOs. */
private[chronicle] object UebaClient {
  val media = Ueba.MediaType
  val accept = Header.Raw(CIString("Accept"),media)
  val content = Header.Raw(CIString("Content-Type"),media)
  def decode[A](codec: BaboonBinCodec[A],bytes: Array[Byte]): A = Ueba.decode(codec,bytes).toTry.get
  def server(bytes: Array[Byte]): ServerEnvelope = decode(ServerEnvelope.codecUeba,bytes)
  def frame(value: ClientEnvelope): Array[Byte] = value.operation match {
    case _: Operation.Hello => Ueba.encode(ArchiveHelpOffer.codecUeba,ArchiveHelpOffer(value.requestId,value.operation,false))
    case _ => Ueba.encode(ClientEnvelope.codecUeba,value)
  }
  def send(socket: WebSocket,value: ClientEnvelope): CompletableFuture[WebSocket] = socket.sendBinary(ByteBuffer.wrap(frame(value)),true)

  /** A JDK client can deliver a message in many callbacks irrespective of the server's fragmentation. */
  abstract class Listener extends WebSocket.Listener {
    private val pending = new ByteArrayOutputStream()
    override def onOpen(ws: WebSocket): Unit = ws.request(1)
    final override def onBinary(ws: WebSocket,part: ByteBuffer,last: Boolean): CompletionStage[?] = {
      val data = new Array[Byte](part.remaining())
      part.get(data)
      pending.write(data)
      if(last) {
        val bytes = pending.toByteArray
        pending.reset()
        message(ws,server(bytes),bytes)
      }
      ws.request(1)
      CompletableFuture.completedFuture(null)
    }
    override def onText(ws: WebSocket,data: CharSequence,last: Boolean): CompletionStage[?] =
      throw new AssertionError("unexpected text on Chronicle socket")
    def message(socket: WebSocket,value: ServerEnvelope,bytes: Array[Byte]): Unit
  }

  def domain(path: String): Boolean = path.startsWith("/api/") && !path.startsWith("/api/account/") && !path.startsWith("/api/models/")
  /** Keep duplicate/missing headers and intentionally illegal bodies intact in the negative cases. */
  def accountBytes(path: String,body: String): Array[Byte] = {
    val raw=body.getBytes(UTF_8)
    if(raw.length>AccountJson.maxBodyBytes) raw
    else try AccountWire.encodeRequest("POST",path,AccountJson.parse(body)) catch { case _: AccountFailure => raw }
  }
  def account(req: Request[IO],body: String,fields: Seq[(String,String)]): Request[IO] = {
    val path=req.uri.path.renderString
    val entity=if(req.method==Method.POST) req.withEntity(accountBytes(path,body)) else if(body.nonEmpty) req.withEntity(body.getBytes(UTF_8)) else req
    val sent=entity.headers.headers.filterNot(_.name==CIString("Content-Type"))++fields.map((k,v) => Header.Raw(CIString(k),v))
    val request=entity.withHeaders(Headers(sent))
    if(req.method==Method.GET && path.endsWith("/callback")) request else request.putHeaders(accept)
  }
  def download(path: String): Boolean = path.matches("/api/raw/[^/]+/[^/]+/[^/]+")
  def bytes(path: String,body: String): Array[Byte] = {
    def send[A](json: BaboonJsonCodec[A],bin: BaboonBinCodec[A]) = Ueba.encode(bin,Wire.decode(json,Wire.parse(body)))
    path match {
      case "/api/login" => send(LoginRequest.codecJson,LoginRequest.codecUeba)
      case "/api/ingest" => send(IngestRequest.codecJson,IngestRequest.codecUeba)
      case "/api/ingest/uploads" => send(UploadOpen.codecJson,UploadOpen.codecUeba)
      case p if p.endsWith("/parts") => send(UploadPart.codecJson,UploadPart.codecUeba)
      case "/api/collector/progress" => send(CollectorProgressUpdate.codecJson,CollectorProgressUpdate.codecUeba)
      case "/api/jobs/v1" => send(ClientEnvelope.codecJson,ClientEnvelope.codecUeba)
      case "/api/maintenance/v1/profile-switch" => send(ProfileSwitchRequest.codecJson,ProfileSwitchRequest.codecUeba)
      case _ => throw new AssertionError(s"unknown request: $path")
    }
  }
  def project(path: String,method: String,status: Int,data: Array[Byte]): String = {
    def read[A](bin: BaboonBinCodec[A],json: BaboonJsonCodec[A]) = Wire.encode(json,decode(bin,data)).noSpaces
    if(!path.startsWith("/api/") || download(path) && status < 300) new String(data,UTF_8)
    else if(status==406 || status==415 || status==303) { require(data.isEmpty); "" }
    else if(path.startsWith("/api/account/")) AccountWire.decodeResponse(method,path,status,data).toTry.get.noSpaces
    else if(path.startsWith("/api/models/")) ModelsWire.decodeResponse(path,status,data).toTry.get.noSpaces
    else if(status>=400) read(Failure.codecUeba,Failure.codecJson)
    else path match {
      case "/api/versions" => read(VersionInfo.codecUeba,VersionInfo.codecJson)
      case "/api/login" => read(LoginResponse.codecUeba,LoginResponse.codecJson)
      case "/api/session/refresh" => read(UserInfo.codecUeba,UserInfo.codecJson)
      case "/api/logout" => read(LogoutAck.codecUeba,LogoutAck.codecJson)
      case "/api/ingest/uploads" if method=="GET" => read(UploadLimits.codecUeba,UploadLimits.codecJson)
      case p if p=="/api/ingest" || p.endsWith("/commit") => read(IngestReceipt.codecUeba,IngestReceipt.codecJson)
      case p if p.startsWith("/api/ingest/uploads") => read(UploadState.codecUeba,UploadState.codecJson)
      case "/api/collector/progress" => read(CollectorProgressAck.codecUeba,CollectorProgressAck.codecJson)
      case "/api/jobs/v1" => read(ServerEnvelope.codecUeba,ServerEnvelope.codecJson)
      case "/api/maintenance/v1/profile-switch" if method=="GET" => read(ProfileSwitchPreview.codecUeba,ProfileSwitchPreview.codecJson)
      case "/api/maintenance/v1/profile-switch" => read(ProfileSwitchReceipt.codecUeba,ProfileSwitchReceipt.codecJson)
      case "/api/indexing/v1/progress" => read(IndexingProgress.codecUeba,IndexingProgress.codecJson)
      case p if p.startsWith("/api/raw/") => read(RawManifest.codecUeba,RawManifest.codecJson)
      case _ => throw new AssertionError(s"unknown response: $path")
    }
  }
  def request(req: Request[IO],body: String): Request[IO] = {
    val path=req.uri.path.renderString
    if(body.nonEmpty) req.withEntity(bytes(path,body)).putHeaders(accept,content)
    else req.removeHeader(CIString("Content-Type")).putHeaders(accept)
  }
  def read(req: Request[IO],response: Response[IO]): IO[String] = {
    val path=req.uri.path.renderString
    if(!path.startsWith("/api/") || response.status.code==404 && !domain(path) && !response.headers.get(CIString("Content-Type")).exists(_.head.value==media)) response.as[String]
    else response.body.compile.to(Array).map { data =>
      if(!Set(303,406,415)(response.status.code) && !(download(path) && response.status.isSuccess)) {
        require(response.headers.get(CIString("Content-Type")).exists(_.toList.map(_.value)==List(media)))
        require(response.contentLength.forall(_==data.length))
      }
      project(path,req.method.name,response.status.code,data)
    }
  }
  def post(builder: HttpRequest.Builder,path: String,body: Option[String]): HttpRequest.Builder = {
    val req=builder.header("Accept",media)
    body match {
      case Some(value) => req.header("Content-Type",media).POST(HttpRequest.BodyPublishers.ofByteArray(bytes(path,value)))
      case None => req.POST(HttpRequest.BodyPublishers.noBody())
    }
  }
  def text(reply: HttpResponse[Array[Byte]]): String = project(reply.uri().getPath,reply.request().method(),reply.statusCode(),reply.body())
  def handler(path: String,method: String): HttpResponse.BodyHandler[String] = info => {
    val route=path.takeWhile(_!='?')
    val typed=info.headers().firstValue("Content-Type").orElse("")==media
    if(info.statusCode()==404 && !typed && !domain(route)) HttpResponse.BodySubscribers.ofString(UTF_8)
    else HttpResponse.BodySubscribers.mapping(HttpResponse.BodySubscribers.ofByteArray(),data => project(route,method,info.statusCode(),data))
  }
}
