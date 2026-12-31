import scala.util.Try
import io.circe.Decoder.{decodeString, decodeUUID}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream
import java.util.UUID

package ontology.api {
  final case class CurationClaim(
    attemptId: UUID,
    scope: String,
    fence: CoordinatorFence,
    baseGeneration: Long,
    frontier: Long,
    previousCoveredFrontier: Long,
    admissionLimits: CurationAdmissionLimits,
    profileId: String,
    profileDigest: String,
    schemaDigest: String,
    graphDigest: String,
    sourceCutDigest: String,
    claimedAt: String,
    deadlineAt: String
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = CurationClaim.baboonDomainVersion
    override def baboonDomainIdentifier: String = CurationClaim.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = CurationClaim.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = CurationClaim.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = CurationClaim.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = CurationClaim.baboonMinReaderVersions
  }
  
  object CurationClaim {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "ontology.api"
    def baboonTypeIdentifier: String = "ontology.api/:#CurationClaim"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[CurationClaim] = CurationClaim_JsonCodec.instance
    def codecUeba: BaboonBinCodec[CurationClaim] = CurationClaim_UEBACodec.instance
  }
  
  object CurationClaim_JsonCodec extends BaboonJsonCodec.BaseGenerated[CurationClaim, BaboonJsonCodec[CurationClaim]] {
    def encode(ctx: BaboonCodecContext, value: CurationClaim): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "attemptId" -> Json.fromString(value.attemptId.toString()),
        "scope" -> Json.fromString(value.scope),
        "fence" -> CoordinatorFence_JsonCodec.instance.encode(ctx, value.fence),
        "baseGeneration" -> Json.fromString(value.baseGeneration.toString),
        "frontier" -> Json.fromString(value.frontier.toString),
        "previousCoveredFrontier" -> Json.fromString(value.previousCoveredFrontier.toString),
        "admissionLimits" -> CurationAdmissionLimits_JsonCodec.instance.encode(ctx, value.admissionLimits),
        "profileId" -> Json.fromString(value.profileId),
        "profileDigest" -> Json.fromString(value.profileDigest),
        "schemaDigest" -> Json.fromString(value.schemaDigest),
        "graphDigest" -> Json.fromString(value.graphDigest),
        "sourceCutDigest" -> Json.fromString(value.sourceCutDigest),
        "claimedAt" -> Json.fromString(value.claimedAt),
        "deadlineAt" -> Json.fromString(value.deadlineAt)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, CurationClaim] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            attemptId <- getField(jsonObject, "attemptId").flatMap(v => decodeUUID(v.hcursor))
            scope <- getField(jsonObject, "scope").flatMap(v => decodeString(v.hcursor))
            fence <- getField(jsonObject, "fence").flatMap(v => CoordinatorFence_JsonCodec.circeDecoder(v.hcursor))
            baseGeneration <- getField(jsonObject, "baseGeneration").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            frontier <- getField(jsonObject, "frontier").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            previousCoveredFrontier <- getField(jsonObject, "previousCoveredFrontier").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            admissionLimits <- getField(jsonObject, "admissionLimits").flatMap(v => CurationAdmissionLimits_JsonCodec.circeDecoder(v.hcursor))
            profileId <- getField(jsonObject, "profileId").flatMap(v => decodeString(v.hcursor))
            profileDigest <- getField(jsonObject, "profileDigest").flatMap(v => decodeString(v.hcursor))
            schemaDigest <- getField(jsonObject, "schemaDigest").flatMap(v => decodeString(v.hcursor))
            graphDigest <- getField(jsonObject, "graphDigest").flatMap(v => decodeString(v.hcursor))
            sourceCutDigest <- getField(jsonObject, "sourceCutDigest").flatMap(v => decodeString(v.hcursor))
            claimedAt <- getField(jsonObject, "claimedAt").flatMap(v => decodeString(v.hcursor))
            deadlineAt <- getField(jsonObject, "deadlineAt").flatMap(v => decodeString(v.hcursor))
          } yield CurationClaim(attemptId,scope,fence,baseGeneration,frontier,previousCoveredFrontier,admissionLimits,profileId,profileDigest,schemaDigest,graphDigest,sourceCutDigest,claimedAt,deadlineAt)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to CurationClaim: object expected"))
      }
    }
  
    def baboonDomainVersion: String = CurationClaim.baboonDomainVersion
    
    def baboonDomainIdentifier: String = CurationClaim.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = CurationClaim.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[CurationClaim]] = Lazy(CurationClaim_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[CurationClaim]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[CurationClaim] = LazyInstance.value
  }
  
  
  object CurationClaim_UEBACodec extends BaboonBinCodec.BaseGenerated[CurationClaim, BaboonBinCodec[CurationClaim]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: CurationClaim): Unit = {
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
              // fence: ontology.api/:#CoordinatorFence
              val before = writeMemoryStream.size()
              CoordinatorFence_UEBACodec.instance.encode(ctx, fakeWriter, value.fence)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 25, "Invalid UEBA field length: " + length)
            }
            {
              // baseGeneration: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.baseGeneration)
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
              // previousCoveredFrontier: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.previousCoveredFrontier)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // admissionLimits: ontology.api/:#CurationAdmissionLimits
              val before = writeMemoryStream.size()
              CurationAdmissionLimits_UEBACodec.instance.encode(ctx, fakeWriter, value.admissionLimits)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 25, "Invalid UEBA field length: " + length)
            }
            {
              // profileId: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.profileId)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // profileDigest: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.profileDigest)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // schemaDigest: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.schemaDigest)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // graphDigest: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.graphDigest)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // sourceCutDigest: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.sourceCutDigest)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // claimedAt: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.claimedAt)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // deadlineAt: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.deadlineAt)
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
        CoordinatorFence_UEBACodec.instance.encode(ctx, writer, value.fence)
        writer.writeLong(value.baseGeneration)
        writer.writeLong(value.frontier)
        writer.writeLong(value.previousCoveredFrontier)
        CurationAdmissionLimits_UEBACodec.instance.encode(ctx, writer, value.admissionLimits)
        BaboonBinTools.writeString(writer, value.profileId)
        BaboonBinTools.writeString(writer, value.profileDigest)
        BaboonBinTools.writeString(writer, value.schemaDigest)
        BaboonBinTools.writeString(writer, value.graphDigest)
        BaboonBinTools.writeString(writer, value.sourceCutDigest)
        BaboonBinTools.writeString(writer, value.claimedAt)
        BaboonBinTools.writeString(writer, value.deadlineAt)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, CurationClaim] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          CurationClaim(
            attemptId = BaboonBinTools.readUid(wire),
            scope = _root_.ponygirls.wire.Ueba.string(wire),
            fence = CoordinatorFence_UEBACodec.instance.decode(ctx, wire).toTry.get,
            baseGeneration = wire.readLong(),
            frontier = wire.readLong(),
            previousCoveredFrontier = wire.readLong(),
            admissionLimits = CurationAdmissionLimits_UEBACodec.instance.decode(ctx, wire).toTry.get,
            profileId = _root_.ponygirls.wire.Ueba.string(wire),
            profileDigest = _root_.ponygirls.wire.Ueba.string(wire),
            schemaDigest = _root_.ponygirls.wire.Ueba.string(wire),
            graphDigest = _root_.ponygirls.wire.Ueba.string(wire),
            sourceCutDigest = _root_.ponygirls.wire.Ueba.string(wire),
            claimedAt = _root_.ponygirls.wire.Ueba.string(wire),
            deadlineAt = _root_.ponygirls.wire.Ueba.string(wire)
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // scope: #str
      // profileId: #str
      // profileDigest: #str
      // schemaDigest: #str
      // graphDigest: #str
      // sourceCutDigest: #str
      // claimedAt: #str
      // deadlineAt: #str
      8
    }
  
    def baboonDomainVersion: String = CurationClaim.baboonDomainVersion
    
    def baboonDomainIdentifier: String = CurationClaim.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = CurationClaim.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[CurationClaim]] = Lazy(CurationClaim_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[CurationClaim]] = cachedLazyInstance
    override def instance: BaboonBinCodec[CurationClaim] = LazyInstance.value
  }
}