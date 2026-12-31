import scala.util.Try
import io.circe.Decoder.decodeString
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package blabber.api {
  final case class LeaveRequest(
    room: String
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = LeaveRequest.baboonDomainVersion
    override def baboonDomainIdentifier: String = LeaveRequest.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = LeaveRequest.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = LeaveRequest.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = LeaveRequest.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = LeaveRequest.baboonMinReaderVersions
  }
  
  object LeaveRequest {
    def baboonDomainVersion: String = "0.2.0"
    def baboonDomainIdentifier: String = "blabber.api"
    def baboonTypeIdentifier: String = "blabber.api/:#LeaveRequest"
    private lazy val _baboonSameInVersions: List[String] = List("0.2.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.2.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.2.0", "prefix-compact" -> "0.2.0", "prefix-any-mode" -> "0.2.0", "identical" -> "0.2.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[LeaveRequest] = LeaveRequest_JsonCodec.instance
    def codecUeba: BaboonBinCodec[LeaveRequest] = LeaveRequest_UEBACodec.instance
  }
  
  object LeaveRequest_JsonCodec extends BaboonJsonCodec.BaseGenerated[LeaveRequest, BaboonJsonCodec[LeaveRequest]] {
    def encode(ctx: BaboonCodecContext, value: LeaveRequest): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "room" -> Json.fromString(value.room)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, LeaveRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            room <- getField(jsonObject, "room").flatMap(v => decodeString(v.hcursor))
          } yield LeaveRequest(room)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to LeaveRequest: object expected"))
      }
    }
  
    def baboonDomainVersion: String = LeaveRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = LeaveRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = LeaveRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[LeaveRequest]] = Lazy(LeaveRequest_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[LeaveRequest]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[LeaveRequest] = LazyInstance.value
  }
  
  
  object LeaveRequest_UEBACodec extends BaboonBinCodec.BaseGenerated[LeaveRequest, BaboonBinCodec[LeaveRequest]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: LeaveRequest): Unit = {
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
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, LeaveRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          LeaveRequest(
            room = _root_.ponygirls.wire.Ueba.string(wire)
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // room: #str
      1
    }
  
    def baboonDomainVersion: String = LeaveRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = LeaveRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = LeaveRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[LeaveRequest]] = Lazy(LeaveRequest_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[LeaveRequest]] = cachedLazyInstance
    override def instance: BaboonBinCodec[LeaveRequest] = LazyInstance.value
  }
}