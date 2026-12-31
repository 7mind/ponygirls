import scala.util.Try
import io.circe.Decoder.{decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package chronicle.api {
  final case class ActivityQuery(
    expression: String,
    sort: ActivityCollectorSort,
    direction: SortDirection,
    cursor: Option[String],
    limit: Int
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = ActivityQuery.baboonDomainVersion
    override def baboonDomainIdentifier: String = ActivityQuery.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = ActivityQuery.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = ActivityQuery.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = ActivityQuery.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = ActivityQuery.baboonMinReaderVersions
  }
  
  object ActivityQuery {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#ActivityQuery"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[ActivityQuery] = ActivityQuery_JsonCodec.instance
    def codecUeba: BaboonBinCodec[ActivityQuery] = ActivityQuery_UEBACodec.instance
  }
  
  object ActivityQuery_JsonCodec extends BaboonJsonCodec.BaseGenerated[ActivityQuery, BaboonJsonCodec[ActivityQuery]] {
    def encode(ctx: BaboonCodecContext, value: ActivityQuery): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "expression" -> Json.fromString(value.expression),
        "sort" -> ActivityCollectorSort_JsonCodec.instance.encode(ctx, value.sort),
        "direction" -> SortDirection_JsonCodec.instance.encode(ctx, value.direction),
        "cursor" -> value.cursor.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "limit" -> Json.fromInt(value.limit)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ActivityQuery] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            expression <- getField(jsonObject, "expression").flatMap(v => decodeString(v.hcursor))
            sort <- getField(jsonObject, "sort").flatMap(v => ActivityCollectorSort_JsonCodec.circeDecoder(v.hcursor))
            direction <- getField(jsonObject, "direction").flatMap(v => SortDirection_JsonCodec.circeDecoder(v.hcursor))
            cursor <- getField(jsonObject, "cursor").flatMap(v => decodeOption(decodeString)(v.hcursor))
            limit <- getField(jsonObject, "limit").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
          } yield ActivityQuery(expression,sort,direction,cursor,limit)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to ActivityQuery: object expected"))
      }
    }
  
    def baboonDomainVersion: String = ActivityQuery.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ActivityQuery.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ActivityQuery.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ActivityQuery]] = Lazy(ActivityQuery_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[ActivityQuery]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[ActivityQuery] = LazyInstance.value
  }
  
  
  object ActivityQuery_UEBACodec extends BaboonBinCodec.BaseGenerated[ActivityQuery, BaboonBinCodec[ActivityQuery]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ActivityQuery): Unit = {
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
              // sort: chronicle.api/:#ActivityCollectorSort
              val before = writeMemoryStream.size()
              ActivityCollectorSort_UEBACodec.instance.encode(ctx, fakeWriter, value.sort)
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
        ActivityCollectorSort_UEBACodec.instance.encode(ctx, writer, value.sort)
        SortDirection_UEBACodec.instance.encode(ctx, writer, value.direction)
        if (value.cursor.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.cursor.get)
        }
        writer.writeInt(value.limit)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ActivityQuery] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          ActivityQuery(
            expression = _root_.ponygirls.wire.Ueba.string(wire),
            sort = ActivityCollectorSort_UEBACodec.instance.decode(ctx, wire).toTry.get,
            direction = SortDirection_UEBACodec.instance.decode(ctx, wire).toTry.get,
            cursor = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            limit = wire.readInt()
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // expression: #str
      // cursor: #opt[#str]
      2
    }
  
    def baboonDomainVersion: String = ActivityQuery.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ActivityQuery.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ActivityQuery.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ActivityQuery]] = Lazy(ActivityQuery_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[ActivityQuery]] = cachedLazyInstance
    override def instance: BaboonBinCodec[ActivityQuery] = LazyInstance.value
  }
}