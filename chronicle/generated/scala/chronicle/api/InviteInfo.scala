import scala.util.Try
import io.circe.Decoder.{decodeString, decodeUUID}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream
import java.util.UUID

package chronicle.api {
  final case class InviteInfo(
    id: UUID,
    groupId: UUID,
    targetId: String,
    expiresAt: String
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = InviteInfo.baboonDomainVersion
    override def baboonDomainIdentifier: String = InviteInfo.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = InviteInfo.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = InviteInfo.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = InviteInfo.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = InviteInfo.baboonMinReaderVersions
  }
  
  object InviteInfo {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#InviteInfo"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[InviteInfo] = InviteInfo_JsonCodec.instance
    def codecUeba: BaboonBinCodec[InviteInfo] = InviteInfo_UEBACodec.instance
  }
  
  object InviteInfo_JsonCodec extends BaboonJsonCodec.BaseGenerated[InviteInfo, BaboonJsonCodec[InviteInfo]] {
    def encode(ctx: BaboonCodecContext, value: InviteInfo): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "id" -> Json.fromString(value.id.toString()),
        "groupId" -> Json.fromString(value.groupId.toString()),
        "targetId" -> Json.fromString(value.targetId),
        "expiresAt" -> Json.fromString(value.expiresAt)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, InviteInfo] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            id <- getField(jsonObject, "id").flatMap(v => decodeUUID(v.hcursor))
            groupId <- getField(jsonObject, "groupId").flatMap(v => decodeUUID(v.hcursor))
            targetId <- getField(jsonObject, "targetId").flatMap(v => decodeString(v.hcursor))
            expiresAt <- getField(jsonObject, "expiresAt").flatMap(v => decodeString(v.hcursor))
          } yield InviteInfo(id,groupId,targetId,expiresAt)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to InviteInfo: object expected"))
      }
    }
  
    def baboonDomainVersion: String = InviteInfo.baboonDomainVersion
    
    def baboonDomainIdentifier: String = InviteInfo.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = InviteInfo.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[InviteInfo]] = Lazy(InviteInfo_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[InviteInfo]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[InviteInfo] = LazyInstance.value
  }
  
  
  object InviteInfo_UEBACodec extends BaboonBinCodec.BaseGenerated[InviteInfo, BaboonBinCodec[InviteInfo]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: InviteInfo): Unit = {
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
              // id: #uid
              val before = writeMemoryStream.size()
              BaboonBinTools.writeUid(fakeWriter, value.id)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 16, "Invalid UEBA field length: " + length)
            }
            {
              // groupId: #uid
              val before = writeMemoryStream.size()
              BaboonBinTools.writeUid(fakeWriter, value.groupId)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 16, "Invalid UEBA field length: " + length)
            }
            {
              // targetId: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.targetId)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // expiresAt: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.expiresAt)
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
        BaboonBinTools.writeUid(writer, value.id)
        BaboonBinTools.writeUid(writer, value.groupId)
        BaboonBinTools.writeString(writer, value.targetId)
        BaboonBinTools.writeString(writer, value.expiresAt)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, InviteInfo] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          InviteInfo(
            id = BaboonBinTools.readUid(wire),
            groupId = BaboonBinTools.readUid(wire),
            targetId = _root_.ponygirls.wire.Ueba.string(wire),
            expiresAt = _root_.ponygirls.wire.Ueba.string(wire)
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // targetId: #str
      // expiresAt: #str
      2
    }
  
    def baboonDomainVersion: String = InviteInfo.baboonDomainVersion
    
    def baboonDomainIdentifier: String = InviteInfo.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = InviteInfo.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[InviteInfo]] = Lazy(InviteInfo_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[InviteInfo]] = cachedLazyInstance
    override def instance: BaboonBinCodec[InviteInfo] = LazyInstance.value
  }
}