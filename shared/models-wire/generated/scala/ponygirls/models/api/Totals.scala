import scala.util.Try
import io.circe.Decoder.{decodeMap, decodeOption}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream
import io.circe.KeyDecoder.decodeKeyString

package ponygirls.models.api {
  final case class Totals(
    completed: Long,
    cancelled: Long,
    failed: Map[String, Long],
    texts: Option[Long],
    bytes: Option[Long],
    inputTokens: Option[Long],
    outputTokens: Option[Long],
    usageCalls: Option[Long],
    inFlightMax: Option[Long],
    waitTime: DurationStats,
    request: DurationStats,
    total: DurationStats,
    busiest: Option[Busiest]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = Totals.baboonDomainVersion
    override def baboonDomainIdentifier: String = Totals.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = Totals.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = Totals.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = Totals.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = Totals.baboonMinReaderVersions
  }
  
  object Totals {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "ponygirls.models.api"
    def baboonTypeIdentifier: String = "ponygirls.models.api/:#Totals"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[Totals] = Totals_JsonCodec.instance
    def codecUeba: BaboonBinCodec[Totals] = Totals_UEBACodec.instance
  }
  
  object Totals_JsonCodec extends BaboonJsonCodec.BaseGenerated[Totals, BaboonJsonCodec[Totals]] {
    def encode(ctx: BaboonCodecContext, value: Totals): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "completed" -> Json.fromString(value.completed.toString),
        "cancelled" -> Json.fromString(value.cancelled.toString),
        "failed" -> Json.obj(value.failed.toList.sortBy(_._1.toString).map(e => (e._1.toString, Json.fromString(e._2.toString))): _*),
        "texts" -> value.texts.map(v => Json.fromString(v.toString)).getOrElse(Json.Null),
        "bytes" -> value.bytes.map(v => Json.fromString(v.toString)).getOrElse(Json.Null),
        "inputTokens" -> value.inputTokens.map(v => Json.fromString(v.toString)).getOrElse(Json.Null),
        "outputTokens" -> value.outputTokens.map(v => Json.fromString(v.toString)).getOrElse(Json.Null),
        "usageCalls" -> value.usageCalls.map(v => Json.fromString(v.toString)).getOrElse(Json.Null),
        "inFlightMax" -> value.inFlightMax.map(v => Json.fromString(v.toString)).getOrElse(Json.Null),
        "waitTime" -> DurationStats_JsonCodec.instance.encode(ctx, value.waitTime),
        "request" -> DurationStats_JsonCodec.instance.encode(ctx, value.request),
        "total" -> DurationStats_JsonCodec.instance.encode(ctx, value.total),
        "busiest" -> value.busiest.map(v => Busiest_JsonCodec.instance.encode(ctx, v)).getOrElse(Json.Null)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Totals] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            completed <- getField(jsonObject, "completed").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            cancelled <- getField(jsonObject, "cancelled").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            failed <- getField(jsonObject, "failed").flatMap(v => decodeMap(decodeKeyString, BaboonJsonCodec.decodeLong)(v.hcursor))
            texts <- getField(jsonObject, "texts").flatMap(v => decodeOption(BaboonJsonCodec.decodeLong)(v.hcursor))
            bytes <- getField(jsonObject, "bytes").flatMap(v => decodeOption(BaboonJsonCodec.decodeLong)(v.hcursor))
            inputTokens <- getField(jsonObject, "inputTokens").flatMap(v => decodeOption(BaboonJsonCodec.decodeLong)(v.hcursor))
            outputTokens <- getField(jsonObject, "outputTokens").flatMap(v => decodeOption(BaboonJsonCodec.decodeLong)(v.hcursor))
            usageCalls <- getField(jsonObject, "usageCalls").flatMap(v => decodeOption(BaboonJsonCodec.decodeLong)(v.hcursor))
            inFlightMax <- getField(jsonObject, "inFlightMax").flatMap(v => decodeOption(BaboonJsonCodec.decodeLong)(v.hcursor))
            waitTime <- getField(jsonObject, "waitTime").flatMap(v => DurationStats_JsonCodec.circeDecoder(v.hcursor))
            request <- getField(jsonObject, "request").flatMap(v => DurationStats_JsonCodec.circeDecoder(v.hcursor))
            total <- getField(jsonObject, "total").flatMap(v => DurationStats_JsonCodec.circeDecoder(v.hcursor))
            busiest <- getField(jsonObject, "busiest").flatMap(v => decodeOption(Busiest_JsonCodec.circeDecoder)(v.hcursor))
          } yield Totals(completed,cancelled,failed,texts,bytes,inputTokens,outputTokens,usageCalls,inFlightMax,waitTime,request,total,busiest)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to Totals: object expected"))
      }
    }
  
    def baboonDomainVersion: String = Totals.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Totals.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Totals.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Totals]] = Lazy(Totals_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[Totals]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[Totals] = LazyInstance.value
  }
  
  
  object Totals_UEBACodec extends BaboonBinCodec.BaseGenerated[Totals, BaboonBinCodec[Totals]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Totals): Unit = {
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
              // completed: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.completed)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // cancelled: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.cancelled)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // failed: #map[#str,#i64]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.failed.size)
              value.failed.foreach {
                case (k, v) =>
                BaboonBinTools.writeString(fakeWriter, k)
                fakeWriter.writeLong(v)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // texts: #opt[#i64]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.texts.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                fakeWriter.writeLong(value.texts.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(Set(9, 1).contains(length), "Invalid UEBA field length: " + length)
            }
            {
              // bytes: #opt[#i64]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.bytes.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                fakeWriter.writeLong(value.bytes.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(Set(9, 1).contains(length), "Invalid UEBA field length: " + length)
            }
            {
              // inputTokens: #opt[#i64]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.inputTokens.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                fakeWriter.writeLong(value.inputTokens.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(Set(9, 1).contains(length), "Invalid UEBA field length: " + length)
            }
            {
              // outputTokens: #opt[#i64]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.outputTokens.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                fakeWriter.writeLong(value.outputTokens.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(Set(9, 1).contains(length), "Invalid UEBA field length: " + length)
            }
            {
              // usageCalls: #opt[#i64]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.usageCalls.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                fakeWriter.writeLong(value.usageCalls.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(Set(9, 1).contains(length), "Invalid UEBA field length: " + length)
            }
            {
              // inFlightMax: #opt[#i64]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.inFlightMax.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                fakeWriter.writeLong(value.inFlightMax.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(Set(9, 1).contains(length), "Invalid UEBA field length: " + length)
            }
            {
              // waitTime: ponygirls.models.api/:#DurationStats
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              DurationStats_UEBACodec.instance.encode(ctx, fakeWriter, value.waitTime)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // request: ponygirls.models.api/:#DurationStats
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              DurationStats_UEBACodec.instance.encode(ctx, fakeWriter, value.request)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // total: ponygirls.models.api/:#DurationStats
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              DurationStats_UEBACodec.instance.encode(ctx, fakeWriter, value.total)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // busiest: #opt[ponygirls.models.api/:#Busiest]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.busiest.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                Busiest_UEBACodec.instance.encode(ctx, fakeWriter, value.busiest.get)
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
        writer.writeLong(value.completed)
        writer.writeLong(value.cancelled)
        writer.writeInt(value.failed.size)
        value.failed.foreach {
          case (k, v) =>
          BaboonBinTools.writeString(writer, k)
          writer.writeLong(v)
        }
        if (value.texts.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          writer.writeLong(value.texts.get)
        }
        if (value.bytes.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          writer.writeLong(value.bytes.get)
        }
        if (value.inputTokens.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          writer.writeLong(value.inputTokens.get)
        }
        if (value.outputTokens.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          writer.writeLong(value.outputTokens.get)
        }
        if (value.usageCalls.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          writer.writeLong(value.usageCalls.get)
        }
        if (value.inFlightMax.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          writer.writeLong(value.inFlightMax.get)
        }
        DurationStats_UEBACodec.instance.encode(ctx, writer, value.waitTime)
        DurationStats_UEBACodec.instance.encode(ctx, writer, value.request)
        DurationStats_UEBACodec.instance.encode(ctx, writer, value.total)
        if (value.busiest.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          Busiest_UEBACodec.instance.encode(ctx, writer, value.busiest.get)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Totals] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          Totals(
            completed = wire.readLong(),
            cancelled = wire.readLong(),
            failed = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => (_root_.ponygirls.wire.Ueba.string(wire) -> wire.readLong())).toMap,
            texts = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(wire.readLong())),
            bytes = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(wire.readLong())),
            inputTokens = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(wire.readLong())),
            outputTokens = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(wire.readLong())),
            usageCalls = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(wire.readLong())),
            inFlightMax = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(wire.readLong())),
            waitTime = DurationStats_UEBACodec.instance.decode(ctx, wire).toTry.get,
            request = DurationStats_UEBACodec.instance.decode(ctx, wire).toTry.get,
            total = DurationStats_UEBACodec.instance.decode(ctx, wire).toTry.get,
            busiest = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(Busiest_UEBACodec.instance.decode(ctx, wire).toTry.get))
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // failed: #map[#str,#i64]
      // texts: #opt[#i64]
      // bytes: #opt[#i64]
      // inputTokens: #opt[#i64]
      // outputTokens: #opt[#i64]
      // usageCalls: #opt[#i64]
      // inFlightMax: #opt[#i64]
      // waitTime: ponygirls.models.api/:#DurationStats
      // request: ponygirls.models.api/:#DurationStats
      // total: ponygirls.models.api/:#DurationStats
      // busiest: #opt[ponygirls.models.api/:#Busiest]
      11
    }
  
    def baboonDomainVersion: String = Totals.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Totals.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Totals.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Totals]] = Lazy(Totals_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[Totals]] = cachedLazyInstance
    override def instance: BaboonBinCodec[Totals] = LazyInstance.value
  }
}