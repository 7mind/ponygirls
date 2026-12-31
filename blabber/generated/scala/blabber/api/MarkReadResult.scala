import scala.util.Try
import io.circe.Decoder.decodeString
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package blabber.api {
  final case class MarkReadResult(
    room: String,
    readSeq: Int
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = MarkReadResult.baboonDomainVersion
    override def baboonDomainIdentifier: String = MarkReadResult.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = MarkReadResult.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = MarkReadResult.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = MarkReadResult.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = MarkReadResult.baboonMinReaderVersions
  }
  
  object MarkReadResult {
    def baboonDomainVersion: String = "0.2.0"
    def baboonDomainIdentifier: String = "blabber.api"
    def baboonTypeIdentifier: String = "blabber.api/:#MarkReadResult"
    private lazy val _baboonSameInVersions: List[String] = List("0.2.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.2.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.2.0", "prefix-compact" -> "0.2.0", "prefix-any-mode" -> "0.2.0", "identical" -> "0.2.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[MarkReadResult] = MarkReadResult_JsonCodec.instance
    def codecUeba: BaboonBinCodec[MarkReadResult] = MarkReadResult_UEBACodec.instance
  }
  
  object MarkReadResult_JsonCodec extends BaboonJsonCodec.BaseGenerated[MarkReadResult, BaboonJsonCodec[MarkReadResult]] {
    def encode(ctx: BaboonCodecContext, value: MarkReadResult): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "room" -> Json.fromString(value.room),
        "readSeq" -> Json.fromInt(value.readSeq)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, MarkReadResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            room <- getField(jsonObject, "room").flatMap(v => decodeString(v.hcursor))
            readSeq <- getField(jsonObject, "readSeq").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
          } yield MarkReadResult(room,readSeq)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to MarkReadResult: object expected"))
      }
    }
  
    def baboonDomainVersion: String = MarkReadResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = MarkReadResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = MarkReadResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[MarkReadResult]] = Lazy(MarkReadResult_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[MarkReadResult]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[MarkReadResult] = LazyInstance.value
  }
  
  
  object MarkReadResult_UEBACodec extends BaboonBinCodec.BaseGenerated[MarkReadResult, BaboonBinCodec[MarkReadResult]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: MarkReadResult): Unit = {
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
              // room: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.room)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // readSeq: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.readSeq)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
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
        BaboonBinTools.writeString(writer, value.room)
        writer.writeInt(value.readSeq)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, MarkReadResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          MarkReadResult(
            room = _root_.ponygirls.wire.Ueba.string(wire),
            readSeq = wire.readInt()
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // room: #str
      1
    }
  
    def baboonDomainVersion: String = MarkReadResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = MarkReadResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = MarkReadResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[MarkReadResult]] = Lazy(MarkReadResult_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[MarkReadResult]] = cachedLazyInstance
    override def instance: BaboonBinCodec[MarkReadResult] = LazyInstance.value
  }
}