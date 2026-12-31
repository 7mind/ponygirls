import scala.util.Try
import io.circe.Decoder.decodeList
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package rites.api {
  final case class OAuthClientsResult(
    items: List[OAuthClientInfo]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = OAuthClientsResult.baboonDomainVersion
    override def baboonDomainIdentifier: String = OAuthClientsResult.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = OAuthClientsResult.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = OAuthClientsResult.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = OAuthClientsResult.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = OAuthClientsResult.baboonMinReaderVersions
  }
  
  object OAuthClientsResult {
    def baboonDomainVersion: String = "0.2.0"
    def baboonDomainIdentifier: String = "rites.api"
    def baboonTypeIdentifier: String = "rites.api/:#OAuthClientsResult"
    private lazy val _baboonSameInVersions: List[String] = List("0.2.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.2.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.2.0", "prefix-compact" -> "0.2.0", "prefix-any-mode" -> "0.2.0", "identical" -> "0.2.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[OAuthClientsResult] = OAuthClientsResult_JsonCodec.instance
    def codecUeba: BaboonBinCodec[OAuthClientsResult] = OAuthClientsResult_UEBACodec.instance
  }
  
  object OAuthClientsResult_JsonCodec extends BaboonJsonCodec.BaseGenerated[OAuthClientsResult, BaboonJsonCodec[OAuthClientsResult]] {
    def encode(ctx: BaboonCodecContext, value: OAuthClientsResult): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "items" -> Json.fromValues(value.items.map(e => OAuthClientInfo_JsonCodec.instance.encode(ctx, e)))
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, OAuthClientsResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            items <- getField(jsonObject, "items").flatMap(v => decodeList(OAuthClientInfo_JsonCodec.circeDecoder)(v.hcursor))
          } yield OAuthClientsResult(items)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to OAuthClientsResult: object expected"))
      }
    }
  
    def baboonDomainVersion: String = OAuthClientsResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = OAuthClientsResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = OAuthClientsResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[OAuthClientsResult]] = Lazy(OAuthClientsResult_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[OAuthClientsResult]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[OAuthClientsResult] = LazyInstance.value
  }
  
  
  object OAuthClientsResult_UEBACodec extends BaboonBinCodec.BaseGenerated[OAuthClientsResult, BaboonBinCodec[OAuthClientsResult]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: OAuthClientsResult): Unit = {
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
              // items: #lst[rites.api/:#OAuthClientInfo]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.items.size)
              value.items.foreach {
                i =>
                  OAuthClientInfo_UEBACodec.instance.encode(ctx, fakeWriter, i)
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
            OAuthClientInfo_UEBACodec.instance.encode(ctx, writer, i)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, OAuthClientsResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          OAuthClientsResult(
            items = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => OAuthClientInfo_UEBACodec.instance.decode(ctx, wire).toTry.get).toList
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // items: #lst[rites.api/:#OAuthClientInfo]
      1
    }
  
    def baboonDomainVersion: String = OAuthClientsResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = OAuthClientsResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = OAuthClientsResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[OAuthClientsResult]] = Lazy(OAuthClientsResult_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[OAuthClientsResult]] = cachedLazyInstance
    override def instance: BaboonBinCodec[OAuthClientsResult] = LazyInstance.value
  }
}