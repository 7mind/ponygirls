import scala.util.Try
import io.circe.Decoder.{decodeString, decodeUUID}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream
import java.util.UUID

package ontology.api {
  final case class CurationPublicationReceipt(
    attemptId: UUID,
    scope: String,
    input: Ref,
    generation: Long,
    frontier: Long,
    coveredFrontier: Long,
    recordedAt: String
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = CurationPublicationReceipt.baboonDomainVersion
    override def baboonDomainIdentifier: String = CurationPublicationReceipt.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = CurationPublicationReceipt.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = CurationPublicationReceipt.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = CurationPublicationReceipt.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = CurationPublicationReceipt.baboonMinReaderVersions
  }
  
  object CurationPublicationReceipt {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "ontology.api"
    def baboonTypeIdentifier: String = "ontology.api/:#CurationPublicationReceipt"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[CurationPublicationReceipt] = CurationPublicationReceipt_JsonCodec.instance
    def codecUeba: BaboonBinCodec[CurationPublicationReceipt] = CurationPublicationReceipt_UEBACodec.instance
  }
  
  object CurationPublicationReceipt_JsonCodec extends BaboonJsonCodec.BaseGenerated[CurationPublicationReceipt, BaboonJsonCodec[CurationPublicationReceipt]] {
    def encode(ctx: BaboonCodecContext, value: CurationPublicationReceipt): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "attemptId" -> Json.fromString(value.attemptId.toString()),
        "scope" -> Json.fromString(value.scope),
        "input" -> Ref_JsonCodec.instance.encode(ctx, value.input),
        "generation" -> Json.fromString(value.generation.toString),
        "frontier" -> Json.fromString(value.frontier.toString),
        "coveredFrontier" -> Json.fromString(value.coveredFrontier.toString),
        "recordedAt" -> Json.fromString(value.recordedAt)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, CurationPublicationReceipt] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            attemptId <- getField(jsonObject, "attemptId").flatMap(v => decodeUUID(v.hcursor))
            scope <- getField(jsonObject, "scope").flatMap(v => decodeString(v.hcursor))
            input <- getField(jsonObject, "input").flatMap(v => Ref_JsonCodec.circeDecoder(v.hcursor))
            generation <- getField(jsonObject, "generation").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            frontier <- getField(jsonObject, "frontier").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            coveredFrontier <- getField(jsonObject, "coveredFrontier").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            recordedAt <- getField(jsonObject, "recordedAt").flatMap(v => decodeString(v.hcursor))
          } yield CurationPublicationReceipt(attemptId,scope,input,generation,frontier,coveredFrontier,recordedAt)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to CurationPublicationReceipt: object expected"))
      }
    }
  
    def baboonDomainVersion: String = CurationPublicationReceipt.baboonDomainVersion
    
    def baboonDomainIdentifier: String = CurationPublicationReceipt.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = CurationPublicationReceipt.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[CurationPublicationReceipt]] = Lazy(CurationPublicationReceipt_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[CurationPublicationReceipt]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[CurationPublicationReceipt] = LazyInstance.value
  }
  
  
  object CurationPublicationReceipt_UEBACodec extends BaboonBinCodec.BaseGenerated[CurationPublicationReceipt, BaboonBinCodec[CurationPublicationReceipt]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: CurationPublicationReceipt): Unit = {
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
              // scope: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.scope)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // input: ontology.api/:#Ref
              val before = writeMemoryStream.size()
              Ref_UEBACodec.instance.encode(ctx, fakeWriter, value.input)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 21, "Invalid UEBA field length: " + length)
            }
            {
              // generation: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.generation)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // frontier: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.frontier)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // coveredFrontier: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.coveredFrontier)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // recordedAt: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.recordedAt)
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
        BaboonBinTools.writeString(writer, value.scope)
        Ref_UEBACodec.instance.encode(ctx, writer, value.input)
        writer.writeLong(value.generation)
        writer.writeLong(value.frontier)
        writer.writeLong(value.coveredFrontier)
        BaboonBinTools.writeString(writer, value.recordedAt)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, CurationPublicationReceipt] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          CurationPublicationReceipt(
            attemptId = BaboonBinTools.readUid(wire),
            scope = _root_.ponygirls.wire.Ueba.string(wire),
            input = Ref_UEBACodec.instance.decode(ctx, wire).toTry.get,
            generation = wire.readLong(),
            frontier = wire.readLong(),
            coveredFrontier = wire.readLong(),
            recordedAt = _root_.ponygirls.wire.Ueba.string(wire)
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // scope: #str
      // recordedAt: #str
      2
    }
  
    def baboonDomainVersion: String = CurationPublicationReceipt.baboonDomainVersion
    
    def baboonDomainIdentifier: String = CurationPublicationReceipt.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = CurationPublicationReceipt.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[CurationPublicationReceipt]] = Lazy(CurationPublicationReceipt_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[CurationPublicationReceipt]] = cachedLazyInstance
    override def instance: BaboonBinCodec[CurationPublicationReceipt] = LazyInstance.value
  }
}