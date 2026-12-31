import scala.util.Try
import io.circe.Decoder.{decodeList, decodeOption, decodeString, decodeUUID}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream
import java.util.UUID

package ontology.api {
  final case class ApplyRequest(
    scope: String,
    requestId: UUID,
    expectedGeneration: Long,
    operations: List[Operation],
    contributionContext: Option[ContextRecordInput]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = ApplyRequest.baboonDomainVersion
    override def baboonDomainIdentifier: String = ApplyRequest.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = ApplyRequest.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = ApplyRequest.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = ApplyRequest.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = ApplyRequest.baboonMinReaderVersions
  }
  
  object ApplyRequest {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "ontology.api"
    def baboonTypeIdentifier: String = "ontology.api/:#ApplyRequest"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[ApplyRequest] = ApplyRequest_JsonCodec.instance
    def codecUeba: BaboonBinCodec[ApplyRequest] = ApplyRequest_UEBACodec.instance
  }
  
  object ApplyRequest_JsonCodec extends BaboonJsonCodec.BaseGenerated[ApplyRequest, BaboonJsonCodec[ApplyRequest]] {
    def encode(ctx: BaboonCodecContext, value: ApplyRequest): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "scope" -> Json.fromString(value.scope),
        "requestId" -> Json.fromString(value.requestId.toString()),
        "expectedGeneration" -> Json.fromString(value.expectedGeneration.toString),
        "operations" -> Json.fromValues(value.operations.map(e => Operation_JsonCodec.instance.encode(ctx, e))),
        "contributionContext" -> value.contributionContext.map(v => ContextRecordInput_JsonCodec.instance.encode(ctx, v)).getOrElse(Json.Null)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ApplyRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            scope <- getField(jsonObject, "scope").flatMap(v => decodeString(v.hcursor))
            requestId <- getField(jsonObject, "requestId").flatMap(v => decodeUUID(v.hcursor))
            expectedGeneration <- getField(jsonObject, "expectedGeneration").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            operations <- getField(jsonObject, "operations").flatMap(v => decodeList(Operation_JsonCodec.circeDecoder)(v.hcursor))
            contributionContext <- getField(jsonObject, "contributionContext").flatMap(v => decodeOption(ContextRecordInput_JsonCodec.circeDecoder)(v.hcursor))
          } yield ApplyRequest(scope,requestId,expectedGeneration,operations,contributionContext)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to ApplyRequest: object expected"))
      }
    }
  
    def baboonDomainVersion: String = ApplyRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ApplyRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ApplyRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ApplyRequest]] = Lazy(ApplyRequest_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[ApplyRequest]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[ApplyRequest] = LazyInstance.value
  }
  
  
  object ApplyRequest_UEBACodec extends BaboonBinCodec.BaseGenerated[ApplyRequest, BaboonBinCodec[ApplyRequest]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ApplyRequest): Unit = {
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
              // expectedGeneration: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.expectedGeneration)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // operations: #lst[ontology.api/:#Operation]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.operations.size)
              value.operations.foreach {
                i =>
                  Operation_UEBACodec.instance.encode(ctx, fakeWriter, i)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // contributionContext: #opt[ontology.api/:#ContextRecordInput]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.contributionContext.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                ContextRecordInput_UEBACodec.instance.encode(ctx, fakeWriter, value.contributionContext.get)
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
        BaboonBinTools.writeString(writer, value.scope)
        BaboonBinTools.writeUid(writer, value.requestId)
        writer.writeLong(value.expectedGeneration)
        writer.writeInt(value.operations.size)
        value.operations.foreach {
          i =>
            Operation_UEBACodec.instance.encode(ctx, writer, i)
        }
        if (value.contributionContext.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          ContextRecordInput_UEBACodec.instance.encode(ctx, writer, value.contributionContext.get)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ApplyRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          ApplyRequest(
            scope = _root_.ponygirls.wire.Ueba.string(wire),
            requestId = BaboonBinTools.readUid(wire),
            expectedGeneration = wire.readLong(),
            operations = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => Operation_UEBACodec.instance.decode(ctx, wire).toTry.get).toList,
            contributionContext = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(ContextRecordInput_UEBACodec.instance.decode(ctx, wire).toTry.get))
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // scope: #str
      // operations: #lst[ontology.api/:#Operation]
      // contributionContext: #opt[ontology.api/:#ContextRecordInput]
      3
    }
  
    def baboonDomainVersion: String = ApplyRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ApplyRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ApplyRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ApplyRequest]] = Lazy(ApplyRequest_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[ApplyRequest]] = cachedLazyInstance
    override def instance: BaboonBinCodec[ApplyRequest] = LazyInstance.value
  }
}