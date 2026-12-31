import scala.util.Try
import io.circe.Decoder.{decodeOption, decodeString, decodeUUID}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream
import java.util.UUID

package ontology.api {
  final case class CaptureContext(
    sessionId: String,
    rootSessionId: Option[String],
    parentSessionId: Option[String],
    lineage: LineageStatus,
    branch: String,
    epoch: UUID
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = CaptureContext.baboonDomainVersion
    override def baboonDomainIdentifier: String = CaptureContext.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = CaptureContext.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = CaptureContext.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = CaptureContext.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = CaptureContext.baboonMinReaderVersions
  }
  
  object CaptureContext {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "ontology.api"
    def baboonTypeIdentifier: String = "ontology.api/:#CaptureContext"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[CaptureContext] = CaptureContext_JsonCodec.instance
    def codecUeba: BaboonBinCodec[CaptureContext] = CaptureContext_UEBACodec.instance
  }
  
  object CaptureContext_JsonCodec extends BaboonJsonCodec.BaseGenerated[CaptureContext, BaboonJsonCodec[CaptureContext]] {
    def encode(ctx: BaboonCodecContext, value: CaptureContext): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "sessionId" -> Json.fromString(value.sessionId),
        "rootSessionId" -> value.rootSessionId.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "parentSessionId" -> value.parentSessionId.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "lineage" -> LineageStatus_JsonCodec.instance.encode(ctx, value.lineage),
        "branch" -> Json.fromString(value.branch),
        "epoch" -> Json.fromString(value.epoch.toString())
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, CaptureContext] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            sessionId <- getField(jsonObject, "sessionId").flatMap(v => decodeString(v.hcursor))
            rootSessionId <- getField(jsonObject, "rootSessionId").flatMap(v => decodeOption(decodeString)(v.hcursor))
            parentSessionId <- getField(jsonObject, "parentSessionId").flatMap(v => decodeOption(decodeString)(v.hcursor))
            lineage <- getField(jsonObject, "lineage").flatMap(v => LineageStatus_JsonCodec.circeDecoder(v.hcursor))
            branch <- getField(jsonObject, "branch").flatMap(v => decodeString(v.hcursor))
            epoch <- getField(jsonObject, "epoch").flatMap(v => decodeUUID(v.hcursor))
          } yield CaptureContext(sessionId,rootSessionId,parentSessionId,lineage,branch,epoch)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to CaptureContext: object expected"))
      }
    }
  
    def baboonDomainVersion: String = CaptureContext.baboonDomainVersion
    
    def baboonDomainIdentifier: String = CaptureContext.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = CaptureContext.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[CaptureContext]] = Lazy(CaptureContext_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[CaptureContext]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[CaptureContext] = LazyInstance.value
  }
  
  
  object CaptureContext_UEBACodec extends BaboonBinCodec.BaseGenerated[CaptureContext, BaboonBinCodec[CaptureContext]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: CaptureContext): Unit = {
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
              // sessionId: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.sessionId)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // rootSessionId: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.rootSessionId.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.rootSessionId.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // parentSessionId: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.parentSessionId.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.parentSessionId.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // lineage: ontology.api/:#LineageStatus
              val before = writeMemoryStream.size()
              LineageStatus_UEBACodec.instance.encode(ctx, fakeWriter, value.lineage)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // branch: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.branch)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // epoch: #uid
              val before = writeMemoryStream.size()
              BaboonBinTools.writeUid(fakeWriter, value.epoch)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 16, "Invalid UEBA field length: " + length)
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
        BaboonBinTools.writeString(writer, value.sessionId)
        if (value.rootSessionId.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.rootSessionId.get)
        }
        if (value.parentSessionId.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.parentSessionId.get)
        }
        LineageStatus_UEBACodec.instance.encode(ctx, writer, value.lineage)
        BaboonBinTools.writeString(writer, value.branch)
        BaboonBinTools.writeUid(writer, value.epoch)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, CaptureContext] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          CaptureContext(
            sessionId = _root_.ponygirls.wire.Ueba.string(wire),
            rootSessionId = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            parentSessionId = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            lineage = LineageStatus_UEBACodec.instance.decode(ctx, wire).toTry.get,
            branch = _root_.ponygirls.wire.Ueba.string(wire),
            epoch = BaboonBinTools.readUid(wire)
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // sessionId: #str
      // rootSessionId: #opt[#str]
      // parentSessionId: #opt[#str]
      // branch: #str
      4
    }
  
    def baboonDomainVersion: String = CaptureContext.baboonDomainVersion
    
    def baboonDomainIdentifier: String = CaptureContext.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = CaptureContext.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[CaptureContext]] = Lazy(CaptureContext_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[CaptureContext]] = cachedLazyInstance
    override def instance: BaboonBinCodec[CaptureContext] = LazyInstance.value
  }
}