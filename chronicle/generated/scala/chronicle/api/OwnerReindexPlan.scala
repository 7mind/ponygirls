import scala.util.Try
import io.circe.Decoder.decodeString
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package chronicle.api {
  final case class OwnerReindexPlan(
    currentTargetProfile: String,
    targetProfile: String,
    selectionHash: String,
    heads: Long,
    alreadyCurrent: Long,
    replacements: Long
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = OwnerReindexPlan.baboonDomainVersion
    override def baboonDomainIdentifier: String = OwnerReindexPlan.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = OwnerReindexPlan.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = OwnerReindexPlan.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = OwnerReindexPlan.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = OwnerReindexPlan.baboonMinReaderVersions
  }
  
  object OwnerReindexPlan {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#OwnerReindexPlan"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[OwnerReindexPlan] = OwnerReindexPlan_JsonCodec.instance
    def codecUeba: BaboonBinCodec[OwnerReindexPlan] = OwnerReindexPlan_UEBACodec.instance
  }
  
  object OwnerReindexPlan_JsonCodec extends BaboonJsonCodec.BaseGenerated[OwnerReindexPlan, BaboonJsonCodec[OwnerReindexPlan]] {
    def encode(ctx: BaboonCodecContext, value: OwnerReindexPlan): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "currentTargetProfile" -> Json.fromString(value.currentTargetProfile),
        "targetProfile" -> Json.fromString(value.targetProfile),
        "selectionHash" -> Json.fromString(value.selectionHash),
        "heads" -> Json.fromString(value.heads.toString),
        "alreadyCurrent" -> Json.fromString(value.alreadyCurrent.toString),
        "replacements" -> Json.fromString(value.replacements.toString)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, OwnerReindexPlan] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            currentTargetProfile <- getField(jsonObject, "currentTargetProfile").flatMap(v => decodeString(v.hcursor))
            targetProfile <- getField(jsonObject, "targetProfile").flatMap(v => decodeString(v.hcursor))
            selectionHash <- getField(jsonObject, "selectionHash").flatMap(v => decodeString(v.hcursor))
            heads <- getField(jsonObject, "heads").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            alreadyCurrent <- getField(jsonObject, "alreadyCurrent").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            replacements <- getField(jsonObject, "replacements").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
          } yield OwnerReindexPlan(currentTargetProfile,targetProfile,selectionHash,heads,alreadyCurrent,replacements)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to OwnerReindexPlan: object expected"))
      }
    }
  
    def baboonDomainVersion: String = OwnerReindexPlan.baboonDomainVersion
    
    def baboonDomainIdentifier: String = OwnerReindexPlan.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = OwnerReindexPlan.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[OwnerReindexPlan]] = Lazy(OwnerReindexPlan_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[OwnerReindexPlan]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[OwnerReindexPlan] = LazyInstance.value
  }
  
  
  object OwnerReindexPlan_UEBACodec extends BaboonBinCodec.BaseGenerated[OwnerReindexPlan, BaboonBinCodec[OwnerReindexPlan]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: OwnerReindexPlan): Unit = {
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
              // currentTargetProfile: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.currentTargetProfile)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // targetProfile: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.targetProfile)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // selectionHash: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.selectionHash)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // heads: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.heads)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // alreadyCurrent: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.alreadyCurrent)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // replacements: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.replacements)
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
        BaboonBinTools.writeString(writer, value.currentTargetProfile)
        BaboonBinTools.writeString(writer, value.targetProfile)
        BaboonBinTools.writeString(writer, value.selectionHash)
        writer.writeLong(value.heads)
        writer.writeLong(value.alreadyCurrent)
        writer.writeLong(value.replacements)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, OwnerReindexPlan] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          OwnerReindexPlan(
            currentTargetProfile = _root_.ponygirls.wire.Ueba.string(wire),
            targetProfile = _root_.ponygirls.wire.Ueba.string(wire),
            selectionHash = _root_.ponygirls.wire.Ueba.string(wire),
            heads = wire.readLong(),
            alreadyCurrent = wire.readLong(),
            replacements = wire.readLong()
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // currentTargetProfile: #str
      // targetProfile: #str
      // selectionHash: #str
      3
    }
  
    def baboonDomainVersion: String = OwnerReindexPlan.baboonDomainVersion
    
    def baboonDomainIdentifier: String = OwnerReindexPlan.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = OwnerReindexPlan.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[OwnerReindexPlan]] = Lazy(OwnerReindexPlan_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[OwnerReindexPlan]] = cachedLazyInstance
    override def instance: BaboonBinCodec[OwnerReindexPlan] = LazyInstance.value
  }
}