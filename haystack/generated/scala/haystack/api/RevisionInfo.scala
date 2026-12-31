import scala.util.Try
import io.circe.Decoder.decodeString
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package haystack.api {
  final case class RevisionInfo(
    revision: Int,
    modifiedAt: String,
    modifiedBy: String,
    tokenId: String
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = RevisionInfo.baboonDomainVersion
    override def baboonDomainIdentifier: String = RevisionInfo.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = RevisionInfo.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = RevisionInfo.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = RevisionInfo.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = RevisionInfo.baboonMinReaderVersions
  }
  
  object RevisionInfo {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "haystack.api"
    def baboonTypeIdentifier: String = "haystack.api/:#RevisionInfo"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[RevisionInfo] = RevisionInfo_JsonCodec.instance
    def codecUeba: BaboonBinCodec[RevisionInfo] = RevisionInfo_UEBACodec.instance
  }
  
  object RevisionInfo_JsonCodec extends BaboonJsonCodec.BaseGenerated[RevisionInfo, BaboonJsonCodec[RevisionInfo]] {
    def encode(ctx: BaboonCodecContext, value: RevisionInfo): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "revision" -> Json.fromInt(value.revision),
        "modifiedAt" -> Json.fromString(value.modifiedAt),
        "modifiedBy" -> Json.fromString(value.modifiedBy),
        "tokenId" -> Json.fromString(value.tokenId)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, RevisionInfo] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            revision <- getField(jsonObject, "revision").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            modifiedAt <- getField(jsonObject, "modifiedAt").flatMap(v => decodeString(v.hcursor))
            modifiedBy <- getField(jsonObject, "modifiedBy").flatMap(v => decodeString(v.hcursor))
            tokenId <- getField(jsonObject, "tokenId").flatMap(v => decodeString(v.hcursor))
          } yield RevisionInfo(revision,modifiedAt,modifiedBy,tokenId)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to RevisionInfo: object expected"))
      }
    }
  
    def baboonDomainVersion: String = RevisionInfo.baboonDomainVersion
    
    def baboonDomainIdentifier: String = RevisionInfo.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = RevisionInfo.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[RevisionInfo]] = Lazy(RevisionInfo_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[RevisionInfo]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[RevisionInfo] = LazyInstance.value
  }
  
  
  object RevisionInfo_UEBACodec extends BaboonBinCodec.BaseGenerated[RevisionInfo, BaboonBinCodec[RevisionInfo]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: RevisionInfo): Unit = {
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
              // revision: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.revision)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // modifiedAt: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.modifiedAt)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // modifiedBy: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.modifiedBy)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // tokenId: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.tokenId)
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
        writer.writeInt(value.revision)
        BaboonBinTools.writeString(writer, value.modifiedAt)
        BaboonBinTools.writeString(writer, value.modifiedBy)
        BaboonBinTools.writeString(writer, value.tokenId)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, RevisionInfo] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          RevisionInfo(
            revision = wire.readInt(),
            modifiedAt = _root_.ponygirls.wire.Ueba.string(wire),
            modifiedBy = _root_.ponygirls.wire.Ueba.string(wire),
            tokenId = _root_.ponygirls.wire.Ueba.string(wire)
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // modifiedAt: #str
      // modifiedBy: #str
      // tokenId: #str
      3
    }
  
    def baboonDomainVersion: String = RevisionInfo.baboonDomainVersion
    
    def baboonDomainIdentifier: String = RevisionInfo.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = RevisionInfo.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[RevisionInfo]] = Lazy(RevisionInfo_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[RevisionInfo]] = cachedLazyInstance
    override def instance: BaboonBinCodec[RevisionInfo] = LazyInstance.value
  }
}