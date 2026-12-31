import scala.util.Try
import io.circe.Decoder.{decodeList, decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package manure.api {
  final case class SearchPage(
    hits: List[SearchHit],
    total: Long,
    countScope: SearchCountScope,
    rankingLimit: Option[Int],
    nextCursor: Option[String],
    pending: Long
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = SearchPage.baboonDomainVersion
    override def baboonDomainIdentifier: String = SearchPage.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = SearchPage.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = SearchPage.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = SearchPage.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = SearchPage.baboonMinReaderVersions
  }
  
  object SearchPage {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "manure.api"
    def baboonTypeIdentifier: String = "manure.api/:#SearchPage"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[SearchPage] = SearchPage_JsonCodec.instance
    def codecUeba: BaboonBinCodec[SearchPage] = SearchPage_UEBACodec.instance
  }
  
  object SearchPage_JsonCodec extends BaboonJsonCodec.BaseGenerated[SearchPage, BaboonJsonCodec[SearchPage]] {
    def encode(ctx: BaboonCodecContext, value: SearchPage): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "hits" -> Json.fromValues(value.hits.map(e => SearchHit_JsonCodec.instance.encode(ctx, e))),
        "total" -> Json.fromString(value.total.toString),
        "countScope" -> SearchCountScope_JsonCodec.instance.encode(ctx, value.countScope),
        "rankingLimit" -> value.rankingLimit.map(v => Json.fromInt(v)).getOrElse(Json.Null),
        "nextCursor" -> value.nextCursor.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "pending" -> Json.fromString(value.pending.toString)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, SearchPage] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            hits <- getField(jsonObject, "hits").flatMap(v => decodeList(SearchHit_JsonCodec.circeDecoder)(v.hcursor))
            total <- getField(jsonObject, "total").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            countScope <- getField(jsonObject, "countScope").flatMap(v => SearchCountScope_JsonCodec.circeDecoder(v.hcursor))
            rankingLimit <- getField(jsonObject, "rankingLimit").flatMap(v => decodeOption(BaboonJsonCodec.decodeInt)(v.hcursor))
            nextCursor <- getField(jsonObject, "nextCursor").flatMap(v => decodeOption(decodeString)(v.hcursor))
            pending <- getField(jsonObject, "pending").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
          } yield SearchPage(hits,total,countScope,rankingLimit,nextCursor,pending)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to SearchPage: object expected"))
      }
    }
  
    def baboonDomainVersion: String = SearchPage.baboonDomainVersion
    
    def baboonDomainIdentifier: String = SearchPage.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = SearchPage.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[SearchPage]] = Lazy(SearchPage_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[SearchPage]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[SearchPage] = LazyInstance.value
  }
  
  
  object SearchPage_UEBACodec extends BaboonBinCodec.BaseGenerated[SearchPage, BaboonBinCodec[SearchPage]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: SearchPage): Unit = {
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
              // hits: #lst[manure.api/:#SearchHit]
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
              // total: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.total)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // countScope: manure.api/:#SearchCountScope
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
            {
              // nextCursor: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.nextCursor.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.nextCursor.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // pending: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.pending)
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
        writer.writeInt(value.hits.size)
        value.hits.foreach {
          i =>
            SearchHit_UEBACodec.instance.encode(ctx, writer, i)
        }
        writer.writeLong(value.total)
        SearchCountScope_UEBACodec.instance.encode(ctx, writer, value.countScope)
        if (value.rankingLimit.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          writer.writeInt(value.rankingLimit.get)
        }
        if (value.nextCursor.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.nextCursor.get)
        }
        writer.writeLong(value.pending)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, SearchPage] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          SearchPage(
            hits = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => SearchHit_UEBACodec.instance.decode(ctx, wire).toTry.get).toList,
            total = wire.readLong(),
            countScope = SearchCountScope_UEBACodec.instance.decode(ctx, wire).toTry.get,
            rankingLimit = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(wire.readInt())),
            nextCursor = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            pending = wire.readLong()
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // hits: #lst[manure.api/:#SearchHit]
      // rankingLimit: #opt[#i32]
      // nextCursor: #opt[#str]
      3
    }
  
    def baboonDomainVersion: String = SearchPage.baboonDomainVersion
    
    def baboonDomainIdentifier: String = SearchPage.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = SearchPage.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[SearchPage]] = Lazy(SearchPage_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[SearchPage]] = cachedLazyInstance
    override def instance: BaboonBinCodec[SearchPage] = LazyInstance.value
  }
}