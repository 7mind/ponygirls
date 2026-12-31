import scala.util.Try
import io.circe.Decoder.{decodeList, decodeString, decodeUUID}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream
import java.util.UUID

package ontology.api {
  final case class CurationInputManifest(
    attemptId: UUID,
    seed: List[CurationRecordPin],
    sources: List[CurationSourcePin],
    encoding: String,
    inputDigest: String,
    inputBytes: Long,
    sealedAt: String
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = CurationInputManifest.baboonDomainVersion
    override def baboonDomainIdentifier: String = CurationInputManifest.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = CurationInputManifest.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = CurationInputManifest.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = CurationInputManifest.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = CurationInputManifest.baboonMinReaderVersions
  }
  
  object CurationInputManifest {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "ontology.api"
    def baboonTypeIdentifier: String = "ontology.api/:#CurationInputManifest"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[CurationInputManifest] = CurationInputManifest_JsonCodec.instance
    def codecUeba: BaboonBinCodec[CurationInputManifest] = CurationInputManifest_UEBACodec.instance
  }
  
  object CurationInputManifest_JsonCodec extends BaboonJsonCodec.BaseGenerated[CurationInputManifest, BaboonJsonCodec[CurationInputManifest]] {
    def encode(ctx: BaboonCodecContext, value: CurationInputManifest): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "attemptId" -> Json.fromString(value.attemptId.toString()),
        "seed" -> Json.fromValues(value.seed.map(e => CurationRecordPin_JsonCodec.instance.encode(ctx, e))),
        "sources" -> Json.fromValues(value.sources.map(e => CurationSourcePin_JsonCodec.instance.encode(ctx, e))),
        "encoding" -> Json.fromString(value.encoding),
        "inputDigest" -> Json.fromString(value.inputDigest),
        "inputBytes" -> Json.fromString(value.inputBytes.toString),
        "sealedAt" -> Json.fromString(value.sealedAt)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, CurationInputManifest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            attemptId <- getField(jsonObject, "attemptId").flatMap(v => decodeUUID(v.hcursor))
            seed <- getField(jsonObject, "seed").flatMap(v => decodeList(CurationRecordPin_JsonCodec.circeDecoder)(v.hcursor))
            sources <- getField(jsonObject, "sources").flatMap(v => decodeList(CurationSourcePin_JsonCodec.circeDecoder)(v.hcursor))
            encoding <- getField(jsonObject, "encoding").flatMap(v => decodeString(v.hcursor))
            inputDigest <- getField(jsonObject, "inputDigest").flatMap(v => decodeString(v.hcursor))
            inputBytes <- getField(jsonObject, "inputBytes").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            sealedAt <- getField(jsonObject, "sealedAt").flatMap(v => decodeString(v.hcursor))
          } yield CurationInputManifest(attemptId,seed,sources,encoding,inputDigest,inputBytes,sealedAt)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to CurationInputManifest: object expected"))
      }
    }
  
    def baboonDomainVersion: String = CurationInputManifest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = CurationInputManifest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = CurationInputManifest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[CurationInputManifest]] = Lazy(CurationInputManifest_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[CurationInputManifest]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[CurationInputManifest] = LazyInstance.value
  }
  
  
  object CurationInputManifest_UEBACodec extends BaboonBinCodec.BaseGenerated[CurationInputManifest, BaboonBinCodec[CurationInputManifest]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: CurationInputManifest): Unit = {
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
              // attemptId: #uid
              val before = writeMemoryStream.size()
              BaboonBinTools.writeUid(fakeWriter, value.attemptId)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 16, "Invalid UEBA field length: " + length)
            }
            {
              // seed: #lst[ontology.api/:#CurationRecordPin]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.seed.size)
              value.seed.foreach {
                i =>
                  CurationRecordPin_UEBACodec.instance.encode(ctx, fakeWriter, i)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // sources: #lst[ontology.api/:#CurationSourcePin]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.sources.size)
              value.sources.foreach {
                i =>
                  CurationSourcePin_UEBACodec.instance.encode(ctx, fakeWriter, i)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // encoding: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.encoding)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // inputDigest: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.inputDigest)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // inputBytes: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.inputBytes)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // sealedAt: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.sealedAt)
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
        BaboonBinTools.writeUid(writer, value.attemptId)
        writer.writeInt(value.seed.size)
        value.seed.foreach {
          i =>
            CurationRecordPin_UEBACodec.instance.encode(ctx, writer, i)
        }
        writer.writeInt(value.sources.size)
        value.sources.foreach {
          i =>
            CurationSourcePin_UEBACodec.instance.encode(ctx, writer, i)
        }
        BaboonBinTools.writeString(writer, value.encoding)
        BaboonBinTools.writeString(writer, value.inputDigest)
        writer.writeLong(value.inputBytes)
        BaboonBinTools.writeString(writer, value.sealedAt)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, CurationInputManifest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          CurationInputManifest(
            attemptId = BaboonBinTools.readUid(wire),
            seed = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => CurationRecordPin_UEBACodec.instance.decode(ctx, wire).toTry.get).toList,
            sources = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => CurationSourcePin_UEBACodec.instance.decode(ctx, wire).toTry.get).toList,
            encoding = _root_.ponygirls.wire.Ueba.string(wire),
            inputDigest = _root_.ponygirls.wire.Ueba.string(wire),
            inputBytes = wire.readLong(),
            sealedAt = _root_.ponygirls.wire.Ueba.string(wire)
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // seed: #lst[ontology.api/:#CurationRecordPin]
      // sources: #lst[ontology.api/:#CurationSourcePin]
      // encoding: #str
      // inputDigest: #str
      // sealedAt: #str
      5
    }
  
    def baboonDomainVersion: String = CurationInputManifest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = CurationInputManifest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = CurationInputManifest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[CurationInputManifest]] = Lazy(CurationInputManifest_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[CurationInputManifest]] = cachedLazyInstance
    override def instance: BaboonBinCodec[CurationInputManifest] = LazyInstance.value
  }
}