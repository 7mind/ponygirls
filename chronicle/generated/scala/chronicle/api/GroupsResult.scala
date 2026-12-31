import scala.util.Try
import io.circe.Decoder.decodeList
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package chronicle.api {
  final case class GroupsResult(
    groups: List[GroupInfo],
    invitations: List[InviteInfo]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = GroupsResult.baboonDomainVersion
    override def baboonDomainIdentifier: String = GroupsResult.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = GroupsResult.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = GroupsResult.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = GroupsResult.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = GroupsResult.baboonMinReaderVersions
  }
  
  object GroupsResult {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#GroupsResult"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[GroupsResult] = GroupsResult_JsonCodec.instance
    def codecUeba: BaboonBinCodec[GroupsResult] = GroupsResult_UEBACodec.instance
  }
  
  object GroupsResult_JsonCodec extends BaboonJsonCodec.BaseGenerated[GroupsResult, BaboonJsonCodec[GroupsResult]] {
    def encode(ctx: BaboonCodecContext, value: GroupsResult): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "groups" -> Json.fromValues(value.groups.map(e => GroupInfo_JsonCodec.instance.encode(ctx, e))),
        "invitations" -> Json.fromValues(value.invitations.map(e => InviteInfo_JsonCodec.instance.encode(ctx, e)))
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, GroupsResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            groups <- getField(jsonObject, "groups").flatMap(v => decodeList(GroupInfo_JsonCodec.circeDecoder)(v.hcursor))
            invitations <- getField(jsonObject, "invitations").flatMap(v => decodeList(InviteInfo_JsonCodec.circeDecoder)(v.hcursor))
          } yield GroupsResult(groups,invitations)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to GroupsResult: object expected"))
      }
    }
  
    def baboonDomainVersion: String = GroupsResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = GroupsResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = GroupsResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[GroupsResult]] = Lazy(GroupsResult_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[GroupsResult]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[GroupsResult] = LazyInstance.value
  }
  
  
  object GroupsResult_UEBACodec extends BaboonBinCodec.BaseGenerated[GroupsResult, BaboonBinCodec[GroupsResult]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: GroupsResult): Unit = {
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
              // groups: #lst[chronicle.api/:#GroupInfo]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.groups.size)
              value.groups.foreach {
                i =>
                  GroupInfo_UEBACodec.instance.encode(ctx, fakeWriter, i)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // invitations: #lst[chronicle.api/:#InviteInfo]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.invitations.size)
              value.invitations.foreach {
                i =>
                  InviteInfo_UEBACodec.instance.encode(ctx, fakeWriter, i)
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
        writer.writeInt(value.groups.size)
        value.groups.foreach {
          i =>
            GroupInfo_UEBACodec.instance.encode(ctx, writer, i)
        }
        writer.writeInt(value.invitations.size)
        value.invitations.foreach {
          i =>
            InviteInfo_UEBACodec.instance.encode(ctx, writer, i)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, GroupsResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          GroupsResult(
            groups = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => GroupInfo_UEBACodec.instance.decode(ctx, wire).toTry.get).toList,
            invitations = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => InviteInfo_UEBACodec.instance.decode(ctx, wire).toTry.get).toList
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // groups: #lst[chronicle.api/:#GroupInfo]
      // invitations: #lst[chronicle.api/:#InviteInfo]
      2
    }
  
    def baboonDomainVersion: String = GroupsResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = GroupsResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = GroupsResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[GroupsResult]] = Lazy(GroupsResult_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[GroupsResult]] = cachedLazyInstance
    override def instance: BaboonBinCodec[GroupsResult] = LazyInstance.value
  }
}