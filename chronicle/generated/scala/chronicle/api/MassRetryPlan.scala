import scala.util.Try
import io.circe.Decoder.decodeString
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package chronicle.api {
  final case class MassRetryPlan(
    targetProfile: String,
    selectionHash: String,
    counts: MassRetryCounts
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = MassRetryPlan.baboonDomainVersion
    override def baboonDomainIdentifier: String = MassRetryPlan.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = MassRetryPlan.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = MassRetryPlan.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = MassRetryPlan.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = MassRetryPlan.baboonMinReaderVersions
  }
  
  object MassRetryPlan {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#MassRetryPlan"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[MassRetryPlan] = MassRetryPlan_JsonCodec.instance
    def codecUeba: BaboonBinCodec[MassRetryPlan] = MassRetryPlan_UEBACodec.instance
  }
  
  object MassRetryPlan_JsonCodec extends BaboonJsonCodec.BaseGenerated[MassRetryPlan, BaboonJsonCodec[MassRetryPlan]] {
    def encode(ctx: BaboonCodecContext, value: MassRetryPlan): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "targetProfile" -> Json.fromString(value.targetProfile),
        "selectionHash" -> Json.fromString(value.selectionHash),
        "counts" -> MassRetryCounts_JsonCodec.instance.encode(ctx, value.counts)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, MassRetryPlan] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            targetProfile <- getField(jsonObject, "targetProfile").flatMap(v => decodeString(v.hcursor))
            selectionHash <- getField(jsonObject, "selectionHash").flatMap(v => decodeString(v.hcursor))
            counts <- getField(jsonObject, "counts").flatMap(v => MassRetryCounts_JsonCodec.circeDecoder(v.hcursor))
          } yield MassRetryPlan(targetProfile,selectionHash,counts)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to MassRetryPlan: object expected"))
      }
    }
  
    def baboonDomainVersion: String = MassRetryPlan.baboonDomainVersion
    
    def baboonDomainIdentifier: String = MassRetryPlan.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = MassRetryPlan.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[MassRetryPlan]] = Lazy(MassRetryPlan_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[MassRetryPlan]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[MassRetryPlan] = LazyInstance.value
  }
  
  
  object MassRetryPlan_UEBACodec extends BaboonBinCodec.BaseGenerated[MassRetryPlan, BaboonBinCodec[MassRetryPlan]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: MassRetryPlan): Unit = {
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
              // counts: chronicle.api/:#MassRetryCounts
              val before = writeMemoryStream.size()
              MassRetryCounts_UEBACodec.instance.encode(ctx, fakeWriter, value.counts)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 90, "Invalid UEBA field length: " + length)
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
        BaboonBinTools.writeString(writer, value.targetProfile)
        BaboonBinTools.writeString(writer, value.selectionHash)
        MassRetryCounts_UEBACodec.instance.encode(ctx, writer, value.counts)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, MassRetryPlan] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          MassRetryPlan(
            targetProfile = _root_.ponygirls.wire.Ueba.string(wire),
            selectionHash = _root_.ponygirls.wire.Ueba.string(wire),
            counts = MassRetryCounts_UEBACodec.instance.decode(ctx, wire).toTry.get
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // targetProfile: #str
      // selectionHash: #str
      2
    }
  
    def baboonDomainVersion: String = MassRetryPlan.baboonDomainVersion
    
    def baboonDomainIdentifier: String = MassRetryPlan.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = MassRetryPlan.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[MassRetryPlan]] = Lazy(MassRetryPlan_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[MassRetryPlan]] = cachedLazyInstance
    override def instance: BaboonBinCodec[MassRetryPlan] = LazyInstance.value
  }
}