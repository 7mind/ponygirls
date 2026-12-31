import scala.util.Try
import io.circe.Decoder.decodeList
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package blabber.api {
  final case class AttachResult(
    room: RoomInfo,
    participant: Participant,
    cursor: Int,
    roster: List[Participant]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = AttachResult.baboonDomainVersion
    override def baboonDomainIdentifier: String = AttachResult.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = AttachResult.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = AttachResult.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = AttachResult.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = AttachResult.baboonMinReaderVersions
  }
  
  object AttachResult {
    def baboonDomainVersion: String = "0.2.0"
    def baboonDomainIdentifier: String = "blabber.api"
    def baboonTypeIdentifier: String = "blabber.api/:#AttachResult"
    private lazy val _baboonSameInVersions: List[String] = List("0.2.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.2.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.2.0", "prefix-compact" -> "0.2.0", "prefix-any-mode" -> "0.2.0", "identical" -> "0.2.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[AttachResult] = AttachResult_JsonCodec.instance
    def codecUeba: BaboonBinCodec[AttachResult] = AttachResult_UEBACodec.instance
  }
  
  object AttachResult_JsonCodec extends BaboonJsonCodec.BaseGenerated[AttachResult, BaboonJsonCodec[AttachResult]] {
    def encode(ctx: BaboonCodecContext, value: AttachResult): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "room" -> RoomInfo_JsonCodec.instance.encode(ctx, value.room),
        "participant" -> Participant_JsonCodec.instance.encode(ctx, value.participant),
        "cursor" -> Json.fromInt(value.cursor),
        "roster" -> Json.fromValues(value.roster.map(e => Participant_JsonCodec.instance.encode(ctx, e)))
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, AttachResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            room <- getField(jsonObject, "room").flatMap(v => RoomInfo_JsonCodec.circeDecoder(v.hcursor))
            participant <- getField(jsonObject, "participant").flatMap(v => Participant_JsonCodec.circeDecoder(v.hcursor))
            cursor <- getField(jsonObject, "cursor").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            roster <- getField(jsonObject, "roster").flatMap(v => decodeList(Participant_JsonCodec.circeDecoder)(v.hcursor))
          } yield AttachResult(room,participant,cursor,roster)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to AttachResult: object expected"))
      }
    }
  
    def baboonDomainVersion: String = AttachResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = AttachResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = AttachResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[AttachResult]] = Lazy(AttachResult_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[AttachResult]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[AttachResult] = LazyInstance.value
  }
  
  
  object AttachResult_UEBACodec extends BaboonBinCodec.BaseGenerated[AttachResult, BaboonBinCodec[AttachResult]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: AttachResult): Unit = {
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
              // participant: blabber.api/:#Participant
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              Participant_UEBACodec.instance.encode(ctx, fakeWriter, value.participant)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // cursor: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.cursor)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // roster: #lst[blabber.api/:#Participant]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.roster.size)
              value.roster.foreach {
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
        Participant_UEBACodec.instance.encode(ctx, writer, value.participant)
        writer.writeInt(value.cursor)
        writer.writeInt(value.roster.size)
        value.roster.foreach {
          i =>
            Participant_UEBACodec.instance.encode(ctx, writer, i)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, AttachResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          AttachResult(
            room = RoomInfo_UEBACodec.instance.decode(ctx, wire).toTry.get,
            participant = Participant_UEBACodec.instance.decode(ctx, wire).toTry.get,
            cursor = wire.readInt(),
            roster = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => Participant_UEBACodec.instance.decode(ctx, wire).toTry.get).toList
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // room: blabber.api/:#RoomInfo
      // participant: blabber.api/:#Participant
      // roster: #lst[blabber.api/:#Participant]
      3
    }
  
    def baboonDomainVersion: String = AttachResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = AttachResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = AttachResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[AttachResult]] = Lazy(AttachResult_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[AttachResult]] = cachedLazyInstance
    override def instance: BaboonBinCodec[AttachResult] = LazyInstance.value
  }
}