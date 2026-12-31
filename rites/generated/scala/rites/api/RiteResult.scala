import scala.util.Try
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package rites.api {
  final case class RiteResult(
    rite: RiteInfo
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = RiteResult.baboonDomainVersion
    override def baboonDomainIdentifier: String = RiteResult.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = RiteResult.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = RiteResult.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = RiteResult.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = RiteResult.baboonMinReaderVersions
  }
  
  object RiteResult {
    def baboonDomainVersion: String = "0.2.0"
    def baboonDomainIdentifier: String = "rites.api"
    def baboonTypeIdentifier: String = "rites.api/:#RiteResult"
    private lazy val _baboonSameInVersions: List[String] = List("0.2.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.2.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.2.0", "prefix-compact" -> "0.2.0", "prefix-any-mode" -> "0.2.0", "identical" -> "0.2.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[RiteResult] = RiteResult_JsonCodec.instance
    def codecUeba: BaboonBinCodec[RiteResult] = RiteResult_UEBACodec.instance
  }
  
  object RiteResult_JsonCodec extends BaboonJsonCodec.BaseGenerated[RiteResult, BaboonJsonCodec[RiteResult]] {
    def encode(ctx: BaboonCodecContext, value: RiteResult): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "rite" -> RiteInfo_JsonCodec.instance.encode(ctx, value.rite)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, RiteResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            rite <- getField(jsonObject, "rite").flatMap(v => RiteInfo_JsonCodec.circeDecoder(v.hcursor))
          } yield RiteResult(rite)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to RiteResult: object expected"))
      }
    }
  
    def baboonDomainVersion: String = RiteResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = RiteResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = RiteResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[RiteResult]] = Lazy(RiteResult_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[RiteResult]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[RiteResult] = LazyInstance.value
  }
  
  
  object RiteResult_UEBACodec extends BaboonBinCodec.BaseGenerated[RiteResult, BaboonBinCodec[RiteResult]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: RiteResult): Unit = {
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
              // rite: rites.api/:#RiteInfo
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              RiteInfo_UEBACodec.instance.encode(ctx, fakeWriter, value.rite)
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
        RiteInfo_UEBACodec.instance.encode(ctx, writer, value.rite)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, RiteResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          RiteResult(
            rite = RiteInfo_UEBACodec.instance.decode(ctx, wire).toTry.get
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // rite: rites.api/:#RiteInfo
      1
    }
  
    def baboonDomainVersion: String = RiteResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = RiteResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = RiteResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[RiteResult]] = Lazy(RiteResult_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[RiteResult]] = cachedLazyInstance
    override def instance: BaboonBinCodec[RiteResult] = LazyInstance.value
  }
}