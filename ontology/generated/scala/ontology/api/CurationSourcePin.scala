import scala.util.Try
import io.circe.Decoder.decodeString
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ontology.api {
  final case class CurationSourcePin(
    ref: Ref,
    frontier: Long,
    digest: String
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = CurationSourcePin.baboonDomainVersion
    override def baboonDomainIdentifier: String = CurationSourcePin.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = CurationSourcePin.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = CurationSourcePin.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = CurationSourcePin.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = CurationSourcePin.baboonMinReaderVersions
  }
  
  object CurationSourcePin {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "ontology.api"
    def baboonTypeIdentifier: String = "ontology.api/:#CurationSourcePin"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[CurationSourcePin] = CurationSourcePin_JsonCodec.instance
    def codecUeba: BaboonBinCodec[CurationSourcePin] = CurationSourcePin_UEBACodec.instance
  }
  
  object CurationSourcePin_JsonCodec extends BaboonJsonCodec.BaseGenerated[CurationSourcePin, BaboonJsonCodec[CurationSourcePin]] {
    def encode(ctx: BaboonCodecContext, value: CurationSourcePin): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "ref" -> Ref_JsonCodec.instance.encode(ctx, value.ref),
        "frontier" -> Json.fromString(value.frontier.toString),
        "digest" -> Json.fromString(value.digest)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, CurationSourcePin] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            ref <- getField(jsonObject, "ref").flatMap(v => Ref_JsonCodec.circeDecoder(v.hcursor))
            frontier <- getField(jsonObject, "frontier").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            digest <- getField(jsonObject, "digest").flatMap(v => decodeString(v.hcursor))
          } yield CurationSourcePin(ref,frontier,digest)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to CurationSourcePin: object expected"))
      }
    }
  
    def baboonDomainVersion: String = CurationSourcePin.baboonDomainVersion
    
    def baboonDomainIdentifier: String = CurationSourcePin.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = CurationSourcePin.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[CurationSourcePin]] = Lazy(CurationSourcePin_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[CurationSourcePin]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[CurationSourcePin] = LazyInstance.value
  }
  
  
  object CurationSourcePin_UEBACodec extends BaboonBinCodec.BaseGenerated[CurationSourcePin, BaboonBinCodec[CurationSourcePin]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: CurationSourcePin): Unit = {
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
              // ref: ontology.api/:#Ref
              val before = writeMemoryStream.size()
              Ref_UEBACodec.instance.encode(ctx, fakeWriter, value.ref)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 21, "Invalid UEBA field length: " + length)
            }
            {
              // frontier: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.frontier)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // digest: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.digest)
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
        Ref_UEBACodec.instance.encode(ctx, writer, value.ref)
        writer.writeLong(value.frontier)
        BaboonBinTools.writeString(writer, value.digest)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, CurationSourcePin] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          CurationSourcePin(
            ref = Ref_UEBACodec.instance.decode(ctx, wire).toTry.get,
            frontier = wire.readLong(),
            digest = _root_.ponygirls.wire.Ueba.string(wire)
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // digest: #str
      1
    }
  
    def baboonDomainVersion: String = CurationSourcePin.baboonDomainVersion
    
    def baboonDomainIdentifier: String = CurationSourcePin.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = CurationSourcePin.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[CurationSourcePin]] = Lazy(CurationSourcePin_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[CurationSourcePin]] = cachedLazyInstance
    override def instance: BaboonBinCodec[CurationSourcePin] = LazyInstance.value
  }
}