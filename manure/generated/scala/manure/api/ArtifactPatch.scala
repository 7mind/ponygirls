import scala.util.Try
import io.circe.Decoder.{decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package manure.api {
  final case class ArtifactPatch(
    name: Option[String],
    visibility: Option[Visibility],
    expiry: ExpiryChange
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = ArtifactPatch.baboonDomainVersion
    override def baboonDomainIdentifier: String = ArtifactPatch.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = ArtifactPatch.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = ArtifactPatch.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = ArtifactPatch.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = ArtifactPatch.baboonMinReaderVersions
  }
  
  object ArtifactPatch {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "manure.api"
    def baboonTypeIdentifier: String = "manure.api/:#ArtifactPatch"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[ArtifactPatch] = ArtifactPatch_JsonCodec.instance
    def codecUeba: BaboonBinCodec[ArtifactPatch] = ArtifactPatch_UEBACodec.instance
  }
  
  object ArtifactPatch_JsonCodec extends BaboonJsonCodec.BaseGenerated[ArtifactPatch, BaboonJsonCodec[ArtifactPatch]] {
    def encode(ctx: BaboonCodecContext, value: ArtifactPatch): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "name" -> value.name.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "visibility" -> value.visibility.map(v => Visibility_JsonCodec.instance.encode(ctx, v)).getOrElse(Json.Null),
        "expiry" -> ExpiryChange_JsonCodec.instance.encode(ctx, value.expiry)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ArtifactPatch] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            name <- getField(jsonObject, "name").flatMap(v => decodeOption(decodeString)(v.hcursor))
            visibility <- getField(jsonObject, "visibility").flatMap(v => decodeOption(Visibility_JsonCodec.circeDecoder)(v.hcursor))
            expiry <- getField(jsonObject, "expiry").flatMap(v => ExpiryChange_JsonCodec.circeDecoder(v.hcursor))
          } yield ArtifactPatch(name,visibility,expiry)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to ArtifactPatch: object expected"))
      }
    }
  
    def baboonDomainVersion: String = ArtifactPatch.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ArtifactPatch.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ArtifactPatch.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ArtifactPatch]] = Lazy(ArtifactPatch_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[ArtifactPatch]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[ArtifactPatch] = LazyInstance.value
  }
  
  
  object ArtifactPatch_UEBACodec extends BaboonBinCodec.BaseGenerated[ArtifactPatch, BaboonBinCodec[ArtifactPatch]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ArtifactPatch): Unit = {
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
              // name: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.name.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.name.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // visibility: #opt[manure.api/:#Visibility]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.visibility.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                Visibility_UEBACodec.instance.encode(ctx, fakeWriter, value.visibility.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(Set(2, 1).contains(length), "Invalid UEBA field length: " + length)
            }
            {
              // expiry: manure.api/:#ExpiryChange
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              ExpiryChange_UEBACodec.instance.encode(ctx, fakeWriter, value.expiry)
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
        if (value.name.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.name.get)
        }
        if (value.visibility.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          Visibility_UEBACodec.instance.encode(ctx, writer, value.visibility.get)
        }
        ExpiryChange_UEBACodec.instance.encode(ctx, writer, value.expiry)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ArtifactPatch] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          ArtifactPatch(
            name = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            visibility = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(Visibility_UEBACodec.instance.decode(ctx, wire).toTry.get)),
            expiry = ExpiryChange_UEBACodec.instance.decode(ctx, wire).toTry.get
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // name: #opt[#str]
      // visibility: #opt[manure.api/:#Visibility]
      // expiry: manure.api/:#ExpiryChange
      3
    }
  
    def baboonDomainVersion: String = ArtifactPatch.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ArtifactPatch.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ArtifactPatch.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ArtifactPatch]] = Lazy(ArtifactPatch_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[ArtifactPatch]] = cachedLazyInstance
    override def instance: BaboonBinCodec[ArtifactPatch] = LazyInstance.value
  }
}