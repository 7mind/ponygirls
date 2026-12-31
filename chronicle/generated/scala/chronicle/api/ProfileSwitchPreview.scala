import scala.util.Try
import io.circe.Decoder.decodeString
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package chronicle.api {
  final case class ProfileSwitchPreview(
    ownerId: String,
    actor: String,
    currentProfile: String,
    targetProfile: String,
    selectionHash: String,
    backfillJobs: Int
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = ProfileSwitchPreview.baboonDomainVersion
    override def baboonDomainIdentifier: String = ProfileSwitchPreview.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = ProfileSwitchPreview.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = ProfileSwitchPreview.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = ProfileSwitchPreview.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = ProfileSwitchPreview.baboonMinReaderVersions
  }
  
  object ProfileSwitchPreview {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#ProfileSwitchPreview"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[ProfileSwitchPreview] = ProfileSwitchPreview_JsonCodec.instance
    def codecUeba: BaboonBinCodec[ProfileSwitchPreview] = ProfileSwitchPreview_UEBACodec.instance
  }
  
  object ProfileSwitchPreview_JsonCodec extends BaboonJsonCodec.BaseGenerated[ProfileSwitchPreview, BaboonJsonCodec[ProfileSwitchPreview]] {
    def encode(ctx: BaboonCodecContext, value: ProfileSwitchPreview): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "ownerId" -> Json.fromString(value.ownerId),
        "actor" -> Json.fromString(value.actor),
        "currentProfile" -> Json.fromString(value.currentProfile),
        "targetProfile" -> Json.fromString(value.targetProfile),
        "selectionHash" -> Json.fromString(value.selectionHash),
        "backfillJobs" -> Json.fromInt(value.backfillJobs)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ProfileSwitchPreview] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            ownerId <- getField(jsonObject, "ownerId").flatMap(v => decodeString(v.hcursor))
            actor <- getField(jsonObject, "actor").flatMap(v => decodeString(v.hcursor))
            currentProfile <- getField(jsonObject, "currentProfile").flatMap(v => decodeString(v.hcursor))
            targetProfile <- getField(jsonObject, "targetProfile").flatMap(v => decodeString(v.hcursor))
            selectionHash <- getField(jsonObject, "selectionHash").flatMap(v => decodeString(v.hcursor))
            backfillJobs <- getField(jsonObject, "backfillJobs").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
          } yield ProfileSwitchPreview(ownerId,actor,currentProfile,targetProfile,selectionHash,backfillJobs)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to ProfileSwitchPreview: object expected"))
      }
    }
  
    def baboonDomainVersion: String = ProfileSwitchPreview.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ProfileSwitchPreview.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ProfileSwitchPreview.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ProfileSwitchPreview]] = Lazy(ProfileSwitchPreview_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[ProfileSwitchPreview]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[ProfileSwitchPreview] = LazyInstance.value
  }
  
  
  object ProfileSwitchPreview_UEBACodec extends BaboonBinCodec.BaseGenerated[ProfileSwitchPreview, BaboonBinCodec[ProfileSwitchPreview]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ProfileSwitchPreview): Unit = {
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
              // ownerId: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.ownerId)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // actor: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.actor)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // currentProfile: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.currentProfile)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // targetProfile: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.targetProfile)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // selectionHash: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.selectionHash)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // backfillJobs: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.backfillJobs)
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
        BaboonBinTools.writeString(writer, value.ownerId)
        BaboonBinTools.writeString(writer, value.actor)
        BaboonBinTools.writeString(writer, value.currentProfile)
        BaboonBinTools.writeString(writer, value.targetProfile)
        BaboonBinTools.writeString(writer, value.selectionHash)
        writer.writeInt(value.backfillJobs)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ProfileSwitchPreview] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          ProfileSwitchPreview(
            ownerId = _root_.ponygirls.wire.Ueba.string(wire),
            actor = _root_.ponygirls.wire.Ueba.string(wire),
            currentProfile = _root_.ponygirls.wire.Ueba.string(wire),
            targetProfile = _root_.ponygirls.wire.Ueba.string(wire),
            selectionHash = _root_.ponygirls.wire.Ueba.string(wire),
            backfillJobs = wire.readInt()
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // ownerId: #str
      // actor: #str
      // currentProfile: #str
      // targetProfile: #str
      // selectionHash: #str
      5
    }
  
    def baboonDomainVersion: String = ProfileSwitchPreview.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ProfileSwitchPreview.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ProfileSwitchPreview.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ProfileSwitchPreview]] = Lazy(ProfileSwitchPreview_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[ProfileSwitchPreview]] = cachedLazyInstance
    override def instance: BaboonBinCodec[ProfileSwitchPreview] = LazyInstance.value
  }
}