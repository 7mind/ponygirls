import scala.util.Try
import io.circe.Decoder.{decodeList, decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package blabber.api {
  final case class PostRequest(
    room: String,
    sessionKey: String,
    to: List[String],
    body: String,
    replyTo: Option[Int],
    requestId: String
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = PostRequest.baboonDomainVersion
    override def baboonDomainIdentifier: String = PostRequest.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = PostRequest.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = PostRequest.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = PostRequest.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = PostRequest.baboonMinReaderVersions
  }
  
  object PostRequest {
    def baboonDomainVersion: String = "0.2.0"
    def baboonDomainIdentifier: String = "blabber.api"
    def baboonTypeIdentifier: String = "blabber.api/:#PostRequest"
    private lazy val _baboonSameInVersions: List[String] = List("0.2.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.2.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.2.0", "prefix-compact" -> "0.2.0", "prefix-any-mode" -> "0.2.0", "identical" -> "0.2.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[PostRequest] = PostRequest_JsonCodec.instance
    def codecUeba: BaboonBinCodec[PostRequest] = PostRequest_UEBACodec.instance
  }
  
  object PostRequest_JsonCodec extends BaboonJsonCodec.BaseGenerated[PostRequest, BaboonJsonCodec[PostRequest]] {
    def encode(ctx: BaboonCodecContext, value: PostRequest): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "room" -> Json.fromString(value.room),
        "sessionKey" -> Json.fromString(value.sessionKey),
        "to" -> Json.fromValues(value.to.map(e => Json.fromString(e))),
        "body" -> Json.fromString(value.body),
        "replyTo" -> value.replyTo.map(v => Json.fromInt(v)).getOrElse(Json.Null),
        "requestId" -> Json.fromString(value.requestId)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, PostRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            room <- getField(jsonObject, "room").flatMap(v => decodeString(v.hcursor))
            sessionKey <- getField(jsonObject, "sessionKey").flatMap(v => decodeString(v.hcursor))
            to <- getField(jsonObject, "to").flatMap(v => decodeList(decodeString)(v.hcursor))
            body <- getField(jsonObject, "body").flatMap(v => decodeString(v.hcursor))
            replyTo <- getField(jsonObject, "replyTo").flatMap(v => decodeOption(BaboonJsonCodec.decodeInt)(v.hcursor))
            requestId <- getField(jsonObject, "requestId").flatMap(v => decodeString(v.hcursor))
          } yield PostRequest(room,sessionKey,to,body,replyTo,requestId)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to PostRequest: object expected"))
      }
    }
  
    def baboonDomainVersion: String = PostRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = PostRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = PostRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[PostRequest]] = Lazy(PostRequest_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[PostRequest]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[PostRequest] = LazyInstance.value
  }
  
  
  object PostRequest_UEBACodec extends BaboonBinCodec.BaseGenerated[PostRequest, BaboonBinCodec[PostRequest]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: PostRequest): Unit = {
      if (this ne LazyInstance.value) {
        LazyInstance.value.encode(ctx, writer, value)
        return
      }
      
      var header: Byte = 0b0000000;
      
      if (ctx.useIndices) {
        header = (header | 0b0000001).toByte
        writer.writeByte(header.toInt)
        val writeMemoryStream = new ByteArrayOutputStream()
        try  {
          val fakeWriter = new LEDataOutputStream(writeMemoryStream)
          try {
            {
              // room: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.room)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // sessionKey: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.sessionKey)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // to: #lst[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.to.size)
              value.to.foreach {
                i =>
                  BaboonBinTools.writeString(fakeWriter, i)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // body: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.body)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // replyTo: #opt[#i32]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.replyTo.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                fakeWriter.writeInt(value.replyTo.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(Set(5, 1).contains(length), "Invalid UEBA field length: " + length)
            }
            {
              // requestId: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.requestId)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
          } finally {
            fakeWriter.close()
          }
          writeMemoryStream.flush()
          writer.write(writeMemoryStream.toByteArray)
        } finally {
            writeMemoryStream.close()
        }
      } else {
        writer.writeByte(header.toInt)
        BaboonBinTools.writeString(writer, value.room)
        BaboonBinTools.writeString(writer, value.sessionKey)
        writer.writeInt(value.to.size)
        value.to.foreach {
          i =>
            BaboonBinTools.writeString(writer, i)
        }
        BaboonBinTools.writeString(writer, value.body)
        if (value.replyTo.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          writer.writeInt(value.replyTo.get)
        }
        BaboonBinTools.writeString(writer, value.requestId)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, PostRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          PostRequest(
            room = _root_.ponygirls.wire.Ueba.string(wire),
            sessionKey = _root_.ponygirls.wire.Ueba.string(wire),
            to = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => _root_.ponygirls.wire.Ueba.string(wire)).toList,
            body = _root_.ponygirls.wire.Ueba.string(wire),
            replyTo = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(wire.readInt())),
            requestId = _root_.ponygirls.wire.Ueba.string(wire)
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // room: #str
      // sessionKey: #str
      // to: #lst[#str]
      // body: #str
      // replyTo: #opt[#i32]
      // requestId: #str
      6
    }
  
    def baboonDomainVersion: String = PostRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = PostRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = PostRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[PostRequest]] = Lazy(PostRequest_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[PostRequest]] = cachedLazyInstance
    override def instance: BaboonBinCodec[PostRequest] = LazyInstance.value
  }
}