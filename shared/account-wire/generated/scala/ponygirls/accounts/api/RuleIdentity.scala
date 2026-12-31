import scala.util.Try
import io.circe.Decoder.{decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ponygirls.accounts.api {
  final case class RuleIdentity(
    subject: String,
    scope: Option[String]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = RuleIdentity.baboonDomainVersion
    override def baboonDomainIdentifier: String = RuleIdentity.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = RuleIdentity.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = RuleIdentity.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = RuleIdentity.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = RuleIdentity.baboonMinReaderVersions
  }
  
  object RuleIdentity {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "ponygirls.accounts.api"
    def baboonTypeIdentifier: String = "ponygirls.accounts.api/:#RuleIdentity"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[RuleIdentity] = RuleIdentity_JsonCodec.instance
    def codecUeba: BaboonBinCodec[RuleIdentity] = RuleIdentity_UEBACodec.instance
  }
  
  object RuleIdentity_JsonCodec extends BaboonJsonCodec.BaseGenerated[RuleIdentity, BaboonJsonCodec[RuleIdentity]] {
    def encode(ctx: BaboonCodecContext, value: RuleIdentity): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "subject" -> Json.fromString(value.subject),
        "scope" -> value.scope.map(v => Json.fromString(v)).getOrElse(Json.Null)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, RuleIdentity] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            subject <- getField(jsonObject, "subject").flatMap(v => decodeString(v.hcursor))
            scope <- getField(jsonObject, "scope").flatMap(v => decodeOption(decodeString)(v.hcursor))
          } yield RuleIdentity(subject,scope)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to RuleIdentity: object expected"))
      }
    }
  
    def baboonDomainVersion: String = RuleIdentity.baboonDomainVersion
    
    def baboonDomainIdentifier: String = RuleIdentity.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = RuleIdentity.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[RuleIdentity]] = Lazy(RuleIdentity_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[RuleIdentity]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[RuleIdentity] = LazyInstance.value
  }
  
  
  object RuleIdentity_UEBACodec extends BaboonBinCodec.BaseGenerated[RuleIdentity, BaboonBinCodec[RuleIdentity]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: RuleIdentity): Unit = {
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
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, RuleIdentity] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          RuleIdentity(
            subject = _root_.ponygirls.wire.Ueba.string(wire),
            scope = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire)))
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // subject: #str
      // scope: #opt[#str]
      2
    }
  
    def baboonDomainVersion: String = RuleIdentity.baboonDomainVersion
    
    def baboonDomainIdentifier: String = RuleIdentity.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = RuleIdentity.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[RuleIdentity]] = Lazy(RuleIdentity_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[RuleIdentity]] = cachedLazyInstance
    override def instance: BaboonBinCodec[RuleIdentity] = LazyInstance.value
  }
}