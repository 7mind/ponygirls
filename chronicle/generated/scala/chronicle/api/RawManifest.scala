import scala.util.Try
import io.circe.Decoder.{decodeList, decodeUUID}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream
import java.util.UUID

package chronicle.api {
  final case class RawManifest(
    sessionId: UUID,
    revision: Int,
    files: List[RawFileInfo]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = RawManifest.baboonDomainVersion
    override def baboonDomainIdentifier: String = RawManifest.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = RawManifest.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = RawManifest.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = RawManifest.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = RawManifest.baboonMinReaderVersions
  }
  
  object RawManifest {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#RawManifest"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[RawManifest] = RawManifest_JsonCodec.instance
    def codecUeba: BaboonBinCodec[RawManifest] = RawManifest_UEBACodec.instance
  }
  
  object RawManifest_JsonCodec extends BaboonJsonCodec.BaseGenerated[RawManifest, BaboonJsonCodec[RawManifest]] {
    def encode(ctx: BaboonCodecContext, value: RawManifest): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "sessionId" -> Json.fromString(value.sessionId.toString()),
        "revision" -> Json.fromInt(value.revision),
        "files" -> Json.fromValues(value.files.map(e => RawFileInfo_JsonCodec.instance.encode(ctx, e)))
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, RawManifest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            sessionId <- getField(jsonObject, "sessionId").flatMap(v => decodeUUID(v.hcursor))
            revision <- getField(jsonObject, "revision").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            files <- getField(jsonObject, "files").flatMap(v => decodeList(RawFileInfo_JsonCodec.circeDecoder)(v.hcursor))
          } yield RawManifest(sessionId,revision,files)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to RawManifest: object expected"))
      }
    }
  
    def baboonDomainVersion: String = RawManifest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = RawManifest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = RawManifest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[RawManifest]] = Lazy(RawManifest_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[RawManifest]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[RawManifest] = LazyInstance.value
  }
  
  
  object RawManifest_UEBACodec extends BaboonBinCodec.BaseGenerated[RawManifest, BaboonBinCodec[RawManifest]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: RawManifest): Unit = {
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
              // sessionId: #uid
              val before = writeMemoryStream.size()
              BaboonBinTools.writeUid(fakeWriter, value.sessionId)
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
              // files: #lst[chronicle.api/:#RawFileInfo]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.files.size)
              value.files.foreach {
                i =>
                  RawFileInfo_UEBACodec.instance.encode(ctx, fakeWriter, i)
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
        BaboonBinTools.writeUid(writer, value.sessionId)
        writer.writeInt(value.revision)
        writer.writeInt(value.files.size)
        value.files.foreach {
          i =>
            RawFileInfo_UEBACodec.instance.encode(ctx, writer, i)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, RawManifest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          RawManifest(
            sessionId = BaboonBinTools.readUid(wire),
            revision = wire.readInt(),
            files = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => RawFileInfo_UEBACodec.instance.decode(ctx, wire).toTry.get).toList
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // files: #lst[chronicle.api/:#RawFileInfo]
      1
    }
  
    def baboonDomainVersion: String = RawManifest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = RawManifest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = RawManifest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[RawManifest]] = Lazy(RawManifest_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[RawManifest]] = cachedLazyInstance
    override def instance: BaboonBinCodec[RawManifest] = LazyInstance.value
  }
}