import scala.util.Try
import io.circe.Decoder.decodeUUID
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream
import java.util.UUID

package ontology.api {
  final case class CoordinatorFence(
    ownerId: UUID,
    epoch: Long
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = CoordinatorFence.baboonDomainVersion
    override def baboonDomainIdentifier: String = CoordinatorFence.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = CoordinatorFence.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = CoordinatorFence.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = CoordinatorFence.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = CoordinatorFence.baboonMinReaderVersions
  }
  
  object CoordinatorFence {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "ontology.api"
    def baboonTypeIdentifier: String = "ontology.api/:#CoordinatorFence"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[CoordinatorFence] = CoordinatorFence_JsonCodec.instance
    def codecUeba: BaboonBinCodec[CoordinatorFence] = CoordinatorFence_UEBACodec.instance
  }
  
  object CoordinatorFence_JsonCodec extends BaboonJsonCodec.BaseGenerated[CoordinatorFence, BaboonJsonCodec[CoordinatorFence]] {
    def encode(ctx: BaboonCodecContext, value: CoordinatorFence): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "ownerId" -> Json.fromString(value.ownerId.toString()),
        "epoch" -> Json.fromString(value.epoch.toString)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, CoordinatorFence] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            ownerId <- getField(jsonObject, "ownerId").flatMap(v => decodeUUID(v.hcursor))
            epoch <- getField(jsonObject, "epoch").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
          } yield CoordinatorFence(ownerId,epoch)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to CoordinatorFence: object expected"))
      }
    }
  
    def baboonDomainVersion: String = CoordinatorFence.baboonDomainVersion
    
    def baboonDomainIdentifier: String = CoordinatorFence.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = CoordinatorFence.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[CoordinatorFence]] = Lazy(CoordinatorFence_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[CoordinatorFence]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[CoordinatorFence] = LazyInstance.value
  }
  
  
  object CoordinatorFence_UEBACodec extends BaboonBinCodec.BaseGenerated[CoordinatorFence, BaboonBinCodec[CoordinatorFence]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: CoordinatorFence): Unit = {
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
              // ownerId: #uid
              val before = writeMemoryStream.size()
              BaboonBinTools.writeUid(fakeWriter, value.ownerId)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 16, "Invalid UEBA field length: " + length)
            }
            {
              // epoch: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.epoch)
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
        BaboonBinTools.writeUid(writer, value.ownerId)
        writer.writeLong(value.epoch)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, CoordinatorFence] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          CoordinatorFence(
            ownerId = BaboonBinTools.readUid(wire),
            epoch = wire.readLong()
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = CoordinatorFence.baboonDomainVersion
    
    def baboonDomainIdentifier: String = CoordinatorFence.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = CoordinatorFence.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[CoordinatorFence]] = Lazy(CoordinatorFence_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[CoordinatorFence]] = cachedLazyInstance
    override def instance: BaboonBinCodec[CoordinatorFence] = LazyInstance.value
  }
}