import scala.util.Try
import io.circe.Decoder.decodeString
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package rites.tools {
  final case class Replacement(
    oldText: String,
    newText: String
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = Replacement.baboonDomainVersion
    override def baboonDomainIdentifier: String = Replacement.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = Replacement.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = Replacement.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = Replacement.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = Replacement.baboonMinReaderVersions
  }
  
  object Replacement {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "rites.tools"
    def baboonTypeIdentifier: String = "rites.tools/:#Replacement"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[Replacement] = Replacement_JsonCodec.instance
    def codecUeba: BaboonBinCodec[Replacement] = Replacement_UEBACodec.instance
  }
  
  object Replacement_JsonCodec extends BaboonJsonCodec.BaseGenerated[Replacement, BaboonJsonCodec[Replacement]] {
    def encode(ctx: BaboonCodecContext, value: Replacement): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "oldText" -> Json.fromString(value.oldText),
        "newText" -> Json.fromString(value.newText)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Replacement] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            oldText <- getField(jsonObject, "oldText").flatMap(v => decodeString(v.hcursor))
            newText <- getField(jsonObject, "newText").flatMap(v => decodeString(v.hcursor))
          } yield Replacement(oldText,newText)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to Replacement: object expected"))
      }
    }
  
    def baboonDomainVersion: String = Replacement.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Replacement.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Replacement.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Replacement]] = Lazy(Replacement_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[Replacement]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[Replacement] = LazyInstance.value
  }
  
  
  object Replacement_UEBACodec extends BaboonBinCodec.BaseGenerated[Replacement, BaboonBinCodec[Replacement]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Replacement): Unit = {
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
              // oldText: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.oldText)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // newText: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.newText)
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
        BaboonBinTools.writeString(writer, value.oldText)
        BaboonBinTools.writeString(writer, value.newText)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Replacement] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          Replacement(
            oldText = _root_.ponygirls.wire.Ueba.string(wire),
            newText = _root_.ponygirls.wire.Ueba.string(wire)
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // oldText: #str
      // newText: #str
      2
    }
  
    def baboonDomainVersion: String = Replacement.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Replacement.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Replacement.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Replacement]] = Lazy(Replacement_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[Replacement]] = cachedLazyInstance
    override def instance: BaboonBinCodec[Replacement] = LazyInstance.value
  }
}