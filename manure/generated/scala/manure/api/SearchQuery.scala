import scala.util.Try
import io.circe.Decoder.{decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package manure.api {
  final case class SearchQuery(
    query: String,
    mode: SearchMode,
    filter: SearchFilter,
    limit: Int,
    cursor: Option[String]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = SearchQuery.baboonDomainVersion
    override def baboonDomainIdentifier: String = SearchQuery.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = SearchQuery.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = SearchQuery.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = SearchQuery.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = SearchQuery.baboonMinReaderVersions
  }
  
  object SearchQuery {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "manure.api"
    def baboonTypeIdentifier: String = "manure.api/:#SearchQuery"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[SearchQuery] = SearchQuery_JsonCodec.instance
    def codecUeba: BaboonBinCodec[SearchQuery] = SearchQuery_UEBACodec.instance
  }
  
  object SearchQuery_JsonCodec extends BaboonJsonCodec.BaseGenerated[SearchQuery, BaboonJsonCodec[SearchQuery]] {
    def encode(ctx: BaboonCodecContext, value: SearchQuery): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "query" -> Json.fromString(value.query),
        "mode" -> SearchMode_JsonCodec.instance.encode(ctx, value.mode),
        "filter" -> SearchFilter_JsonCodec.instance.encode(ctx, value.filter),
        "limit" -> Json.fromInt(value.limit),
        "cursor" -> value.cursor.map(v => Json.fromString(v)).getOrElse(Json.Null)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, SearchQuery] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            query <- getField(jsonObject, "query").flatMap(v => decodeString(v.hcursor))
            mode <- getField(jsonObject, "mode").flatMap(v => SearchMode_JsonCodec.circeDecoder(v.hcursor))
            filter <- getField(jsonObject, "filter").flatMap(v => SearchFilter_JsonCodec.circeDecoder(v.hcursor))
            limit <- getField(jsonObject, "limit").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            cursor <- getField(jsonObject, "cursor").flatMap(v => decodeOption(decodeString)(v.hcursor))
          } yield SearchQuery(query,mode,filter,limit,cursor)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to SearchQuery: object expected"))
      }
    }
  
    def baboonDomainVersion: String = SearchQuery.baboonDomainVersion
    
    def baboonDomainIdentifier: String = SearchQuery.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = SearchQuery.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[SearchQuery]] = Lazy(SearchQuery_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[SearchQuery]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[SearchQuery] = LazyInstance.value
  }
  
  
  object SearchQuery_UEBACodec extends BaboonBinCodec.BaseGenerated[SearchQuery, BaboonBinCodec[SearchQuery]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: SearchQuery): Unit = {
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
              // query: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.query)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // mode: manure.api/:#SearchMode
              val before = writeMemoryStream.size()
              SearchMode_UEBACodec.instance.encode(ctx, fakeWriter, value.mode)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // filter: manure.api/:#SearchFilter
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              SearchFilter_UEBACodec.instance.encode(ctx, fakeWriter, value.filter)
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
        BaboonBinTools.writeString(writer, value.query)
        SearchMode_UEBACodec.instance.encode(ctx, writer, value.mode)
        SearchFilter_UEBACodec.instance.encode(ctx, writer, value.filter)
        writer.writeInt(value.limit)
        if (value.cursor.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.cursor.get)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, SearchQuery] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          SearchQuery(
            query = _root_.ponygirls.wire.Ueba.string(wire),
            mode = SearchMode_UEBACodec.instance.decode(ctx, wire).toTry.get,
            filter = SearchFilter_UEBACodec.instance.decode(ctx, wire).toTry.get,
            limit = wire.readInt(),
            cursor = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire)))
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // query: #str
      // filter: manure.api/:#SearchFilter
      // cursor: #opt[#str]
      3
    }
  
    def baboonDomainVersion: String = SearchQuery.baboonDomainVersion
    
    def baboonDomainIdentifier: String = SearchQuery.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = SearchQuery.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[SearchQuery]] = Lazy(SearchQuery_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[SearchQuery]] = cachedLazyInstance
    override def instance: BaboonBinCodec[SearchQuery] = LazyInstance.value
  }
}