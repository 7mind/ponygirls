import scala.util.Try
import io.circe.Decoder.decodeString
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ponygirls.accounts.api {
  final case class IssueResetRequest(
    currentPassword: String
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = IssueResetRequest.baboonDomainVersion
    override def baboonDomainIdentifier: String = IssueResetRequest.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = IssueResetRequest.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = IssueResetRequest.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = IssueResetRequest.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = IssueResetRequest.baboonMinReaderVersions
  }
  
  object IssueResetRequest {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "ponygirls.accounts.api"
    def baboonTypeIdentifier: String = "ponygirls.accounts.api/:#IssueResetRequest"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[IssueResetRequest] = IssueResetRequest_JsonCodec.instance
    def codecUeba: BaboonBinCodec[IssueResetRequest] = IssueResetRequest_UEBACodec.instance
  }
  
  object IssueResetRequest_JsonCodec extends BaboonJsonCodec.BaseGenerated[IssueResetRequest, BaboonJsonCodec[IssueResetRequest]] {
    def encode(ctx: BaboonCodecContext, value: IssueResetRequest): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "currentPassword" -> Json.fromString(value.currentPassword)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, IssueResetRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            currentPassword <- getField(jsonObject, "currentPassword").flatMap(v => decodeString(v.hcursor))
          } yield IssueResetRequest(currentPassword)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to IssueResetRequest: object expected"))
      }
    }
  
    def baboonDomainVersion: String = IssueResetRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = IssueResetRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = IssueResetRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[IssueResetRequest]] = Lazy(IssueResetRequest_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[IssueResetRequest]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[IssueResetRequest] = LazyInstance.value
  }
  
  
  object IssueResetRequest_UEBACodec extends BaboonBinCodec.BaseGenerated[IssueResetRequest, BaboonBinCodec[IssueResetRequest]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: IssueResetRequest): Unit = {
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
              // currentPassword: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.currentPassword)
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
        BaboonBinTools.writeString(writer, value.currentPassword)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, IssueResetRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          IssueResetRequest(
            currentPassword = _root_.ponygirls.wire.Ueba.string(wire)
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // currentPassword: #str
      1
    }
  
    def baboonDomainVersion: String = IssueResetRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = IssueResetRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = IssueResetRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[IssueResetRequest]] = Lazy(IssueResetRequest_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[IssueResetRequest]] = cachedLazyInstance
    override def instance: BaboonBinCodec[IssueResetRequest] = LazyInstance.value
  }
}