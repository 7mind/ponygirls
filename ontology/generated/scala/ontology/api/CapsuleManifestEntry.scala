import scala.util.Try
import io.circe.Decoder.decodeList
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ontology.api {
  final case class CapsuleManifestEntry(
    ref: Ref,
    partition: CapsulePartition,
    roles: List[CapsuleRole],
    evidence: List[Ref]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = CapsuleManifestEntry.baboonDomainVersion
    override def baboonDomainIdentifier: String = CapsuleManifestEntry.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = CapsuleManifestEntry.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = CapsuleManifestEntry.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = CapsuleManifestEntry.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = CapsuleManifestEntry.baboonMinReaderVersions
  }
  
  object CapsuleManifestEntry {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "ontology.api"
    def baboonTypeIdentifier: String = "ontology.api/:#CapsuleManifestEntry"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[CapsuleManifestEntry] = CapsuleManifestEntry_JsonCodec.instance
    def codecUeba: BaboonBinCodec[CapsuleManifestEntry] = CapsuleManifestEntry_UEBACodec.instance
  }
  
  object CapsuleManifestEntry_JsonCodec extends BaboonJsonCodec.BaseGenerated[CapsuleManifestEntry, BaboonJsonCodec[CapsuleManifestEntry]] {
    def encode(ctx: BaboonCodecContext, value: CapsuleManifestEntry): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "ref" -> Ref_JsonCodec.instance.encode(ctx, value.ref),
        "partition" -> CapsulePartition_JsonCodec.instance.encode(ctx, value.partition),
        "roles" -> Json.fromValues(value.roles.map(e => CapsuleRole_JsonCodec.instance.encode(ctx, e))),
        "evidence" -> Json.fromValues(value.evidence.map(e => Ref_JsonCodec.instance.encode(ctx, e)))
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, CapsuleManifestEntry] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            ref <- getField(jsonObject, "ref").flatMap(v => Ref_JsonCodec.circeDecoder(v.hcursor))
            partition <- getField(jsonObject, "partition").flatMap(v => CapsulePartition_JsonCodec.circeDecoder(v.hcursor))
            roles <- getField(jsonObject, "roles").flatMap(v => decodeList(CapsuleRole_JsonCodec.circeDecoder)(v.hcursor))
            evidence <- getField(jsonObject, "evidence").flatMap(v => decodeList(Ref_JsonCodec.circeDecoder)(v.hcursor))
          } yield CapsuleManifestEntry(ref,partition,roles,evidence)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to CapsuleManifestEntry: object expected"))
      }
    }
  
    def baboonDomainVersion: String = CapsuleManifestEntry.baboonDomainVersion
    
    def baboonDomainIdentifier: String = CapsuleManifestEntry.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = CapsuleManifestEntry.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[CapsuleManifestEntry]] = Lazy(CapsuleManifestEntry_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[CapsuleManifestEntry]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[CapsuleManifestEntry] = LazyInstance.value
  }
  
  
  object CapsuleManifestEntry_UEBACodec extends BaboonBinCodec.BaseGenerated[CapsuleManifestEntry, BaboonBinCodec[CapsuleManifestEntry]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: CapsuleManifestEntry): Unit = {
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
              // partition: ontology.api/:#CapsulePartition
              val before = writeMemoryStream.size()
              CapsulePartition_UEBACodec.instance.encode(ctx, fakeWriter, value.partition)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // roles: #lst[ontology.api/:#CapsuleRole]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.roles.size)
              value.roles.foreach {
                i =>
                  CapsuleRole_UEBACodec.instance.encode(ctx, fakeWriter, i)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // evidence: #lst[ontology.api/:#Ref]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.evidence.size)
              value.evidence.foreach {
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
        Ref_UEBACodec.instance.encode(ctx, writer, value.ref)
        CapsulePartition_UEBACodec.instance.encode(ctx, writer, value.partition)
        writer.writeInt(value.roles.size)
        value.roles.foreach {
          i =>
            CapsuleRole_UEBACodec.instance.encode(ctx, writer, i)
        }
        writer.writeInt(value.evidence.size)
        value.evidence.foreach {
          i =>
            Ref_UEBACodec.instance.encode(ctx, writer, i)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, CapsuleManifestEntry] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          CapsuleManifestEntry(
            ref = Ref_UEBACodec.instance.decode(ctx, wire).toTry.get,
            partition = CapsulePartition_UEBACodec.instance.decode(ctx, wire).toTry.get,
            roles = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => CapsuleRole_UEBACodec.instance.decode(ctx, wire).toTry.get).toList,
            evidence = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => Ref_UEBACodec.instance.decode(ctx, wire).toTry.get).toList
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // roles: #lst[ontology.api/:#CapsuleRole]
      // evidence: #lst[ontology.api/:#Ref]
      2
    }
  
    def baboonDomainVersion: String = CapsuleManifestEntry.baboonDomainVersion
    
    def baboonDomainIdentifier: String = CapsuleManifestEntry.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = CapsuleManifestEntry.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[CapsuleManifestEntry]] = Lazy(CapsuleManifestEntry_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[CapsuleManifestEntry]] = cachedLazyInstance
    override def instance: BaboonBinCodec[CapsuleManifestEntry] = LazyInstance.value
  }
}