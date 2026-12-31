import scala.util.Try
import io.circe.Decoder.{decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ponygirls.models.api {
  final case class ManagementFailure(
    code: String,
    message: String,
    retryAfterSeconds: Option[Int]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = ManagementFailure.baboonDomainVersion
    override def baboonDomainIdentifier: String = ManagementFailure.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = ManagementFailure.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = ManagementFailure.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = ManagementFailure.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = ManagementFailure.baboonMinReaderVersions
  }
  
  object ManagementFailure {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "ponygirls.models.api"
    def baboonTypeIdentifier: String = "ponygirls.models.api/:#ManagementFailure"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[ManagementFailure] = ManagementFailure_JsonCodec.instance
    def codecUeba: BaboonBinCodec[ManagementFailure] = ManagementFailure_UEBACodec.instance
  }
  
  object ManagementFailure_JsonCodec extends BaboonJsonCodec.BaseGenerated[ManagementFailure, BaboonJsonCodec[ManagementFailure]] {
    def encode(ctx: BaboonCodecContext, value: ManagementFailure): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "code" -> Json.fromString(value.code),
        "message" -> Json.fromString(value.message),
        "retryAfterSeconds" -> value.retryAfterSeconds.map(v => Json.fromInt(v)).getOrElse(Json.Null)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ManagementFailure] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            code <- getField(jsonObject, "code").flatMap(v => decodeString(v.hcursor))
            message <- getField(jsonObject, "message").flatMap(v => decodeString(v.hcursor))
            retryAfterSeconds <- getField(jsonObject, "retryAfterSeconds").flatMap(v => decodeOption(BaboonJsonCodec.decodeInt)(v.hcursor))
          } yield ManagementFailure(code,message,retryAfterSeconds)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to ManagementFailure: object expected"))
      }
    }
  
    def baboonDomainVersion: String = ManagementFailure.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ManagementFailure.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ManagementFailure.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ManagementFailure]] = Lazy(ManagementFailure_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[ManagementFailure]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[ManagementFailure] = LazyInstance.value
  }
  
  
  object ManagementFailure_UEBACodec extends BaboonBinCodec.BaseGenerated[ManagementFailure, BaboonBinCodec[ManagementFailure]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ManagementFailure): Unit = {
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
              // code: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.code)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // message: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.message)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // retryAfterSeconds: #opt[#i32]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.retryAfterSeconds.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                fakeWriter.writeInt(value.retryAfterSeconds.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(Set(5, 1).contains(length), "Invalid UEBA field length: " + length)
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
        BaboonBinTools.writeString(writer, value.code)
        BaboonBinTools.writeString(writer, value.message)
        if (value.retryAfterSeconds.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          writer.writeInt(value.retryAfterSeconds.get)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ManagementFailure] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          ManagementFailure(
            code = _root_.ponygirls.wire.Ueba.string(wire),
            message = _root_.ponygirls.wire.Ueba.string(wire),
            retryAfterSeconds = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(wire.readInt()))
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // code: #str
      // message: #str
      // retryAfterSeconds: #opt[#i32]
      3
    }
  
    def baboonDomainVersion: String = ManagementFailure.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ManagementFailure.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ManagementFailure.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ManagementFailure]] = Lazy(ManagementFailure_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[ManagementFailure]] = cachedLazyInstance
    override def instance: BaboonBinCodec[ManagementFailure] = LazyInstance.value
  }
}