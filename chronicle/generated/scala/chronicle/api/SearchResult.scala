import scala.util.Try
import io.circe.Decoder.{decodeList, decodeOption}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package chronicle.api {
  final case class SearchResult(
    hits: List[SearchHit],
    total: Int,
    countScope: SearchCountScope,
    rankingLimit: Option[Int]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = SearchResult.baboonDomainVersion
    override def baboonDomainIdentifier: String = SearchResult.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = SearchResult.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = SearchResult.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = SearchResult.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = SearchResult.baboonMinReaderVersions
  }
  
  object SearchResult {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#SearchResult"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[SearchResult] = SearchResult_JsonCodec.instance
    def codecUeba: BaboonBinCodec[SearchResult] = SearchResult_UEBACodec.instance
  }
  
  object SearchResult_JsonCodec extends BaboonJsonCodec.BaseGenerated[SearchResult, BaboonJsonCodec[SearchResult]] {
    def encode(ctx: BaboonCodecContext, value: SearchResult): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "hits" -> Json.fromValues(value.hits.map(e => SearchHit_JsonCodec.instance.encode(ctx, e))),
        "total" -> Json.fromInt(value.total),
        "countScope" -> SearchCountScope_JsonCodec.instance.encode(ctx, value.countScope),
        "rankingLimit" -> value.rankingLimit.map(v => Json.fromInt(v)).getOrElse(Json.Null)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, SearchResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            hits <- getField(jsonObject, "hits").flatMap(v => decodeList(SearchHit_JsonCodec.circeDecoder)(v.hcursor))
            total <- getField(jsonObject, "total").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            countScope <- getField(jsonObject, "countScope").flatMap(v => SearchCountScope_JsonCodec.circeDecoder(v.hcursor))
            rankingLimit <- getField(jsonObject, "rankingLimit").flatMap(v => decodeOption(BaboonJsonCodec.decodeInt)(v.hcursor))
          } yield SearchResult(hits,total,countScope,rankingLimit)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to SearchResult: object expected"))
      }
    }
  
    def baboonDomainVersion: String = SearchResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = SearchResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = SearchResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[SearchResult]] = Lazy(SearchResult_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[SearchResult]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[SearchResult] = LazyInstance.value
  }
  
  
  object SearchResult_UEBACodec extends BaboonBinCodec.BaseGenerated[SearchResult, BaboonBinCodec[SearchResult]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: SearchResult): Unit = {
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
              // hits: #lst[chronicle.api/:#SearchHit]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.hits.size)
              value.hits.foreach {
                i =>
                  SearchHit_UEBACodec.instance.encode(ctx, fakeWriter, i)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // total: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.total)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // countScope: chronicle.api/:#SearchCountScope
              val before = writeMemoryStream.size()
              SearchCountScope_UEBACodec.instance.encode(ctx, fakeWriter, value.countScope)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // rankingLimit: #opt[#i32]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.rankingLimit.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                fakeWriter.writeInt(value.rankingLimit.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(Set(5, 1).contains(length), "Invalid UEBA field length: " + length)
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
        writer.writeInt(value.hits.size)
        value.hits.foreach {
          i =>
            SearchHit_UEBACodec.instance.encode(ctx, writer, i)
        }
        writer.writeInt(value.total)
        SearchCountScope_UEBACodec.instance.encode(ctx, writer, value.countScope)
        if (value.rankingLimit.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          writer.writeInt(value.rankingLimit.get)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, SearchResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          SearchResult(
            hits = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => SearchHit_UEBACodec.instance.decode(ctx, wire).toTry.get).toList,
            total = wire.readInt(),
            countScope = SearchCountScope_UEBACodec.instance.decode(ctx, wire).toTry.get,
            rankingLimit = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(wire.readInt()))
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // hits: #lst[chronicle.api/:#SearchHit]
      // rankingLimit: #opt[#i32]
      2
    }
  
    def baboonDomainVersion: String = SearchResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = SearchResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = SearchResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[SearchResult]] = Lazy(SearchResult_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[SearchResult]] = cachedLazyInstance
    override def instance: BaboonBinCodec[SearchResult] = LazyInstance.value
  }
}