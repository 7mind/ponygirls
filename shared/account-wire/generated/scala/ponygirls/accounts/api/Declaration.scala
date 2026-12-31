import scala.util.Try
import io.circe.Decoder.{decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ponygirls.accounts.api {
  final case class Declaration(
    provider: String,
    subject: String,
    scope: Option[String]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = Declaration.baboonDomainVersion
    override def baboonDomainIdentifier: String = Declaration.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = Declaration.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = Declaration.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = Declaration.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = Declaration.baboonMinReaderVersions
  }
  
  object Declaration {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "ponygirls.accounts.api"
    def baboonTypeIdentifier: String = "ponygirls.accounts.api/:#Declaration"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[Declaration] = Declaration_JsonCodec.instance
    def codecUeba: BaboonBinCodec[Declaration] = Declaration_UEBACodec.instance
  }
  
  object Declaration_JsonCodec extends BaboonJsonCodec.BaseGenerated[Declaration, BaboonJsonCodec[Declaration]] {
    def encode(ctx: BaboonCodecContext, value: Declaration): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "provider" -> Json.fromString(value.provider),
        "subject" -> Json.fromString(value.subject),
        "scope" -> value.scope.map(v => Json.fromString(v)).getOrElse(Json.Null)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Declaration] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            provider <- getField(jsonObject, "provider").flatMap(v => decodeString(v.hcursor))
            subject <- getField(jsonObject, "subject").flatMap(v => decodeString(v.hcursor))
            scope <- getField(jsonObject, "scope").flatMap(v => decodeOption(decodeString)(v.hcursor))
          } yield Declaration(provider,subject,scope)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to Declaration: object expected"))
      }
    }
  
    def baboonDomainVersion: String = Declaration.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Declaration.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Declaration.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Declaration]] = Lazy(Declaration_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[Declaration]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[Declaration] = LazyInstance.value
  }
  
  
  object Declaration_UEBACodec extends BaboonBinCodec.BaseGenerated[Declaration, BaboonBinCodec[Declaration]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Declaration): Unit = {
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
              // provider: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.provider)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // subject: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.subject)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // scope: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.scope.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.scope.get)
              }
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
        BaboonBinTools.writeString(writer, value.provider)
        BaboonBinTools.writeString(writer, value.subject)
        if (value.scope.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.scope.get)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Declaration] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          Declaration(
            provider = _root_.ponygirls.wire.Ueba.string(wire),
            subject = _root_.ponygirls.wire.Ueba.string(wire),
            scope = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire)))
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // provider: #str
      // subject: #str
      // scope: #opt[#str]
      3
    }
  
    def baboonDomainVersion: String = Declaration.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Declaration.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Declaration.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Declaration]] = Lazy(Declaration_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[Declaration]] = cachedLazyInstance
    override def instance: BaboonBinCodec[Declaration] = LazyInstance.value
  }
}