import scala.util.Try
import io.circe.Decoder.{decodeList, decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package haystack.api {
  final case class RetrieveResult(
    sources: List[RetrievedSource],
    mode: RetrievalMode,
    countScope: String,
    total: Long,
    rankingLimit: Option[Int],
    pending: Long
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = RetrieveResult.baboonDomainVersion
    override def baboonDomainIdentifier: String = RetrieveResult.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = RetrieveResult.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = RetrieveResult.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = RetrieveResult.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = RetrieveResult.baboonMinReaderVersions
  }
  
  object RetrieveResult {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "haystack.api"
    def baboonTypeIdentifier: String = "haystack.api/:#RetrieveResult"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[RetrieveResult] = RetrieveResult_JsonCodec.instance
    def codecUeba: BaboonBinCodec[RetrieveResult] = RetrieveResult_UEBACodec.instance
  }
  
  object RetrieveResult_JsonCodec extends BaboonJsonCodec.BaseGenerated[RetrieveResult, BaboonJsonCodec[RetrieveResult]] {
    def encode(ctx: BaboonCodecContext, value: RetrieveResult): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "sources" -> Json.fromValues(value.sources.map(e => RetrievedSource_JsonCodec.instance.encode(ctx, e))),
        "mode" -> RetrievalMode_JsonCodec.instance.encode(ctx, value.mode),
        "countScope" -> Json.fromString(value.countScope),
        "total" -> Json.fromString(value.total.toString),
        "rankingLimit" -> value.rankingLimit.map(v => Json.fromInt(v)).getOrElse(Json.Null),
        "pending" -> Json.fromString(value.pending.toString)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, RetrieveResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            sources <- getField(jsonObject, "sources").flatMap(v => decodeList(RetrievedSource_JsonCodec.circeDecoder)(v.hcursor))
            mode <- getField(jsonObject, "mode").flatMap(v => RetrievalMode_JsonCodec.circeDecoder(v.hcursor))
            countScope <- getField(jsonObject, "countScope").flatMap(v => decodeString(v.hcursor))
            total <- getField(jsonObject, "total").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            rankingLimit <- getField(jsonObject, "rankingLimit").flatMap(v => decodeOption(BaboonJsonCodec.decodeInt)(v.hcursor))
            pending <- getField(jsonObject, "pending").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
          } yield RetrieveResult(sources,mode,countScope,total,rankingLimit,pending)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to RetrieveResult: object expected"))
      }
    }
  
    def baboonDomainVersion: String = RetrieveResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = RetrieveResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = RetrieveResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[RetrieveResult]] = Lazy(RetrieveResult_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[RetrieveResult]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[RetrieveResult] = LazyInstance.value
  }
  
  
  object RetrieveResult_UEBACodec extends BaboonBinCodec.BaseGenerated[RetrieveResult, BaboonBinCodec[RetrieveResult]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: RetrieveResult): Unit = {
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
              // sources: #lst[haystack.api/:#RetrievedSource]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.sources.size)
              value.sources.foreach {
                i =>
                  RetrievedSource_UEBACodec.instance.encode(ctx, fakeWriter, i)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // mode: haystack.api/:#RetrievalMode
              val before = writeMemoryStream.size()
              RetrievalMode_UEBACodec.instance.encode(ctx, fakeWriter, value.mode)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // countScope: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.countScope)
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
        writer.writeInt(value.sources.size)
        value.sources.foreach {
          i =>
            RetrievedSource_UEBACodec.instance.encode(ctx, writer, i)
        }
        RetrievalMode_UEBACodec.instance.encode(ctx, writer, value.mode)
        BaboonBinTools.writeString(writer, value.countScope)
        writer.writeLong(value.total)
        if (value.rankingLimit.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          writer.writeInt(value.rankingLimit.get)
        }
        writer.writeLong(value.pending)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, RetrieveResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          RetrieveResult(
            sources = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => RetrievedSource_UEBACodec.instance.decode(ctx, wire).toTry.get).toList,
            mode = RetrievalMode_UEBACodec.instance.decode(ctx, wire).toTry.get,
            countScope = _root_.ponygirls.wire.Ueba.string(wire),
            total = wire.readLong(),
            rankingLimit = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(wire.readInt())),
            pending = wire.readLong()
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // sources: #lst[haystack.api/:#RetrievedSource]
      // countScope: #str
      // rankingLimit: #opt[#i32]
      3
    }
  
    def baboonDomainVersion: String = RetrieveResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = RetrieveResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = RetrieveResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[RetrieveResult]] = Lazy(RetrieveResult_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[RetrieveResult]] = cachedLazyInstance
    override def instance: BaboonBinCodec[RetrieveResult] = LazyInstance.value
  }
}