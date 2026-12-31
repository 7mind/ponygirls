import scala.util.Try
import io.circe.Decoder.{decodeBoolean, decodeList, decodeOption, decodeString, decodeUUID}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream
import java.util.UUID

package chronicle.api {
  final case class McpTestSnapshot(
    instanceId: UUID,
    runId: UUID,
    state: McpTestState,
    observedAt: String,
    events: List[McpTestEvent],
    lastSequence: Long,
    hasMore: Boolean,
    failure: Option[Failure]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = McpTestSnapshot.baboonDomainVersion
    override def baboonDomainIdentifier: String = McpTestSnapshot.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = McpTestSnapshot.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = McpTestSnapshot.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = McpTestSnapshot.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = McpTestSnapshot.baboonMinReaderVersions
  }
  
  object McpTestSnapshot {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#McpTestSnapshot"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[McpTestSnapshot] = McpTestSnapshot_JsonCodec.instance
    def codecUeba: BaboonBinCodec[McpTestSnapshot] = McpTestSnapshot_UEBACodec.instance
  }
  
  object McpTestSnapshot_JsonCodec extends BaboonJsonCodec.BaseGenerated[McpTestSnapshot, BaboonJsonCodec[McpTestSnapshot]] {
    def encode(ctx: BaboonCodecContext, value: McpTestSnapshot): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "instanceId" -> Json.fromString(value.instanceId.toString()),
        "runId" -> Json.fromString(value.runId.toString()),
        "state" -> McpTestState_JsonCodec.instance.encode(ctx, value.state),
        "observedAt" -> Json.fromString(value.observedAt),
        "events" -> Json.fromValues(value.events.map(e => McpTestEvent_JsonCodec.instance.encode(ctx, e))),
        "lastSequence" -> Json.fromString(value.lastSequence.toString),
        "hasMore" -> Json.fromBoolean(value.hasMore),
        "failure" -> value.failure.map(v => Failure_JsonCodec.instance.encode(ctx, v)).getOrElse(Json.Null)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, McpTestSnapshot] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            instanceId <- getField(jsonObject, "instanceId").flatMap(v => decodeUUID(v.hcursor))
            runId <- getField(jsonObject, "runId").flatMap(v => decodeUUID(v.hcursor))
            state <- getField(jsonObject, "state").flatMap(v => McpTestState_JsonCodec.circeDecoder(v.hcursor))
            observedAt <- getField(jsonObject, "observedAt").flatMap(v => decodeString(v.hcursor))
            events <- getField(jsonObject, "events").flatMap(v => decodeList(McpTestEvent_JsonCodec.circeDecoder)(v.hcursor))
            lastSequence <- getField(jsonObject, "lastSequence").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            hasMore <- getField(jsonObject, "hasMore").flatMap(v => decodeBoolean(v.hcursor))
            failure <- getField(jsonObject, "failure").flatMap(v => decodeOption(Failure_JsonCodec.circeDecoder)(v.hcursor))
          } yield McpTestSnapshot(instanceId,runId,state,observedAt,events,lastSequence,hasMore,failure)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to McpTestSnapshot: object expected"))
      }
    }
  
    def baboonDomainVersion: String = McpTestSnapshot.baboonDomainVersion
    
    def baboonDomainIdentifier: String = McpTestSnapshot.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = McpTestSnapshot.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[McpTestSnapshot]] = Lazy(McpTestSnapshot_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[McpTestSnapshot]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[McpTestSnapshot] = LazyInstance.value
  }
  
  
  object McpTestSnapshot_UEBACodec extends BaboonBinCodec.BaseGenerated[McpTestSnapshot, BaboonBinCodec[McpTestSnapshot]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: McpTestSnapshot): Unit = {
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
              // instanceId: #uid
              val before = writeMemoryStream.size()
              BaboonBinTools.writeUid(fakeWriter, value.instanceId)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 16, "Invalid UEBA field length: " + length)
            }
            {
              // runId: #uid
              val before = writeMemoryStream.size()
              BaboonBinTools.writeUid(fakeWriter, value.runId)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 16, "Invalid UEBA field length: " + length)
            }
            {
              // state: chronicle.api/:#McpTestState
              val before = writeMemoryStream.size()
              McpTestState_UEBACodec.instance.encode(ctx, fakeWriter, value.state)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // observedAt: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.observedAt)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // events: #lst[chronicle.api/:#McpTestEvent]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.events.size)
              value.events.foreach {
                i =>
                  McpTestEvent_UEBACodec.instance.encode(ctx, fakeWriter, i)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // lastSequence: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.lastSequence)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // hasMore: #bit
              val before = writeMemoryStream.size()
              fakeWriter.writeBoolean(value.hasMore)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // failure: #opt[chronicle.api/:#Failure]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.failure.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                Failure_UEBACodec.instance.encode(ctx, fakeWriter, value.failure.get)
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
        BaboonBinTools.writeUid(writer, value.instanceId)
        BaboonBinTools.writeUid(writer, value.runId)
        McpTestState_UEBACodec.instance.encode(ctx, writer, value.state)
        BaboonBinTools.writeString(writer, value.observedAt)
        writer.writeInt(value.events.size)
        value.events.foreach {
          i =>
            McpTestEvent_UEBACodec.instance.encode(ctx, writer, i)
        }
        writer.writeLong(value.lastSequence)
        writer.writeBoolean(value.hasMore)
        if (value.failure.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          Failure_UEBACodec.instance.encode(ctx, writer, value.failure.get)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, McpTestSnapshot] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          McpTestSnapshot(
            instanceId = BaboonBinTools.readUid(wire),
            runId = BaboonBinTools.readUid(wire),
            state = McpTestState_UEBACodec.instance.decode(ctx, wire).toTry.get,
            observedAt = _root_.ponygirls.wire.Ueba.string(wire),
            events = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => McpTestEvent_UEBACodec.instance.decode(ctx, wire).toTry.get).toList,
            lastSequence = wire.readLong(),
            hasMore = _root_.ponygirls.wire.Ueba.flag(wire),
            failure = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(Failure_UEBACodec.instance.decode(ctx, wire).toTry.get))
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // observedAt: #str
      // events: #lst[chronicle.api/:#McpTestEvent]
      // failure: #opt[chronicle.api/:#Failure]
      3
    }
  
    def baboonDomainVersion: String = McpTestSnapshot.baboonDomainVersion
    
    def baboonDomainIdentifier: String = McpTestSnapshot.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = McpTestSnapshot.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[McpTestSnapshot]] = Lazy(McpTestSnapshot_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[McpTestSnapshot]] = cachedLazyInstance
    override def instance: BaboonBinCodec[McpTestSnapshot] = LazyInstance.value
  }
}