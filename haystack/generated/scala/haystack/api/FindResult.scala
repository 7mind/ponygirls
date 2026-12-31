import scala.util.Try
import io.circe.Decoder.{decodeBoolean, decodeList, decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package haystack.api {
  final case class FindResult(
    records: List[FindRecord],
    cursor: Option[String],
    mode: Option[RetrievalMode],
    defaulted: Boolean,
    fallbackReason: Option[String],
    relevanceOrdered: Boolean,
    total: Option[Long],
    nearestPerText: Option[Int],
    pending: Long
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = FindResult.baboonDomainVersion
    override def baboonDomainIdentifier: String = FindResult.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = FindResult.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = FindResult.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = FindResult.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = FindResult.baboonMinReaderVersions
  }
  
  object FindResult {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "haystack.api"
    def baboonTypeIdentifier: String = "haystack.api/:#FindResult"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[FindResult] = FindResult_JsonCodec.instance
    def codecUeba: BaboonBinCodec[FindResult] = FindResult_UEBACodec.instance
  }
  
  object FindResult_JsonCodec extends BaboonJsonCodec.BaseGenerated[FindResult, BaboonJsonCodec[FindResult]] {
    def encode(ctx: BaboonCodecContext, value: FindResult): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "records" -> Json.fromValues(value.records.map(e => FindRecord_JsonCodec.instance.encode(ctx, e))),
        "cursor" -> value.cursor.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "mode" -> value.mode.map(v => RetrievalMode_JsonCodec.instance.encode(ctx, v)).getOrElse(Json.Null),
        "defaulted" -> Json.fromBoolean(value.defaulted),
        "fallbackReason" -> value.fallbackReason.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "relevanceOrdered" -> Json.fromBoolean(value.relevanceOrdered),
        "total" -> value.total.map(v => Json.fromString(v.toString)).getOrElse(Json.Null),
        "nearestPerText" -> value.nearestPerText.map(v => Json.fromInt(v)).getOrElse(Json.Null),
        "pending" -> Json.fromString(value.pending.toString)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, FindResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            records <- getField(jsonObject, "records").flatMap(v => decodeList(FindRecord_JsonCodec.circeDecoder)(v.hcursor))
            cursor <- getField(jsonObject, "cursor").flatMap(v => decodeOption(decodeString)(v.hcursor))
            mode <- getField(jsonObject, "mode").flatMap(v => decodeOption(RetrievalMode_JsonCodec.circeDecoder)(v.hcursor))
            defaulted <- getField(jsonObject, "defaulted").flatMap(v => decodeBoolean(v.hcursor))
            fallbackReason <- getField(jsonObject, "fallbackReason").flatMap(v => decodeOption(decodeString)(v.hcursor))
            relevanceOrdered <- getField(jsonObject, "relevanceOrdered").flatMap(v => decodeBoolean(v.hcursor))
            total <- getField(jsonObject, "total").flatMap(v => decodeOption(BaboonJsonCodec.decodeLong)(v.hcursor))
            nearestPerText <- getField(jsonObject, "nearestPerText").flatMap(v => decodeOption(BaboonJsonCodec.decodeInt)(v.hcursor))
            pending <- getField(jsonObject, "pending").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
          } yield FindResult(records,cursor,mode,defaulted,fallbackReason,relevanceOrdered,total,nearestPerText,pending)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to FindResult: object expected"))
      }
    }
  
    def baboonDomainVersion: String = FindResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = FindResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = FindResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[FindResult]] = Lazy(FindResult_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[FindResult]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[FindResult] = LazyInstance.value
  }
  
  
  object FindResult_UEBACodec extends BaboonBinCodec.BaseGenerated[FindResult, BaboonBinCodec[FindResult]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: FindResult): Unit = {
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
              // records: #lst[haystack.api/:#FindRecord]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.records.size)
              value.records.foreach {
                i =>
                  FindRecord_UEBACodec.instance.encode(ctx, fakeWriter, i)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // cursor: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.cursor.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.cursor.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // mode: #opt[haystack.api/:#RetrievalMode]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.mode.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                RetrievalMode_UEBACodec.instance.encode(ctx, fakeWriter, value.mode.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(Set(2, 1).contains(length), "Invalid UEBA field length: " + length)
            }
            {
              // defaulted: #bit
              val before = writeMemoryStream.size()
              fakeWriter.writeBoolean(value.defaulted)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // fallbackReason: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.fallbackReason.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.fallbackReason.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // relevanceOrdered: #bit
              val before = writeMemoryStream.size()
              fakeWriter.writeBoolean(value.relevanceOrdered)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // total: #opt[#i64]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.total.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                fakeWriter.writeLong(value.total.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(Set(9, 1).contains(length), "Invalid UEBA field length: " + length)
            }
            {
              // nearestPerText: #opt[#i32]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.nearestPerText.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                fakeWriter.writeInt(value.nearestPerText.get)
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
        writer.writeInt(value.records.size)
        value.records.foreach {
          i =>
            FindRecord_UEBACodec.instance.encode(ctx, writer, i)
        }
        if (value.cursor.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.cursor.get)
        }
        if (value.mode.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          RetrievalMode_UEBACodec.instance.encode(ctx, writer, value.mode.get)
        }
        writer.writeBoolean(value.defaulted)
        if (value.fallbackReason.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.fallbackReason.get)
        }
        writer.writeBoolean(value.relevanceOrdered)
        if (value.total.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          writer.writeLong(value.total.get)
        }
        if (value.nearestPerText.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          writer.writeInt(value.nearestPerText.get)
        }
        writer.writeLong(value.pending)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, FindResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          FindResult(
            records = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => FindRecord_UEBACodec.instance.decode(ctx, wire).toTry.get).toList,
            cursor = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            mode = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(RetrievalMode_UEBACodec.instance.decode(ctx, wire).toTry.get)),
            defaulted = _root_.ponygirls.wire.Ueba.flag(wire),
            fallbackReason = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            relevanceOrdered = _root_.ponygirls.wire.Ueba.flag(wire),
            total = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(wire.readLong())),
            nearestPerText = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(wire.readInt())),
            pending = wire.readLong()
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // records: #lst[haystack.api/:#FindRecord]
      // cursor: #opt[#str]
      // mode: #opt[haystack.api/:#RetrievalMode]
      // fallbackReason: #opt[#str]
      // total: #opt[#i64]
      // nearestPerText: #opt[#i32]
      6
    }
  
    def baboonDomainVersion: String = FindResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = FindResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = FindResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[FindResult]] = Lazy(FindResult_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[FindResult]] = cachedLazyInstance
    override def instance: BaboonBinCodec[FindResult] = LazyInstance.value
  }
}