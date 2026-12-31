import scala.util.Try
import io.circe.Decoder.{decodeList, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package haystack.api {
  final case class Summary(
    key: String,
    project: String,
    item: String,
    revision: Int,
    title: String,
    docType: String,
    status: String,
    importance: String,
    humanAttention: String,
    tags: List[String],
    modifiedAt: String,
    modifiedBy: String
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = Summary.baboonDomainVersion
    override def baboonDomainIdentifier: String = Summary.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = Summary.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = Summary.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = Summary.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = Summary.baboonMinReaderVersions
  }
  
  object Summary {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "haystack.api"
    def baboonTypeIdentifier: String = "haystack.api/:#Summary"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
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
        "key" -> Json.fromString(value.key),
        "project" -> Json.fromString(value.project),
        "item" -> Json.fromString(value.item),
        "revision" -> Json.fromInt(value.revision),
        "title" -> Json.fromString(value.title),
        "docType" -> Json.fromString(value.docType),
        "status" -> Json.fromString(value.status),
        "importance" -> Json.fromString(value.importance),
        "humanAttention" -> Json.fromString(value.humanAttention),
        "tags" -> Json.fromValues(value.tags.map(e => Json.fromString(e))),
        "modifiedAt" -> Json.fromString(value.modifiedAt),
        "modifiedBy" -> Json.fromString(value.modifiedBy)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Summary] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            key <- getField(jsonObject, "key").flatMap(v => decodeString(v.hcursor))
            project <- getField(jsonObject, "project").flatMap(v => decodeString(v.hcursor))
            item <- getField(jsonObject, "item").flatMap(v => decodeString(v.hcursor))
            revision <- getField(jsonObject, "revision").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            title <- getField(jsonObject, "title").flatMap(v => decodeString(v.hcursor))
            docType <- getField(jsonObject, "docType").flatMap(v => decodeString(v.hcursor))
            status <- getField(jsonObject, "status").flatMap(v => decodeString(v.hcursor))
            importance <- getField(jsonObject, "importance").flatMap(v => decodeString(v.hcursor))
            humanAttention <- getField(jsonObject, "humanAttention").flatMap(v => decodeString(v.hcursor))
            tags <- getField(jsonObject, "tags").flatMap(v => decodeList(decodeString)(v.hcursor))
            modifiedAt <- getField(jsonObject, "modifiedAt").flatMap(v => decodeString(v.hcursor))
            modifiedBy <- getField(jsonObject, "modifiedBy").flatMap(v => decodeString(v.hcursor))
          } yield Summary(key,project,item,revision,title,docType,status,importance,humanAttention,tags,modifiedAt,modifiedBy)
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
              // key: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.key)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // project: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.project)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // item: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.item)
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
              // docType: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.docType)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // status: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.status)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // importance: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.importance)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // humanAttention: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.humanAttention)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // tags: #lst[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.tags.size)
              value.tags.foreach {
                i =>
                  BaboonBinTools.writeString(fakeWriter, i)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // modifiedAt: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.modifiedAt)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // modifiedBy: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.modifiedBy)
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
        BaboonBinTools.writeString(writer, value.key)
        BaboonBinTools.writeString(writer, value.project)
        BaboonBinTools.writeString(writer, value.item)
        writer.writeInt(value.revision)
        BaboonBinTools.writeString(writer, value.title)
        BaboonBinTools.writeString(writer, value.docType)
        BaboonBinTools.writeString(writer, value.status)
        BaboonBinTools.writeString(writer, value.importance)
        BaboonBinTools.writeString(writer, value.humanAttention)
        writer.writeInt(value.tags.size)
        value.tags.foreach {
          i =>
            BaboonBinTools.writeString(writer, i)
        }
        BaboonBinTools.writeString(writer, value.modifiedAt)
        BaboonBinTools.writeString(writer, value.modifiedBy)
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
            key = _root_.ponygirls.wire.Ueba.string(wire),
            project = _root_.ponygirls.wire.Ueba.string(wire),
            item = _root_.ponygirls.wire.Ueba.string(wire),
            revision = wire.readInt(),
            title = _root_.ponygirls.wire.Ueba.string(wire),
            docType = _root_.ponygirls.wire.Ueba.string(wire),
            status = _root_.ponygirls.wire.Ueba.string(wire),
            importance = _root_.ponygirls.wire.Ueba.string(wire),
            humanAttention = _root_.ponygirls.wire.Ueba.string(wire),
            tags = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => _root_.ponygirls.wire.Ueba.string(wire)).toList,
            modifiedAt = _root_.ponygirls.wire.Ueba.string(wire),
            modifiedBy = _root_.ponygirls.wire.Ueba.string(wire)
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // key: #str
      // project: #str
      // item: #str
      // title: #str
      // docType: #str
      // status: #str
      // importance: #str
      // humanAttention: #str
      // tags: #lst[#str]
      // modifiedAt: #str
      // modifiedBy: #str
      11
    }
  
    def baboonDomainVersion: String = Summary.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Summary.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Summary.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Summary]] = Lazy(Summary_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[Summary]] = cachedLazyInstance
    override def instance: BaboonBinCodec[Summary] = LazyInstance.value
  }
}