import scala.util.Try
import io.circe.Decoder.decodeString
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ontology.api {
  final case class AliasRef(
    alias: String,
    ref: Ref
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = AliasRef.baboonDomainVersion
    override def baboonDomainIdentifier: String = AliasRef.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = AliasRef.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = AliasRef.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = AliasRef.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = AliasRef.baboonMinReaderVersions
  }
  
  object AliasRef {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "ontology.api"
    def baboonTypeIdentifier: String = "ontology.api/:#AliasRef"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[AliasRef] = AliasRef_JsonCodec.instance
    def codecUeba: BaboonBinCodec[AliasRef] = AliasRef_UEBACodec.instance
  }
  
  object AliasRef_JsonCodec extends BaboonJsonCodec.BaseGenerated[AliasRef, BaboonJsonCodec[AliasRef]] {
    def encode(ctx: BaboonCodecContext, value: AliasRef): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "alias" -> Json.fromString(value.alias),
        "ref" -> Ref_JsonCodec.instance.encode(ctx, value.ref)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, AliasRef] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            alias <- getField(jsonObject, "alias").flatMap(v => decodeString(v.hcursor))
            ref <- getField(jsonObject, "ref").flatMap(v => Ref_JsonCodec.circeDecoder(v.hcursor))
          } yield AliasRef(alias,ref)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to AliasRef: object expected"))
      }
    }
  
    def baboonDomainVersion: String = AliasRef.baboonDomainVersion
    
    def baboonDomainIdentifier: String = AliasRef.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = AliasRef.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[AliasRef]] = Lazy(AliasRef_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[AliasRef]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[AliasRef] = LazyInstance.value
  }
  
  
  object AliasRef_UEBACodec extends BaboonBinCodec.BaseGenerated[AliasRef, BaboonBinCodec[AliasRef]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: AliasRef): Unit = {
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
              // alias: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.alias)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // ref: ontology.api/:#Ref
              val before = writeMemoryStream.size()
              Ref_UEBACodec.instance.encode(ctx, fakeWriter, value.ref)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 21, "Invalid UEBA field length: " + length)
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
        BaboonBinTools.writeString(writer, value.alias)
        Ref_UEBACodec.instance.encode(ctx, writer, value.ref)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, AliasRef] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          AliasRef(
            alias = _root_.ponygirls.wire.Ueba.string(wire),
            ref = Ref_UEBACodec.instance.decode(ctx, wire).toTry.get
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // alias: #str
      1
    }
  
    def baboonDomainVersion: String = AliasRef.baboonDomainVersion
    
    def baboonDomainIdentifier: String = AliasRef.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = AliasRef.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[AliasRef]] = Lazy(AliasRef_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[AliasRef]] = cachedLazyInstance
    override def instance: BaboonBinCodec[AliasRef] = LazyInstance.value
  }
}