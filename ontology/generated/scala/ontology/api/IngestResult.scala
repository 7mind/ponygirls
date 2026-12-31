import scala.util.Try
import io.circe.Decoder.{decodeBoolean, decodeList, decodeString, decodeUUID}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream
import java.util.UUID

package ontology.api {
  final case class IngestResult(
    scope: String,
    requestId: UUID,
    eventId: UUID,
    sourceNamespace: String,
    source: Ref,
    artifacts: List[Ref],
    frontier: Long,
    replayed: Boolean
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = IngestResult.baboonDomainVersion
    override def baboonDomainIdentifier: String = IngestResult.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = IngestResult.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = IngestResult.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = IngestResult.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = IngestResult.baboonMinReaderVersions
  }
  
  object IngestResult {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "ontology.api"
    def baboonTypeIdentifier: String = "ontology.api/:#IngestResult"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[IngestResult] = IngestResult_JsonCodec.instance
    def codecUeba: BaboonBinCodec[IngestResult] = IngestResult_UEBACodec.instance
  }
  
  object IngestResult_JsonCodec extends BaboonJsonCodec.BaseGenerated[IngestResult, BaboonJsonCodec[IngestResult]] {
    def encode(ctx: BaboonCodecContext, value: IngestResult): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "scope" -> Json.fromString(value.scope),
        "requestId" -> Json.fromString(value.requestId.toString()),
        "eventId" -> Json.fromString(value.eventId.toString()),
        "sourceNamespace" -> Json.fromString(value.sourceNamespace),
        "source" -> Ref_JsonCodec.instance.encode(ctx, value.source),
        "artifacts" -> Json.fromValues(value.artifacts.map(e => Ref_JsonCodec.instance.encode(ctx, e))),
        "frontier" -> Json.fromString(value.frontier.toString),
        "replayed" -> Json.fromBoolean(value.replayed)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, IngestResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            scope <- getField(jsonObject, "scope").flatMap(v => decodeString(v.hcursor))
            requestId <- getField(jsonObject, "requestId").flatMap(v => decodeUUID(v.hcursor))
            eventId <- getField(jsonObject, "eventId").flatMap(v => decodeUUID(v.hcursor))
            sourceNamespace <- getField(jsonObject, "sourceNamespace").flatMap(v => decodeString(v.hcursor))
            source <- getField(jsonObject, "source").flatMap(v => Ref_JsonCodec.circeDecoder(v.hcursor))
            artifacts <- getField(jsonObject, "artifacts").flatMap(v => decodeList(Ref_JsonCodec.circeDecoder)(v.hcursor))
            frontier <- getField(jsonObject, "frontier").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            replayed <- getField(jsonObject, "replayed").flatMap(v => decodeBoolean(v.hcursor))
          } yield IngestResult(scope,requestId,eventId,sourceNamespace,source,artifacts,frontier,replayed)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to IngestResult: object expected"))
      }
    }
  
    def baboonDomainVersion: String = IngestResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = IngestResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = IngestResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[IngestResult]] = Lazy(IngestResult_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[IngestResult]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[IngestResult] = LazyInstance.value
  }
  
  
  object IngestResult_UEBACodec extends BaboonBinCodec.BaseGenerated[IngestResult, BaboonBinCodec[IngestResult]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: IngestResult): Unit = {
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
              // eventId: #uid
              val before = writeMemoryStream.size()
              BaboonBinTools.writeUid(fakeWriter, value.eventId)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 16, "Invalid UEBA field length: " + length)
            }
            {
              // sourceNamespace: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.sourceNamespace)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // source: ontology.api/:#Ref
              val before = writeMemoryStream.size()
              Ref_UEBACodec.instance.encode(ctx, fakeWriter, value.source)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 21, "Invalid UEBA field length: " + length)
            }
            {
              // artifacts: #lst[ontology.api/:#Ref]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.artifacts.size)
              value.artifacts.foreach {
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
              // frontier: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.frontier)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // replayed: #bit
              val before = writeMemoryStream.size()
              fakeWriter.writeBoolean(value.replayed)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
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
        BaboonBinTools.writeUid(writer, value.eventId)
        BaboonBinTools.writeString(writer, value.sourceNamespace)
        Ref_UEBACodec.instance.encode(ctx, writer, value.source)
        writer.writeInt(value.artifacts.size)
        value.artifacts.foreach {
          i =>
            Ref_UEBACodec.instance.encode(ctx, writer, i)
        }
        writer.writeLong(value.frontier)
        writer.writeBoolean(value.replayed)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, IngestResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          IngestResult(
            scope = _root_.ponygirls.wire.Ueba.string(wire),
            requestId = BaboonBinTools.readUid(wire),
            eventId = BaboonBinTools.readUid(wire),
            sourceNamespace = _root_.ponygirls.wire.Ueba.string(wire),
            source = Ref_UEBACodec.instance.decode(ctx, wire).toTry.get,
            artifacts = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => Ref_UEBACodec.instance.decode(ctx, wire).toTry.get).toList,
            frontier = wire.readLong(),
            replayed = _root_.ponygirls.wire.Ueba.flag(wire)
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // scope: #str
      // sourceNamespace: #str
      // artifacts: #lst[ontology.api/:#Ref]
      3
    }
  
    def baboonDomainVersion: String = IngestResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = IngestResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = IngestResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[IngestResult]] = Lazy(IngestResult_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[IngestResult]] = cachedLazyInstance
    override def instance: BaboonBinCodec[IngestResult] = LazyInstance.value
  }
}