import scala.util.Try
import io.circe.Decoder.decodeString
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ponygirls.accounts.api {
  final case class InviteRequest(
    username: String
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = InviteRequest.baboonDomainVersion
    override def baboonDomainIdentifier: String = InviteRequest.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = InviteRequest.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = InviteRequest.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = InviteRequest.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = InviteRequest.baboonMinReaderVersions
  }
  
  object InviteRequest {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "ponygirls.accounts.api"
    def baboonTypeIdentifier: String = "ponygirls.accounts.api/:#InviteRequest"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[InviteRequest] = InviteRequest_JsonCodec.instance
    def codecUeba: BaboonBinCodec[InviteRequest] = InviteRequest_UEBACodec.instance
  }
  
  object InviteRequest_JsonCodec extends BaboonJsonCodec.BaseGenerated[InviteRequest, BaboonJsonCodec[InviteRequest]] {
    def encode(ctx: BaboonCodecContext, value: InviteRequest): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "username" -> Json.fromString(value.username)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, InviteRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            username <- getField(jsonObject, "username").flatMap(v => decodeString(v.hcursor))
          } yield InviteRequest(username)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to InviteRequest: object expected"))
      }
    }
  
    def baboonDomainVersion: String = InviteRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = InviteRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = InviteRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[InviteRequest]] = Lazy(InviteRequest_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[InviteRequest]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[InviteRequest] = LazyInstance.value
  }
  
  
  object InviteRequest_UEBACodec extends BaboonBinCodec.BaseGenerated[InviteRequest, BaboonBinCodec[InviteRequest]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: InviteRequest): Unit = {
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
              // username: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.username)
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
        BaboonBinTools.writeString(writer, value.username)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, InviteRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          InviteRequest(
            username = _root_.ponygirls.wire.Ueba.string(wire)
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // username: #str
      1
    }
  
    def baboonDomainVersion: String = InviteRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = InviteRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = InviteRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[InviteRequest]] = Lazy(InviteRequest_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[InviteRequest]] = cachedLazyInstance
    override def instance: BaboonBinCodec[InviteRequest] = LazyInstance.value
  }
}