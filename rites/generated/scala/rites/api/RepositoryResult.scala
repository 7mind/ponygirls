import scala.util.Try
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package rites.api {
  final case class RepositoryResult(
    repository: RepositoryInfo
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = RepositoryResult.baboonDomainVersion
    override def baboonDomainIdentifier: String = RepositoryResult.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = RepositoryResult.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = RepositoryResult.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = RepositoryResult.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = RepositoryResult.baboonMinReaderVersions
  }
  
  object RepositoryResult {
    def baboonDomainVersion: String = "0.2.0"
    def baboonDomainIdentifier: String = "rites.api"
    def baboonTypeIdentifier: String = "rites.api/:#RepositoryResult"
    private lazy val _baboonSameInVersions: List[String] = List("0.2.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.2.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.2.0", "prefix-compact" -> "0.2.0", "prefix-any-mode" -> "0.2.0", "identical" -> "0.2.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[RepositoryResult] = RepositoryResult_JsonCodec.instance
    def codecUeba: BaboonBinCodec[RepositoryResult] = RepositoryResult_UEBACodec.instance
  }
  
  object RepositoryResult_JsonCodec extends BaboonJsonCodec.BaseGenerated[RepositoryResult, BaboonJsonCodec[RepositoryResult]] {
    def encode(ctx: BaboonCodecContext, value: RepositoryResult): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "repository" -> RepositoryInfo_JsonCodec.instance.encode(ctx, value.repository)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, RepositoryResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            repository <- getField(jsonObject, "repository").flatMap(v => RepositoryInfo_JsonCodec.circeDecoder(v.hcursor))
          } yield RepositoryResult(repository)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to RepositoryResult: object expected"))
      }
    }
  
    def baboonDomainVersion: String = RepositoryResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = RepositoryResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = RepositoryResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[RepositoryResult]] = Lazy(RepositoryResult_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[RepositoryResult]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[RepositoryResult] = LazyInstance.value
  }
  
  
  object RepositoryResult_UEBACodec extends BaboonBinCodec.BaseGenerated[RepositoryResult, BaboonBinCodec[RepositoryResult]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: RepositoryResult): Unit = {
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
              // repository: rites.api/:#RepositoryInfo
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              RepositoryInfo_UEBACodec.instance.encode(ctx, fakeWriter, value.repository)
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
        RepositoryInfo_UEBACodec.instance.encode(ctx, writer, value.repository)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, RepositoryResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          RepositoryResult(
            repository = RepositoryInfo_UEBACodec.instance.decode(ctx, wire).toTry.get
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // repository: rites.api/:#RepositoryInfo
      1
    }
  
    def baboonDomainVersion: String = RepositoryResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = RepositoryResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = RepositoryResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[RepositoryResult]] = Lazy(RepositoryResult_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[RepositoryResult]] = cachedLazyInstance
    override def instance: BaboonBinCodec[RepositoryResult] = LazyInstance.value
  }
}