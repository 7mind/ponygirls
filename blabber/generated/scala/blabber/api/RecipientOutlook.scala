import scala.util.Try
import io.circe.Decoder.decodeString
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package blabber.api {
  final case class RecipientOutlook(
    handle: String,
    outlook: Outlook
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = RecipientOutlook.baboonDomainVersion
    override def baboonDomainIdentifier: String = RecipientOutlook.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = RecipientOutlook.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = RecipientOutlook.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = RecipientOutlook.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = RecipientOutlook.baboonMinReaderVersions
  }
  
  object RecipientOutlook {
    def baboonDomainVersion: String = "0.2.0"
    def baboonDomainIdentifier: String = "blabber.api"
    def baboonTypeIdentifier: String = "blabber.api/:#RecipientOutlook"
    private lazy val _baboonSameInVersions: List[String] = List("0.2.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.2.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.2.0", "prefix-compact" -> "0.2.0", "prefix-any-mode" -> "0.2.0", "identical" -> "0.2.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[RecipientOutlook] = RecipientOutlook_JsonCodec.instance
    def codecUeba: BaboonBinCodec[RecipientOutlook] = RecipientOutlook_UEBACodec.instance
  }
  
  object RecipientOutlook_JsonCodec extends BaboonJsonCodec.BaseGenerated[RecipientOutlook, BaboonJsonCodec[RecipientOutlook]] {
    def encode(ctx: BaboonCodecContext, value: RecipientOutlook): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "handle" -> Json.fromString(value.handle),
        "outlook" -> Outlook_JsonCodec.instance.encode(ctx, value.outlook)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, RecipientOutlook] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            handle <- getField(jsonObject, "handle").flatMap(v => decodeString(v.hcursor))
            outlook <- getField(jsonObject, "outlook").flatMap(v => Outlook_JsonCodec.circeDecoder(v.hcursor))
          } yield RecipientOutlook(handle,outlook)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to RecipientOutlook: object expected"))
      }
    }
  
    def baboonDomainVersion: String = RecipientOutlook.baboonDomainVersion
    
    def baboonDomainIdentifier: String = RecipientOutlook.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = RecipientOutlook.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[RecipientOutlook]] = Lazy(RecipientOutlook_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[RecipientOutlook]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[RecipientOutlook] = LazyInstance.value
  }
  
  
  object RecipientOutlook_UEBACodec extends BaboonBinCodec.BaseGenerated[RecipientOutlook, BaboonBinCodec[RecipientOutlook]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: RecipientOutlook): Unit = {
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
              // handle: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.handle)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // outlook: blabber.api/:#Outlook
              val before = writeMemoryStream.size()
              Outlook_UEBACodec.instance.encode(ctx, fakeWriter, value.outlook)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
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
        BaboonBinTools.writeString(writer, value.handle)
        Outlook_UEBACodec.instance.encode(ctx, writer, value.outlook)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, RecipientOutlook] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          RecipientOutlook(
            handle = _root_.ponygirls.wire.Ueba.string(wire),
            outlook = Outlook_UEBACodec.instance.decode(ctx, wire).toTry.get
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // handle: #str
      1
    }
  
    def baboonDomainVersion: String = RecipientOutlook.baboonDomainVersion
    
    def baboonDomainIdentifier: String = RecipientOutlook.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = RecipientOutlook.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[RecipientOutlook]] = Lazy(RecipientOutlook_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[RecipientOutlook]] = cachedLazyInstance
    override def instance: BaboonBinCodec[RecipientOutlook] = LazyInstance.value
  }
}