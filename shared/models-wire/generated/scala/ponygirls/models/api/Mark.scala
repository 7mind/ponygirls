import scala.util.Try
import io.circe.Decoder.decodeString
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ponygirls.models.api {
  final case class Mark(
    at: String,
    id: String
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = Mark.baboonDomainVersion
    override def baboonDomainIdentifier: String = Mark.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = Mark.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = Mark.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = Mark.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = Mark.baboonMinReaderVersions
  }
  
  object Mark {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "ponygirls.models.api"
    def baboonTypeIdentifier: String = "ponygirls.models.api/:#Mark"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[Mark] = Mark_JsonCodec.instance
    def codecUeba: BaboonBinCodec[Mark] = Mark_UEBACodec.instance
  }
  
  object Mark_JsonCodec extends BaboonJsonCodec.BaseGenerated[Mark, BaboonJsonCodec[Mark]] {
    def encode(ctx: BaboonCodecContext, value: Mark): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "at" -> Json.fromString(value.at),
        "id" -> Json.fromString(value.id)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Mark] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            at <- getField(jsonObject, "at").flatMap(v => decodeString(v.hcursor))
            id <- getField(jsonObject, "id").flatMap(v => decodeString(v.hcursor))
          } yield Mark(at,id)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to Mark: object expected"))
      }
    }
  
    def baboonDomainVersion: String = Mark.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Mark.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Mark.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Mark]] = Lazy(Mark_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[Mark]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[Mark] = LazyInstance.value
  }
  
  
  object Mark_UEBACodec extends BaboonBinCodec.BaseGenerated[Mark, BaboonBinCodec[Mark]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Mark): Unit = {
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
              // at: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.at)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // id: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.id)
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
        BaboonBinTools.writeString(writer, value.at)
        BaboonBinTools.writeString(writer, value.id)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Mark] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          Mark(
            at = _root_.ponygirls.wire.Ueba.string(wire),
            id = _root_.ponygirls.wire.Ueba.string(wire)
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // at: #str
      // id: #str
      2
    }
  
    def baboonDomainVersion: String = Mark.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Mark.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Mark.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Mark]] = Lazy(Mark_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[Mark]] = cachedLazyInstance
    override def instance: BaboonBinCodec[Mark] = LazyInstance.value
  }
}