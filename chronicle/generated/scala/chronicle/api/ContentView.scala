import scala.util.Try
import io.circe.Decoder.{decodeOption, decodeUUID}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream
import java.util.UUID

package chronicle.api {
  final case class ContentView(
    revision: Int,
    generationId: Option[UUID]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = ContentView.baboonDomainVersion
    override def baboonDomainIdentifier: String = ContentView.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = ContentView.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = ContentView.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = ContentView.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = ContentView.baboonMinReaderVersions
  }
  
  object ContentView {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#ContentView"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[ContentView] = ContentView_JsonCodec.instance
    def codecUeba: BaboonBinCodec[ContentView] = ContentView_UEBACodec.instance
  }
  
  object ContentView_JsonCodec extends BaboonJsonCodec.BaseGenerated[ContentView, BaboonJsonCodec[ContentView]] {
    def encode(ctx: BaboonCodecContext, value: ContentView): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "revision" -> Json.fromInt(value.revision),
        "generationId" -> value.generationId.map(v => Json.fromString(v.toString())).getOrElse(Json.Null)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ContentView] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            revision <- getField(jsonObject, "revision").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            generationId <- getField(jsonObject, "generationId").flatMap(v => decodeOption(decodeUUID)(v.hcursor))
          } yield ContentView(revision,generationId)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to ContentView: object expected"))
      }
    }
  
    def baboonDomainVersion: String = ContentView.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ContentView.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ContentView.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ContentView]] = Lazy(ContentView_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[ContentView]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[ContentView] = LazyInstance.value
  }
  
  
  object ContentView_UEBACodec extends BaboonBinCodec.BaseGenerated[ContentView, BaboonBinCodec[ContentView]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ContentView): Unit = {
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
              // revision: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.revision)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // generationId: #opt[#uid]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.generationId.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeUid(fakeWriter, value.generationId.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(Set(17, 1).contains(length), "Invalid UEBA field length: " + length)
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
        writer.writeInt(value.revision)
        if (value.generationId.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeUid(writer, value.generationId.get)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ContentView] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          ContentView(
            revision = wire.readInt(),
            generationId = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(BaboonBinTools.readUid(wire)))
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // generationId: #opt[#uid]
      1
    }
  
    def baboonDomainVersion: String = ContentView.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ContentView.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ContentView.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ContentView]] = Lazy(ContentView_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[ContentView]] = cachedLazyInstance
    override def instance: BaboonBinCodec[ContentView] = LazyInstance.value
  }
}