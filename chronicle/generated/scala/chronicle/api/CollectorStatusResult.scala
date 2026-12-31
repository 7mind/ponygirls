import scala.util.Try
import io.circe.Decoder.decodeList
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package chronicle.api {
  final case class CollectorStatusResult(
    collectors: List[CollectorStatus]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = CollectorStatusResult.baboonDomainVersion
    override def baboonDomainIdentifier: String = CollectorStatusResult.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = CollectorStatusResult.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = CollectorStatusResult.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = CollectorStatusResult.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = CollectorStatusResult.baboonMinReaderVersions
  }
  
  object CollectorStatusResult {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#CollectorStatusResult"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[CollectorStatusResult] = CollectorStatusResult_JsonCodec.instance
    def codecUeba: BaboonBinCodec[CollectorStatusResult] = CollectorStatusResult_UEBACodec.instance
  }
  
  object CollectorStatusResult_JsonCodec extends BaboonJsonCodec.BaseGenerated[CollectorStatusResult, BaboonJsonCodec[CollectorStatusResult]] {
    def encode(ctx: BaboonCodecContext, value: CollectorStatusResult): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "collectors" -> Json.fromValues(value.collectors.map(e => CollectorStatus_JsonCodec.instance.encode(ctx, e)))
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, CollectorStatusResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            collectors <- getField(jsonObject, "collectors").flatMap(v => decodeList(CollectorStatus_JsonCodec.circeDecoder)(v.hcursor))
          } yield CollectorStatusResult(collectors)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to CollectorStatusResult: object expected"))
      }
    }
  
    def baboonDomainVersion: String = CollectorStatusResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = CollectorStatusResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = CollectorStatusResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[CollectorStatusResult]] = Lazy(CollectorStatusResult_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[CollectorStatusResult]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[CollectorStatusResult] = LazyInstance.value
  }
  
  
  object CollectorStatusResult_UEBACodec extends BaboonBinCodec.BaseGenerated[CollectorStatusResult, BaboonBinCodec[CollectorStatusResult]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: CollectorStatusResult): Unit = {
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
              // collectors: #lst[chronicle.api/:#CollectorStatus]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.collectors.size)
              value.collectors.foreach {
                i =>
                  CollectorStatus_UEBACodec.instance.encode(ctx, fakeWriter, i)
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
        writer.writeInt(value.collectors.size)
        value.collectors.foreach {
          i =>
            CollectorStatus_UEBACodec.instance.encode(ctx, writer, i)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, CollectorStatusResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          CollectorStatusResult(
            collectors = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => CollectorStatus_UEBACodec.instance.decode(ctx, wire).toTry.get).toList
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // collectors: #lst[chronicle.api/:#CollectorStatus]
      1
    }
  
    def baboonDomainVersion: String = CollectorStatusResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = CollectorStatusResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = CollectorStatusResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[CollectorStatusResult]] = Lazy(CollectorStatusResult_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[CollectorStatusResult]] = cachedLazyInstance
    override def instance: BaboonBinCodec[CollectorStatusResult] = LazyInstance.value
  }
}