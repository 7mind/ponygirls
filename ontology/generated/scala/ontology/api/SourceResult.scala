import scala.util.Try
import io.circe.Decoder.{decodeList, decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ontology.api {
  final case class SourceResult(
    scope: String,
    events: List[CapturedEvent],
    frontier: Long,
    nextAfter: Option[Long]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = SourceResult.baboonDomainVersion
    override def baboonDomainIdentifier: String = SourceResult.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = SourceResult.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = SourceResult.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = SourceResult.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = SourceResult.baboonMinReaderVersions
  }
  
  object SourceResult {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "ontology.api"
    def baboonTypeIdentifier: String = "ontology.api/:#SourceResult"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[SourceResult] = SourceResult_JsonCodec.instance
    def codecUeba: BaboonBinCodec[SourceResult] = SourceResult_UEBACodec.instance
  }
  
  object SourceResult_JsonCodec extends BaboonJsonCodec.BaseGenerated[SourceResult, BaboonJsonCodec[SourceResult]] {
    def encode(ctx: BaboonCodecContext, value: SourceResult): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "scope" -> Json.fromString(value.scope),
        "events" -> Json.fromValues(value.events.map(e => CapturedEvent_JsonCodec.instance.encode(ctx, e))),
        "frontier" -> Json.fromString(value.frontier.toString),
        "nextAfter" -> value.nextAfter.map(v => Json.fromString(v.toString)).getOrElse(Json.Null)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, SourceResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            scope <- getField(jsonObject, "scope").flatMap(v => decodeString(v.hcursor))
            events <- getField(jsonObject, "events").flatMap(v => decodeList(CapturedEvent_JsonCodec.circeDecoder)(v.hcursor))
            frontier <- getField(jsonObject, "frontier").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            nextAfter <- getField(jsonObject, "nextAfter").flatMap(v => decodeOption(BaboonJsonCodec.decodeLong)(v.hcursor))
          } yield SourceResult(scope,events,frontier,nextAfter)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to SourceResult: object expected"))
      }
    }
  
    def baboonDomainVersion: String = SourceResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = SourceResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = SourceResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[SourceResult]] = Lazy(SourceResult_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[SourceResult]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[SourceResult] = LazyInstance.value
  }
  
  
  object SourceResult_UEBACodec extends BaboonBinCodec.BaseGenerated[SourceResult, BaboonBinCodec[SourceResult]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: SourceResult): Unit = {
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
              // scope: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.scope)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // events: #lst[ontology.api/:#CapturedEvent]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.events.size)
              value.events.foreach {
                i =>
                  CapturedEvent_UEBACodec.instance.encode(ctx, fakeWriter, i)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // frontier: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.frontier)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // nextAfter: #opt[#i64]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.nextAfter.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                fakeWriter.writeLong(value.nextAfter.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(Set(9, 1).contains(length), "Invalid UEBA field length: " + length)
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
        BaboonBinTools.writeString(writer, value.scope)
        writer.writeInt(value.events.size)
        value.events.foreach {
          i =>
            CapturedEvent_UEBACodec.instance.encode(ctx, writer, i)
        }
        writer.writeLong(value.frontier)
        if (value.nextAfter.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          writer.writeLong(value.nextAfter.get)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, SourceResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          SourceResult(
            scope = _root_.ponygirls.wire.Ueba.string(wire),
            events = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => CapturedEvent_UEBACodec.instance.decode(ctx, wire).toTry.get).toList,
            frontier = wire.readLong(),
            nextAfter = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(wire.readLong()))
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // scope: #str
      // events: #lst[ontology.api/:#CapturedEvent]
      // nextAfter: #opt[#i64]
      3
    }
  
    def baboonDomainVersion: String = SourceResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = SourceResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = SourceResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[SourceResult]] = Lazy(SourceResult_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[SourceResult]] = cachedLazyInstance
    override def instance: BaboonBinCodec[SourceResult] = LazyInstance.value
  }
}