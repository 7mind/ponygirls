import scala.util.Try
import io.circe.Decoder.{decodeList, decodeOption}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ponygirls.models.api {
  final case class DurationSeries(
    count: List[Option[Long]],
    p50: List[Option[Long]],
    p95: List[Option[Long]],
    p99: List[Option[Long]]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = DurationSeries.baboonDomainVersion
    override def baboonDomainIdentifier: String = DurationSeries.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = DurationSeries.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = DurationSeries.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = DurationSeries.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = DurationSeries.baboonMinReaderVersions
  }
  
  object DurationSeries {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "ponygirls.models.api"
    def baboonTypeIdentifier: String = "ponygirls.models.api/:#DurationSeries"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[DurationSeries] = DurationSeries_JsonCodec.instance
    def codecUeba: BaboonBinCodec[DurationSeries] = DurationSeries_UEBACodec.instance
  }
  
  object DurationSeries_JsonCodec extends BaboonJsonCodec.BaseGenerated[DurationSeries, BaboonJsonCodec[DurationSeries]] {
    def encode(ctx: BaboonCodecContext, value: DurationSeries): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "count" -> Json.fromValues(value.count.map(e => e.map(v => Json.fromString(v.toString)).getOrElse(Json.Null))),
        "p50" -> Json.fromValues(value.p50.map(e => e.map(v => Json.fromString(v.toString)).getOrElse(Json.Null))),
        "p95" -> Json.fromValues(value.p95.map(e => e.map(v => Json.fromString(v.toString)).getOrElse(Json.Null))),
        "p99" -> Json.fromValues(value.p99.map(e => e.map(v => Json.fromString(v.toString)).getOrElse(Json.Null)))
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, DurationSeries] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            count <- getField(jsonObject, "count").flatMap(v => decodeList(decodeOption(BaboonJsonCodec.decodeLong))(v.hcursor))
            p50 <- getField(jsonObject, "p50").flatMap(v => decodeList(decodeOption(BaboonJsonCodec.decodeLong))(v.hcursor))
            p95 <- getField(jsonObject, "p95").flatMap(v => decodeList(decodeOption(BaboonJsonCodec.decodeLong))(v.hcursor))
            p99 <- getField(jsonObject, "p99").flatMap(v => decodeList(decodeOption(BaboonJsonCodec.decodeLong))(v.hcursor))
          } yield DurationSeries(count,p50,p95,p99)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to DurationSeries: object expected"))
      }
    }
  
    def baboonDomainVersion: String = DurationSeries.baboonDomainVersion
    
    def baboonDomainIdentifier: String = DurationSeries.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = DurationSeries.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[DurationSeries]] = Lazy(DurationSeries_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[DurationSeries]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[DurationSeries] = LazyInstance.value
  }
  
  
  object DurationSeries_UEBACodec extends BaboonBinCodec.BaseGenerated[DurationSeries, BaboonBinCodec[DurationSeries]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: DurationSeries): Unit = {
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
              // count: #lst[#opt[#i64]]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.count.size)
              value.count.foreach {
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
              // p50: #lst[#opt[#i64]]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.p50.size)
              value.p50.foreach {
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
              // p95: #lst[#opt[#i64]]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.p95.size)
              value.p95.foreach {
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
              // p99: #lst[#opt[#i64]]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.p99.size)
              value.p99.foreach {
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
        writer.writeInt(value.count.size)
        value.count.foreach {
          i =>
            if (i.isEmpty) {
              writer.writeByte(0);
            }
            else {
              writer.writeByte(1);
              writer.writeLong(i.get)
            }
        }
        writer.writeInt(value.p50.size)
        value.p50.foreach {
          i =>
            if (i.isEmpty) {
              writer.writeByte(0);
            }
            else {
              writer.writeByte(1);
              writer.writeLong(i.get)
            }
        }
        writer.writeInt(value.p95.size)
        value.p95.foreach {
          i =>
            if (i.isEmpty) {
              writer.writeByte(0);
            }
            else {
              writer.writeByte(1);
              writer.writeLong(i.get)
            }
        }
        writer.writeInt(value.p99.size)
        value.p99.foreach {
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
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, DurationSeries] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          DurationSeries(
            count = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(wire.readLong()))).toList,
            p50 = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(wire.readLong()))).toList,
            p95 = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(wire.readLong()))).toList,
            p99 = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(wire.readLong()))).toList
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // count: #lst[#opt[#i64]]
      // p50: #lst[#opt[#i64]]
      // p95: #lst[#opt[#i64]]
      // p99: #lst[#opt[#i64]]
      4
    }
  
    def baboonDomainVersion: String = DurationSeries.baboonDomainVersion
    
    def baboonDomainIdentifier: String = DurationSeries.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = DurationSeries.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[DurationSeries]] = Lazy(DurationSeries_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[DurationSeries]] = cachedLazyInstance
    override def instance: BaboonBinCodec[DurationSeries] = LazyInstance.value
  }
}