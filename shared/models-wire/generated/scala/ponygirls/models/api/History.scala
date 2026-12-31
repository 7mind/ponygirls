import scala.util.Try
import io.circe.Decoder.{decodeList, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ponygirls.models.api {
  final case class History(
    version: Int,
    range: String,
    from: String,
    until: String,
    stepSeconds: Int,
    covered: List[Int],
    calls: List[Calls],
    index: IndexSeries,
    marks: List[Mark]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = History.baboonDomainVersion
    override def baboonDomainIdentifier: String = History.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = History.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = History.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = History.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = History.baboonMinReaderVersions
  }
  
  object History {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "ponygirls.models.api"
    def baboonTypeIdentifier: String = "ponygirls.models.api/:#History"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[History] = History_JsonCodec.instance
    def codecUeba: BaboonBinCodec[History] = History_UEBACodec.instance
  }
  
  object History_JsonCodec extends BaboonJsonCodec.BaseGenerated[History, BaboonJsonCodec[History]] {
    def encode(ctx: BaboonCodecContext, value: History): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "version" -> Json.fromInt(value.version),
        "range" -> Json.fromString(value.range),
        "from" -> Json.fromString(value.from),
        "until" -> Json.fromString(value.until),
        "stepSeconds" -> Json.fromInt(value.stepSeconds),
        "covered" -> Json.fromValues(value.covered.map(e => Json.fromInt(e))),
        "calls" -> Json.fromValues(value.calls.map(e => Calls_JsonCodec.instance.encode(ctx, e))),
        "index" -> IndexSeries_JsonCodec.instance.encode(ctx, value.index),
        "marks" -> Json.fromValues(value.marks.map(e => Mark_JsonCodec.instance.encode(ctx, e)))
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, History] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            version <- getField(jsonObject, "version").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            range <- getField(jsonObject, "range").flatMap(v => decodeString(v.hcursor))
            from <- getField(jsonObject, "from").flatMap(v => decodeString(v.hcursor))
            until <- getField(jsonObject, "until").flatMap(v => decodeString(v.hcursor))
            stepSeconds <- getField(jsonObject, "stepSeconds").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            covered <- getField(jsonObject, "covered").flatMap(v => decodeList(BaboonJsonCodec.decodeInt)(v.hcursor))
            calls <- getField(jsonObject, "calls").flatMap(v => decodeList(Calls_JsonCodec.circeDecoder)(v.hcursor))
            index <- getField(jsonObject, "index").flatMap(v => IndexSeries_JsonCodec.circeDecoder(v.hcursor))
            marks <- getField(jsonObject, "marks").flatMap(v => decodeList(Mark_JsonCodec.circeDecoder)(v.hcursor))
          } yield History(version,range,from,until,stepSeconds,covered,calls,index,marks)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to History: object expected"))
      }
    }
  
    def baboonDomainVersion: String = History.baboonDomainVersion
    
    def baboonDomainIdentifier: String = History.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = History.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[History]] = Lazy(History_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[History]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[History] = LazyInstance.value
  }
  
  
  object History_UEBACodec extends BaboonBinCodec.BaseGenerated[History, BaboonBinCodec[History]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: History): Unit = {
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
              // version: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.version)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // range: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.range)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // from: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.from)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // until: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.until)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // stepSeconds: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.stepSeconds)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // covered: #lst[#i32]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.covered.size)
              value.covered.foreach {
                i =>
                  fakeWriter.writeInt(i)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // calls: #lst[ponygirls.models.api/:#Calls]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.calls.size)
              value.calls.foreach {
                i =>
                  Calls_UEBACodec.instance.encode(ctx, fakeWriter, i)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // index: ponygirls.models.api/:#IndexSeries
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              IndexSeries_UEBACodec.instance.encode(ctx, fakeWriter, value.index)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // marks: #lst[ponygirls.models.api/:#Mark]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.marks.size)
              value.marks.foreach {
                i =>
                  Mark_UEBACodec.instance.encode(ctx, fakeWriter, i)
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
        writer.writeInt(value.version)
        BaboonBinTools.writeString(writer, value.range)
        BaboonBinTools.writeString(writer, value.from)
        BaboonBinTools.writeString(writer, value.until)
        writer.writeInt(value.stepSeconds)
        writer.writeInt(value.covered.size)
        value.covered.foreach {
          i =>
            writer.writeInt(i)
        }
        writer.writeInt(value.calls.size)
        value.calls.foreach {
          i =>
            Calls_UEBACodec.instance.encode(ctx, writer, i)
        }
        IndexSeries_UEBACodec.instance.encode(ctx, writer, value.index)
        writer.writeInt(value.marks.size)
        value.marks.foreach {
          i =>
            Mark_UEBACodec.instance.encode(ctx, writer, i)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, History] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          History(
            version = wire.readInt(),
            range = _root_.ponygirls.wire.Ueba.string(wire),
            from = _root_.ponygirls.wire.Ueba.string(wire),
            until = _root_.ponygirls.wire.Ueba.string(wire),
            stepSeconds = wire.readInt(),
            covered = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => wire.readInt()).toList,
            calls = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => Calls_UEBACodec.instance.decode(ctx, wire).toTry.get).toList,
            index = IndexSeries_UEBACodec.instance.decode(ctx, wire).toTry.get,
            marks = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => Mark_UEBACodec.instance.decode(ctx, wire).toTry.get).toList
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // range: #str
      // from: #str
      // until: #str
      // covered: #lst[#i32]
      // calls: #lst[ponygirls.models.api/:#Calls]
      // index: ponygirls.models.api/:#IndexSeries
      // marks: #lst[ponygirls.models.api/:#Mark]
      7
    }
  
    def baboonDomainVersion: String = History.baboonDomainVersion
    
    def baboonDomainIdentifier: String = History.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = History.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[History]] = Lazy(History_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[History]] = cachedLazyInstance
    override def instance: BaboonBinCodec[History] = LazyInstance.value
  }
}