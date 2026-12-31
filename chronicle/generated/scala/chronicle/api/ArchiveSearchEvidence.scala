import scala.util.Try
import io.circe.Decoder.{decodeList, decodeUUID}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream
import java.util.UUID

package chronicle.api {
  final case class ArchiveSearchEvidence(
    sessionId: UUID,
    matches: List[ArchiveSourceMatch]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = ArchiveSearchEvidence.baboonDomainVersion
    override def baboonDomainIdentifier: String = ArchiveSearchEvidence.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = ArchiveSearchEvidence.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = ArchiveSearchEvidence.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = ArchiveSearchEvidence.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = ArchiveSearchEvidence.baboonMinReaderVersions
  }
  
  object ArchiveSearchEvidence {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#ArchiveSearchEvidence"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[ArchiveSearchEvidence] = ArchiveSearchEvidence_JsonCodec.instance
    def codecUeba: BaboonBinCodec[ArchiveSearchEvidence] = ArchiveSearchEvidence_UEBACodec.instance
  }
  
  object ArchiveSearchEvidence_JsonCodec extends BaboonJsonCodec.BaseGenerated[ArchiveSearchEvidence, BaboonJsonCodec[ArchiveSearchEvidence]] {
    def encode(ctx: BaboonCodecContext, value: ArchiveSearchEvidence): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "sessionId" -> Json.fromString(value.sessionId.toString()),
        "matches" -> Json.fromValues(value.matches.map(e => ArchiveSourceMatch_JsonCodec.instance.encode(ctx, e)))
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ArchiveSearchEvidence] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            sessionId <- getField(jsonObject, "sessionId").flatMap(v => decodeUUID(v.hcursor))
            matches <- getField(jsonObject, "matches").flatMap(v => decodeList(ArchiveSourceMatch_JsonCodec.circeDecoder)(v.hcursor))
          } yield ArchiveSearchEvidence(sessionId,matches)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to ArchiveSearchEvidence: object expected"))
      }
    }
  
    def baboonDomainVersion: String = ArchiveSearchEvidence.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ArchiveSearchEvidence.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ArchiveSearchEvidence.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ArchiveSearchEvidence]] = Lazy(ArchiveSearchEvidence_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[ArchiveSearchEvidence]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[ArchiveSearchEvidence] = LazyInstance.value
  }
  
  
  object ArchiveSearchEvidence_UEBACodec extends BaboonBinCodec.BaseGenerated[ArchiveSearchEvidence, BaboonBinCodec[ArchiveSearchEvidence]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ArchiveSearchEvidence): Unit = {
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
              // matches: #lst[chronicle.api/:#ArchiveSourceMatch]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.matches.size)
              value.matches.foreach {
                i =>
                  ArchiveSourceMatch_UEBACodec.instance.encode(ctx, fakeWriter, i)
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
        writer.writeInt(value.matches.size)
        value.matches.foreach {
          i =>
            ArchiveSourceMatch_UEBACodec.instance.encode(ctx, writer, i)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ArchiveSearchEvidence] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          ArchiveSearchEvidence(
            sessionId = BaboonBinTools.readUid(wire),
            matches = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => ArchiveSourceMatch_UEBACodec.instance.decode(ctx, wire).toTry.get).toList
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // matches: #lst[chronicle.api/:#ArchiveSourceMatch]
      1
    }
  
    def baboonDomainVersion: String = ArchiveSearchEvidence.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ArchiveSearchEvidence.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ArchiveSearchEvidence.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ArchiveSearchEvidence]] = Lazy(ArchiveSearchEvidence_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[ArchiveSearchEvidence]] = cachedLazyInstance
    override def instance: BaboonBinCodec[ArchiveSearchEvidence] = LazyInstance.value
  }
}