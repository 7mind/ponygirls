import scala.util.Try
import io.circe.Decoder.{decodeBoolean, decodeOption, decodeString, decodeUUID}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream
import java.util.UUID

package chronicle.api {
  final case class UploadState(
    uploadId: UUID,
    requestId: UUID,
    phase: UploadPhase,
    append: Boolean,
    receivedParts: Int,
    receivedRawBytes: Long,
    receivedMessages: Int,
    lastPartSha256: Option[String],
    expiresInSeconds: Int,
    limits: UploadLimits,
    receipt: Option[IngestReceipt],
    failure: Option[String]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = UploadState.baboonDomainVersion
    override def baboonDomainIdentifier: String = UploadState.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = UploadState.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = UploadState.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = UploadState.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = UploadState.baboonMinReaderVersions
  }
  
  object UploadState {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#UploadState"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[UploadState] = UploadState_JsonCodec.instance
    def codecUeba: BaboonBinCodec[UploadState] = UploadState_UEBACodec.instance
  }
  
  object UploadState_JsonCodec extends BaboonJsonCodec.BaseGenerated[UploadState, BaboonJsonCodec[UploadState]] {
    def encode(ctx: BaboonCodecContext, value: UploadState): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "uploadId" -> Json.fromString(value.uploadId.toString()),
        "requestId" -> Json.fromString(value.requestId.toString()),
        "phase" -> UploadPhase_JsonCodec.instance.encode(ctx, value.phase),
        "append" -> Json.fromBoolean(value.append),
        "receivedParts" -> Json.fromInt(value.receivedParts),
        "receivedRawBytes" -> Json.fromString(value.receivedRawBytes.toString),
        "receivedMessages" -> Json.fromInt(value.receivedMessages),
        "lastPartSha256" -> value.lastPartSha256.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "expiresInSeconds" -> Json.fromInt(value.expiresInSeconds),
        "limits" -> UploadLimits_JsonCodec.instance.encode(ctx, value.limits),
        "receipt" -> value.receipt.map(v => IngestReceipt_JsonCodec.instance.encode(ctx, v)).getOrElse(Json.Null),
        "failure" -> value.failure.map(v => Json.fromString(v)).getOrElse(Json.Null)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, UploadState] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            uploadId <- getField(jsonObject, "uploadId").flatMap(v => decodeUUID(v.hcursor))
            requestId <- getField(jsonObject, "requestId").flatMap(v => decodeUUID(v.hcursor))
            phase <- getField(jsonObject, "phase").flatMap(v => UploadPhase_JsonCodec.circeDecoder(v.hcursor))
            append <- getField(jsonObject, "append").flatMap(v => decodeBoolean(v.hcursor))
            receivedParts <- getField(jsonObject, "receivedParts").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            receivedRawBytes <- getField(jsonObject, "receivedRawBytes").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            receivedMessages <- getField(jsonObject, "receivedMessages").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            lastPartSha256 <- getField(jsonObject, "lastPartSha256").flatMap(v => decodeOption(decodeString)(v.hcursor))
            expiresInSeconds <- getField(jsonObject, "expiresInSeconds").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            limits <- getField(jsonObject, "limits").flatMap(v => UploadLimits_JsonCodec.circeDecoder(v.hcursor))
            receipt <- getField(jsonObject, "receipt").flatMap(v => decodeOption(IngestReceipt_JsonCodec.circeDecoder)(v.hcursor))
            failure <- getField(jsonObject, "failure").flatMap(v => decodeOption(decodeString)(v.hcursor))
          } yield UploadState(uploadId,requestId,phase,append,receivedParts,receivedRawBytes,receivedMessages,lastPartSha256,expiresInSeconds,limits,receipt,failure)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to UploadState: object expected"))
      }
    }
  
    def baboonDomainVersion: String = UploadState.baboonDomainVersion
    
    def baboonDomainIdentifier: String = UploadState.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = UploadState.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[UploadState]] = Lazy(UploadState_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[UploadState]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[UploadState] = LazyInstance.value
  }
  
  
  object UploadState_UEBACodec extends BaboonBinCodec.BaseGenerated[UploadState, BaboonBinCodec[UploadState]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: UploadState): Unit = {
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
              // uploadId: #uid
              val before = writeMemoryStream.size()
              BaboonBinTools.writeUid(fakeWriter, value.uploadId)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 16, "Invalid UEBA field length: " + length)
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
              // phase: chronicle.api/:#UploadPhase
              val before = writeMemoryStream.size()
              UploadPhase_UEBACodec.instance.encode(ctx, fakeWriter, value.phase)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // append: #bit
              val before = writeMemoryStream.size()
              fakeWriter.writeBoolean(value.append)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // receivedParts: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.receivedParts)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // receivedRawBytes: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.receivedRawBytes)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // receivedMessages: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.receivedMessages)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // lastPartSha256: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.lastPartSha256.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.lastPartSha256.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // expiresInSeconds: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.expiresInSeconds)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // limits: chronicle.api/:#UploadLimits
              val before = writeMemoryStream.size()
              UploadLimits_UEBACodec.instance.encode(ctx, fakeWriter, value.limits)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 37, "Invalid UEBA field length: " + length)
            }
            {
              // receipt: #opt[chronicle.api/:#IngestReceipt]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.receipt.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                IngestReceipt_UEBACodec.instance.encode(ctx, fakeWriter, value.receipt.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(Set(54, 1).contains(length), "Invalid UEBA field length: " + length)
            }
            {
              // failure: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.failure.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.failure.get)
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
        BaboonBinTools.writeUid(writer, value.uploadId)
        BaboonBinTools.writeUid(writer, value.requestId)
        UploadPhase_UEBACodec.instance.encode(ctx, writer, value.phase)
        writer.writeBoolean(value.append)
        writer.writeInt(value.receivedParts)
        writer.writeLong(value.receivedRawBytes)
        writer.writeInt(value.receivedMessages)
        if (value.lastPartSha256.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.lastPartSha256.get)
        }
        writer.writeInt(value.expiresInSeconds)
        UploadLimits_UEBACodec.instance.encode(ctx, writer, value.limits)
        if (value.receipt.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          IngestReceipt_UEBACodec.instance.encode(ctx, writer, value.receipt.get)
        }
        if (value.failure.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.failure.get)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, UploadState] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          UploadState(
            uploadId = BaboonBinTools.readUid(wire),
            requestId = BaboonBinTools.readUid(wire),
            phase = UploadPhase_UEBACodec.instance.decode(ctx, wire).toTry.get,
            append = _root_.ponygirls.wire.Ueba.flag(wire),
            receivedParts = wire.readInt(),
            receivedRawBytes = wire.readLong(),
            receivedMessages = wire.readInt(),
            lastPartSha256 = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            expiresInSeconds = wire.readInt(),
            limits = UploadLimits_UEBACodec.instance.decode(ctx, wire).toTry.get,
            receipt = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(IngestReceipt_UEBACodec.instance.decode(ctx, wire).toTry.get)),
            failure = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire)))
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // lastPartSha256: #opt[#str]
      // receipt: #opt[chronicle.api/:#IngestReceipt]
      // failure: #opt[#str]
      3
    }
  
    def baboonDomainVersion: String = UploadState.baboonDomainVersion
    
    def baboonDomainIdentifier: String = UploadState.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = UploadState.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[UploadState]] = Lazy(UploadState_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[UploadState]] = cachedLazyInstance
    override def instance: BaboonBinCodec[UploadState] = LazyInstance.value
  }
}