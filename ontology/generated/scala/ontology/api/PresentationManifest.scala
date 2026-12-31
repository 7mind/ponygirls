import scala.util.Try
import io.circe.Decoder.decodeList
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ontology.api {
  final case class PresentationManifest(
    choices: List[PresentedSelection],
    adoptionTargets: List[Ref]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = PresentationManifest.baboonDomainVersion
    override def baboonDomainIdentifier: String = PresentationManifest.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = PresentationManifest.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = PresentationManifest.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = PresentationManifest.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = PresentationManifest.baboonMinReaderVersions
  }
  
  object PresentationManifest {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "ontology.api"
    def baboonTypeIdentifier: String = "ontology.api/:#PresentationManifest"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[PresentationManifest] = PresentationManifest_JsonCodec.instance
    def codecUeba: BaboonBinCodec[PresentationManifest] = PresentationManifest_UEBACodec.instance
  }
  
  object PresentationManifest_JsonCodec extends BaboonJsonCodec.BaseGenerated[PresentationManifest, BaboonJsonCodec[PresentationManifest]] {
    def encode(ctx: BaboonCodecContext, value: PresentationManifest): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "choices" -> Json.fromValues(value.choices.map(e => PresentedSelection_JsonCodec.instance.encode(ctx, e))),
        "adoptionTargets" -> Json.fromValues(value.adoptionTargets.map(e => Ref_JsonCodec.instance.encode(ctx, e)))
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, PresentationManifest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            choices <- getField(jsonObject, "choices").flatMap(v => decodeList(PresentedSelection_JsonCodec.circeDecoder)(v.hcursor))
            adoptionTargets <- getField(jsonObject, "adoptionTargets").flatMap(v => decodeList(Ref_JsonCodec.circeDecoder)(v.hcursor))
          } yield PresentationManifest(choices,adoptionTargets)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to PresentationManifest: object expected"))
      }
    }
  
    def baboonDomainVersion: String = PresentationManifest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = PresentationManifest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = PresentationManifest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[PresentationManifest]] = Lazy(PresentationManifest_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[PresentationManifest]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[PresentationManifest] = LazyInstance.value
  }
  
  
  object PresentationManifest_UEBACodec extends BaboonBinCodec.BaseGenerated[PresentationManifest, BaboonBinCodec[PresentationManifest]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: PresentationManifest): Unit = {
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
              // choices: #lst[ontology.api/:#PresentedSelection]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.choices.size)
              value.choices.foreach {
                i =>
                  PresentedSelection_UEBACodec.instance.encode(ctx, fakeWriter, i)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // adoptionTargets: #lst[ontology.api/:#Ref]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.adoptionTargets.size)
              value.adoptionTargets.foreach {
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
        writer.writeInt(value.choices.size)
        value.choices.foreach {
          i =>
            PresentedSelection_UEBACodec.instance.encode(ctx, writer, i)
        }
        writer.writeInt(value.adoptionTargets.size)
        value.adoptionTargets.foreach {
          i =>
            Ref_UEBACodec.instance.encode(ctx, writer, i)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, PresentationManifest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          PresentationManifest(
            choices = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => PresentedSelection_UEBACodec.instance.decode(ctx, wire).toTry.get).toList,
            adoptionTargets = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => Ref_UEBACodec.instance.decode(ctx, wire).toTry.get).toList
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // choices: #lst[ontology.api/:#PresentedSelection]
      // adoptionTargets: #lst[ontology.api/:#Ref]
      2
    }
  
    def baboonDomainVersion: String = PresentationManifest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = PresentationManifest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = PresentationManifest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[PresentationManifest]] = Lazy(PresentationManifest_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[PresentationManifest]] = cachedLazyInstance
    override def instance: BaboonBinCodec[PresentationManifest] = LazyInstance.value
  }
}