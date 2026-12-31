import scala.util.Try
import io.circe.Decoder.decodeString
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ontology.api {
  final case class CurationPublicationInput(
    claim: CurationClaim,
    manifest: CurationInputManifest,
    responseOrdinal: Int,
    responseDigest: String,
    proposal: CurationProposal,
    proposalDigest: String,
    publishedAt: String
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = CurationPublicationInput.baboonDomainVersion
    override def baboonDomainIdentifier: String = CurationPublicationInput.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = CurationPublicationInput.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = CurationPublicationInput.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = CurationPublicationInput.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = CurationPublicationInput.baboonMinReaderVersions
  }
  
  object CurationPublicationInput {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "ontology.api"
    def baboonTypeIdentifier: String = "ontology.api/:#CurationPublicationInput"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[CurationPublicationInput] = CurationPublicationInput_JsonCodec.instance
    def codecUeba: BaboonBinCodec[CurationPublicationInput] = CurationPublicationInput_UEBACodec.instance
  }
  
  object CurationPublicationInput_JsonCodec extends BaboonJsonCodec.BaseGenerated[CurationPublicationInput, BaboonJsonCodec[CurationPublicationInput]] {
    def encode(ctx: BaboonCodecContext, value: CurationPublicationInput): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "claim" -> CurationClaim_JsonCodec.instance.encode(ctx, value.claim),
        "manifest" -> CurationInputManifest_JsonCodec.instance.encode(ctx, value.manifest),
        "responseOrdinal" -> Json.fromInt(value.responseOrdinal),
        "responseDigest" -> Json.fromString(value.responseDigest),
        "proposal" -> CurationProposal_JsonCodec.instance.encode(ctx, value.proposal),
        "proposalDigest" -> Json.fromString(value.proposalDigest),
        "publishedAt" -> Json.fromString(value.publishedAt)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, CurationPublicationInput] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            claim <- getField(jsonObject, "claim").flatMap(v => CurationClaim_JsonCodec.circeDecoder(v.hcursor))
            manifest <- getField(jsonObject, "manifest").flatMap(v => CurationInputManifest_JsonCodec.circeDecoder(v.hcursor))
            responseOrdinal <- getField(jsonObject, "responseOrdinal").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            responseDigest <- getField(jsonObject, "responseDigest").flatMap(v => decodeString(v.hcursor))
            proposal <- getField(jsonObject, "proposal").flatMap(v => CurationProposal_JsonCodec.circeDecoder(v.hcursor))
            proposalDigest <- getField(jsonObject, "proposalDigest").flatMap(v => decodeString(v.hcursor))
            publishedAt <- getField(jsonObject, "publishedAt").flatMap(v => decodeString(v.hcursor))
          } yield CurationPublicationInput(claim,manifest,responseOrdinal,responseDigest,proposal,proposalDigest,publishedAt)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to CurationPublicationInput: object expected"))
      }
    }
  
    def baboonDomainVersion: String = CurationPublicationInput.baboonDomainVersion
    
    def baboonDomainIdentifier: String = CurationPublicationInput.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = CurationPublicationInput.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[CurationPublicationInput]] = Lazy(CurationPublicationInput_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[CurationPublicationInput]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[CurationPublicationInput] = LazyInstance.value
  }
  
  
  object CurationPublicationInput_UEBACodec extends BaboonBinCodec.BaseGenerated[CurationPublicationInput, BaboonBinCodec[CurationPublicationInput]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: CurationPublicationInput): Unit = {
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
              // claim: ontology.api/:#CurationClaim
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              CurationClaim_UEBACodec.instance.encode(ctx, fakeWriter, value.claim)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // manifest: ontology.api/:#CurationInputManifest
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              CurationInputManifest_UEBACodec.instance.encode(ctx, fakeWriter, value.manifest)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // responseOrdinal: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.responseOrdinal)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // responseDigest: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.responseDigest)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // proposal: ontology.api/:#CurationProposal
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              CurationProposal_UEBACodec.instance.encode(ctx, fakeWriter, value.proposal)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // proposalDigest: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.proposalDigest)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // publishedAt: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.publishedAt)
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
        CurationClaim_UEBACodec.instance.encode(ctx, writer, value.claim)
        CurationInputManifest_UEBACodec.instance.encode(ctx, writer, value.manifest)
        writer.writeInt(value.responseOrdinal)
        BaboonBinTools.writeString(writer, value.responseDigest)
        CurationProposal_UEBACodec.instance.encode(ctx, writer, value.proposal)
        BaboonBinTools.writeString(writer, value.proposalDigest)
        BaboonBinTools.writeString(writer, value.publishedAt)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, CurationPublicationInput] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          CurationPublicationInput(
            claim = CurationClaim_UEBACodec.instance.decode(ctx, wire).toTry.get,
            manifest = CurationInputManifest_UEBACodec.instance.decode(ctx, wire).toTry.get,
            responseOrdinal = wire.readInt(),
            responseDigest = _root_.ponygirls.wire.Ueba.string(wire),
            proposal = CurationProposal_UEBACodec.instance.decode(ctx, wire).toTry.get,
            proposalDigest = _root_.ponygirls.wire.Ueba.string(wire),
            publishedAt = _root_.ponygirls.wire.Ueba.string(wire)
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // claim: ontology.api/:#CurationClaim
      // manifest: ontology.api/:#CurationInputManifest
      // responseDigest: #str
      // proposal: ontology.api/:#CurationProposal
      // proposalDigest: #str
      // publishedAt: #str
      6
    }
  
    def baboonDomainVersion: String = CurationPublicationInput.baboonDomainVersion
    
    def baboonDomainIdentifier: String = CurationPublicationInput.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = CurationPublicationInput.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[CurationPublicationInput]] = Lazy(CurationPublicationInput_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[CurationPublicationInput]] = cachedLazyInstance
    override def instance: BaboonBinCodec[CurationPublicationInput] = LazyInstance.value
  }
}