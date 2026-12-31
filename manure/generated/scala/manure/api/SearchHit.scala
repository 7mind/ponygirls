import scala.util.Try
import io.circe.Decoder.{decodeDouble, decodeList, decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package manure.api {
  final case class SearchHit(
    artifact: Artifact,
    sourceVersion: String,
    generationId: String,
    policyId: String,
    embeddingProfile: Option[String],
    embeddingSpace: Option[String],
    evidence: List[SearchEvidence],
    score: Double
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = SearchHit.baboonDomainVersion
    override def baboonDomainIdentifier: String = SearchHit.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = SearchHit.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = SearchHit.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = SearchHit.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = SearchHit.baboonMinReaderVersions
  }
  
  object SearchHit {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "manure.api"
    def baboonTypeIdentifier: String = "manure.api/:#SearchHit"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[SearchHit] = SearchHit_JsonCodec.instance
    def codecUeba: BaboonBinCodec[SearchHit] = SearchHit_UEBACodec.instance
  }
  
  object SearchHit_JsonCodec extends BaboonJsonCodec.BaseGenerated[SearchHit, BaboonJsonCodec[SearchHit]] {
    def encode(ctx: BaboonCodecContext, value: SearchHit): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "artifact" -> Artifact_JsonCodec.instance.encode(ctx, value.artifact),
        "sourceVersion" -> Json.fromString(value.sourceVersion),
        "generationId" -> Json.fromString(value.generationId),
        "policyId" -> Json.fromString(value.policyId),
        "embeddingProfile" -> value.embeddingProfile.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "embeddingSpace" -> value.embeddingSpace.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "evidence" -> Json.fromValues(value.evidence.map(e => SearchEvidence_JsonCodec.instance.encode(ctx, e))),
        "score" -> Json.fromDouble(value.score).get
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, SearchHit] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            artifact <- getField(jsonObject, "artifact").flatMap(v => Artifact_JsonCodec.circeDecoder(v.hcursor))
            sourceVersion <- getField(jsonObject, "sourceVersion").flatMap(v => decodeString(v.hcursor))
            generationId <- getField(jsonObject, "generationId").flatMap(v => decodeString(v.hcursor))
            policyId <- getField(jsonObject, "policyId").flatMap(v => decodeString(v.hcursor))
            embeddingProfile <- getField(jsonObject, "embeddingProfile").flatMap(v => decodeOption(decodeString)(v.hcursor))
            embeddingSpace <- getField(jsonObject, "embeddingSpace").flatMap(v => decodeOption(decodeString)(v.hcursor))
            evidence <- getField(jsonObject, "evidence").flatMap(v => decodeList(SearchEvidence_JsonCodec.circeDecoder)(v.hcursor))
            score <- getField(jsonObject, "score").flatMap(v => decodeDouble(v.hcursor))
          } yield SearchHit(artifact,sourceVersion,generationId,policyId,embeddingProfile,embeddingSpace,evidence,score)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to SearchHit: object expected"))
      }
    }
  
    def baboonDomainVersion: String = SearchHit.baboonDomainVersion
    
    def baboonDomainIdentifier: String = SearchHit.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = SearchHit.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[SearchHit]] = Lazy(SearchHit_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[SearchHit]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[SearchHit] = LazyInstance.value
  }
  
  
  object SearchHit_UEBACodec extends BaboonBinCodec.BaseGenerated[SearchHit, BaboonBinCodec[SearchHit]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: SearchHit): Unit = {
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
              // artifact: manure.api/:#Artifact
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              Artifact_UEBACodec.instance.encode(ctx, fakeWriter, value.artifact)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // sourceVersion: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.sourceVersion)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // generationId: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.generationId)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // policyId: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.policyId)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // embeddingProfile: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.embeddingProfile.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.embeddingProfile.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // embeddingSpace: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.embeddingSpace.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.embeddingSpace.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // evidence: #lst[manure.api/:#SearchEvidence]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.evidence.size)
              value.evidence.foreach {
                i =>
                  SearchEvidence_UEBACodec.instance.encode(ctx, fakeWriter, i)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // score: #f64
              val before = writeMemoryStream.size()
              fakeWriter.writeDouble(value.score)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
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
        Artifact_UEBACodec.instance.encode(ctx, writer, value.artifact)
        BaboonBinTools.writeString(writer, value.sourceVersion)
        BaboonBinTools.writeString(writer, value.generationId)
        BaboonBinTools.writeString(writer, value.policyId)
        if (value.embeddingProfile.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.embeddingProfile.get)
        }
        if (value.embeddingSpace.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.embeddingSpace.get)
        }
        writer.writeInt(value.evidence.size)
        value.evidence.foreach {
          i =>
            SearchEvidence_UEBACodec.instance.encode(ctx, writer, i)
        }
        writer.writeDouble(value.score)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, SearchHit] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          SearchHit(
            artifact = Artifact_UEBACodec.instance.decode(ctx, wire).toTry.get,
            sourceVersion = _root_.ponygirls.wire.Ueba.string(wire),
            generationId = _root_.ponygirls.wire.Ueba.string(wire),
            policyId = _root_.ponygirls.wire.Ueba.string(wire),
            embeddingProfile = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            embeddingSpace = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            evidence = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => SearchEvidence_UEBACodec.instance.decode(ctx, wire).toTry.get).toList,
            score = wire.readDouble()
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // artifact: manure.api/:#Artifact
      // sourceVersion: #str
      // generationId: #str
      // policyId: #str
      // embeddingProfile: #opt[#str]
      // embeddingSpace: #opt[#str]
      // evidence: #lst[manure.api/:#SearchEvidence]
      7
    }
  
    def baboonDomainVersion: String = SearchHit.baboonDomainVersion
    
    def baboonDomainIdentifier: String = SearchHit.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = SearchHit.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[SearchHit]] = Lazy(SearchHit_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[SearchHit]] = cachedLazyInstance
    override def instance: BaboonBinCodec[SearchHit] = LazyInstance.value
  }
}