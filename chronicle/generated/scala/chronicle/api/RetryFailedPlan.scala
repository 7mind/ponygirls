import scala.util.Try
import io.circe.Decoder.decodeString
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package chronicle.api {
  final case class RetryFailedPlan(
    targetProfile: String,
    selectionHash: String,
    counts: RetryFailedCounts
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = RetryFailedPlan.baboonDomainVersion
    override def baboonDomainIdentifier: String = RetryFailedPlan.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = RetryFailedPlan.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = RetryFailedPlan.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = RetryFailedPlan.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = RetryFailedPlan.baboonMinReaderVersions
  }
  
  object RetryFailedPlan {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#RetryFailedPlan"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[RetryFailedPlan] = RetryFailedPlan_JsonCodec.instance
    def codecUeba: BaboonBinCodec[RetryFailedPlan] = RetryFailedPlan_UEBACodec.instance
  }
  
  object RetryFailedPlan_JsonCodec extends BaboonJsonCodec.BaseGenerated[RetryFailedPlan, BaboonJsonCodec[RetryFailedPlan]] {
    def encode(ctx: BaboonCodecContext, value: RetryFailedPlan): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "targetProfile" -> Json.fromString(value.targetProfile),
        "selectionHash" -> Json.fromString(value.selectionHash),
        "counts" -> RetryFailedCounts_JsonCodec.instance.encode(ctx, value.counts)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, RetryFailedPlan] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            targetProfile <- getField(jsonObject, "targetProfile").flatMap(v => decodeString(v.hcursor))
            selectionHash <- getField(jsonObject, "selectionHash").flatMap(v => decodeString(v.hcursor))
            counts <- getField(jsonObject, "counts").flatMap(v => RetryFailedCounts_JsonCodec.circeDecoder(v.hcursor))
          } yield RetryFailedPlan(targetProfile,selectionHash,counts)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to RetryFailedPlan: object expected"))
      }
    }
  
    def baboonDomainVersion: String = RetryFailedPlan.baboonDomainVersion
    
    def baboonDomainIdentifier: String = RetryFailedPlan.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = RetryFailedPlan.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[RetryFailedPlan]] = Lazy(RetryFailedPlan_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[RetryFailedPlan]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[RetryFailedPlan] = LazyInstance.value
  }
  
  
  object RetryFailedPlan_UEBACodec extends BaboonBinCodec.BaseGenerated[RetryFailedPlan, BaboonBinCodec[RetryFailedPlan]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: RetryFailedPlan): Unit = {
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
              // counts: chronicle.api/:#RetryFailedCounts
              val before = writeMemoryStream.size()
              RetryFailedCounts_UEBACodec.instance.encode(ctx, fakeWriter, value.counts)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 57, "Invalid UEBA field length: " + length)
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
        RetryFailedCounts_UEBACodec.instance.encode(ctx, writer, value.counts)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, RetryFailedPlan] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          RetryFailedPlan(
            targetProfile = _root_.ponygirls.wire.Ueba.string(wire),
            selectionHash = _root_.ponygirls.wire.Ueba.string(wire),
            counts = RetryFailedCounts_UEBACodec.instance.decode(ctx, wire).toTry.get
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // targetProfile: #str
      // selectionHash: #str
      2
    }
  
    def baboonDomainVersion: String = RetryFailedPlan.baboonDomainVersion
    
    def baboonDomainIdentifier: String = RetryFailedPlan.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = RetryFailedPlan.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[RetryFailedPlan]] = Lazy(RetryFailedPlan_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[RetryFailedPlan]] = cachedLazyInstance
    override def instance: BaboonBinCodec[RetryFailedPlan] = LazyInstance.value
  }
}