import scala.util.Try
import io.circe.Decoder.{decodeList, decodeString, decodeUUID}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream
import java.util.UUID

package chronicle.api {
  final case class PassageInfo(
    id: UUID,
    ordinal: Int,
    summary: String,
    tags: List[String],
    start: PassagePoint,
    `end`: PassagePoint,
    sourceBytes: Long,
    spanCount: Long,
    pieceCount: Long
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = PassageInfo.baboonDomainVersion
    override def baboonDomainIdentifier: String = PassageInfo.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = PassageInfo.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = PassageInfo.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = PassageInfo.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = PassageInfo.baboonMinReaderVersions
  }
  
  object PassageInfo {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#PassageInfo"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[PassageInfo] = PassageInfo_JsonCodec.instance
    def codecUeba: BaboonBinCodec[PassageInfo] = PassageInfo_UEBACodec.instance
  }
  
  object PassageInfo_JsonCodec extends BaboonJsonCodec.BaseGenerated[PassageInfo, BaboonJsonCodec[PassageInfo]] {
    def encode(ctx: BaboonCodecContext, value: PassageInfo): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "id" -> Json.fromString(value.id.toString()),
        "ordinal" -> Json.fromInt(value.ordinal),
        "summary" -> Json.fromString(value.summary),
        "tags" -> Json.fromValues(value.tags.map(e => Json.fromString(e))),
        "start" -> PassagePoint_JsonCodec.instance.encode(ctx, value.start),
        "end" -> PassagePoint_JsonCodec.instance.encode(ctx, value.`end`),
        "sourceBytes" -> Json.fromString(value.sourceBytes.toString),
        "spanCount" -> Json.fromString(value.spanCount.toString),
        "pieceCount" -> Json.fromString(value.pieceCount.toString)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, PassageInfo] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            id <- getField(jsonObject, "id").flatMap(v => decodeUUID(v.hcursor))
            ordinal <- getField(jsonObject, "ordinal").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            summary <- getField(jsonObject, "summary").flatMap(v => decodeString(v.hcursor))
            tags <- getField(jsonObject, "tags").flatMap(v => decodeList(decodeString)(v.hcursor))
            start <- getField(jsonObject, "start").flatMap(v => PassagePoint_JsonCodec.circeDecoder(v.hcursor))
            `end` <- getField(jsonObject, "end").flatMap(v => PassagePoint_JsonCodec.circeDecoder(v.hcursor))
            sourceBytes <- getField(jsonObject, "sourceBytes").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            spanCount <- getField(jsonObject, "spanCount").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            pieceCount <- getField(jsonObject, "pieceCount").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
          } yield PassageInfo(id,ordinal,summary,tags,start,`end`,sourceBytes,spanCount,pieceCount)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to PassageInfo: object expected"))
      }
    }
  
    def baboonDomainVersion: String = PassageInfo.baboonDomainVersion
    
    def baboonDomainIdentifier: String = PassageInfo.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = PassageInfo.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[PassageInfo]] = Lazy(PassageInfo_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[PassageInfo]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[PassageInfo] = LazyInstance.value
  }
  
  
  object PassageInfo_UEBACodec extends BaboonBinCodec.BaseGenerated[PassageInfo, BaboonBinCodec[PassageInfo]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: PassageInfo): Unit = {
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
              // id: #uid
              val before = writeMemoryStream.size()
              BaboonBinTools.writeUid(fakeWriter, value.id)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 16, "Invalid UEBA field length: " + length)
            }
            {
              // ordinal: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.ordinal)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // summary: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.summary)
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
              // start: chronicle.api/:#PassagePoint
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              PassagePoint_UEBACodec.instance.encode(ctx, fakeWriter, value.start)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // end: chronicle.api/:#PassagePoint
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              PassagePoint_UEBACodec.instance.encode(ctx, fakeWriter, value.`end`)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // sourceBytes: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.sourceBytes)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // spanCount: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.spanCount)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // pieceCount: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.pieceCount)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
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
        BaboonBinTools.writeUid(writer, value.id)
        writer.writeInt(value.ordinal)
        BaboonBinTools.writeString(writer, value.summary)
        writer.writeInt(value.tags.size)
        value.tags.foreach {
          i =>
            BaboonBinTools.writeString(writer, i)
        }
        PassagePoint_UEBACodec.instance.encode(ctx, writer, value.start)
        PassagePoint_UEBACodec.instance.encode(ctx, writer, value.`end`)
        writer.writeLong(value.sourceBytes)
        writer.writeLong(value.spanCount)
        writer.writeLong(value.pieceCount)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, PassageInfo] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          PassageInfo(
            id = BaboonBinTools.readUid(wire),
            ordinal = wire.readInt(),
            summary = _root_.ponygirls.wire.Ueba.string(wire),
            tags = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => _root_.ponygirls.wire.Ueba.string(wire)).toList,
            start = PassagePoint_UEBACodec.instance.decode(ctx, wire).toTry.get,
            `end` = PassagePoint_UEBACodec.instance.decode(ctx, wire).toTry.get,
            sourceBytes = wire.readLong(),
            spanCount = wire.readLong(),
            pieceCount = wire.readLong()
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // summary: #str
      // tags: #lst[#str]
      // start: chronicle.api/:#PassagePoint
      // end: chronicle.api/:#PassagePoint
      4
    }
  
    def baboonDomainVersion: String = PassageInfo.baboonDomainVersion
    
    def baboonDomainIdentifier: String = PassageInfo.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = PassageInfo.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[PassageInfo]] = Lazy(PassageInfo_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[PassageInfo]] = cachedLazyInstance
    override def instance: BaboonBinCodec[PassageInfo] = LazyInstance.value
  }
}