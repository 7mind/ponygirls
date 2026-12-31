import scala.util.Try
import io.circe.Decoder.{decodeList, decodeString, decodeUUID}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream
import java.util.UUID

package chronicle.api {
  final case class GroupInfo(
    id: UUID,
    name: String,
    ownerId: String,
    members: List[String]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = GroupInfo.baboonDomainVersion
    override def baboonDomainIdentifier: String = GroupInfo.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = GroupInfo.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = GroupInfo.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = GroupInfo.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = GroupInfo.baboonMinReaderVersions
  }
  
  object GroupInfo {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#GroupInfo"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[GroupInfo] = GroupInfo_JsonCodec.instance
    def codecUeba: BaboonBinCodec[GroupInfo] = GroupInfo_UEBACodec.instance
  }
  
  object GroupInfo_JsonCodec extends BaboonJsonCodec.BaseGenerated[GroupInfo, BaboonJsonCodec[GroupInfo]] {
    def encode(ctx: BaboonCodecContext, value: GroupInfo): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "id" -> Json.fromString(value.id.toString()),
        "name" -> Json.fromString(value.name),
        "ownerId" -> Json.fromString(value.ownerId),
        "members" -> Json.fromValues(value.members.map(e => Json.fromString(e)))
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, GroupInfo] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            id <- getField(jsonObject, "id").flatMap(v => decodeUUID(v.hcursor))
            name <- getField(jsonObject, "name").flatMap(v => decodeString(v.hcursor))
            ownerId <- getField(jsonObject, "ownerId").flatMap(v => decodeString(v.hcursor))
            members <- getField(jsonObject, "members").flatMap(v => decodeList(decodeString)(v.hcursor))
          } yield GroupInfo(id,name,ownerId,members)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to GroupInfo: object expected"))
      }
    }
  
    def baboonDomainVersion: String = GroupInfo.baboonDomainVersion
    
    def baboonDomainIdentifier: String = GroupInfo.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = GroupInfo.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[GroupInfo]] = Lazy(GroupInfo_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[GroupInfo]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[GroupInfo] = LazyInstance.value
  }
  
  
  object GroupInfo_UEBACodec extends BaboonBinCodec.BaseGenerated[GroupInfo, BaboonBinCodec[GroupInfo]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: GroupInfo): Unit = {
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
              // name: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.name)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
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
              // members: #lst[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.members.size)
              value.members.foreach {
                i =>
                  BaboonBinTools.writeString(fakeWriter, i)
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
        BaboonBinTools.writeUid(writer, value.id)
        BaboonBinTools.writeString(writer, value.name)
        BaboonBinTools.writeString(writer, value.ownerId)
        writer.writeInt(value.members.size)
        value.members.foreach {
          i =>
            BaboonBinTools.writeString(writer, i)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, GroupInfo] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          GroupInfo(
            id = BaboonBinTools.readUid(wire),
            name = _root_.ponygirls.wire.Ueba.string(wire),
            ownerId = _root_.ponygirls.wire.Ueba.string(wire),
            members = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => _root_.ponygirls.wire.Ueba.string(wire)).toList
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // name: #str
      // ownerId: #str
      // members: #lst[#str]
      3
    }
  
    def baboonDomainVersion: String = GroupInfo.baboonDomainVersion
    
    def baboonDomainIdentifier: String = GroupInfo.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = GroupInfo.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[GroupInfo]] = Lazy(GroupInfo_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[GroupInfo]] = cachedLazyInstance
    override def instance: BaboonBinCodec[GroupInfo] = LazyInstance.value
  }
}