import scala.util.Try
import io.circe.Decoder.{decodeBoolean, decodeString, decodeUUID}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream
import java.util.UUID

package chronicle.api {
  final case class ProfileSwitchRequest(
    requestId: UUID,
    targetProfile: String,
    selectionHash: String,
    confirm: Boolean
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = ProfileSwitchRequest.baboonDomainVersion
    override def baboonDomainIdentifier: String = ProfileSwitchRequest.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = ProfileSwitchRequest.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = ProfileSwitchRequest.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = ProfileSwitchRequest.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = ProfileSwitchRequest.baboonMinReaderVersions
  }
  
  object ProfileSwitchRequest {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#ProfileSwitchRequest"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[ProfileSwitchRequest] = ProfileSwitchRequest_JsonCodec.instance
    def codecUeba: BaboonBinCodec[ProfileSwitchRequest] = ProfileSwitchRequest_UEBACodec.instance
  }
  
  object ProfileSwitchRequest_JsonCodec extends BaboonJsonCodec.BaseGenerated[ProfileSwitchRequest, BaboonJsonCodec[ProfileSwitchRequest]] {
    def encode(ctx: BaboonCodecContext, value: ProfileSwitchRequest): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "requestId" -> Json.fromString(value.requestId.toString()),
        "targetProfile" -> Json.fromString(value.targetProfile),
        "selectionHash" -> Json.fromString(value.selectionHash),
        "confirm" -> Json.fromBoolean(value.confirm)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ProfileSwitchRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            requestId <- getField(jsonObject, "requestId").flatMap(v => decodeUUID(v.hcursor))
            targetProfile <- getField(jsonObject, "targetProfile").flatMap(v => decodeString(v.hcursor))
            selectionHash <- getField(jsonObject, "selectionHash").flatMap(v => decodeString(v.hcursor))
            confirm <- getField(jsonObject, "confirm").flatMap(v => decodeBoolean(v.hcursor))
          } yield ProfileSwitchRequest(requestId,targetProfile,selectionHash,confirm)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to ProfileSwitchRequest: object expected"))
      }
    }
  
    def baboonDomainVersion: String = ProfileSwitchRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ProfileSwitchRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ProfileSwitchRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ProfileSwitchRequest]] = Lazy(ProfileSwitchRequest_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[ProfileSwitchRequest]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[ProfileSwitchRequest] = LazyInstance.value
  }
  
  
  object ProfileSwitchRequest_UEBACodec extends BaboonBinCodec.BaseGenerated[ProfileSwitchRequest, BaboonBinCodec[ProfileSwitchRequest]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ProfileSwitchRequest): Unit = {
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
              // confirm: #bit
              val before = writeMemoryStream.size()
              fakeWriter.writeBoolean(value.confirm)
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
        BaboonBinTools.writeUid(writer, value.requestId)
        BaboonBinTools.writeString(writer, value.targetProfile)
        BaboonBinTools.writeString(writer, value.selectionHash)
        writer.writeBoolean(value.confirm)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ProfileSwitchRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          ProfileSwitchRequest(
            requestId = BaboonBinTools.readUid(wire),
            targetProfile = _root_.ponygirls.wire.Ueba.string(wire),
            selectionHash = _root_.ponygirls.wire.Ueba.string(wire),
            confirm = _root_.ponygirls.wire.Ueba.flag(wire)
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // targetProfile: #str
      // selectionHash: #str
      2
    }
  
    def baboonDomainVersion: String = ProfileSwitchRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ProfileSwitchRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ProfileSwitchRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ProfileSwitchRequest]] = Lazy(ProfileSwitchRequest_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[ProfileSwitchRequest]] = cachedLazyInstance
    override def instance: BaboonBinCodec[ProfileSwitchRequest] = LazyInstance.value
  }
}