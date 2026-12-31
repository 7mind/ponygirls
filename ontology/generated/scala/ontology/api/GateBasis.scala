import scala.util.Try
import io.circe.Decoder.decodeList
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ontology.api {
  final case class GateBasis(
    references: List[Ref],
    selectionWitnesses: List[Ref]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = GateBasis.baboonDomainVersion
    override def baboonDomainIdentifier: String = GateBasis.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = GateBasis.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = GateBasis.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = GateBasis.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = GateBasis.baboonMinReaderVersions
  }
  
  object GateBasis {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "ontology.api"
    def baboonTypeIdentifier: String = "ontology.api/:#GateBasis"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[GateBasis] = GateBasis_JsonCodec.instance
    def codecUeba: BaboonBinCodec[GateBasis] = GateBasis_UEBACodec.instance
  }
  
  object GateBasis_JsonCodec extends BaboonJsonCodec.BaseGenerated[GateBasis, BaboonJsonCodec[GateBasis]] {
    def encode(ctx: BaboonCodecContext, value: GateBasis): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "references" -> Json.fromValues(value.references.map(e => Ref_JsonCodec.instance.encode(ctx, e))),
        "selectionWitnesses" -> Json.fromValues(value.selectionWitnesses.map(e => Ref_JsonCodec.instance.encode(ctx, e)))
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, GateBasis] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            references <- getField(jsonObject, "references").flatMap(v => decodeList(Ref_JsonCodec.circeDecoder)(v.hcursor))
            selectionWitnesses <- getField(jsonObject, "selectionWitnesses").flatMap(v => decodeList(Ref_JsonCodec.circeDecoder)(v.hcursor))
          } yield GateBasis(references,selectionWitnesses)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to GateBasis: object expected"))
      }
    }
  
    def baboonDomainVersion: String = GateBasis.baboonDomainVersion
    
    def baboonDomainIdentifier: String = GateBasis.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = GateBasis.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[GateBasis]] = Lazy(GateBasis_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[GateBasis]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[GateBasis] = LazyInstance.value
  }
  
  
  object GateBasis_UEBACodec extends BaboonBinCodec.BaseGenerated[GateBasis, BaboonBinCodec[GateBasis]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: GateBasis): Unit = {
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
              // references: #lst[ontology.api/:#Ref]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.references.size)
              value.references.foreach {
                i =>
                  Ref_UEBACodec.instance.encode(ctx, fakeWriter, i)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // selectionWitnesses: #lst[ontology.api/:#Ref]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.selectionWitnesses.size)
              value.selectionWitnesses.foreach {
                i =>
                  Ref_UEBACodec.instance.encode(ctx, fakeWriter, i)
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
        writer.writeInt(value.references.size)
        value.references.foreach {
          i =>
            Ref_UEBACodec.instance.encode(ctx, writer, i)
        }
        writer.writeInt(value.selectionWitnesses.size)
        value.selectionWitnesses.foreach {
          i =>
            Ref_UEBACodec.instance.encode(ctx, writer, i)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, GateBasis] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          GateBasis(
            references = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => Ref_UEBACodec.instance.decode(ctx, wire).toTry.get).toList,
            selectionWitnesses = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => Ref_UEBACodec.instance.decode(ctx, wire).toTry.get).toList
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // references: #lst[ontology.api/:#Ref]
      // selectionWitnesses: #lst[ontology.api/:#Ref]
      2
    }
  
    def baboonDomainVersion: String = GateBasis.baboonDomainVersion
    
    def baboonDomainIdentifier: String = GateBasis.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = GateBasis.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[GateBasis]] = Lazy(GateBasis_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[GateBasis]] = cachedLazyInstance
    override def instance: BaboonBinCodec[GateBasis] = LazyInstance.value
  }
}