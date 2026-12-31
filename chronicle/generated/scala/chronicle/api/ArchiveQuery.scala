import scala.util.Try
import io.circe.Decoder.{decodeBoolean, decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package chronicle.api {
  final case class ArchiveQuery(
    expression: String,
    sort: ArchiveSort,
    direction: SortDirection,
    cursor: Option[String],
    limit: Int,
    preferRelevance: Boolean
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = ArchiveQuery.baboonDomainVersion
    override def baboonDomainIdentifier: String = ArchiveQuery.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = ArchiveQuery.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = ArchiveQuery.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = ArchiveQuery.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = ArchiveQuery.baboonMinReaderVersions
  }
  
  object ArchiveQuery {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#ArchiveQuery"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[ArchiveQuery] = ArchiveQuery_JsonCodec.instance
    def codecUeba: BaboonBinCodec[ArchiveQuery] = ArchiveQuery_UEBACodec.instance
  }
  
  object ArchiveQuery_JsonCodec extends BaboonJsonCodec.BaseGenerated[ArchiveQuery, BaboonJsonCodec[ArchiveQuery]] {
    def encode(ctx: BaboonCodecContext, value: ArchiveQuery): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "expression" -> Json.fromString(value.expression),
        "sort" -> ArchiveSort_JsonCodec.instance.encode(ctx, value.sort),
        "direction" -> SortDirection_JsonCodec.instance.encode(ctx, value.direction),
        "cursor" -> value.cursor.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "limit" -> Json.fromInt(value.limit),
        "preferRelevance" -> Json.fromBoolean(value.preferRelevance)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ArchiveQuery] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            expression <- getField(jsonObject, "expression").flatMap(v => decodeString(v.hcursor))
            sort <- getField(jsonObject, "sort").flatMap(v => ArchiveSort_JsonCodec.circeDecoder(v.hcursor))
            direction <- getField(jsonObject, "direction").flatMap(v => SortDirection_JsonCodec.circeDecoder(v.hcursor))
            cursor <- getField(jsonObject, "cursor").flatMap(v => decodeOption(decodeString)(v.hcursor))
            limit <- getField(jsonObject, "limit").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            preferRelevance <- getField(jsonObject, "preferRelevance").flatMap(v => decodeBoolean(v.hcursor))
          } yield ArchiveQuery(expression,sort,direction,cursor,limit,preferRelevance)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to ArchiveQuery: object expected"))
      }
    }
  
    def baboonDomainVersion: String = ArchiveQuery.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ArchiveQuery.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ArchiveQuery.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ArchiveQuery]] = Lazy(ArchiveQuery_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[ArchiveQuery]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[ArchiveQuery] = LazyInstance.value
  }
  
  
  object ArchiveQuery_UEBACodec extends BaboonBinCodec.BaseGenerated[ArchiveQuery, BaboonBinCodec[ArchiveQuery]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ArchiveQuery): Unit = {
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
              // expression: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.expression)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // sort: chronicle.api/:#ArchiveSort
              val before = writeMemoryStream.size()
              ArchiveSort_UEBACodec.instance.encode(ctx, fakeWriter, value.sort)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // direction: chronicle.api/:#SortDirection
              val before = writeMemoryStream.size()
              SortDirection_UEBACodec.instance.encode(ctx, fakeWriter, value.direction)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // cursor: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.cursor.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.cursor.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // limit: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.limit)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // preferRelevance: #bit
              val before = writeMemoryStream.size()
              fakeWriter.writeBoolean(value.preferRelevance)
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
        BaboonBinTools.writeString(writer, value.expression)
        ArchiveSort_UEBACodec.instance.encode(ctx, writer, value.sort)
        SortDirection_UEBACodec.instance.encode(ctx, writer, value.direction)
        if (value.cursor.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.cursor.get)
        }
        writer.writeInt(value.limit)
        writer.writeBoolean(value.preferRelevance)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ArchiveQuery] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          ArchiveQuery(
            expression = _root_.ponygirls.wire.Ueba.string(wire),
            sort = ArchiveSort_UEBACodec.instance.decode(ctx, wire).toTry.get,
            direction = SortDirection_UEBACodec.instance.decode(ctx, wire).toTry.get,
            cursor = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            limit = wire.readInt(),
            preferRelevance = _root_.ponygirls.wire.Ueba.flag(wire)
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // expression: #str
      // cursor: #opt[#str]
      2
    }
  
    def baboonDomainVersion: String = ArchiveQuery.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ArchiveQuery.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ArchiveQuery.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ArchiveQuery]] = Lazy(ArchiveQuery_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[ArchiveQuery]] = cachedLazyInstance
    override def instance: BaboonBinCodec[ArchiveQuery] = LazyInstance.value
  }
}