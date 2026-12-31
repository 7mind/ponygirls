import scala.util.Try
import io.circe.Decoder.{decodeBoolean, decodeList, decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package chronicle.api {
  final case class ArchiveResult(
    rows: List[ArchiveRow],
    total: Long,
    nextCursor: Option[String],
    textScope: ArchiveTextScope,
    annChunkLimitPerOperand: Option[Int],
    relevanceOrdered: Boolean
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = ArchiveResult.baboonDomainVersion
    override def baboonDomainIdentifier: String = ArchiveResult.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = ArchiveResult.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = ArchiveResult.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = ArchiveResult.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = ArchiveResult.baboonMinReaderVersions
  }
  
  object ArchiveResult {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#ArchiveResult"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[ArchiveResult] = ArchiveResult_JsonCodec.instance
    def codecUeba: BaboonBinCodec[ArchiveResult] = ArchiveResult_UEBACodec.instance
  }
  
  object ArchiveResult_JsonCodec extends BaboonJsonCodec.BaseGenerated[ArchiveResult, BaboonJsonCodec[ArchiveResult]] {
    def encode(ctx: BaboonCodecContext, value: ArchiveResult): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "rows" -> Json.fromValues(value.rows.map(e => ArchiveRow_JsonCodec.instance.encode(ctx, e))),
        "total" -> Json.fromString(value.total.toString),
        "nextCursor" -> value.nextCursor.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "textScope" -> ArchiveTextScope_JsonCodec.instance.encode(ctx, value.textScope),
        "annChunkLimitPerOperand" -> value.annChunkLimitPerOperand.map(v => Json.fromInt(v)).getOrElse(Json.Null),
        "relevanceOrdered" -> Json.fromBoolean(value.relevanceOrdered)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ArchiveResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            rows <- getField(jsonObject, "rows").flatMap(v => decodeList(ArchiveRow_JsonCodec.circeDecoder)(v.hcursor))
            total <- getField(jsonObject, "total").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            nextCursor <- getField(jsonObject, "nextCursor").flatMap(v => decodeOption(decodeString)(v.hcursor))
            textScope <- getField(jsonObject, "textScope").flatMap(v => ArchiveTextScope_JsonCodec.circeDecoder(v.hcursor))
            annChunkLimitPerOperand <- getField(jsonObject, "annChunkLimitPerOperand").flatMap(v => decodeOption(BaboonJsonCodec.decodeInt)(v.hcursor))
            relevanceOrdered <- getField(jsonObject, "relevanceOrdered").flatMap(v => decodeBoolean(v.hcursor))
          } yield ArchiveResult(rows,total,nextCursor,textScope,annChunkLimitPerOperand,relevanceOrdered)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to ArchiveResult: object expected"))
      }
    }
  
    def baboonDomainVersion: String = ArchiveResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ArchiveResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ArchiveResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ArchiveResult]] = Lazy(ArchiveResult_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[ArchiveResult]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[ArchiveResult] = LazyInstance.value
  }
  
  
  object ArchiveResult_UEBACodec extends BaboonBinCodec.BaseGenerated[ArchiveResult, BaboonBinCodec[ArchiveResult]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ArchiveResult): Unit = {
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
              // rows: #lst[chronicle.api/:#ArchiveRow]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.rows.size)
              value.rows.foreach {
                i =>
                  ArchiveRow_UEBACodec.instance.encode(ctx, fakeWriter, i)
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
              // textScope: chronicle.api/:#ArchiveTextScope
              val before = writeMemoryStream.size()
              ArchiveTextScope_UEBACodec.instance.encode(ctx, fakeWriter, value.textScope)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // annChunkLimitPerOperand: #opt[#i32]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.annChunkLimitPerOperand.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                fakeWriter.writeInt(value.annChunkLimitPerOperand.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(Set(5, 1).contains(length), "Invalid UEBA field length: " + length)
            }
            {
              // relevanceOrdered: #bit
              val before = writeMemoryStream.size()
              fakeWriter.writeBoolean(value.relevanceOrdered)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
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
        writer.writeInt(value.rows.size)
        value.rows.foreach {
          i =>
            ArchiveRow_UEBACodec.instance.encode(ctx, writer, i)
        }
        writer.writeLong(value.total)
        if (value.nextCursor.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.nextCursor.get)
        }
        ArchiveTextScope_UEBACodec.instance.encode(ctx, writer, value.textScope)
        if (value.annChunkLimitPerOperand.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          writer.writeInt(value.annChunkLimitPerOperand.get)
        }
        writer.writeBoolean(value.relevanceOrdered)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ArchiveResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          ArchiveResult(
            rows = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => ArchiveRow_UEBACodec.instance.decode(ctx, wire).toTry.get).toList,
            total = wire.readLong(),
            nextCursor = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            textScope = ArchiveTextScope_UEBACodec.instance.decode(ctx, wire).toTry.get,
            annChunkLimitPerOperand = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(wire.readInt())),
            relevanceOrdered = _root_.ponygirls.wire.Ueba.flag(wire)
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // rows: #lst[chronicle.api/:#ArchiveRow]
      // nextCursor: #opt[#str]
      // annChunkLimitPerOperand: #opt[#i32]
      3
    }
  
    def baboonDomainVersion: String = ArchiveResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ArchiveResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ArchiveResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ArchiveResult]] = Lazy(ArchiveResult_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[ArchiveResult]] = cachedLazyInstance
    override def instance: BaboonBinCodec[ArchiveResult] = LazyInstance.value
  }
}