import scala.util.Try
import io.circe.Decoder.{decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package haystack.api {
  final case class SearchRequest(
    query: String,
    project: Option[String],
    limit: Int,
    cursor: Option[String],
    sort: SearchSort
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = SearchRequest.baboonDomainVersion
    override def baboonDomainIdentifier: String = SearchRequest.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = SearchRequest.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = SearchRequest.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = SearchRequest.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = SearchRequest.baboonMinReaderVersions
  }
  
  object SearchRequest {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "haystack.api"
    def baboonTypeIdentifier: String = "haystack.api/:#SearchRequest"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[SearchRequest] = SearchRequest_JsonCodec.instance
    def codecUeba: BaboonBinCodec[SearchRequest] = SearchRequest_UEBACodec.instance
  }
  
  object SearchRequest_JsonCodec extends BaboonJsonCodec.BaseGenerated[SearchRequest, BaboonJsonCodec[SearchRequest]] {
    def encode(ctx: BaboonCodecContext, value: SearchRequest): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "query" -> Json.fromString(value.query),
        "project" -> value.project.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "limit" -> Json.fromInt(value.limit),
        "cursor" -> value.cursor.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "sort" -> SearchSort_JsonCodec.instance.encode(ctx, value.sort)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, SearchRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            query <- getField(jsonObject, "query").flatMap(v => decodeString(v.hcursor))
            project <- getField(jsonObject, "project").flatMap(v => decodeOption(decodeString)(v.hcursor))
            limit <- getField(jsonObject, "limit").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            cursor <- getField(jsonObject, "cursor").flatMap(v => decodeOption(decodeString)(v.hcursor))
            sort <- getField(jsonObject, "sort").flatMap(v => SearchSort_JsonCodec.circeDecoder(v.hcursor))
          } yield SearchRequest(query,project,limit,cursor,sort)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to SearchRequest: object expected"))
      }
    }
  
    def baboonDomainVersion: String = SearchRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = SearchRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = SearchRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[SearchRequest]] = Lazy(SearchRequest_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[SearchRequest]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[SearchRequest] = LazyInstance.value
  }
  
  
  object SearchRequest_UEBACodec extends BaboonBinCodec.BaseGenerated[SearchRequest, BaboonBinCodec[SearchRequest]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: SearchRequest): Unit = {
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
              // project: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.project.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.project.get)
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
              // sort: haystack.api/:#SearchSort
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              SearchSort_UEBACodec.instance.encode(ctx, fakeWriter, value.sort)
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
        if (value.project.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.project.get)
        }
        writer.writeInt(value.limit)
        if (value.cursor.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.cursor.get)
        }
        SearchSort_UEBACodec.instance.encode(ctx, writer, value.sort)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, SearchRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          SearchRequest(
            query = _root_.ponygirls.wire.Ueba.string(wire),
            project = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            limit = wire.readInt(),
            cursor = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            sort = SearchSort_UEBACodec.instance.decode(ctx, wire).toTry.get
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // query: #str
      // project: #opt[#str]
      // cursor: #opt[#str]
      // sort: haystack.api/:#SearchSort
      4
    }
  
    def baboonDomainVersion: String = SearchRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = SearchRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = SearchRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[SearchRequest]] = Lazy(SearchRequest_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[SearchRequest]] = cachedLazyInstance
    override def instance: BaboonBinCodec[SearchRequest] = LazyInstance.value
  }
}