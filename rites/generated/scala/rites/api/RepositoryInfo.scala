import scala.util.Try
import io.circe.Decoder.{decodeList, decodeString, decodeUUID}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream
import java.util.UUID

package rites.api {
  final case class RepositoryInfo(
    id: String,
    owner: String,
    forge: ForgeKind,
    host: String,
    project: String,
    baseBranch: String,
    credentialId: UUID,
    revision: Int,
    grants: List[GrantInfo]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = RepositoryInfo.baboonDomainVersion
    override def baboonDomainIdentifier: String = RepositoryInfo.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = RepositoryInfo.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = RepositoryInfo.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = RepositoryInfo.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = RepositoryInfo.baboonMinReaderVersions
  }
  
  object RepositoryInfo {
    def baboonDomainVersion: String = "0.2.0"
    def baboonDomainIdentifier: String = "rites.api"
    def baboonTypeIdentifier: String = "rites.api/:#RepositoryInfo"
    private lazy val _baboonSameInVersions: List[String] = List("0.2.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.2.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.2.0", "prefix-compact" -> "0.2.0", "prefix-any-mode" -> "0.2.0", "identical" -> "0.2.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[RepositoryInfo] = RepositoryInfo_JsonCodec.instance
    def codecUeba: BaboonBinCodec[RepositoryInfo] = RepositoryInfo_UEBACodec.instance
  }
  
  object RepositoryInfo_JsonCodec extends BaboonJsonCodec.BaseGenerated[RepositoryInfo, BaboonJsonCodec[RepositoryInfo]] {
    def encode(ctx: BaboonCodecContext, value: RepositoryInfo): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "id" -> Json.fromString(value.id),
        "owner" -> Json.fromString(value.owner),
        "forge" -> ForgeKind_JsonCodec.instance.encode(ctx, value.forge),
        "host" -> Json.fromString(value.host),
        "project" -> Json.fromString(value.project),
        "baseBranch" -> Json.fromString(value.baseBranch),
        "credentialId" -> Json.fromString(value.credentialId.toString()),
        "revision" -> Json.fromInt(value.revision),
        "grants" -> Json.fromValues(value.grants.map(e => GrantInfo_JsonCodec.instance.encode(ctx, e)))
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, RepositoryInfo] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            id <- getField(jsonObject, "id").flatMap(v => decodeString(v.hcursor))
            owner <- getField(jsonObject, "owner").flatMap(v => decodeString(v.hcursor))
            forge <- getField(jsonObject, "forge").flatMap(v => ForgeKind_JsonCodec.circeDecoder(v.hcursor))
            host <- getField(jsonObject, "host").flatMap(v => decodeString(v.hcursor))
            project <- getField(jsonObject, "project").flatMap(v => decodeString(v.hcursor))
            baseBranch <- getField(jsonObject, "baseBranch").flatMap(v => decodeString(v.hcursor))
            credentialId <- getField(jsonObject, "credentialId").flatMap(v => decodeUUID(v.hcursor))
            revision <- getField(jsonObject, "revision").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            grants <- getField(jsonObject, "grants").flatMap(v => decodeList(GrantInfo_JsonCodec.circeDecoder)(v.hcursor))
          } yield RepositoryInfo(id,owner,forge,host,project,baseBranch,credentialId,revision,grants)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to RepositoryInfo: object expected"))
      }
    }
  
    def baboonDomainVersion: String = RepositoryInfo.baboonDomainVersion
    
    def baboonDomainIdentifier: String = RepositoryInfo.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = RepositoryInfo.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[RepositoryInfo]] = Lazy(RepositoryInfo_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[RepositoryInfo]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[RepositoryInfo] = LazyInstance.value
  }
  
  
  object RepositoryInfo_UEBACodec extends BaboonBinCodec.BaseGenerated[RepositoryInfo, BaboonBinCodec[RepositoryInfo]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: RepositoryInfo): Unit = {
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
              // id: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.id)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // owner: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.owner)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // forge: rites.api/:#ForgeKind
              val before = writeMemoryStream.size()
              ForgeKind_UEBACodec.instance.encode(ctx, fakeWriter, value.forge)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // host: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.host)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // project: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.project)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // baseBranch: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.baseBranch)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // credentialId: #uid
              val before = writeMemoryStream.size()
              BaboonBinTools.writeUid(fakeWriter, value.credentialId)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 16, "Invalid UEBA field length: " + length)
            }
            {
              // revision: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.revision)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // grants: #lst[rites.api/:#GrantInfo]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.grants.size)
              value.grants.foreach {
                i =>
                  GrantInfo_UEBACodec.instance.encode(ctx, fakeWriter, i)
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
        BaboonBinTools.writeString(writer, value.id)
        BaboonBinTools.writeString(writer, value.owner)
        ForgeKind_UEBACodec.instance.encode(ctx, writer, value.forge)
        BaboonBinTools.writeString(writer, value.host)
        BaboonBinTools.writeString(writer, value.project)
        BaboonBinTools.writeString(writer, value.baseBranch)
        BaboonBinTools.writeUid(writer, value.credentialId)
        writer.writeInt(value.revision)
        writer.writeInt(value.grants.size)
        value.grants.foreach {
          i =>
            GrantInfo_UEBACodec.instance.encode(ctx, writer, i)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, RepositoryInfo] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          RepositoryInfo(
            id = _root_.ponygirls.wire.Ueba.string(wire),
            owner = _root_.ponygirls.wire.Ueba.string(wire),
            forge = ForgeKind_UEBACodec.instance.decode(ctx, wire).toTry.get,
            host = _root_.ponygirls.wire.Ueba.string(wire),
            project = _root_.ponygirls.wire.Ueba.string(wire),
            baseBranch = _root_.ponygirls.wire.Ueba.string(wire),
            credentialId = BaboonBinTools.readUid(wire),
            revision = wire.readInt(),
            grants = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => GrantInfo_UEBACodec.instance.decode(ctx, wire).toTry.get).toList
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // id: #str
      // owner: #str
      // host: #str
      // project: #str
      // baseBranch: #str
      // grants: #lst[rites.api/:#GrantInfo]
      6
    }
  
    def baboonDomainVersion: String = RepositoryInfo.baboonDomainVersion
    
    def baboonDomainIdentifier: String = RepositoryInfo.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = RepositoryInfo.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[RepositoryInfo]] = Lazy(RepositoryInfo_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[RepositoryInfo]] = cachedLazyInstance
    override def instance: BaboonBinCodec[RepositoryInfo] = LazyInstance.value
  }
}