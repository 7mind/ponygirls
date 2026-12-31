import scala.util.Try
import io.circe.Decoder.decodeString
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package chronicle.api {
  final case class McpToolDefinition(
    name: String,
    description: String,
    inputSchemaJson: String
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = McpToolDefinition.baboonDomainVersion
    override def baboonDomainIdentifier: String = McpToolDefinition.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = McpToolDefinition.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = McpToolDefinition.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = McpToolDefinition.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = McpToolDefinition.baboonMinReaderVersions
  }
  
  object McpToolDefinition {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#McpToolDefinition"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[McpToolDefinition] = McpToolDefinition_JsonCodec.instance
    def codecUeba: BaboonBinCodec[McpToolDefinition] = McpToolDefinition_UEBACodec.instance
  }
  
  object McpToolDefinition_JsonCodec extends BaboonJsonCodec.BaseGenerated[McpToolDefinition, BaboonJsonCodec[McpToolDefinition]] {
    def encode(ctx: BaboonCodecContext, value: McpToolDefinition): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "name" -> Json.fromString(value.name),
        "description" -> Json.fromString(value.description),
        "inputSchemaJson" -> Json.fromString(value.inputSchemaJson)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, McpToolDefinition] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            name <- getField(jsonObject, "name").flatMap(v => decodeString(v.hcursor))
            description <- getField(jsonObject, "description").flatMap(v => decodeString(v.hcursor))
            inputSchemaJson <- getField(jsonObject, "inputSchemaJson").flatMap(v => decodeString(v.hcursor))
          } yield McpToolDefinition(name,description,inputSchemaJson)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to McpToolDefinition: object expected"))
      }
    }
  
    def baboonDomainVersion: String = McpToolDefinition.baboonDomainVersion
    
    def baboonDomainIdentifier: String = McpToolDefinition.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = McpToolDefinition.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[McpToolDefinition]] = Lazy(McpToolDefinition_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[McpToolDefinition]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[McpToolDefinition] = LazyInstance.value
  }
  
  
  object McpToolDefinition_UEBACodec extends BaboonBinCodec.BaseGenerated[McpToolDefinition, BaboonBinCodec[McpToolDefinition]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: McpToolDefinition): Unit = {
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
              // name: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.name)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // description: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.description)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // inputSchemaJson: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.inputSchemaJson)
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
        BaboonBinTools.writeString(writer, value.name)
        BaboonBinTools.writeString(writer, value.description)
        BaboonBinTools.writeString(writer, value.inputSchemaJson)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, McpToolDefinition] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          McpToolDefinition(
            name = _root_.ponygirls.wire.Ueba.string(wire),
            description = _root_.ponygirls.wire.Ueba.string(wire),
            inputSchemaJson = _root_.ponygirls.wire.Ueba.string(wire)
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // name: #str
      // description: #str
      // inputSchemaJson: #str
      3
    }
  
    def baboonDomainVersion: String = McpToolDefinition.baboonDomainVersion
    
    def baboonDomainIdentifier: String = McpToolDefinition.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = McpToolDefinition.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[McpToolDefinition]] = Lazy(McpToolDefinition_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[McpToolDefinition]] = cachedLazyInstance
    override def instance: BaboonBinCodec[McpToolDefinition] = LazyInstance.value
  }
}