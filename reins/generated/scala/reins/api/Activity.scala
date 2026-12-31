import scala.util.Try
import io.circe.Decoder.decodeString
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package reins.api {
  final case class Activity(
    kind: String,
    text: String,
    at: String
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = Activity.baboonDomainVersion
    override def baboonDomainIdentifier: String = Activity.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = Activity.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = Activity.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = Activity.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = Activity.baboonMinReaderVersions
  }
  
  object Activity {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "reins.api"
    def baboonTypeIdentifier: String = "reins.api/:#Activity"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[Activity] = Activity_JsonCodec.instance
    def codecUeba: BaboonBinCodec[Activity] = Activity_UEBACodec.instance
  }
  
  object Activity_JsonCodec extends BaboonJsonCodec.BaseGenerated[Activity, BaboonJsonCodec[Activity]] {
    def encode(ctx: BaboonCodecContext, value: Activity): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "kind" -> Json.fromString(value.kind),
        "text" -> Json.fromString(value.text),
        "at" -> Json.fromString(value.at)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Activity] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            kind <- getField(jsonObject, "kind").flatMap(v => decodeString(v.hcursor))
            text <- getField(jsonObject, "text").flatMap(v => decodeString(v.hcursor))
            at <- getField(jsonObject, "at").flatMap(v => decodeString(v.hcursor))
          } yield Activity(kind,text,at)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to Activity: object expected"))
      }
    }
  
    def baboonDomainVersion: String = Activity.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Activity.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Activity.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Activity]] = Lazy(Activity_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[Activity]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[Activity] = LazyInstance.value
  }
  
  
  object Activity_UEBACodec extends BaboonBinCodec.BaseGenerated[Activity, BaboonBinCodec[Activity]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Activity): Unit = {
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
              // kind: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.kind)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // text: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.text)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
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
        BaboonBinTools.writeString(writer, value.kind)
        BaboonBinTools.writeString(writer, value.text)
        BaboonBinTools.writeString(writer, value.at)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Activity] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          Activity(
            kind = _root_.ponygirls.wire.Ueba.string(wire),
            text = _root_.ponygirls.wire.Ueba.string(wire),
            at = _root_.ponygirls.wire.Ueba.string(wire)
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // kind: #str
      // text: #str
      // at: #str
      3
    }
  
    def baboonDomainVersion: String = Activity.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Activity.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Activity.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Activity]] = Lazy(Activity_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[Activity]] = cachedLazyInstance
    override def instance: BaboonBinCodec[Activity] = LazyInstance.value
  }
}