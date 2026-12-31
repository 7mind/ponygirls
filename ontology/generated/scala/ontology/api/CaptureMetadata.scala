import scala.util.Try
import io.circe.Decoder.{decodeList, decodeOption, decodeString, decodeUUID}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream
import java.util.UUID

package ontology.api {
  final case class CaptureMetadata(
    sourceId: String,
    parentSourceId: Option[String],
    observedAt: Option[String],
    representation: SourceRepresentation,
    omissions: List[String],
    exposedDeliveries: List[UUID]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = CaptureMetadata.baboonDomainVersion
    override def baboonDomainIdentifier: String = CaptureMetadata.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = CaptureMetadata.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = CaptureMetadata.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = CaptureMetadata.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = CaptureMetadata.baboonMinReaderVersions
  }
  
  object CaptureMetadata {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "ontology.api"
    def baboonTypeIdentifier: String = "ontology.api/:#CaptureMetadata"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[CaptureMetadata] = CaptureMetadata_JsonCodec.instance
    def codecUeba: BaboonBinCodec[CaptureMetadata] = CaptureMetadata_UEBACodec.instance
  }
  
  object CaptureMetadata_JsonCodec extends BaboonJsonCodec.BaseGenerated[CaptureMetadata, BaboonJsonCodec[CaptureMetadata]] {
    def encode(ctx: BaboonCodecContext, value: CaptureMetadata): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "sourceId" -> Json.fromString(value.sourceId),
        "parentSourceId" -> value.parentSourceId.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "observedAt" -> value.observedAt.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "representation" -> SourceRepresentation_JsonCodec.instance.encode(ctx, value.representation),
        "omissions" -> Json.fromValues(value.omissions.map(e => Json.fromString(e))),
        "exposedDeliveries" -> Json.fromValues(value.exposedDeliveries.map(e => Json.fromString(e.toString())))
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, CaptureMetadata] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            sourceId <- getField(jsonObject, "sourceId").flatMap(v => decodeString(v.hcursor))
            parentSourceId <- getField(jsonObject, "parentSourceId").flatMap(v => decodeOption(decodeString)(v.hcursor))
            observedAt <- getField(jsonObject, "observedAt").flatMap(v => decodeOption(decodeString)(v.hcursor))
            representation <- getField(jsonObject, "representation").flatMap(v => SourceRepresentation_JsonCodec.circeDecoder(v.hcursor))
            omissions <- getField(jsonObject, "omissions").flatMap(v => decodeList(decodeString)(v.hcursor))
            exposedDeliveries <- getField(jsonObject, "exposedDeliveries").flatMap(v => decodeList(decodeUUID)(v.hcursor))
          } yield CaptureMetadata(sourceId,parentSourceId,observedAt,representation,omissions,exposedDeliveries)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to CaptureMetadata: object expected"))
      }
    }
  
    def baboonDomainVersion: String = CaptureMetadata.baboonDomainVersion
    
    def baboonDomainIdentifier: String = CaptureMetadata.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = CaptureMetadata.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[CaptureMetadata]] = Lazy(CaptureMetadata_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[CaptureMetadata]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[CaptureMetadata] = LazyInstance.value
  }
  
  
  object CaptureMetadata_UEBACodec extends BaboonBinCodec.BaseGenerated[CaptureMetadata, BaboonBinCodec[CaptureMetadata]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: CaptureMetadata): Unit = {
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
              // sourceId: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.sourceId)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // parentSourceId: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.parentSourceId.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.parentSourceId.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // observedAt: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.observedAt.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.observedAt.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // representation: ontology.api/:#SourceRepresentation
              val before = writeMemoryStream.size()
              SourceRepresentation_UEBACodec.instance.encode(ctx, fakeWriter, value.representation)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // omissions: #lst[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.omissions.size)
              value.omissions.foreach {
                i =>
                  BaboonBinTools.writeString(fakeWriter, i)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // exposedDeliveries: #lst[#uid]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.exposedDeliveries.size)
              value.exposedDeliveries.foreach {
                i =>
                  BaboonBinTools.writeUid(fakeWriter, i)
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
        BaboonBinTools.writeString(writer, value.sourceId)
        if (value.parentSourceId.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.parentSourceId.get)
        }
        if (value.observedAt.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.observedAt.get)
        }
        SourceRepresentation_UEBACodec.instance.encode(ctx, writer, value.representation)
        writer.writeInt(value.omissions.size)
        value.omissions.foreach {
          i =>
            BaboonBinTools.writeString(writer, i)
        }
        writer.writeInt(value.exposedDeliveries.size)
        value.exposedDeliveries.foreach {
          i =>
            BaboonBinTools.writeUid(writer, i)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, CaptureMetadata] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          CaptureMetadata(
            sourceId = _root_.ponygirls.wire.Ueba.string(wire),
            parentSourceId = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            observedAt = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            representation = SourceRepresentation_UEBACodec.instance.decode(ctx, wire).toTry.get,
            omissions = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => _root_.ponygirls.wire.Ueba.string(wire)).toList,
            exposedDeliveries = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => BaboonBinTools.readUid(wire)).toList
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // sourceId: #str
      // parentSourceId: #opt[#str]
      // observedAt: #opt[#str]
      // omissions: #lst[#str]
      // exposedDeliveries: #lst[#uid]
      5
    }
  
    def baboonDomainVersion: String = CaptureMetadata.baboonDomainVersion
    
    def baboonDomainIdentifier: String = CaptureMetadata.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = CaptureMetadata.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[CaptureMetadata]] = Lazy(CaptureMetadata_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[CaptureMetadata]] = cachedLazyInstance
    override def instance: BaboonBinCodec[CaptureMetadata] = LazyInstance.value
  }
}