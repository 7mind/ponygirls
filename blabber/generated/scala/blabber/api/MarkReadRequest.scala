import scala.util.Try
import io.circe.Decoder.decodeString
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package blabber.api {
  final case class MarkReadRequest(
    room: String,
    seq: Int
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = MarkReadRequest.baboonDomainVersion
    override def baboonDomainIdentifier: String = MarkReadRequest.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = MarkReadRequest.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = MarkReadRequest.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = MarkReadRequest.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = MarkReadRequest.baboonMinReaderVersions
  }
  
  object MarkReadRequest {
    def baboonDomainVersion: String = "0.2.0"
    def baboonDomainIdentifier: String = "blabber.api"
    def baboonTypeIdentifier: String = "blabber.api/:#MarkReadRequest"
    private lazy val _baboonSameInVersions: List[String] = List("0.2.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.2.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.2.0", "prefix-compact" -> "0.2.0", "prefix-any-mode" -> "0.2.0", "identical" -> "0.2.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[MarkReadRequest] = MarkReadRequest_JsonCodec.instance
    def codecUeba: BaboonBinCodec[MarkReadRequest] = MarkReadRequest_UEBACodec.instance
  }
  
  object MarkReadRequest_JsonCodec extends BaboonJsonCodec.BaseGenerated[MarkReadRequest, BaboonJsonCodec[MarkReadRequest]] {
    def encode(ctx: BaboonCodecContext, value: MarkReadRequest): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "room" -> Json.fromString(value.room),
        "seq" -> Json.fromInt(value.seq)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, MarkReadRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            room <- getField(jsonObject, "room").flatMap(v => decodeString(v.hcursor))
            seq <- getField(jsonObject, "seq").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
          } yield MarkReadRequest(room,seq)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to MarkReadRequest: object expected"))
      }
    }
  
    def baboonDomainVersion: String = MarkReadRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = MarkReadRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = MarkReadRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[MarkReadRequest]] = Lazy(MarkReadRequest_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[MarkReadRequest]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[MarkReadRequest] = LazyInstance.value
  }
  
  
  object MarkReadRequest_UEBACodec extends BaboonBinCodec.BaseGenerated[MarkReadRequest, BaboonBinCodec[MarkReadRequest]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: MarkReadRequest): Unit = {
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
              // seq: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.seq)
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
        writer.writeInt(value.seq)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, MarkReadRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          MarkReadRequest(
            room = _root_.ponygirls.wire.Ueba.string(wire),
            seq = wire.readInt()
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // room: #str
      1
    }
  
    def baboonDomainVersion: String = MarkReadRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = MarkReadRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = MarkReadRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[MarkReadRequest]] = Lazy(MarkReadRequest_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[MarkReadRequest]] = cachedLazyInstance
    override def instance: BaboonBinCodec[MarkReadRequest] = LazyInstance.value
  }
}