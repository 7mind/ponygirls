import scala.util.Try
import io.circe.Decoder.{decodeList, decodeOption, decodeString, decodeUUID}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream
import java.util.UUID

package ontology.api {
  final case class CapsulePayload(
    scope: String,
    workContext: String,
    reportedContext: ContextRecord,
    cut: CapsuleCut,
    previousCapsuleId: Option[UUID],
    policy: CapsulePolicyIdentity,
    records: List[GraphRecord],
    manifest: CapsuleManifest,
    text: String
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = CapsulePayload.baboonDomainVersion
    override def baboonDomainIdentifier: String = CapsulePayload.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = CapsulePayload.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = CapsulePayload.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = CapsulePayload.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = CapsulePayload.baboonMinReaderVersions
  }
  
  object CapsulePayload {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "ontology.api"
    def baboonTypeIdentifier: String = "ontology.api/:#CapsulePayload"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[CapsulePayload] = CapsulePayload_JsonCodec.instance
    def codecUeba: BaboonBinCodec[CapsulePayload] = CapsulePayload_UEBACodec.instance
  }
  
  object CapsulePayload_JsonCodec extends BaboonJsonCodec.BaseGenerated[CapsulePayload, BaboonJsonCodec[CapsulePayload]] {
    def encode(ctx: BaboonCodecContext, value: CapsulePayload): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "scope" -> Json.fromString(value.scope),
        "workContext" -> Json.fromString(value.workContext),
        "reportedContext" -> ContextRecord_JsonCodec.instance.encode(ctx, value.reportedContext),
        "cut" -> CapsuleCut_JsonCodec.instance.encode(ctx, value.cut),
        "previousCapsuleId" -> value.previousCapsuleId.map(v => Json.fromString(v.toString())).getOrElse(Json.Null),
        "policy" -> CapsulePolicyIdentity_JsonCodec.instance.encode(ctx, value.policy),
        "records" -> Json.fromValues(value.records.map(e => GraphRecord_JsonCodec.instance.encode(ctx, e))),
        "manifest" -> CapsuleManifest_JsonCodec.instance.encode(ctx, value.manifest),
        "text" -> Json.fromString(value.text)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, CapsulePayload] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            scope <- getField(jsonObject, "scope").flatMap(v => decodeString(v.hcursor))
            workContext <- getField(jsonObject, "workContext").flatMap(v => decodeString(v.hcursor))
            reportedContext <- getField(jsonObject, "reportedContext").flatMap(v => ContextRecord_JsonCodec.circeDecoder(v.hcursor))
            cut <- getField(jsonObject, "cut").flatMap(v => CapsuleCut_JsonCodec.circeDecoder(v.hcursor))
            previousCapsuleId <- getField(jsonObject, "previousCapsuleId").flatMap(v => decodeOption(decodeUUID)(v.hcursor))
            policy <- getField(jsonObject, "policy").flatMap(v => CapsulePolicyIdentity_JsonCodec.circeDecoder(v.hcursor))
            records <- getField(jsonObject, "records").flatMap(v => decodeList(GraphRecord_JsonCodec.circeDecoder)(v.hcursor))
            manifest <- getField(jsonObject, "manifest").flatMap(v => CapsuleManifest_JsonCodec.circeDecoder(v.hcursor))
            text <- getField(jsonObject, "text").flatMap(v => decodeString(v.hcursor))
          } yield CapsulePayload(scope,workContext,reportedContext,cut,previousCapsuleId,policy,records,manifest,text)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to CapsulePayload: object expected"))
      }
    }
  
    def baboonDomainVersion: String = CapsulePayload.baboonDomainVersion
    
    def baboonDomainIdentifier: String = CapsulePayload.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = CapsulePayload.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[CapsulePayload]] = Lazy(CapsulePayload_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[CapsulePayload]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[CapsulePayload] = LazyInstance.value
  }
  
  
  object CapsulePayload_UEBACodec extends BaboonBinCodec.BaseGenerated[CapsulePayload, BaboonBinCodec[CapsulePayload]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: CapsulePayload): Unit = {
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
              // scope: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.scope)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // workContext: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.workContext)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // reportedContext: ontology.api/:#ContextRecord
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              ContextRecord_UEBACodec.instance.encode(ctx, fakeWriter, value.reportedContext)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // cut: ontology.api/:#CapsuleCut
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              CapsuleCut_UEBACodec.instance.encode(ctx, fakeWriter, value.cut)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // previousCapsuleId: #opt[#uid]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.previousCapsuleId.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeUid(fakeWriter, value.previousCapsuleId.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(Set(17, 1).contains(length), "Invalid UEBA field length: " + length)
            }
            {
              // policy: ontology.api/:#CapsulePolicyIdentity
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              CapsulePolicyIdentity_UEBACodec.instance.encode(ctx, fakeWriter, value.policy)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // records: #lst[ontology.api/:#GraphRecord]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.records.size)
              value.records.foreach {
                i =>
                  GraphRecord_UEBACodec.instance.encode(ctx, fakeWriter, i)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // manifest: ontology.api/:#CapsuleManifest
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              CapsuleManifest_UEBACodec.instance.encode(ctx, fakeWriter, value.manifest)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // text: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.text)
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
        BaboonBinTools.writeString(writer, value.scope)
        BaboonBinTools.writeString(writer, value.workContext)
        ContextRecord_UEBACodec.instance.encode(ctx, writer, value.reportedContext)
        CapsuleCut_UEBACodec.instance.encode(ctx, writer, value.cut)
        if (value.previousCapsuleId.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeUid(writer, value.previousCapsuleId.get)
        }
        CapsulePolicyIdentity_UEBACodec.instance.encode(ctx, writer, value.policy)
        writer.writeInt(value.records.size)
        value.records.foreach {
          i =>
            GraphRecord_UEBACodec.instance.encode(ctx, writer, i)
        }
        CapsuleManifest_UEBACodec.instance.encode(ctx, writer, value.manifest)
        BaboonBinTools.writeString(writer, value.text)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, CapsulePayload] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          CapsulePayload(
            scope = _root_.ponygirls.wire.Ueba.string(wire),
            workContext = _root_.ponygirls.wire.Ueba.string(wire),
            reportedContext = ContextRecord_UEBACodec.instance.decode(ctx, wire).toTry.get,
            cut = CapsuleCut_UEBACodec.instance.decode(ctx, wire).toTry.get,
            previousCapsuleId = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(BaboonBinTools.readUid(wire))),
            policy = CapsulePolicyIdentity_UEBACodec.instance.decode(ctx, wire).toTry.get,
            records = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => GraphRecord_UEBACodec.instance.decode(ctx, wire).toTry.get).toList,
            manifest = CapsuleManifest_UEBACodec.instance.decode(ctx, wire).toTry.get,
            text = _root_.ponygirls.wire.Ueba.string(wire)
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // scope: #str
      // workContext: #str
      // reportedContext: ontology.api/:#ContextRecord
      // cut: ontology.api/:#CapsuleCut
      // previousCapsuleId: #opt[#uid]
      // policy: ontology.api/:#CapsulePolicyIdentity
      // records: #lst[ontology.api/:#GraphRecord]
      // manifest: ontology.api/:#CapsuleManifest
      // text: #str
      9
    }
  
    def baboonDomainVersion: String = CapsulePayload.baboonDomainVersion
    
    def baboonDomainIdentifier: String = CapsulePayload.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = CapsulePayload.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[CapsulePayload]] = Lazy(CapsulePayload_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[CapsulePayload]] = cachedLazyInstance
    override def instance: BaboonBinCodec[CapsulePayload] = LazyInstance.value
  }
}