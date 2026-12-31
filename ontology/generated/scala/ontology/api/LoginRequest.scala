import scala.util.Try
import io.circe.Decoder.decodeString
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ontology.api {
  final case class LoginRequest(
    token: String
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = LoginRequest.baboonDomainVersion
    override def baboonDomainIdentifier: String = LoginRequest.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = LoginRequest.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = LoginRequest.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = LoginRequest.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = LoginRequest.baboonMinReaderVersions
  }
  
  object LoginRequest {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "ontology.api"
    def baboonTypeIdentifier: String = "ontology.api/:#LoginRequest"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[LoginRequest] = LoginRequest_JsonCodec.instance
    def codecUeba: BaboonBinCodec[LoginRequest] = LoginRequest_UEBACodec.instance
  }
  
  object LoginRequest_JsonCodec extends BaboonJsonCodec.BaseGenerated[LoginRequest, BaboonJsonCodec[LoginRequest]] {
    def encode(ctx: BaboonCodecContext, value: LoginRequest): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "token" -> Json.fromString(value.token)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, LoginRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            token <- getField(jsonObject, "token").flatMap(v => decodeString(v.hcursor))
          } yield LoginRequest(token)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to LoginRequest: object expected"))
      }
    }
  
    def baboonDomainVersion: String = LoginRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = LoginRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = LoginRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[LoginRequest]] = Lazy(LoginRequest_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[LoginRequest]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[LoginRequest] = LazyInstance.value
  }
  
  
  object LoginRequest_UEBACodec extends BaboonBinCodec.BaseGenerated[LoginRequest, BaboonBinCodec[LoginRequest]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: LoginRequest): Unit = {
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
              // token: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.token)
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
        BaboonBinTools.writeString(writer, value.token)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, LoginRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          LoginRequest(
            token = _root_.ponygirls.wire.Ueba.string(wire)
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // token: #str
      1
    }
  
    def baboonDomainVersion: String = LoginRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = LoginRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = LoginRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[LoginRequest]] = Lazy(LoginRequest_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[LoginRequest]] = cachedLazyInstance
    override def instance: BaboonBinCodec[LoginRequest] = LazyInstance.value
  }
}