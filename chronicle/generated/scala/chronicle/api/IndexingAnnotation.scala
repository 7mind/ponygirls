import scala.util.Try
import io.circe.Decoder.{decodeList, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package chronicle.api {
  final case class IndexingAnnotation(
    servingModel: String,
    servingRevision: String,
    servingPolicy: String,
    profileIdentity: String,
    slots: Int,
    claimOrder: String,
    bulkLanes: Int,
    largeLanes: Int,
    provenance: List[IndexingProvenance],
    windowBuckets: List[IndexingWindowBucket],
    knownWindowsCompleted: Long,
    knownWindowsTotal: Long,
    activeJobs: List[IndexingActiveJob]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = IndexingAnnotation.baboonDomainVersion
    override def baboonDomainIdentifier: String = IndexingAnnotation.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = IndexingAnnotation.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = IndexingAnnotation.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = IndexingAnnotation.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = IndexingAnnotation.baboonMinReaderVersions
  }
  
  object IndexingAnnotation {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#IndexingAnnotation"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[IndexingAnnotation] = IndexingAnnotation_JsonCodec.instance
    def codecUeba: BaboonBinCodec[IndexingAnnotation] = IndexingAnnotation_UEBACodec.instance
  }
  
  object IndexingAnnotation_JsonCodec extends BaboonJsonCodec.BaseGenerated[IndexingAnnotation, BaboonJsonCodec[IndexingAnnotation]] {
    def encode(ctx: BaboonCodecContext, value: IndexingAnnotation): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "servingModel" -> Json.fromString(value.servingModel),
        "servingRevision" -> Json.fromString(value.servingRevision),
        "servingPolicy" -> Json.fromString(value.servingPolicy),
        "profileIdentity" -> Json.fromString(value.profileIdentity),
        "slots" -> Json.fromInt(value.slots),
        "claimOrder" -> Json.fromString(value.claimOrder),
        "bulkLanes" -> Json.fromInt(value.bulkLanes),
        "largeLanes" -> Json.fromInt(value.largeLanes),
        "provenance" -> Json.fromValues(value.provenance.map(e => IndexingProvenance_JsonCodec.instance.encode(ctx, e))),
        "windowBuckets" -> Json.fromValues(value.windowBuckets.map(e => IndexingWindowBucket_JsonCodec.instance.encode(ctx, e))),
        "knownWindowsCompleted" -> Json.fromString(value.knownWindowsCompleted.toString),
        "knownWindowsTotal" -> Json.fromString(value.knownWindowsTotal.toString),
        "activeJobs" -> Json.fromValues(value.activeJobs.map(e => IndexingActiveJob_JsonCodec.instance.encode(ctx, e)))
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, IndexingAnnotation] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            servingModel <- getField(jsonObject, "servingModel").flatMap(v => decodeString(v.hcursor))
            servingRevision <- getField(jsonObject, "servingRevision").flatMap(v => decodeString(v.hcursor))
            servingPolicy <- getField(jsonObject, "servingPolicy").flatMap(v => decodeString(v.hcursor))
            profileIdentity <- getField(jsonObject, "profileIdentity").flatMap(v => decodeString(v.hcursor))
            slots <- getField(jsonObject, "slots").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            claimOrder <- getField(jsonObject, "claimOrder").flatMap(v => decodeString(v.hcursor))
            bulkLanes <- getField(jsonObject, "bulkLanes").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            largeLanes <- getField(jsonObject, "largeLanes").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            provenance <- getField(jsonObject, "provenance").flatMap(v => decodeList(IndexingProvenance_JsonCodec.circeDecoder)(v.hcursor))
            windowBuckets <- getField(jsonObject, "windowBuckets").flatMap(v => decodeList(IndexingWindowBucket_JsonCodec.circeDecoder)(v.hcursor))
            knownWindowsCompleted <- getField(jsonObject, "knownWindowsCompleted").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            knownWindowsTotal <- getField(jsonObject, "knownWindowsTotal").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            activeJobs <- getField(jsonObject, "activeJobs").flatMap(v => decodeList(IndexingActiveJob_JsonCodec.circeDecoder)(v.hcursor))
          } yield IndexingAnnotation(servingModel,servingRevision,servingPolicy,profileIdentity,slots,claimOrder,bulkLanes,largeLanes,provenance,windowBuckets,knownWindowsCompleted,knownWindowsTotal,activeJobs)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to IndexingAnnotation: object expected"))
      }
    }
  
    def baboonDomainVersion: String = IndexingAnnotation.baboonDomainVersion
    
    def baboonDomainIdentifier: String = IndexingAnnotation.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = IndexingAnnotation.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[IndexingAnnotation]] = Lazy(IndexingAnnotation_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[IndexingAnnotation]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[IndexingAnnotation] = LazyInstance.value
  }
  
  
  object IndexingAnnotation_UEBACodec extends BaboonBinCodec.BaseGenerated[IndexingAnnotation, BaboonBinCodec[IndexingAnnotation]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: IndexingAnnotation): Unit = {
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
              // servingModel: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.servingModel)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // servingRevision: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.servingRevision)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // servingPolicy: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.servingPolicy)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // profileIdentity: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.profileIdentity)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // slots: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.slots)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // claimOrder: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.claimOrder)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // bulkLanes: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.bulkLanes)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // largeLanes: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.largeLanes)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // provenance: #lst[chronicle.api/:#IndexingProvenance]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.provenance.size)
              value.provenance.foreach {
                i =>
                  IndexingProvenance_UEBACodec.instance.encode(ctx, fakeWriter, i)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // windowBuckets: #lst[chronicle.api/:#IndexingWindowBucket]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.windowBuckets.size)
              value.windowBuckets.foreach {
                i =>
                  IndexingWindowBucket_UEBACodec.instance.encode(ctx, fakeWriter, i)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // knownWindowsCompleted: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.knownWindowsCompleted)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // knownWindowsTotal: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.knownWindowsTotal)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // activeJobs: #lst[chronicle.api/:#IndexingActiveJob]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.activeJobs.size)
              value.activeJobs.foreach {
                i =>
                  IndexingActiveJob_UEBACodec.instance.encode(ctx, fakeWriter, i)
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
        BaboonBinTools.writeString(writer, value.servingModel)
        BaboonBinTools.writeString(writer, value.servingRevision)
        BaboonBinTools.writeString(writer, value.servingPolicy)
        BaboonBinTools.writeString(writer, value.profileIdentity)
        writer.writeInt(value.slots)
        BaboonBinTools.writeString(writer, value.claimOrder)
        writer.writeInt(value.bulkLanes)
        writer.writeInt(value.largeLanes)
        writer.writeInt(value.provenance.size)
        value.provenance.foreach {
          i =>
            IndexingProvenance_UEBACodec.instance.encode(ctx, writer, i)
        }
        writer.writeInt(value.windowBuckets.size)
        value.windowBuckets.foreach {
          i =>
            IndexingWindowBucket_UEBACodec.instance.encode(ctx, writer, i)
        }
        writer.writeLong(value.knownWindowsCompleted)
        writer.writeLong(value.knownWindowsTotal)
        writer.writeInt(value.activeJobs.size)
        value.activeJobs.foreach {
          i =>
            IndexingActiveJob_UEBACodec.instance.encode(ctx, writer, i)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, IndexingAnnotation] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          IndexingAnnotation(
            servingModel = _root_.ponygirls.wire.Ueba.string(wire),
            servingRevision = _root_.ponygirls.wire.Ueba.string(wire),
            servingPolicy = _root_.ponygirls.wire.Ueba.string(wire),
            profileIdentity = _root_.ponygirls.wire.Ueba.string(wire),
            slots = wire.readInt(),
            claimOrder = _root_.ponygirls.wire.Ueba.string(wire),
            bulkLanes = wire.readInt(),
            largeLanes = wire.readInt(),
            provenance = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => IndexingProvenance_UEBACodec.instance.decode(ctx, wire).toTry.get).toList,
            windowBuckets = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => IndexingWindowBucket_UEBACodec.instance.decode(ctx, wire).toTry.get).toList,
            knownWindowsCompleted = wire.readLong(),
            knownWindowsTotal = wire.readLong(),
            activeJobs = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => IndexingActiveJob_UEBACodec.instance.decode(ctx, wire).toTry.get).toList
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // servingModel: #str
      // servingRevision: #str
      // servingPolicy: #str
      // profileIdentity: #str
      // claimOrder: #str
      // provenance: #lst[chronicle.api/:#IndexingProvenance]
      // windowBuckets: #lst[chronicle.api/:#IndexingWindowBucket]
      // activeJobs: #lst[chronicle.api/:#IndexingActiveJob]
      8
    }
  
    def baboonDomainVersion: String = IndexingAnnotation.baboonDomainVersion
    
    def baboonDomainIdentifier: String = IndexingAnnotation.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = IndexingAnnotation.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[IndexingAnnotation]] = Lazy(IndexingAnnotation_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[IndexingAnnotation]] = cachedLazyInstance
    override def instance: BaboonBinCodec[IndexingAnnotation] = LazyInstance.value
  }
}