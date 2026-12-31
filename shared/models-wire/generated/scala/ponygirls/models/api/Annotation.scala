import scala.util.Try
import io.circe.Decoder.{decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ponygirls.models.api {
  final case class Annotation(
    model: String,
    revision: String,
    policy: String,
    profileIdentity: Option[String]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = Annotation.baboonDomainVersion
    override def baboonDomainIdentifier: String = Annotation.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = Annotation.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = Annotation.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = Annotation.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = Annotation.baboonMinReaderVersions
  }
  
  object Annotation {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "ponygirls.models.api"
    def baboonTypeIdentifier: String = "ponygirls.models.api/:#Annotation"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[Annotation] = Annotation_JsonCodec.instance
    def codecUeba: BaboonBinCodec[Annotation] = Annotation_UEBACodec.instance
  }
  
  object Annotation_JsonCodec extends BaboonJsonCodec.BaseGenerated[Annotation, BaboonJsonCodec[Annotation]] {
    def encode(ctx: BaboonCodecContext, value: Annotation): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "model" -> Json.fromString(value.model),
        "revision" -> Json.fromString(value.revision),
        "policy" -> Json.fromString(value.policy),
        "profileIdentity" -> value.profileIdentity.map(v => Json.fromString(v)).getOrElse(Json.Null)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Annotation] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            model <- getField(jsonObject, "model").flatMap(v => decodeString(v.hcursor))
            revision <- getField(jsonObject, "revision").flatMap(v => decodeString(v.hcursor))
            policy <- getField(jsonObject, "policy").flatMap(v => decodeString(v.hcursor))
            profileIdentity <- getField(jsonObject, "profileIdentity").flatMap(v => decodeOption(decodeString)(v.hcursor))
          } yield Annotation(model,revision,policy,profileIdentity)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to Annotation: object expected"))
      }
    }
  
    def baboonDomainVersion: String = Annotation.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Annotation.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Annotation.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Annotation]] = Lazy(Annotation_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[Annotation]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[Annotation] = LazyInstance.value
  }
  
  
  object Annotation_UEBACodec extends BaboonBinCodec.BaseGenerated[Annotation, BaboonBinCodec[Annotation]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Annotation): Unit = {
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
              // model: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.model)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // revision: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.revision)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // policy: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.policy)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // profileIdentity: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.profileIdentity.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.profileIdentity.get)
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
        BaboonBinTools.writeString(writer, value.model)
        BaboonBinTools.writeString(writer, value.revision)
        BaboonBinTools.writeString(writer, value.policy)
        if (value.profileIdentity.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.profileIdentity.get)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Annotation] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          Annotation(
            model = _root_.ponygirls.wire.Ueba.string(wire),
            revision = _root_.ponygirls.wire.Ueba.string(wire),
            policy = _root_.ponygirls.wire.Ueba.string(wire),
            profileIdentity = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire)))
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // model: #str
      // revision: #str
      // policy: #str
      // profileIdentity: #opt[#str]
      4
    }
  
    def baboonDomainVersion: String = Annotation.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Annotation.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Annotation.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Annotation]] = Lazy(Annotation_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[Annotation]] = cachedLazyInstance
    override def instance: BaboonBinCodec[Annotation] = LazyInstance.value
  }
}