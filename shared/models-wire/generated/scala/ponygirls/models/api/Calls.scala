import scala.util.Try
import io.circe.Decoder.{decodeList, decodeMap, decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream
import io.circe.KeyDecoder.decodeKeyString

package ponygirls.models.api {
  final case class Calls(
    role: String,
    purpose: String,
    completed: List[Option[Long]],
    cancelled: List[Option[Long]],
    failed: Map[String, List[Option[Long]]],
    texts: Option[List[Option[Long]]],
    bytes: Option[List[Option[Long]]],
    inputTokens: Option[List[Option[Long]]],
    outputTokens: Option[List[Option[Long]]],
    usageCalls: Option[List[Option[Long]]],
    inFlightMax: Option[List[Option[Long]]],
    waitTime: DurationSeries,
    request: DurationSeries,
    total: DurationSeries,
    range: Totals
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = Calls.baboonDomainVersion
    override def baboonDomainIdentifier: String = Calls.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = Calls.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = Calls.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = Calls.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = Calls.baboonMinReaderVersions
  }
  
  object Calls {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "ponygirls.models.api"
    def baboonTypeIdentifier: String = "ponygirls.models.api/:#Calls"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[Calls] = Calls_JsonCodec.instance
    def codecUeba: BaboonBinCodec[Calls] = Calls_UEBACodec.instance
  }
  
  object Calls_JsonCodec extends BaboonJsonCodec.BaseGenerated[Calls, BaboonJsonCodec[Calls]] {
    def encode(ctx: BaboonCodecContext, value: Calls): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "role" -> Json.fromString(value.role),
        "purpose" -> Json.fromString(value.purpose),
        "completed" -> Json.fromValues(value.completed.map(e => e.map(v => Json.fromString(v.toString)).getOrElse(Json.Null))),
        "cancelled" -> Json.fromValues(value.cancelled.map(e => e.map(v => Json.fromString(v.toString)).getOrElse(Json.Null))),
        "failed" -> Json.obj(value.failed.toList.sortBy(_._1.toString).map(e => (e._1.toString, Json.fromValues(e._2.map(e => e.map(v => Json.fromString(v.toString)).getOrElse(Json.Null))))): _*),
        "texts" -> value.texts.map(v => Json.fromValues(v.map(e => e.map(v => Json.fromString(v.toString)).getOrElse(Json.Null)))).getOrElse(Json.Null),
        "bytes" -> value.bytes.map(v => Json.fromValues(v.map(e => e.map(v => Json.fromString(v.toString)).getOrElse(Json.Null)))).getOrElse(Json.Null),
        "inputTokens" -> value.inputTokens.map(v => Json.fromValues(v.map(e => e.map(v => Json.fromString(v.toString)).getOrElse(Json.Null)))).getOrElse(Json.Null),
        "outputTokens" -> value.outputTokens.map(v => Json.fromValues(v.map(e => e.map(v => Json.fromString(v.toString)).getOrElse(Json.Null)))).getOrElse(Json.Null),
        "usageCalls" -> value.usageCalls.map(v => Json.fromValues(v.map(e => e.map(v => Json.fromString(v.toString)).getOrElse(Json.Null)))).getOrElse(Json.Null),
        "inFlightMax" -> value.inFlightMax.map(v => Json.fromValues(v.map(e => e.map(v => Json.fromString(v.toString)).getOrElse(Json.Null)))).getOrElse(Json.Null),
        "waitTime" -> DurationSeries_JsonCodec.instance.encode(ctx, value.waitTime),
        "request" -> DurationSeries_JsonCodec.instance.encode(ctx, value.request),
        "total" -> DurationSeries_JsonCodec.instance.encode(ctx, value.total),
        "range" -> Totals_JsonCodec.instance.encode(ctx, value.range)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Calls] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            role <- getField(jsonObject, "role").flatMap(v => decodeString(v.hcursor))
            purpose <- getField(jsonObject, "purpose").flatMap(v => decodeString(v.hcursor))
            completed <- getField(jsonObject, "completed").flatMap(v => decodeList(decodeOption(BaboonJsonCodec.decodeLong))(v.hcursor))
            cancelled <- getField(jsonObject, "cancelled").flatMap(v => decodeList(decodeOption(BaboonJsonCodec.decodeLong))(v.hcursor))
            failed <- getField(jsonObject, "failed").flatMap(v => decodeMap(decodeKeyString, decodeList(decodeOption(BaboonJsonCodec.decodeLong)))(v.hcursor))
            texts <- getField(jsonObject, "texts").flatMap(v => decodeOption(decodeList(decodeOption(BaboonJsonCodec.decodeLong)))(v.hcursor))
            bytes <- getField(jsonObject, "bytes").flatMap(v => decodeOption(decodeList(decodeOption(BaboonJsonCodec.decodeLong)))(v.hcursor))
            inputTokens <- getField(jsonObject, "inputTokens").flatMap(v => decodeOption(decodeList(decodeOption(BaboonJsonCodec.decodeLong)))(v.hcursor))
            outputTokens <- getField(jsonObject, "outputTokens").flatMap(v => decodeOption(decodeList(decodeOption(BaboonJsonCodec.decodeLong)))(v.hcursor))
            usageCalls <- getField(jsonObject, "usageCalls").flatMap(v => decodeOption(decodeList(decodeOption(BaboonJsonCodec.decodeLong)))(v.hcursor))
            inFlightMax <- getField(jsonObject, "inFlightMax").flatMap(v => decodeOption(decodeList(decodeOption(BaboonJsonCodec.decodeLong)))(v.hcursor))
            waitTime <- getField(jsonObject, "waitTime").flatMap(v => DurationSeries_JsonCodec.circeDecoder(v.hcursor))
            request <- getField(jsonObject, "request").flatMap(v => DurationSeries_JsonCodec.circeDecoder(v.hcursor))
            total <- getField(jsonObject, "total").flatMap(v => DurationSeries_JsonCodec.circeDecoder(v.hcursor))
            range <- getField(jsonObject, "range").flatMap(v => Totals_JsonCodec.circeDecoder(v.hcursor))
          } yield Calls(role,purpose,completed,cancelled,failed,texts,bytes,inputTokens,outputTokens,usageCalls,inFlightMax,waitTime,request,total,range)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to Calls: object expected"))
      }
    }
  
    def baboonDomainVersion: String = Calls.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Calls.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Calls.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Calls]] = Lazy(Calls_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[Calls]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[Calls] = LazyInstance.value
  }
  
  
  object Calls_UEBACodec extends BaboonBinCodec.BaseGenerated[Calls, BaboonBinCodec[Calls]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Calls): Unit = {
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
              // role: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.role)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // purpose: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.purpose)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // completed: #lst[#opt[#i64]]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.completed.size)
              value.completed.foreach {
                i =>
                  if (i.isEmpty) {
                    fakeWriter.writeByte(0);
                  }
                  else {
                    fakeWriter.writeByte(1);
                    fakeWriter.writeLong(i.get)
                  }
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // cancelled: #lst[#opt[#i64]]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.cancelled.size)
              value.cancelled.foreach {
                i =>
                  if (i.isEmpty) {
                    fakeWriter.writeByte(0);
                  }
                  else {
                    fakeWriter.writeByte(1);
                    fakeWriter.writeLong(i.get)
                  }
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // failed: #map[#str,#lst[#opt[#i64]]]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.failed.size)
              value.failed.foreach {
                case (k, v) =>
                BaboonBinTools.writeString(fakeWriter, k)
                fakeWriter.writeInt(v.size)
                v.foreach {
                  i =>
                    if (i.isEmpty) {
                      fakeWriter.writeByte(0);
                    }
                    else {
                      fakeWriter.writeByte(1);
                      fakeWriter.writeLong(i.get)
                    }
                }
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // texts: #opt[#lst[#opt[#i64]]]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.texts.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                fakeWriter.writeInt(value.texts.get.size)
                value.texts.get.foreach {
                  i =>
                    if (i.isEmpty) {
                      fakeWriter.writeByte(0);
                    }
                    else {
                      fakeWriter.writeByte(1);
                      fakeWriter.writeLong(i.get)
                    }
                }
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // bytes: #opt[#lst[#opt[#i64]]]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.bytes.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                fakeWriter.writeInt(value.bytes.get.size)
                value.bytes.get.foreach {
                  i =>
                    if (i.isEmpty) {
                      fakeWriter.writeByte(0);
                    }
                    else {
                      fakeWriter.writeByte(1);
                      fakeWriter.writeLong(i.get)
                    }
                }
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // inputTokens: #opt[#lst[#opt[#i64]]]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.inputTokens.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                fakeWriter.writeInt(value.inputTokens.get.size)
                value.inputTokens.get.foreach {
                  i =>
                    if (i.isEmpty) {
                      fakeWriter.writeByte(0);
                    }
                    else {
                      fakeWriter.writeByte(1);
                      fakeWriter.writeLong(i.get)
                    }
                }
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // outputTokens: #opt[#lst[#opt[#i64]]]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.outputTokens.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                fakeWriter.writeInt(value.outputTokens.get.size)
                value.outputTokens.get.foreach {
                  i =>
                    if (i.isEmpty) {
                      fakeWriter.writeByte(0);
                    }
                    else {
                      fakeWriter.writeByte(1);
                      fakeWriter.writeLong(i.get)
                    }
                }
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // usageCalls: #opt[#lst[#opt[#i64]]]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.usageCalls.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                fakeWriter.writeInt(value.usageCalls.get.size)
                value.usageCalls.get.foreach {
                  i =>
                    if (i.isEmpty) {
                      fakeWriter.writeByte(0);
                    }
                    else {
                      fakeWriter.writeByte(1);
                      fakeWriter.writeLong(i.get)
                    }
                }
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // inFlightMax: #opt[#lst[#opt[#i64]]]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.inFlightMax.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                fakeWriter.writeInt(value.inFlightMax.get.size)
                value.inFlightMax.get.foreach {
                  i =>
                    if (i.isEmpty) {
                      fakeWriter.writeByte(0);
                    }
                    else {
                      fakeWriter.writeByte(1);
                      fakeWriter.writeLong(i.get)
                    }
                }
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // waitTime: ponygirls.models.api/:#DurationSeries
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              DurationSeries_UEBACodec.instance.encode(ctx, fakeWriter, value.waitTime)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // request: ponygirls.models.api/:#DurationSeries
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              DurationSeries_UEBACodec.instance.encode(ctx, fakeWriter, value.request)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // total: ponygirls.models.api/:#DurationSeries
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              DurationSeries_UEBACodec.instance.encode(ctx, fakeWriter, value.total)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // range: ponygirls.models.api/:#Totals
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              Totals_UEBACodec.instance.encode(ctx, fakeWriter, value.range)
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
        BaboonBinTools.writeString(writer, value.role)
        BaboonBinTools.writeString(writer, value.purpose)
        writer.writeInt(value.completed.size)
        value.completed.foreach {
          i =>
            if (i.isEmpty) {
              writer.writeByte(0);
            }
            else {
              writer.writeByte(1);
              writer.writeLong(i.get)
            }
        }
        writer.writeInt(value.cancelled.size)
        value.cancelled.foreach {
          i =>
            if (i.isEmpty) {
              writer.writeByte(0);
            }
            else {
              writer.writeByte(1);
              writer.writeLong(i.get)
            }
        }
        writer.writeInt(value.failed.size)
        value.failed.foreach {
          case (k, v) =>
          BaboonBinTools.writeString(writer, k)
          writer.writeInt(v.size)
          v.foreach {
            i =>
              if (i.isEmpty) {
                writer.writeByte(0);
              }
              else {
                writer.writeByte(1);
                writer.writeLong(i.get)
              }
          }
        }
        if (value.texts.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          writer.writeInt(value.texts.get.size)
          value.texts.get.foreach {
            i =>
              if (i.isEmpty) {
                writer.writeByte(0);
              }
              else {
                writer.writeByte(1);
                writer.writeLong(i.get)
              }
          }
        }
        if (value.bytes.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          writer.writeInt(value.bytes.get.size)
          value.bytes.get.foreach {
            i =>
              if (i.isEmpty) {
                writer.writeByte(0);
              }
              else {
                writer.writeByte(1);
                writer.writeLong(i.get)
              }
          }
        }
        if (value.inputTokens.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          writer.writeInt(value.inputTokens.get.size)
          value.inputTokens.get.foreach {
            i =>
              if (i.isEmpty) {
                writer.writeByte(0);
              }
              else {
                writer.writeByte(1);
                writer.writeLong(i.get)
              }
          }
        }
        if (value.outputTokens.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          writer.writeInt(value.outputTokens.get.size)
          value.outputTokens.get.foreach {
            i =>
              if (i.isEmpty) {
                writer.writeByte(0);
              }
              else {
                writer.writeByte(1);
                writer.writeLong(i.get)
              }
          }
        }
        if (value.usageCalls.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          writer.writeInt(value.usageCalls.get.size)
          value.usageCalls.get.foreach {
            i =>
              if (i.isEmpty) {
                writer.writeByte(0);
              }
              else {
                writer.writeByte(1);
                writer.writeLong(i.get)
              }
          }
        }
        if (value.inFlightMax.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          writer.writeInt(value.inFlightMax.get.size)
          value.inFlightMax.get.foreach {
            i =>
              if (i.isEmpty) {
                writer.writeByte(0);
              }
              else {
                writer.writeByte(1);
                writer.writeLong(i.get)
              }
          }
        }
        DurationSeries_UEBACodec.instance.encode(ctx, writer, value.waitTime)
        DurationSeries_UEBACodec.instance.encode(ctx, writer, value.request)
        DurationSeries_UEBACodec.instance.encode(ctx, writer, value.total)
        Totals_UEBACodec.instance.encode(ctx, writer, value.range)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Calls] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          Calls(
            role = _root_.ponygirls.wire.Ueba.string(wire),
            purpose = _root_.ponygirls.wire.Ueba.string(wire),
            completed = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(wire.readLong()))).toList,
            cancelled = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(wire.readLong()))).toList,
            failed = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => (_root_.ponygirls.wire.Ueba.string(wire) -> (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(wire.readLong()))).toList)).toMap,
            texts = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option((0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(wire.readLong()))).toList)),
            bytes = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option((0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(wire.readLong()))).toList)),
            inputTokens = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option((0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(wire.readLong()))).toList)),
            outputTokens = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option((0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(wire.readLong()))).toList)),
            usageCalls = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option((0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(wire.readLong()))).toList)),
            inFlightMax = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option((0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(wire.readLong()))).toList)),
            waitTime = DurationSeries_UEBACodec.instance.decode(ctx, wire).toTry.get,
            request = DurationSeries_UEBACodec.instance.decode(ctx, wire).toTry.get,
            total = DurationSeries_UEBACodec.instance.decode(ctx, wire).toTry.get,
            range = Totals_UEBACodec.instance.decode(ctx, wire).toTry.get
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // role: #str
      // purpose: #str
      // completed: #lst[#opt[#i64]]
      // cancelled: #lst[#opt[#i64]]
      // failed: #map[#str,#lst[#opt[#i64]]]
      // texts: #opt[#lst[#opt[#i64]]]
      // bytes: #opt[#lst[#opt[#i64]]]
      // inputTokens: #opt[#lst[#opt[#i64]]]
      // outputTokens: #opt[#lst[#opt[#i64]]]
      // usageCalls: #opt[#lst[#opt[#i64]]]
      // inFlightMax: #opt[#lst[#opt[#i64]]]
      // waitTime: ponygirls.models.api/:#DurationSeries
      // request: ponygirls.models.api/:#DurationSeries
      // total: ponygirls.models.api/:#DurationSeries
      // range: ponygirls.models.api/:#Totals
      15
    }
  
    def baboonDomainVersion: String = Calls.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Calls.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Calls.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Calls]] = Lazy(Calls_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[Calls]] = cachedLazyInstance
    override def instance: BaboonBinCodec[Calls] = LazyInstance.value
  }
}