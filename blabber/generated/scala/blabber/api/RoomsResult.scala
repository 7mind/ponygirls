import scala.util.Try
import io.circe.Decoder.decodeList
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package blabber.api {
  final case class RoomsResult(
    rooms: List[RoomEntry]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = RoomsResult.baboonDomainVersion
    override def baboonDomainIdentifier: String = RoomsResult.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = RoomsResult.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = RoomsResult.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = RoomsResult.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = RoomsResult.baboonMinReaderVersions
  }
  
  object RoomsResult {
    def baboonDomainVersion: String = "0.2.0"
    def baboonDomainIdentifier: String = "blabber.api"
    def baboonTypeIdentifier: String = "blabber.api/:#RoomsResult"
    private lazy val _baboonSameInVersions: List[String] = List("0.2.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.2.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.2.0", "prefix-compact" -> "0.2.0", "prefix-any-mode" -> "0.2.0", "identical" -> "0.2.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[RoomsResult] = RoomsResult_JsonCodec.instance
    def codecUeba: BaboonBinCodec[RoomsResult] = RoomsResult_UEBACodec.instance
  }
  
  object RoomsResult_JsonCodec extends BaboonJsonCodec.BaseGenerated[RoomsResult, BaboonJsonCodec[RoomsResult]] {
    def encode(ctx: BaboonCodecContext, value: RoomsResult): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "rooms" -> Json.fromValues(value.rooms.map(e => RoomEntry_JsonCodec.instance.encode(ctx, e)))
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, RoomsResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            rooms <- getField(jsonObject, "rooms").flatMap(v => decodeList(RoomEntry_JsonCodec.circeDecoder)(v.hcursor))
          } yield RoomsResult(rooms)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to RoomsResult: object expected"))
      }
    }
  
    def baboonDomainVersion: String = RoomsResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = RoomsResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = RoomsResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[RoomsResult]] = Lazy(RoomsResult_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[RoomsResult]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[RoomsResult] = LazyInstance.value
  }
  
  
  object RoomsResult_UEBACodec extends BaboonBinCodec.BaseGenerated[RoomsResult, BaboonBinCodec[RoomsResult]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: RoomsResult): Unit = {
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
              // rooms: #lst[blabber.api/:#RoomEntry]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.rooms.size)
              value.rooms.foreach {
                i =>
                  RoomEntry_UEBACodec.instance.encode(ctx, fakeWriter, i)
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
        writer.writeInt(value.rooms.size)
        value.rooms.foreach {
          i =>
            RoomEntry_UEBACodec.instance.encode(ctx, writer, i)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, RoomsResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          RoomsResult(
            rooms = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => RoomEntry_UEBACodec.instance.decode(ctx, wire).toTry.get).toList
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // rooms: #lst[blabber.api/:#RoomEntry]
      1
    }
  
    def baboonDomainVersion: String = RoomsResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = RoomsResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = RoomsResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[RoomsResult]] = Lazy(RoomsResult_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[RoomsResult]] = cachedLazyInstance
    override def instance: BaboonBinCodec[RoomsResult] = LazyInstance.value
  }
}