import scala.util.Try
import io.circe.Decoder.{decodeOption, decodeString, decodeUUID}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream
import java.util.UUID

package ontology.api {
  final case class CapsuleRequest(
    scope: String,
    requestId: UUID,
    workContext: String,
    reportedContext: Option[ContextRecordInput],
    expectedFrontier: Long,
    previousCapsuleId: Option[UUID]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = CapsuleRequest.baboonDomainVersion
    override def baboonDomainIdentifier: String = CapsuleRequest.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = CapsuleRequest.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = CapsuleRequest.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = CapsuleRequest.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = CapsuleRequest.baboonMinReaderVersions
  }
  
  object CapsuleRequest {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "ontology.api"
    def baboonTypeIdentifier: String = "ontology.api/:#CapsuleRequest"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[CapsuleRequest] = CapsuleRequest_JsonCodec.instance
    def codecUeba: BaboonBinCodec[CapsuleRequest] = CapsuleRequest_UEBACodec.instance
  }
  
  object CapsuleRequest_JsonCodec extends BaboonJsonCodec.BaseGenerated[CapsuleRequest, BaboonJsonCodec[CapsuleRequest]] {
    def encode(ctx: BaboonCodecContext, value: CapsuleRequest): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "scope" -> Json.fromString(value.scope),
        "requestId" -> Json.fromString(value.requestId.toString()),
        "workContext" -> Json.fromString(value.workContext),
        "reportedContext" -> value.reportedContext.map(v => ContextRecordInput_JsonCodec.instance.encode(ctx, v)).getOrElse(Json.Null),
        "expectedFrontier" -> Json.fromString(value.expectedFrontier.toString),
        "previousCapsuleId" -> value.previousCapsuleId.map(v => Json.fromString(v.toString())).getOrElse(Json.Null)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, CapsuleRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            scope <- getField(jsonObject, "scope").flatMap(v => decodeString(v.hcursor))
            requestId <- getField(jsonObject, "requestId").flatMap(v => decodeUUID(v.hcursor))
            workContext <- getField(jsonObject, "workContext").flatMap(v => decodeString(v.hcursor))
            reportedContext <- getField(jsonObject, "reportedContext").flatMap(v => decodeOption(ContextRecordInput_JsonCodec.circeDecoder)(v.hcursor))
            expectedFrontier <- getField(jsonObject, "expectedFrontier").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            previousCapsuleId <- getField(jsonObject, "previousCapsuleId").flatMap(v => decodeOption(decodeUUID)(v.hcursor))
          } yield CapsuleRequest(scope,requestId,workContext,reportedContext,expectedFrontier,previousCapsuleId)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to CapsuleRequest: object expected"))
      }
    }
  
    def baboonDomainVersion: String = CapsuleRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = CapsuleRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = CapsuleRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[CapsuleRequest]] = Lazy(CapsuleRequest_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[CapsuleRequest]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[CapsuleRequest] = LazyInstance.value
  }
  
  
  object CapsuleRequest_UEBACodec extends BaboonBinCodec.BaseGenerated[CapsuleRequest, BaboonBinCodec[CapsuleRequest]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: CapsuleRequest): Unit = {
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
              // requestId: #uid
              val before = writeMemoryStream.size()
              BaboonBinTools.writeUid(fakeWriter, value.requestId)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 16, "Invalid UEBA field length: " + length)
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
              // reportedContext: #opt[ontology.api/:#ContextRecordInput]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.reportedContext.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                ContextRecordInput_UEBACodec.instance.encode(ctx, fakeWriter, value.reportedContext.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // expectedFrontier: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.expectedFrontier)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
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
        BaboonBinTools.writeUid(writer, value.requestId)
        BaboonBinTools.writeString(writer, value.workContext)
        if (value.reportedContext.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          ContextRecordInput_UEBACodec.instance.encode(ctx, writer, value.reportedContext.get)
        }
        writer.writeLong(value.expectedFrontier)
        if (value.previousCapsuleId.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeUid(writer, value.previousCapsuleId.get)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, CapsuleRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          CapsuleRequest(
            scope = _root_.ponygirls.wire.Ueba.string(wire),
            requestId = BaboonBinTools.readUid(wire),
            workContext = _root_.ponygirls.wire.Ueba.string(wire),
            reportedContext = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(ContextRecordInput_UEBACodec.instance.decode(ctx, wire).toTry.get)),
            expectedFrontier = wire.readLong(),
            previousCapsuleId = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(BaboonBinTools.readUid(wire)))
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // scope: #str
      // workContext: #str
      // reportedContext: #opt[ontology.api/:#ContextRecordInput]
      // previousCapsuleId: #opt[#uid]
      4
    }
  
    def baboonDomainVersion: String = CapsuleRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = CapsuleRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = CapsuleRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[CapsuleRequest]] = Lazy(CapsuleRequest_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[CapsuleRequest]] = cachedLazyInstance
    override def instance: BaboonBinCodec[CapsuleRequest] = LazyInstance.value
  }
}