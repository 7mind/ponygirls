import scala.util.Try
import io.circe.Decoder.decodeList
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package rites.api {
  final case class CredentialsResult(
    items: List[CredentialInfo]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = CredentialsResult.baboonDomainVersion
    override def baboonDomainIdentifier: String = CredentialsResult.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = CredentialsResult.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = CredentialsResult.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = CredentialsResult.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = CredentialsResult.baboonMinReaderVersions
  }
  
  object CredentialsResult {
    def baboonDomainVersion: String = "0.2.0"
    def baboonDomainIdentifier: String = "rites.api"
    def baboonTypeIdentifier: String = "rites.api/:#CredentialsResult"
    private lazy val _baboonSameInVersions: List[String] = List("0.2.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.2.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.2.0", "prefix-compact" -> "0.2.0", "prefix-any-mode" -> "0.2.0", "identical" -> "0.2.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[CredentialsResult] = CredentialsResult_JsonCodec.instance
    def codecUeba: BaboonBinCodec[CredentialsResult] = CredentialsResult_UEBACodec.instance
  }
  
  object CredentialsResult_JsonCodec extends BaboonJsonCodec.BaseGenerated[CredentialsResult, BaboonJsonCodec[CredentialsResult]] {
    def encode(ctx: BaboonCodecContext, value: CredentialsResult): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "items" -> Json.fromValues(value.items.map(e => CredentialInfo_JsonCodec.instance.encode(ctx, e)))
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, CredentialsResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            items <- getField(jsonObject, "items").flatMap(v => decodeList(CredentialInfo_JsonCodec.circeDecoder)(v.hcursor))
          } yield CredentialsResult(items)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to CredentialsResult: object expected"))
      }
    }
  
    def baboonDomainVersion: String = CredentialsResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = CredentialsResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = CredentialsResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[CredentialsResult]] = Lazy(CredentialsResult_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[CredentialsResult]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[CredentialsResult] = LazyInstance.value
  }
  
  
  object CredentialsResult_UEBACodec extends BaboonBinCodec.BaseGenerated[CredentialsResult, BaboonBinCodec[CredentialsResult]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: CredentialsResult): Unit = {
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
              // items: #lst[rites.api/:#CredentialInfo]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.items.size)
              value.items.foreach {
                i =>
                  CredentialInfo_UEBACodec.instance.encode(ctx, fakeWriter, i)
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
        writer.writeInt(value.items.size)
        value.items.foreach {
          i =>
            CredentialInfo_UEBACodec.instance.encode(ctx, writer, i)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, CredentialsResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          CredentialsResult(
            items = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => CredentialInfo_UEBACodec.instance.decode(ctx, wire).toTry.get).toList
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // items: #lst[rites.api/:#CredentialInfo]
      1
    }
  
    def baboonDomainVersion: String = CredentialsResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = CredentialsResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = CredentialsResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[CredentialsResult]] = Lazy(CredentialsResult_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[CredentialsResult]] = cachedLazyInstance
    override def instance: BaboonBinCodec[CredentialsResult] = LazyInstance.value
  }
}