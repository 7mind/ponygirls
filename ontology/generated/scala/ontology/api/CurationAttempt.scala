import scala.util.Try
import io.circe.Decoder.{decodeBoolean, decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ontology.api {
  final case class CurationAttempt(
    claim: CurationClaim,
    state: CurationAttemptState,
    inputManifest: Option[CurationInputManifest],
    candidate: Option[CurationCandidate],
    publication: Option[CurationPublicationReceipt],
    terminalCode: Option[String],
    auditUncertain: Boolean,
    finishedAt: Option[String]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = CurationAttempt.baboonDomainVersion
    override def baboonDomainIdentifier: String = CurationAttempt.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = CurationAttempt.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = CurationAttempt.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = CurationAttempt.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = CurationAttempt.baboonMinReaderVersions
  }
  
  object CurationAttempt {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "ontology.api"
    def baboonTypeIdentifier: String = "ontology.api/:#CurationAttempt"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[CurationAttempt] = CurationAttempt_JsonCodec.instance
    def codecUeba: BaboonBinCodec[CurationAttempt] = CurationAttempt_UEBACodec.instance
  }
  
  object CurationAttempt_JsonCodec extends BaboonJsonCodec.BaseGenerated[CurationAttempt, BaboonJsonCodec[CurationAttempt]] {
    def encode(ctx: BaboonCodecContext, value: CurationAttempt): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "claim" -> CurationClaim_JsonCodec.instance.encode(ctx, value.claim),
        "state" -> CurationAttemptState_JsonCodec.instance.encode(ctx, value.state),
        "inputManifest" -> value.inputManifest.map(v => CurationInputManifest_JsonCodec.instance.encode(ctx, v)).getOrElse(Json.Null),
        "candidate" -> value.candidate.map(v => CurationCandidate_JsonCodec.instance.encode(ctx, v)).getOrElse(Json.Null),
        "publication" -> value.publication.map(v => CurationPublicationReceipt_JsonCodec.instance.encode(ctx, v)).getOrElse(Json.Null),
        "terminalCode" -> value.terminalCode.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "auditUncertain" -> Json.fromBoolean(value.auditUncertain),
        "finishedAt" -> value.finishedAt.map(v => Json.fromString(v)).getOrElse(Json.Null)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, CurationAttempt] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            claim <- getField(jsonObject, "claim").flatMap(v => CurationClaim_JsonCodec.circeDecoder(v.hcursor))
            state <- getField(jsonObject, "state").flatMap(v => CurationAttemptState_JsonCodec.circeDecoder(v.hcursor))
            inputManifest <- getField(jsonObject, "inputManifest").flatMap(v => decodeOption(CurationInputManifest_JsonCodec.circeDecoder)(v.hcursor))
            candidate <- getField(jsonObject, "candidate").flatMap(v => decodeOption(CurationCandidate_JsonCodec.circeDecoder)(v.hcursor))
            publication <- getField(jsonObject, "publication").flatMap(v => decodeOption(CurationPublicationReceipt_JsonCodec.circeDecoder)(v.hcursor))
            terminalCode <- getField(jsonObject, "terminalCode").flatMap(v => decodeOption(decodeString)(v.hcursor))
            auditUncertain <- getField(jsonObject, "auditUncertain").flatMap(v => decodeBoolean(v.hcursor))
            finishedAt <- getField(jsonObject, "finishedAt").flatMap(v => decodeOption(decodeString)(v.hcursor))
          } yield CurationAttempt(claim,state,inputManifest,candidate,publication,terminalCode,auditUncertain,finishedAt)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to CurationAttempt: object expected"))
      }
    }
  
    def baboonDomainVersion: String = CurationAttempt.baboonDomainVersion
    
    def baboonDomainIdentifier: String = CurationAttempt.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = CurationAttempt.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[CurationAttempt]] = Lazy(CurationAttempt_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[CurationAttempt]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[CurationAttempt] = LazyInstance.value
  }
  
  
  object CurationAttempt_UEBACodec extends BaboonBinCodec.BaseGenerated[CurationAttempt, BaboonBinCodec[CurationAttempt]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: CurationAttempt): Unit = {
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
              // state: ontology.api/:#CurationAttemptState
              val before = writeMemoryStream.size()
              CurationAttemptState_UEBACodec.instance.encode(ctx, fakeWriter, value.state)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // inputManifest: #opt[ontology.api/:#CurationInputManifest]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.inputManifest.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                CurationInputManifest_UEBACodec.instance.encode(ctx, fakeWriter, value.inputManifest.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // candidate: #opt[ontology.api/:#CurationCandidate]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.candidate.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                CurationCandidate_UEBACodec.instance.encode(ctx, fakeWriter, value.candidate.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // publication: #opt[ontology.api/:#CurationPublicationReceipt]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.publication.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                CurationPublicationReceipt_UEBACodec.instance.encode(ctx, fakeWriter, value.publication.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // terminalCode: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.terminalCode.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.terminalCode.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // auditUncertain: #bit
              val before = writeMemoryStream.size()
              fakeWriter.writeBoolean(value.auditUncertain)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // finishedAt: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.finishedAt.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.finishedAt.get)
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
        CurationClaim_UEBACodec.instance.encode(ctx, writer, value.claim)
        CurationAttemptState_UEBACodec.instance.encode(ctx, writer, value.state)
        if (value.inputManifest.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          CurationInputManifest_UEBACodec.instance.encode(ctx, writer, value.inputManifest.get)
        }
        if (value.candidate.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          CurationCandidate_UEBACodec.instance.encode(ctx, writer, value.candidate.get)
        }
        if (value.publication.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          CurationPublicationReceipt_UEBACodec.instance.encode(ctx, writer, value.publication.get)
        }
        if (value.terminalCode.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.terminalCode.get)
        }
        writer.writeBoolean(value.auditUncertain)
        if (value.finishedAt.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.finishedAt.get)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, CurationAttempt] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          CurationAttempt(
            claim = CurationClaim_UEBACodec.instance.decode(ctx, wire).toTry.get,
            state = CurationAttemptState_UEBACodec.instance.decode(ctx, wire).toTry.get,
            inputManifest = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(CurationInputManifest_UEBACodec.instance.decode(ctx, wire).toTry.get)),
            candidate = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(CurationCandidate_UEBACodec.instance.decode(ctx, wire).toTry.get)),
            publication = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(CurationPublicationReceipt_UEBACodec.instance.decode(ctx, wire).toTry.get)),
            terminalCode = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            auditUncertain = _root_.ponygirls.wire.Ueba.flag(wire),
            finishedAt = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire)))
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // claim: ontology.api/:#CurationClaim
      // inputManifest: #opt[ontology.api/:#CurationInputManifest]
      // candidate: #opt[ontology.api/:#CurationCandidate]
      // publication: #opt[ontology.api/:#CurationPublicationReceipt]
      // terminalCode: #opt[#str]
      // finishedAt: #opt[#str]
      6
    }
  
    def baboonDomainVersion: String = CurationAttempt.baboonDomainVersion
    
    def baboonDomainIdentifier: String = CurationAttempt.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = CurationAttempt.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[CurationAttempt]] = Lazy(CurationAttempt_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[CurationAttempt]] = cachedLazyInstance
    override def instance: BaboonBinCodec[CurationAttempt] = LazyInstance.value
  }
}