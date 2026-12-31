import scala.util.Try
import io.circe.Decoder.decodeOption
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ontology.api {
  final case class CapsuleCut(
    generation: Long,
    frontier: Long,
    coveredFrontier: Long,
    lastPublicationGeneration: Option[Long],
    attempt: Option[CurationAttemptSummary]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = CapsuleCut.baboonDomainVersion
    override def baboonDomainIdentifier: String = CapsuleCut.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = CapsuleCut.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = CapsuleCut.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = CapsuleCut.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = CapsuleCut.baboonMinReaderVersions
  }
  
  object CapsuleCut {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "ontology.api"
    def baboonTypeIdentifier: String = "ontology.api/:#CapsuleCut"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[CapsuleCut] = CapsuleCut_JsonCodec.instance
    def codecUeba: BaboonBinCodec[CapsuleCut] = CapsuleCut_UEBACodec.instance
  }
  
  object CapsuleCut_JsonCodec extends BaboonJsonCodec.BaseGenerated[CapsuleCut, BaboonJsonCodec[CapsuleCut]] {
    def encode(ctx: BaboonCodecContext, value: CapsuleCut): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "generation" -> Json.fromString(value.generation.toString),
        "frontier" -> Json.fromString(value.frontier.toString),
        "coveredFrontier" -> Json.fromString(value.coveredFrontier.toString),
        "lastPublicationGeneration" -> value.lastPublicationGeneration.map(v => Json.fromString(v.toString)).getOrElse(Json.Null),
        "attempt" -> value.attempt.map(v => CurationAttemptSummary_JsonCodec.instance.encode(ctx, v)).getOrElse(Json.Null)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, CapsuleCut] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            generation <- getField(jsonObject, "generation").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            frontier <- getField(jsonObject, "frontier").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            coveredFrontier <- getField(jsonObject, "coveredFrontier").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            lastPublicationGeneration <- getField(jsonObject, "lastPublicationGeneration").flatMap(v => decodeOption(BaboonJsonCodec.decodeLong)(v.hcursor))
            attempt <- getField(jsonObject, "attempt").flatMap(v => decodeOption(CurationAttemptSummary_JsonCodec.circeDecoder)(v.hcursor))
          } yield CapsuleCut(generation,frontier,coveredFrontier,lastPublicationGeneration,attempt)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to CapsuleCut: object expected"))
      }
    }
  
    def baboonDomainVersion: String = CapsuleCut.baboonDomainVersion
    
    def baboonDomainIdentifier: String = CapsuleCut.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = CapsuleCut.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[CapsuleCut]] = Lazy(CapsuleCut_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[CapsuleCut]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[CapsuleCut] = LazyInstance.value
  }
  
  
  object CapsuleCut_UEBACodec extends BaboonBinCodec.BaseGenerated[CapsuleCut, BaboonBinCodec[CapsuleCut]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: CapsuleCut): Unit = {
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
              // lastPublicationGeneration: #opt[#i64]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.lastPublicationGeneration.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                fakeWriter.writeLong(value.lastPublicationGeneration.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(Set(9, 1).contains(length), "Invalid UEBA field length: " + length)
            }
            {
              // attempt: #opt[ontology.api/:#CurationAttemptSummary]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.attempt.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                CurationAttemptSummary_UEBACodec.instance.encode(ctx, fakeWriter, value.attempt.get)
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
        writer.writeLong(value.generation)
        writer.writeLong(value.frontier)
        writer.writeLong(value.coveredFrontier)
        if (value.lastPublicationGeneration.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          writer.writeLong(value.lastPublicationGeneration.get)
        }
        if (value.attempt.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          CurationAttemptSummary_UEBACodec.instance.encode(ctx, writer, value.attempt.get)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, CapsuleCut] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          CapsuleCut(
            generation = wire.readLong(),
            frontier = wire.readLong(),
            coveredFrontier = wire.readLong(),
            lastPublicationGeneration = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(wire.readLong())),
            attempt = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(CurationAttemptSummary_UEBACodec.instance.decode(ctx, wire).toTry.get))
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // lastPublicationGeneration: #opt[#i64]
      // attempt: #opt[ontology.api/:#CurationAttemptSummary]
      2
    }
  
    def baboonDomainVersion: String = CapsuleCut.baboonDomainVersion
    
    def baboonDomainIdentifier: String = CapsuleCut.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = CapsuleCut.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[CapsuleCut]] = Lazy(CapsuleCut_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[CapsuleCut]] = cachedLazyInstance
    override def instance: BaboonBinCodec[CapsuleCut] = LazyInstance.value
  }
}