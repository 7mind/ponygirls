import scala.util.Try
import io.circe.Decoder.decodeString
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ontology.api {
  final case class CoordinatorLease(
    fence: CoordinatorFence,
    acquiredAt: String,
    renewedAt: String,
    expiresAt: String
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = CoordinatorLease.baboonDomainVersion
    override def baboonDomainIdentifier: String = CoordinatorLease.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = CoordinatorLease.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = CoordinatorLease.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = CoordinatorLease.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = CoordinatorLease.baboonMinReaderVersions
  }
  
  object CoordinatorLease {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "ontology.api"
    def baboonTypeIdentifier: String = "ontology.api/:#CoordinatorLease"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[CoordinatorLease] = CoordinatorLease_JsonCodec.instance
    def codecUeba: BaboonBinCodec[CoordinatorLease] = CoordinatorLease_UEBACodec.instance
  }
  
  object CoordinatorLease_JsonCodec extends BaboonJsonCodec.BaseGenerated[CoordinatorLease, BaboonJsonCodec[CoordinatorLease]] {
    def encode(ctx: BaboonCodecContext, value: CoordinatorLease): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "fence" -> CoordinatorFence_JsonCodec.instance.encode(ctx, value.fence),
        "acquiredAt" -> Json.fromString(value.acquiredAt),
        "renewedAt" -> Json.fromString(value.renewedAt),
        "expiresAt" -> Json.fromString(value.expiresAt)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, CoordinatorLease] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            fence <- getField(jsonObject, "fence").flatMap(v => CoordinatorFence_JsonCodec.circeDecoder(v.hcursor))
            acquiredAt <- getField(jsonObject, "acquiredAt").flatMap(v => decodeString(v.hcursor))
            renewedAt <- getField(jsonObject, "renewedAt").flatMap(v => decodeString(v.hcursor))
            expiresAt <- getField(jsonObject, "expiresAt").flatMap(v => decodeString(v.hcursor))
          } yield CoordinatorLease(fence,acquiredAt,renewedAt,expiresAt)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to CoordinatorLease: object expected"))
      }
    }
  
    def baboonDomainVersion: String = CoordinatorLease.baboonDomainVersion
    
    def baboonDomainIdentifier: String = CoordinatorLease.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = CoordinatorLease.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[CoordinatorLease]] = Lazy(CoordinatorLease_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[CoordinatorLease]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[CoordinatorLease] = LazyInstance.value
  }
  
  
  object CoordinatorLease_UEBACodec extends BaboonBinCodec.BaseGenerated[CoordinatorLease, BaboonBinCodec[CoordinatorLease]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: CoordinatorLease): Unit = {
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
              // fence: ontology.api/:#CoordinatorFence
              val before = writeMemoryStream.size()
              CoordinatorFence_UEBACodec.instance.encode(ctx, fakeWriter, value.fence)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 25, "Invalid UEBA field length: " + length)
            }
            {
              // acquiredAt: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.acquiredAt)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // renewedAt: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.renewedAt)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // expiresAt: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.expiresAt)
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
        CoordinatorFence_UEBACodec.instance.encode(ctx, writer, value.fence)
        BaboonBinTools.writeString(writer, value.acquiredAt)
        BaboonBinTools.writeString(writer, value.renewedAt)
        BaboonBinTools.writeString(writer, value.expiresAt)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, CoordinatorLease] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          CoordinatorLease(
            fence = CoordinatorFence_UEBACodec.instance.decode(ctx, wire).toTry.get,
            acquiredAt = _root_.ponygirls.wire.Ueba.string(wire),
            renewedAt = _root_.ponygirls.wire.Ueba.string(wire),
            expiresAt = _root_.ponygirls.wire.Ueba.string(wire)
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // acquiredAt: #str
      // renewedAt: #str
      // expiresAt: #str
      3
    }
  
    def baboonDomainVersion: String = CoordinatorLease.baboonDomainVersion
    
    def baboonDomainIdentifier: String = CoordinatorLease.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = CoordinatorLease.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[CoordinatorLease]] = Lazy(CoordinatorLease_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[CoordinatorLease]] = cachedLazyInstance
    override def instance: BaboonBinCodec[CoordinatorLease] = LazyInstance.value
  }
}