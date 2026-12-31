import scala.util.Try
import io.circe.Decoder.decodeString
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package reins.api {
  final case class Summary(
    id: String,
    revision: Int,
    status: ItemStatus,
    title: String,
    updatedAt: String,
    sessionId: String,
    createdAt: String
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = Summary.baboonDomainVersion
    override def baboonDomainIdentifier: String = Summary.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = Summary.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = Summary.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = Summary.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = Summary.baboonMinReaderVersions
  }
  
  object Summary {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "reins.api"
    def baboonTypeIdentifier: String = "reins.api/:#Summary"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[Summary] = Summary_JsonCodec.instance
    def codecUeba: BaboonBinCodec[Summary] = Summary_UEBACodec.instance
  }
  
  object Summary_JsonCodec extends BaboonJsonCodec.BaseGenerated[Summary, BaboonJsonCodec[Summary]] {
    def encode(ctx: BaboonCodecContext, value: Summary): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "id" -> Json.fromString(value.id),
        "revision" -> Json.fromInt(value.revision),
        "status" -> ItemStatus_JsonCodec.instance.encode(ctx, value.status),
        "title" -> Json.fromString(value.title),
        "updatedAt" -> Json.fromString(value.updatedAt),
        "sessionId" -> Json.fromString(value.sessionId),
        "createdAt" -> Json.fromString(value.createdAt)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Summary] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            id <- getField(jsonObject, "id").flatMap(v => decodeString(v.hcursor))
            revision <- getField(jsonObject, "revision").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            status <- getField(jsonObject, "status").flatMap(v => ItemStatus_JsonCodec.circeDecoder(v.hcursor))
            title <- getField(jsonObject, "title").flatMap(v => decodeString(v.hcursor))
            updatedAt <- getField(jsonObject, "updatedAt").flatMap(v => decodeString(v.hcursor))
            sessionId <- getField(jsonObject, "sessionId").flatMap(v => decodeString(v.hcursor))
            createdAt <- getField(jsonObject, "createdAt").flatMap(v => decodeString(v.hcursor))
          } yield Summary(id,revision,status,title,updatedAt,sessionId,createdAt)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to Summary: object expected"))
      }
    }
  
    def baboonDomainVersion: String = Summary.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Summary.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Summary.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Summary]] = Lazy(Summary_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[Summary]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[Summary] = LazyInstance.value
  }
  
  
  object Summary_UEBACodec extends BaboonBinCodec.BaseGenerated[Summary, BaboonBinCodec[Summary]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Summary): Unit = {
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
            {
              // revision: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.revision)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // status: reins.api/:#ItemStatus
              val before = writeMemoryStream.size()
              ItemStatus_UEBACodec.instance.encode(ctx, fakeWriter, value.status)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // title: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.title)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // updatedAt: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.updatedAt)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // sessionId: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.sessionId)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // createdAt: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.createdAt)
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
        BaboonBinTools.writeString(writer, value.id)
        writer.writeInt(value.revision)
        ItemStatus_UEBACodec.instance.encode(ctx, writer, value.status)
        BaboonBinTools.writeString(writer, value.title)
        BaboonBinTools.writeString(writer, value.updatedAt)
        BaboonBinTools.writeString(writer, value.sessionId)
        BaboonBinTools.writeString(writer, value.createdAt)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Summary] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          Summary(
            id = _root_.ponygirls.wire.Ueba.string(wire),
            revision = wire.readInt(),
            status = ItemStatus_UEBACodec.instance.decode(ctx, wire).toTry.get,
            title = _root_.ponygirls.wire.Ueba.string(wire),
            updatedAt = _root_.ponygirls.wire.Ueba.string(wire),
            sessionId = _root_.ponygirls.wire.Ueba.string(wire),
            createdAt = _root_.ponygirls.wire.Ueba.string(wire)
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // id: #str
      // title: #str
      // updatedAt: #str
      // sessionId: #str
      // createdAt: #str
      5
    }
  
    def baboonDomainVersion: String = Summary.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Summary.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Summary.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Summary]] = Lazy(Summary_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[Summary]] = cachedLazyInstance
    override def instance: BaboonBinCodec[Summary] = LazyInstance.value
  }
}