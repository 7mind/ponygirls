import scala.util.Try
import io.circe.Decoder.{decodeBoolean, decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package haystack.api {
  final case class FindRequest(
    query: String,
    limit: Int,
    cursor: Option[String],
    sort: SearchSort,
    preferRelevance: Boolean,
    evidence: Boolean
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = FindRequest.baboonDomainVersion
    override def baboonDomainIdentifier: String = FindRequest.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = FindRequest.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = FindRequest.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = FindRequest.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = FindRequest.baboonMinReaderVersions
  }
  
  object FindRequest {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "haystack.api"
    def baboonTypeIdentifier: String = "haystack.api/:#FindRequest"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[FindRequest] = FindRequest_JsonCodec.instance
    def codecUeba: BaboonBinCodec[FindRequest] = FindRequest_UEBACodec.instance
  }
  
  object FindRequest_JsonCodec extends BaboonJsonCodec.BaseGenerated[FindRequest, BaboonJsonCodec[FindRequest]] {
    def encode(ctx: BaboonCodecContext, value: FindRequest): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "query" -> Json.fromString(value.query),
        "limit" -> Json.fromInt(value.limit),
        "cursor" -> value.cursor.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "sort" -> SearchSort_JsonCodec.instance.encode(ctx, value.sort),
        "preferRelevance" -> Json.fromBoolean(value.preferRelevance),
        "evidence" -> Json.fromBoolean(value.evidence)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, FindRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            query <- getField(jsonObject, "query").flatMap(v => decodeString(v.hcursor))
            limit <- getField(jsonObject, "limit").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            cursor <- getField(jsonObject, "cursor").flatMap(v => decodeOption(decodeString)(v.hcursor))
            sort <- getField(jsonObject, "sort").flatMap(v => SearchSort_JsonCodec.circeDecoder(v.hcursor))
            preferRelevance <- getField(jsonObject, "preferRelevance").flatMap(v => decodeBoolean(v.hcursor))
            evidence <- getField(jsonObject, "evidence").flatMap(v => decodeBoolean(v.hcursor))
          } yield FindRequest(query,limit,cursor,sort,preferRelevance,evidence)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to FindRequest: object expected"))
      }
    }
  
    def baboonDomainVersion: String = FindRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = FindRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = FindRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[FindRequest]] = Lazy(FindRequest_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[FindRequest]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[FindRequest] = LazyInstance.value
  }
  
  
  object FindRequest_UEBACodec extends BaboonBinCodec.BaseGenerated[FindRequest, BaboonBinCodec[FindRequest]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: FindRequest): Unit = {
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
            {
              // preferRelevance: #bit
              val before = writeMemoryStream.size()
              fakeWriter.writeBoolean(value.preferRelevance)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // evidence: #bit
              val before = writeMemoryStream.size()
              fakeWriter.writeBoolean(value.evidence)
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
        BaboonBinTools.writeString(writer, value.query)
        writer.writeInt(value.limit)
        if (value.cursor.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.cursor.get)
        }
        SearchSort_UEBACodec.instance.encode(ctx, writer, value.sort)
        writer.writeBoolean(value.preferRelevance)
        writer.writeBoolean(value.evidence)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, FindRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          FindRequest(
            query = _root_.ponygirls.wire.Ueba.string(wire),
            limit = wire.readInt(),
            cursor = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            sort = SearchSort_UEBACodec.instance.decode(ctx, wire).toTry.get,
            preferRelevance = _root_.ponygirls.wire.Ueba.flag(wire),
            evidence = _root_.ponygirls.wire.Ueba.flag(wire)
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // query: #str
      // cursor: #opt[#str]
      // sort: haystack.api/:#SearchSort
      3
    }
  
    def baboonDomainVersion: String = FindRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = FindRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = FindRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[FindRequest]] = Lazy(FindRequest_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[FindRequest]] = cachedLazyInstance
    override def instance: BaboonBinCodec[FindRequest] = LazyInstance.value
  }
}