import scala.util.Try
import io.circe.Decoder.decodeOption
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ponygirls.models.api {
  final case class DurationStats(
    count: Long,
    p50: Option[Long],
    p95: Option[Long],
    p99: Option[Long]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = DurationStats.baboonDomainVersion
    override def baboonDomainIdentifier: String = DurationStats.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = DurationStats.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = DurationStats.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = DurationStats.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = DurationStats.baboonMinReaderVersions
  }
  
  object DurationStats {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "ponygirls.models.api"
    def baboonTypeIdentifier: String = "ponygirls.models.api/:#DurationStats"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[DurationStats] = DurationStats_JsonCodec.instance
    def codecUeba: BaboonBinCodec[DurationStats] = DurationStats_UEBACodec.instance
  }
  
  object DurationStats_JsonCodec extends BaboonJsonCodec.BaseGenerated[DurationStats, BaboonJsonCodec[DurationStats]] {
    def encode(ctx: BaboonCodecContext, value: DurationStats): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "count" -> Json.fromString(value.count.toString),
        "p50" -> value.p50.map(v => Json.fromString(v.toString)).getOrElse(Json.Null),
        "p95" -> value.p95.map(v => Json.fromString(v.toString)).getOrElse(Json.Null),
        "p99" -> value.p99.map(v => Json.fromString(v.toString)).getOrElse(Json.Null)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, DurationStats] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            count <- getField(jsonObject, "count").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            p50 <- getField(jsonObject, "p50").flatMap(v => decodeOption(BaboonJsonCodec.decodeLong)(v.hcursor))
            p95 <- getField(jsonObject, "p95").flatMap(v => decodeOption(BaboonJsonCodec.decodeLong)(v.hcursor))
            p99 <- getField(jsonObject, "p99").flatMap(v => decodeOption(BaboonJsonCodec.decodeLong)(v.hcursor))
          } yield DurationStats(count,p50,p95,p99)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to DurationStats: object expected"))
      }
    }
  
    def baboonDomainVersion: String = DurationStats.baboonDomainVersion
    
    def baboonDomainIdentifier: String = DurationStats.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = DurationStats.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[DurationStats]] = Lazy(DurationStats_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[DurationStats]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[DurationStats] = LazyInstance.value
  }
  
  
  object DurationStats_UEBACodec extends BaboonBinCodec.BaseGenerated[DurationStats, BaboonBinCodec[DurationStats]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: DurationStats): Unit = {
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
              // count: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.count)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // p50: #opt[#i64]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.p50.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                fakeWriter.writeLong(value.p50.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(Set(9, 1).contains(length), "Invalid UEBA field length: " + length)
            }
            {
              // p95: #opt[#i64]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.p95.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                fakeWriter.writeLong(value.p95.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(Set(9, 1).contains(length), "Invalid UEBA field length: " + length)
            }
            {
              // p99: #opt[#i64]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.p99.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                fakeWriter.writeLong(value.p99.get)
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
        writer.writeLong(value.count)
        if (value.p50.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          writer.writeLong(value.p50.get)
        }
        if (value.p95.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          writer.writeLong(value.p95.get)
        }
        if (value.p99.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          writer.writeLong(value.p99.get)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, DurationStats] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          DurationStats(
            count = wire.readLong(),
            p50 = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(wire.readLong())),
            p95 = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(wire.readLong())),
            p99 = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(wire.readLong()))
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // p50: #opt[#i64]
      // p95: #opt[#i64]
      // p99: #opt[#i64]
      3
    }
  
    def baboonDomainVersion: String = DurationStats.baboonDomainVersion
    
    def baboonDomainIdentifier: String = DurationStats.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = DurationStats.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[DurationStats]] = Lazy(DurationStats_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[DurationStats]] = cachedLazyInstance
    override def instance: BaboonBinCodec[DurationStats] = LazyInstance.value
  }
}