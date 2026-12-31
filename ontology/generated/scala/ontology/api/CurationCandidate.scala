import scala.util.Try
import io.circe.Decoder.{decodeString, decodeUUID}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream
import java.util.UUID

package ontology.api {
  final case class CurationCandidate(
    attemptId: UUID,
    inputDigest: String,
    responseOrdinal: Int,
    responseDigest: String,
    proposal: CurationProposal,
    proposalDigest: String
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = CurationCandidate.baboonDomainVersion
    override def baboonDomainIdentifier: String = CurationCandidate.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = CurationCandidate.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = CurationCandidate.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = CurationCandidate.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = CurationCandidate.baboonMinReaderVersions
  }
  
  object CurationCandidate {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "ontology.api"
    def baboonTypeIdentifier: String = "ontology.api/:#CurationCandidate"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[CurationCandidate] = CurationCandidate_JsonCodec.instance
    def codecUeba: BaboonBinCodec[CurationCandidate] = CurationCandidate_UEBACodec.instance
  }
  
  object CurationCandidate_JsonCodec extends BaboonJsonCodec.BaseGenerated[CurationCandidate, BaboonJsonCodec[CurationCandidate]] {
    def encode(ctx: BaboonCodecContext, value: CurationCandidate): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "attemptId" -> Json.fromString(value.attemptId.toString()),
        "inputDigest" -> Json.fromString(value.inputDigest),
        "responseOrdinal" -> Json.fromInt(value.responseOrdinal),
        "responseDigest" -> Json.fromString(value.responseDigest),
        "proposal" -> CurationProposal_JsonCodec.instance.encode(ctx, value.proposal),
        "proposalDigest" -> Json.fromString(value.proposalDigest)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, CurationCandidate] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            attemptId <- getField(jsonObject, "attemptId").flatMap(v => decodeUUID(v.hcursor))
            inputDigest <- getField(jsonObject, "inputDigest").flatMap(v => decodeString(v.hcursor))
            responseOrdinal <- getField(jsonObject, "responseOrdinal").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            responseDigest <- getField(jsonObject, "responseDigest").flatMap(v => decodeString(v.hcursor))
            proposal <- getField(jsonObject, "proposal").flatMap(v => CurationProposal_JsonCodec.circeDecoder(v.hcursor))
            proposalDigest <- getField(jsonObject, "proposalDigest").flatMap(v => decodeString(v.hcursor))
          } yield CurationCandidate(attemptId,inputDigest,responseOrdinal,responseDigest,proposal,proposalDigest)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to CurationCandidate: object expected"))
      }
    }
  
    def baboonDomainVersion: String = CurationCandidate.baboonDomainVersion
    
    def baboonDomainIdentifier: String = CurationCandidate.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = CurationCandidate.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[CurationCandidate]] = Lazy(CurationCandidate_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[CurationCandidate]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[CurationCandidate] = LazyInstance.value
  }
  
  
  object CurationCandidate_UEBACodec extends BaboonBinCodec.BaseGenerated[CurationCandidate, BaboonBinCodec[CurationCandidate]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: CurationCandidate): Unit = {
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
        BaboonBinTools.writeString(writer, value.inputDigest)
        writer.writeInt(value.responseOrdinal)
        BaboonBinTools.writeString(writer, value.responseDigest)
        CurationProposal_UEBACodec.instance.encode(ctx, writer, value.proposal)
        BaboonBinTools.writeString(writer, value.proposalDigest)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, CurationCandidate] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          CurationCandidate(
            attemptId = BaboonBinTools.readUid(wire),
            inputDigest = _root_.ponygirls.wire.Ueba.string(wire),
            responseOrdinal = wire.readInt(),
            responseDigest = _root_.ponygirls.wire.Ueba.string(wire),
            proposal = CurationProposal_UEBACodec.instance.decode(ctx, wire).toTry.get,
            proposalDigest = _root_.ponygirls.wire.Ueba.string(wire)
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // inputDigest: #str
      // responseDigest: #str
      // proposal: ontology.api/:#CurationProposal
      // proposalDigest: #str
      4
    }
  
    def baboonDomainVersion: String = CurationCandidate.baboonDomainVersion
    
    def baboonDomainIdentifier: String = CurationCandidate.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = CurationCandidate.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[CurationCandidate]] = Lazy(CurationCandidate_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[CurationCandidate]] = cachedLazyInstance
    override def instance: BaboonBinCodec[CurationCandidate] = LazyInstance.value
  }
}