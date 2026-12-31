import scala.util.Try
import io.circe.Decoder.{decodeString, decodeUUID}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream
import java.util.UUID

package chronicle.api {
  final case class ProfileSwitchReceipt(
    requestId: UUID,
    targetProfile: String,
    backfillJobs: Int
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = ProfileSwitchReceipt.baboonDomainVersion
    override def baboonDomainIdentifier: String = ProfileSwitchReceipt.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = ProfileSwitchReceipt.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = ProfileSwitchReceipt.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = ProfileSwitchReceipt.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = ProfileSwitchReceipt.baboonMinReaderVersions
  }
  
  object ProfileSwitchReceipt {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#ProfileSwitchReceipt"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[ProfileSwitchReceipt] = ProfileSwitchReceipt_JsonCodec.instance
    def codecUeba: BaboonBinCodec[ProfileSwitchReceipt] = ProfileSwitchReceipt_UEBACodec.instance
  }
  
  object ProfileSwitchReceipt_JsonCodec extends BaboonJsonCodec.BaseGenerated[ProfileSwitchReceipt, BaboonJsonCodec[ProfileSwitchReceipt]] {
    def encode(ctx: BaboonCodecContext, value: ProfileSwitchReceipt): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "requestId" -> Json.fromString(value.requestId.toString()),
        "targetProfile" -> Json.fromString(value.targetProfile),
        "backfillJobs" -> Json.fromInt(value.backfillJobs)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ProfileSwitchReceipt] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            requestId <- getField(jsonObject, "requestId").flatMap(v => decodeUUID(v.hcursor))
            targetProfile <- getField(jsonObject, "targetProfile").flatMap(v => decodeString(v.hcursor))
            backfillJobs <- getField(jsonObject, "backfillJobs").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
          } yield ProfileSwitchReceipt(requestId,targetProfile,backfillJobs)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to ProfileSwitchReceipt: object expected"))
      }
    }
  
    def baboonDomainVersion: String = ProfileSwitchReceipt.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ProfileSwitchReceipt.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ProfileSwitchReceipt.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ProfileSwitchReceipt]] = Lazy(ProfileSwitchReceipt_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[ProfileSwitchReceipt]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[ProfileSwitchReceipt] = LazyInstance.value
  }
  
  
  object ProfileSwitchReceipt_UEBACodec extends BaboonBinCodec.BaseGenerated[ProfileSwitchReceipt, BaboonBinCodec[ProfileSwitchReceipt]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ProfileSwitchReceipt): Unit = {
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
              // requestId: #uid
              val before = writeMemoryStream.size()
              BaboonBinTools.writeUid(fakeWriter, value.requestId)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 16, "Invalid UEBA field length: " + length)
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
        BaboonBinTools.writeUid(writer, value.requestId)
        BaboonBinTools.writeString(writer, value.targetProfile)
        writer.writeInt(value.backfillJobs)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ProfileSwitchReceipt] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          ProfileSwitchReceipt(
            requestId = BaboonBinTools.readUid(wire),
            targetProfile = _root_.ponygirls.wire.Ueba.string(wire),
            backfillJobs = wire.readInt()
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // targetProfile: #str
      1
    }
  
    def baboonDomainVersion: String = ProfileSwitchReceipt.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ProfileSwitchReceipt.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ProfileSwitchReceipt.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ProfileSwitchReceipt]] = Lazy(ProfileSwitchReceipt_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[ProfileSwitchReceipt]] = cachedLazyInstance
    override def instance: BaboonBinCodec[ProfileSwitchReceipt] = LazyInstance.value
  }
}