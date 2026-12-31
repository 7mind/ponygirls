import scala.util.Try
import io.circe.Decoder.decodeBoolean
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package chronicle.api {
  final case class CollectorProgressAck(
    sequence: Long,
    accepted: Boolean
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = CollectorProgressAck.baboonDomainVersion
    override def baboonDomainIdentifier: String = CollectorProgressAck.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = CollectorProgressAck.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = CollectorProgressAck.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = CollectorProgressAck.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = CollectorProgressAck.baboonMinReaderVersions
  }
  
  object CollectorProgressAck {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#CollectorProgressAck"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[CollectorProgressAck] = CollectorProgressAck_JsonCodec.instance
    def codecUeba: BaboonBinCodec[CollectorProgressAck] = CollectorProgressAck_UEBACodec.instance
  }
  
  object CollectorProgressAck_JsonCodec extends BaboonJsonCodec.BaseGenerated[CollectorProgressAck, BaboonJsonCodec[CollectorProgressAck]] {
    def encode(ctx: BaboonCodecContext, value: CollectorProgressAck): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "sequence" -> Json.fromString(value.sequence.toString),
        "accepted" -> Json.fromBoolean(value.accepted)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, CollectorProgressAck] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            sequence <- getField(jsonObject, "sequence").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            accepted <- getField(jsonObject, "accepted").flatMap(v => decodeBoolean(v.hcursor))
          } yield CollectorProgressAck(sequence,accepted)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to CollectorProgressAck: object expected"))
      }
    }
  
    def baboonDomainVersion: String = CollectorProgressAck.baboonDomainVersion
    
    def baboonDomainIdentifier: String = CollectorProgressAck.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = CollectorProgressAck.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[CollectorProgressAck]] = Lazy(CollectorProgressAck_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[CollectorProgressAck]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[CollectorProgressAck] = LazyInstance.value
  }
  
  
  object CollectorProgressAck_UEBACodec extends BaboonBinCodec.BaseGenerated[CollectorProgressAck, BaboonBinCodec[CollectorProgressAck]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: CollectorProgressAck): Unit = {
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
              // sequence: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.sequence)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // accepted: #bit
              val before = writeMemoryStream.size()
              fakeWriter.writeBoolean(value.accepted)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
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
        writer.writeLong(value.sequence)
        writer.writeBoolean(value.accepted)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, CollectorProgressAck] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          CollectorProgressAck(
            sequence = wire.readLong(),
            accepted = _root_.ponygirls.wire.Ueba.flag(wire)
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = CollectorProgressAck.baboonDomainVersion
    
    def baboonDomainIdentifier: String = CollectorProgressAck.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = CollectorProgressAck.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[CollectorProgressAck]] = Lazy(CollectorProgressAck_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[CollectorProgressAck]] = cachedLazyInstance
    override def instance: BaboonBinCodec[CollectorProgressAck] = LazyInstance.value
  }
}