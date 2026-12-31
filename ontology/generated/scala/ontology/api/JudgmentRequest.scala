import scala.util.Try
import io.circe.Decoder.{decodeString, decodeUUID}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream
import java.util.UUID

package ontology.api {
  final case class JudgmentRequest(
    scope: String,
    requestId: UUID,
    presentationId: UUID,
    action: ReviewAction,
    rationale: String
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = JudgmentRequest.baboonDomainVersion
    override def baboonDomainIdentifier: String = JudgmentRequest.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = JudgmentRequest.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = JudgmentRequest.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = JudgmentRequest.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = JudgmentRequest.baboonMinReaderVersions
  }
  
  object JudgmentRequest {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "ontology.api"
    def baboonTypeIdentifier: String = "ontology.api/:#JudgmentRequest"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[JudgmentRequest] = JudgmentRequest_JsonCodec.instance
    def codecUeba: BaboonBinCodec[JudgmentRequest] = JudgmentRequest_UEBACodec.instance
  }
  
  object JudgmentRequest_JsonCodec extends BaboonJsonCodec.BaseGenerated[JudgmentRequest, BaboonJsonCodec[JudgmentRequest]] {
    def encode(ctx: BaboonCodecContext, value: JudgmentRequest): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "scope" -> Json.fromString(value.scope),
        "requestId" -> Json.fromString(value.requestId.toString()),
        "presentationId" -> Json.fromString(value.presentationId.toString()),
        "action" -> ReviewAction_JsonCodec.instance.encode(ctx, value.action),
        "rationale" -> Json.fromString(value.rationale)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, JudgmentRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            scope <- getField(jsonObject, "scope").flatMap(v => decodeString(v.hcursor))
            requestId <- getField(jsonObject, "requestId").flatMap(v => decodeUUID(v.hcursor))
            presentationId <- getField(jsonObject, "presentationId").flatMap(v => decodeUUID(v.hcursor))
            action <- getField(jsonObject, "action").flatMap(v => ReviewAction_JsonCodec.circeDecoder(v.hcursor))
            rationale <- getField(jsonObject, "rationale").flatMap(v => decodeString(v.hcursor))
          } yield JudgmentRequest(scope,requestId,presentationId,action,rationale)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to JudgmentRequest: object expected"))
      }
    }
  
    def baboonDomainVersion: String = JudgmentRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = JudgmentRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = JudgmentRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[JudgmentRequest]] = Lazy(JudgmentRequest_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[JudgmentRequest]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[JudgmentRequest] = LazyInstance.value
  }
  
  
  object JudgmentRequest_UEBACodec extends BaboonBinCodec.BaseGenerated[JudgmentRequest, BaboonBinCodec[JudgmentRequest]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: JudgmentRequest): Unit = {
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
              // presentationId: #uid
              val before = writeMemoryStream.size()
              BaboonBinTools.writeUid(fakeWriter, value.presentationId)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 16, "Invalid UEBA field length: " + length)
            }
            {
              // action: ontology.api/:#ReviewAction
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              ReviewAction_UEBACodec.instance.encode(ctx, fakeWriter, value.action)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // rationale: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.rationale)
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
        BaboonBinTools.writeUid(writer, value.requestId)
        BaboonBinTools.writeUid(writer, value.presentationId)
        ReviewAction_UEBACodec.instance.encode(ctx, writer, value.action)
        BaboonBinTools.writeString(writer, value.rationale)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, JudgmentRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          JudgmentRequest(
            scope = _root_.ponygirls.wire.Ueba.string(wire),
            requestId = BaboonBinTools.readUid(wire),
            presentationId = BaboonBinTools.readUid(wire),
            action = ReviewAction_UEBACodec.instance.decode(ctx, wire).toTry.get,
            rationale = _root_.ponygirls.wire.Ueba.string(wire)
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // scope: #str
      // action: ontology.api/:#ReviewAction
      // rationale: #str
      3
    }
  
    def baboonDomainVersion: String = JudgmentRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = JudgmentRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = JudgmentRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[JudgmentRequest]] = Lazy(JudgmentRequest_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[JudgmentRequest]] = cachedLazyInstance
    override def instance: BaboonBinCodec[JudgmentRequest] = LazyInstance.value
  }
}