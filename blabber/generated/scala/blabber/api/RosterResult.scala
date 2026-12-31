import scala.util.Try
import io.circe.Decoder.decodeList
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package blabber.api {
  final case class RosterResult(
    room: RoomInfo,
    participants: List[Participant]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = RosterResult.baboonDomainVersion
    override def baboonDomainIdentifier: String = RosterResult.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = RosterResult.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = RosterResult.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = RosterResult.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = RosterResult.baboonMinReaderVersions
  }
  
  object RosterResult {
    def baboonDomainVersion: String = "0.2.0"
    def baboonDomainIdentifier: String = "blabber.api"
    def baboonTypeIdentifier: String = "blabber.api/:#RosterResult"
    private lazy val _baboonSameInVersions: List[String] = List("0.2.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.2.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.2.0", "prefix-compact" -> "0.2.0", "prefix-any-mode" -> "0.2.0", "identical" -> "0.2.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[RosterResult] = RosterResult_JsonCodec.instance
    def codecUeba: BaboonBinCodec[RosterResult] = RosterResult_UEBACodec.instance
  }
  
  object RosterResult_JsonCodec extends BaboonJsonCodec.BaseGenerated[RosterResult, BaboonJsonCodec[RosterResult]] {
    def encode(ctx: BaboonCodecContext, value: RosterResult): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "room" -> RoomInfo_JsonCodec.instance.encode(ctx, value.room),
        "participants" -> Json.fromValues(value.participants.map(e => Participant_JsonCodec.instance.encode(ctx, e)))
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, RosterResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            room <- getField(jsonObject, "room").flatMap(v => RoomInfo_JsonCodec.circeDecoder(v.hcursor))
            participants <- getField(jsonObject, "participants").flatMap(v => decodeList(Participant_JsonCodec.circeDecoder)(v.hcursor))
          } yield RosterResult(room,participants)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to RosterResult: object expected"))
      }
    }
  
    def baboonDomainVersion: String = RosterResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = RosterResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = RosterResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[RosterResult]] = Lazy(RosterResult_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[RosterResult]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[RosterResult] = LazyInstance.value
  }
  
  
  object RosterResult_UEBACodec extends BaboonBinCodec.BaseGenerated[RosterResult, BaboonBinCodec[RosterResult]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: RosterResult): Unit = {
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
              // room: blabber.api/:#RoomInfo
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              RoomInfo_UEBACodec.instance.encode(ctx, fakeWriter, value.room)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // participants: #lst[blabber.api/:#Participant]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.participants.size)
              value.participants.foreach {
                i =>
                  Participant_UEBACodec.instance.encode(ctx, fakeWriter, i)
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
        RoomInfo_UEBACodec.instance.encode(ctx, writer, value.room)
        writer.writeInt(value.participants.size)
        value.participants.foreach {
          i =>
            Participant_UEBACodec.instance.encode(ctx, writer, i)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, RosterResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          RosterResult(
            room = RoomInfo_UEBACodec.instance.decode(ctx, wire).toTry.get,
            participants = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => Participant_UEBACodec.instance.decode(ctx, wire).toTry.get).toList
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // room: blabber.api/:#RoomInfo
      // participants: #lst[blabber.api/:#Participant]
      2
    }
  
    def baboonDomainVersion: String = RosterResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = RosterResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = RosterResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[RosterResult]] = Lazy(RosterResult_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[RosterResult]] = cachedLazyInstance
    override def instance: BaboonBinCodec[RosterResult] = LazyInstance.value
  }
}