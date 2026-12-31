import scala.util.Try
import io.circe.Decoder.decodeString
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package chronicle.api {
  final case class McpTestEvent(
    sequence: Long,
    observedAt: String,
    item: McpTestItem
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = McpTestEvent.baboonDomainVersion
    override def baboonDomainIdentifier: String = McpTestEvent.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = McpTestEvent.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = McpTestEvent.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = McpTestEvent.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = McpTestEvent.baboonMinReaderVersions
  }
  
  object McpTestEvent {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#McpTestEvent"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[McpTestEvent] = McpTestEvent_JsonCodec.instance
    def codecUeba: BaboonBinCodec[McpTestEvent] = McpTestEvent_UEBACodec.instance
  }
  
  object McpTestEvent_JsonCodec extends BaboonJsonCodec.BaseGenerated[McpTestEvent, BaboonJsonCodec[McpTestEvent]] {
    def encode(ctx: BaboonCodecContext, value: McpTestEvent): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "sequence" -> Json.fromString(value.sequence.toString),
        "observedAt" -> Json.fromString(value.observedAt),
        "item" -> McpTestItem_JsonCodec.instance.encode(ctx, value.item)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, McpTestEvent] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            sequence <- getField(jsonObject, "sequence").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            observedAt <- getField(jsonObject, "observedAt").flatMap(v => decodeString(v.hcursor))
            item <- getField(jsonObject, "item").flatMap(v => McpTestItem_JsonCodec.circeDecoder(v.hcursor))
          } yield McpTestEvent(sequence,observedAt,item)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to McpTestEvent: object expected"))
      }
    }
  
    def baboonDomainVersion: String = McpTestEvent.baboonDomainVersion
    
    def baboonDomainIdentifier: String = McpTestEvent.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = McpTestEvent.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[McpTestEvent]] = Lazy(McpTestEvent_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[McpTestEvent]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[McpTestEvent] = LazyInstance.value
  }
  
  
  object McpTestEvent_UEBACodec extends BaboonBinCodec.BaseGenerated[McpTestEvent, BaboonBinCodec[McpTestEvent]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: McpTestEvent): Unit = {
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
              // sequence: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.sequence)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // observedAt: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.observedAt)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // item: chronicle.api/:#McpTestItem
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              McpTestItem_UEBACodec.instance.encode(ctx, fakeWriter, value.item)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 2, "Invalid UEBA field length: " + length)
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
        writer.writeLong(value.sequence)
        BaboonBinTools.writeString(writer, value.observedAt)
        McpTestItem_UEBACodec.instance.encode(ctx, writer, value.item)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, McpTestEvent] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          McpTestEvent(
            sequence = wire.readLong(),
            observedAt = _root_.ponygirls.wire.Ueba.string(wire),
            item = McpTestItem_UEBACodec.instance.decode(ctx, wire).toTry.get
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // observedAt: #str
      // item: chronicle.api/:#McpTestItem
      2
    }
  
    def baboonDomainVersion: String = McpTestEvent.baboonDomainVersion
    
    def baboonDomainIdentifier: String = McpTestEvent.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = McpTestEvent.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[McpTestEvent]] = Lazy(McpTestEvent_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[McpTestEvent]] = cachedLazyInstance
    override def instance: BaboonBinCodec[McpTestEvent] = LazyInstance.value
  }
}