import scala.util.Try
import io.circe.Decoder.decodeList
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ontology.api {
  final case class CapsuleManifest(
    entries: List[CapsuleManifestEntry],
    changes: List[CapsuleChange],
    qualifications: List[CapsuleQualification]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = CapsuleManifest.baboonDomainVersion
    override def baboonDomainIdentifier: String = CapsuleManifest.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = CapsuleManifest.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = CapsuleManifest.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = CapsuleManifest.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = CapsuleManifest.baboonMinReaderVersions
  }
  
  object CapsuleManifest {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "ontology.api"
    def baboonTypeIdentifier: String = "ontology.api/:#CapsuleManifest"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[CapsuleManifest] = CapsuleManifest_JsonCodec.instance
    def codecUeba: BaboonBinCodec[CapsuleManifest] = CapsuleManifest_UEBACodec.instance
  }
  
  object CapsuleManifest_JsonCodec extends BaboonJsonCodec.BaseGenerated[CapsuleManifest, BaboonJsonCodec[CapsuleManifest]] {
    def encode(ctx: BaboonCodecContext, value: CapsuleManifest): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "entries" -> Json.fromValues(value.entries.map(e => CapsuleManifestEntry_JsonCodec.instance.encode(ctx, e))),
        "changes" -> Json.fromValues(value.changes.map(e => CapsuleChange_JsonCodec.instance.encode(ctx, e))),
        "qualifications" -> Json.fromValues(value.qualifications.map(e => CapsuleQualification_JsonCodec.instance.encode(ctx, e)))
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, CapsuleManifest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            entries <- getField(jsonObject, "entries").flatMap(v => decodeList(CapsuleManifestEntry_JsonCodec.circeDecoder)(v.hcursor))
            changes <- getField(jsonObject, "changes").flatMap(v => decodeList(CapsuleChange_JsonCodec.circeDecoder)(v.hcursor))
            qualifications <- getField(jsonObject, "qualifications").flatMap(v => decodeList(CapsuleQualification_JsonCodec.circeDecoder)(v.hcursor))
          } yield CapsuleManifest(entries,changes,qualifications)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to CapsuleManifest: object expected"))
      }
    }
  
    def baboonDomainVersion: String = CapsuleManifest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = CapsuleManifest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = CapsuleManifest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[CapsuleManifest]] = Lazy(CapsuleManifest_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[CapsuleManifest]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[CapsuleManifest] = LazyInstance.value
  }
  
  
  object CapsuleManifest_UEBACodec extends BaboonBinCodec.BaseGenerated[CapsuleManifest, BaboonBinCodec[CapsuleManifest]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: CapsuleManifest): Unit = {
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
              // entries: #lst[ontology.api/:#CapsuleManifestEntry]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.entries.size)
              value.entries.foreach {
                i =>
                  CapsuleManifestEntry_UEBACodec.instance.encode(ctx, fakeWriter, i)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // changes: #lst[ontology.api/:#CapsuleChange]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.changes.size)
              value.changes.foreach {
                i =>
                  CapsuleChange_UEBACodec.instance.encode(ctx, fakeWriter, i)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // qualifications: #lst[ontology.api/:#CapsuleQualification]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.qualifications.size)
              value.qualifications.foreach {
                i =>
                  CapsuleQualification_UEBACodec.instance.encode(ctx, fakeWriter, i)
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
        writer.writeInt(value.entries.size)
        value.entries.foreach {
          i =>
            CapsuleManifestEntry_UEBACodec.instance.encode(ctx, writer, i)
        }
        writer.writeInt(value.changes.size)
        value.changes.foreach {
          i =>
            CapsuleChange_UEBACodec.instance.encode(ctx, writer, i)
        }
        writer.writeInt(value.qualifications.size)
        value.qualifications.foreach {
          i =>
            CapsuleQualification_UEBACodec.instance.encode(ctx, writer, i)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, CapsuleManifest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          CapsuleManifest(
            entries = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => CapsuleManifestEntry_UEBACodec.instance.decode(ctx, wire).toTry.get).toList,
            changes = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => CapsuleChange_UEBACodec.instance.decode(ctx, wire).toTry.get).toList,
            qualifications = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => CapsuleQualification_UEBACodec.instance.decode(ctx, wire).toTry.get).toList
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // entries: #lst[ontology.api/:#CapsuleManifestEntry]
      // changes: #lst[ontology.api/:#CapsuleChange]
      // qualifications: #lst[ontology.api/:#CapsuleQualification]
      3
    }
  
    def baboonDomainVersion: String = CapsuleManifest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = CapsuleManifest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = CapsuleManifest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[CapsuleManifest]] = Lazy(CapsuleManifest_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[CapsuleManifest]] = cachedLazyInstance
    override def instance: BaboonBinCodec[CapsuleManifest] = LazyInstance.value
  }
}