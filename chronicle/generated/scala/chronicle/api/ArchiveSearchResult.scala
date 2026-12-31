import scala.util.Try
import io.circe.Decoder.decodeList
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package chronicle.api {
  final case class ArchiveSearchResult(
    page: ArchiveResult,
    evidence: List[ArchiveSearchEvidence]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = ArchiveSearchResult.baboonDomainVersion
    override def baboonDomainIdentifier: String = ArchiveSearchResult.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = ArchiveSearchResult.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = ArchiveSearchResult.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = ArchiveSearchResult.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = ArchiveSearchResult.baboonMinReaderVersions
  }
  
  object ArchiveSearchResult {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#ArchiveSearchResult"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[ArchiveSearchResult] = ArchiveSearchResult_JsonCodec.instance
    def codecUeba: BaboonBinCodec[ArchiveSearchResult] = ArchiveSearchResult_UEBACodec.instance
  }
  
  object ArchiveSearchResult_JsonCodec extends BaboonJsonCodec.BaseGenerated[ArchiveSearchResult, BaboonJsonCodec[ArchiveSearchResult]] {
    def encode(ctx: BaboonCodecContext, value: ArchiveSearchResult): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "page" -> ArchiveResult_JsonCodec.instance.encode(ctx, value.page),
        "evidence" -> Json.fromValues(value.evidence.map(e => ArchiveSearchEvidence_JsonCodec.instance.encode(ctx, e)))
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ArchiveSearchResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            page <- getField(jsonObject, "page").flatMap(v => ArchiveResult_JsonCodec.circeDecoder(v.hcursor))
            evidence <- getField(jsonObject, "evidence").flatMap(v => decodeList(ArchiveSearchEvidence_JsonCodec.circeDecoder)(v.hcursor))
          } yield ArchiveSearchResult(page,evidence)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to ArchiveSearchResult: object expected"))
      }
    }
  
    def baboonDomainVersion: String = ArchiveSearchResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ArchiveSearchResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ArchiveSearchResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ArchiveSearchResult]] = Lazy(ArchiveSearchResult_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[ArchiveSearchResult]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[ArchiveSearchResult] = LazyInstance.value
  }
  
  
  object ArchiveSearchResult_UEBACodec extends BaboonBinCodec.BaseGenerated[ArchiveSearchResult, BaboonBinCodec[ArchiveSearchResult]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ArchiveSearchResult): Unit = {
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
              // page: chronicle.api/:#ArchiveResult
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              ArchiveResult_UEBACodec.instance.encode(ctx, fakeWriter, value.page)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // evidence: #lst[chronicle.api/:#ArchiveSearchEvidence]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.evidence.size)
              value.evidence.foreach {
                i =>
                  ArchiveSearchEvidence_UEBACodec.instance.encode(ctx, fakeWriter, i)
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
        ArchiveResult_UEBACodec.instance.encode(ctx, writer, value.page)
        writer.writeInt(value.evidence.size)
        value.evidence.foreach {
          i =>
            ArchiveSearchEvidence_UEBACodec.instance.encode(ctx, writer, i)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ArchiveSearchResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          ArchiveSearchResult(
            page = ArchiveResult_UEBACodec.instance.decode(ctx, wire).toTry.get,
            evidence = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => ArchiveSearchEvidence_UEBACodec.instance.decode(ctx, wire).toTry.get).toList
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // page: chronicle.api/:#ArchiveResult
      // evidence: #lst[chronicle.api/:#ArchiveSearchEvidence]
      2
    }
  
    def baboonDomainVersion: String = ArchiveSearchResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ArchiveSearchResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ArchiveSearchResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ArchiveSearchResult]] = Lazy(ArchiveSearchResult_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[ArchiveSearchResult]] = cachedLazyInstance
    override def instance: BaboonBinCodec[ArchiveSearchResult] = LazyInstance.value
  }
}