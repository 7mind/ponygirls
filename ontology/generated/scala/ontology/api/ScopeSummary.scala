import scala.util.Try
import io.circe.Decoder.{decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ontology.api {
  final case class ScopeSummary(
    scope: String,
    generation: Long,
    frontier: Long,
    coveredFrontier: Long,
    curation: CurationState,
    failure: Option[String],
    rdfGeneration: Option[Long],
    lastPublicationGeneration: Option[Long],
    attempt: Option[CurationAttemptSummary]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = ScopeSummary.baboonDomainVersion
    override def baboonDomainIdentifier: String = ScopeSummary.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = ScopeSummary.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = ScopeSummary.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = ScopeSummary.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = ScopeSummary.baboonMinReaderVersions
  }
  
  object ScopeSummary {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "ontology.api"
    def baboonTypeIdentifier: String = "ontology.api/:#ScopeSummary"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[ScopeSummary] = ScopeSummary_JsonCodec.instance
    def codecUeba: BaboonBinCodec[ScopeSummary] = ScopeSummary_UEBACodec.instance
  }
  
  object ScopeSummary_JsonCodec extends BaboonJsonCodec.BaseGenerated[ScopeSummary, BaboonJsonCodec[ScopeSummary]] {
    def encode(ctx: BaboonCodecContext, value: ScopeSummary): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "scope" -> Json.fromString(value.scope),
        "generation" -> Json.fromString(value.generation.toString),
        "frontier" -> Json.fromString(value.frontier.toString),
        "coveredFrontier" -> Json.fromString(value.coveredFrontier.toString),
        "curation" -> CurationState_JsonCodec.instance.encode(ctx, value.curation),
        "failure" -> value.failure.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "rdfGeneration" -> value.rdfGeneration.map(v => Json.fromString(v.toString)).getOrElse(Json.Null),
        "lastPublicationGeneration" -> value.lastPublicationGeneration.map(v => Json.fromString(v.toString)).getOrElse(Json.Null),
        "attempt" -> value.attempt.map(v => CurationAttemptSummary_JsonCodec.instance.encode(ctx, v)).getOrElse(Json.Null)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ScopeSummary] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            scope <- getField(jsonObject, "scope").flatMap(v => decodeString(v.hcursor))
            generation <- getField(jsonObject, "generation").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            frontier <- getField(jsonObject, "frontier").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            coveredFrontier <- getField(jsonObject, "coveredFrontier").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            curation <- getField(jsonObject, "curation").flatMap(v => CurationState_JsonCodec.circeDecoder(v.hcursor))
            failure <- getField(jsonObject, "failure").flatMap(v => decodeOption(decodeString)(v.hcursor))
            rdfGeneration <- getField(jsonObject, "rdfGeneration").flatMap(v => decodeOption(BaboonJsonCodec.decodeLong)(v.hcursor))
            lastPublicationGeneration <- getField(jsonObject, "lastPublicationGeneration").flatMap(v => decodeOption(BaboonJsonCodec.decodeLong)(v.hcursor))
            attempt <- getField(jsonObject, "attempt").flatMap(v => decodeOption(CurationAttemptSummary_JsonCodec.circeDecoder)(v.hcursor))
          } yield ScopeSummary(scope,generation,frontier,coveredFrontier,curation,failure,rdfGeneration,lastPublicationGeneration,attempt)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to ScopeSummary: object expected"))
      }
    }
  
    def baboonDomainVersion: String = ScopeSummary.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ScopeSummary.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ScopeSummary.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ScopeSummary]] = Lazy(ScopeSummary_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[ScopeSummary]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[ScopeSummary] = LazyInstance.value
  }
  
  
  object ScopeSummary_UEBACodec extends BaboonBinCodec.BaseGenerated[ScopeSummary, BaboonBinCodec[ScopeSummary]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ScopeSummary): Unit = {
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
              // curation: ontology.api/:#CurationState
              val before = writeMemoryStream.size()
              CurationState_UEBACodec.instance.encode(ctx, fakeWriter, value.curation)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // failure: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.failure.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.failure.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // rdfGeneration: #opt[#i64]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.rdfGeneration.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                fakeWriter.writeLong(value.rdfGeneration.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(Set(9, 1).contains(length), "Invalid UEBA field length: " + length)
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
        BaboonBinTools.writeString(writer, value.scope)
        writer.writeLong(value.generation)
        writer.writeLong(value.frontier)
        writer.writeLong(value.coveredFrontier)
        CurationState_UEBACodec.instance.encode(ctx, writer, value.curation)
        if (value.failure.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.failure.get)
        }
        if (value.rdfGeneration.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          writer.writeLong(value.rdfGeneration.get)
        }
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
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ScopeSummary] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          ScopeSummary(
            scope = _root_.ponygirls.wire.Ueba.string(wire),
            generation = wire.readLong(),
            frontier = wire.readLong(),
            coveredFrontier = wire.readLong(),
            curation = CurationState_UEBACodec.instance.decode(ctx, wire).toTry.get,
            failure = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            rdfGeneration = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(wire.readLong())),
            lastPublicationGeneration = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(wire.readLong())),
            attempt = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(CurationAttemptSummary_UEBACodec.instance.decode(ctx, wire).toTry.get))
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // scope: #str
      // failure: #opt[#str]
      // rdfGeneration: #opt[#i64]
      // lastPublicationGeneration: #opt[#i64]
      // attempt: #opt[ontology.api/:#CurationAttemptSummary]
      5
    }
  
    def baboonDomainVersion: String = ScopeSummary.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ScopeSummary.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ScopeSummary.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ScopeSummary]] = Lazy(ScopeSummary_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[ScopeSummary]] = cachedLazyInstance
    override def instance: BaboonBinCodec[ScopeSummary] = LazyInstance.value
  }
}