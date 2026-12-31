import scala.util.Try
import io.circe.Decoder.{decodeList, decodeOption}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ponygirls.models.api {
  final case class IndexSeries(
    sources: List[Option[Long]],
    embedded: List[Option[Long]],
    pending: List[Option[Long]],
    pendingMax: List[Option[Long]],
    failed: List[Option[Long]]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = IndexSeries.baboonDomainVersion
    override def baboonDomainIdentifier: String = IndexSeries.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = IndexSeries.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = IndexSeries.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = IndexSeries.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = IndexSeries.baboonMinReaderVersions
  }
  
  object IndexSeries {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "ponygirls.models.api"
    def baboonTypeIdentifier: String = "ponygirls.models.api/:#IndexSeries"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[IndexSeries] = IndexSeries_JsonCodec.instance
    def codecUeba: BaboonBinCodec[IndexSeries] = IndexSeries_UEBACodec.instance
  }
  
  object IndexSeries_JsonCodec extends BaboonJsonCodec.BaseGenerated[IndexSeries, BaboonJsonCodec[IndexSeries]] {
    def encode(ctx: BaboonCodecContext, value: IndexSeries): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "sources" -> Json.fromValues(value.sources.map(e => e.map(v => Json.fromString(v.toString)).getOrElse(Json.Null))),
        "embedded" -> Json.fromValues(value.embedded.map(e => e.map(v => Json.fromString(v.toString)).getOrElse(Json.Null))),
        "pending" -> Json.fromValues(value.pending.map(e => e.map(v => Json.fromString(v.toString)).getOrElse(Json.Null))),
        "pendingMax" -> Json.fromValues(value.pendingMax.map(e => e.map(v => Json.fromString(v.toString)).getOrElse(Json.Null))),
        "failed" -> Json.fromValues(value.failed.map(e => e.map(v => Json.fromString(v.toString)).getOrElse(Json.Null)))
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, IndexSeries] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            sources <- getField(jsonObject, "sources").flatMap(v => decodeList(decodeOption(BaboonJsonCodec.decodeLong))(v.hcursor))
            embedded <- getField(jsonObject, "embedded").flatMap(v => decodeList(decodeOption(BaboonJsonCodec.decodeLong))(v.hcursor))
            pending <- getField(jsonObject, "pending").flatMap(v => decodeList(decodeOption(BaboonJsonCodec.decodeLong))(v.hcursor))
            pendingMax <- getField(jsonObject, "pendingMax").flatMap(v => decodeList(decodeOption(BaboonJsonCodec.decodeLong))(v.hcursor))
            failed <- getField(jsonObject, "failed").flatMap(v => decodeList(decodeOption(BaboonJsonCodec.decodeLong))(v.hcursor))
          } yield IndexSeries(sources,embedded,pending,pendingMax,failed)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to IndexSeries: object expected"))
      }
    }
  
    def baboonDomainVersion: String = IndexSeries.baboonDomainVersion
    
    def baboonDomainIdentifier: String = IndexSeries.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = IndexSeries.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[IndexSeries]] = Lazy(IndexSeries_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[IndexSeries]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[IndexSeries] = LazyInstance.value
  }
  
  
  object IndexSeries_UEBACodec extends BaboonBinCodec.BaseGenerated[IndexSeries, BaboonBinCodec[IndexSeries]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: IndexSeries): Unit = {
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
              // sources: #lst[#opt[#i64]]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.sources.size)
              value.sources.foreach {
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
              // embedded: #lst[#opt[#i64]]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.embedded.size)
              value.embedded.foreach {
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
              // pending: #lst[#opt[#i64]]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.pending.size)
              value.pending.foreach {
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
              // pendingMax: #lst[#opt[#i64]]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.pendingMax.size)
              value.pendingMax.foreach {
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
              // failed: #lst[#opt[#i64]]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.failed.size)
              value.failed.foreach {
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
        writer.writeInt(value.sources.size)
        value.sources.foreach {
          i =>
            if (i.isEmpty) {
              writer.writeByte(0);
            }
            else {
              writer.writeByte(1);
              writer.writeLong(i.get)
            }
        }
        writer.writeInt(value.embedded.size)
        value.embedded.foreach {
          i =>
            if (i.isEmpty) {
              writer.writeByte(0);
            }
            else {
              writer.writeByte(1);
              writer.writeLong(i.get)
            }
        }
        writer.writeInt(value.pending.size)
        value.pending.foreach {
          i =>
            if (i.isEmpty) {
              writer.writeByte(0);
            }
            else {
              writer.writeByte(1);
              writer.writeLong(i.get)
            }
        }
        writer.writeInt(value.pendingMax.size)
        value.pendingMax.foreach {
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
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, IndexSeries] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          IndexSeries(
            sources = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(wire.readLong()))).toList,
            embedded = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(wire.readLong()))).toList,
            pending = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(wire.readLong()))).toList,
            pendingMax = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(wire.readLong()))).toList,
            failed = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(wire.readLong()))).toList
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // sources: #lst[#opt[#i64]]
      // embedded: #lst[#opt[#i64]]
      // pending: #lst[#opt[#i64]]
      // pendingMax: #lst[#opt[#i64]]
      // failed: #lst[#opt[#i64]]
      5
    }
  
    def baboonDomainVersion: String = IndexSeries.baboonDomainVersion
    
    def baboonDomainIdentifier: String = IndexSeries.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = IndexSeries.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[IndexSeries]] = Lazy(IndexSeries_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[IndexSeries]] = cachedLazyInstance
    override def instance: BaboonBinCodec[IndexSeries] = LazyInstance.value
  }
}