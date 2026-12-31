import scala.util.Try
import io.circe.Decoder.{decodeOption, decodeString, decodeUUID}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream
import java.util.UUID

package chronicle.api {
  final case class MutationReceipt(
    requestId: UUID,
    operation: String,
    entityId: Option[UUID]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = MutationReceipt.baboonDomainVersion
    override def baboonDomainIdentifier: String = MutationReceipt.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = MutationReceipt.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = MutationReceipt.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = MutationReceipt.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = MutationReceipt.baboonMinReaderVersions
  }
  
  object MutationReceipt {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#MutationReceipt"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[MutationReceipt] = MutationReceipt_JsonCodec.instance
    def codecUeba: BaboonBinCodec[MutationReceipt] = MutationReceipt_UEBACodec.instance
  }
  
  object MutationReceipt_JsonCodec extends BaboonJsonCodec.BaseGenerated[MutationReceipt, BaboonJsonCodec[MutationReceipt]] {
    def encode(ctx: BaboonCodecContext, value: MutationReceipt): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "requestId" -> Json.fromString(value.requestId.toString()),
        "operation" -> Json.fromString(value.operation),
        "entityId" -> value.entityId.map(v => Json.fromString(v.toString())).getOrElse(Json.Null)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, MutationReceipt] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            requestId <- getField(jsonObject, "requestId").flatMap(v => decodeUUID(v.hcursor))
            operation <- getField(jsonObject, "operation").flatMap(v => decodeString(v.hcursor))
            entityId <- getField(jsonObject, "entityId").flatMap(v => decodeOption(decodeUUID)(v.hcursor))
          } yield MutationReceipt(requestId,operation,entityId)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to MutationReceipt: object expected"))
      }
    }
  
    def baboonDomainVersion: String = MutationReceipt.baboonDomainVersion
    
    def baboonDomainIdentifier: String = MutationReceipt.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = MutationReceipt.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[MutationReceipt]] = Lazy(MutationReceipt_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[MutationReceipt]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[MutationReceipt] = LazyInstance.value
  }
  
  
  object MutationReceipt_UEBACodec extends BaboonBinCodec.BaseGenerated[MutationReceipt, BaboonBinCodec[MutationReceipt]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: MutationReceipt): Unit = {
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
              // requestId: #uid
              val before = writeMemoryStream.size()
              BaboonBinTools.writeUid(fakeWriter, value.requestId)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 16, "Invalid UEBA field length: " + length)
            }
            {
              // operation: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.operation)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // entityId: #opt[#uid]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.entityId.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeUid(fakeWriter, value.entityId.get)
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
        BaboonBinTools.writeUid(writer, value.requestId)
        BaboonBinTools.writeString(writer, value.operation)
        if (value.entityId.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeUid(writer, value.entityId.get)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, MutationReceipt] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          MutationReceipt(
            requestId = BaboonBinTools.readUid(wire),
            operation = _root_.ponygirls.wire.Ueba.string(wire),
            entityId = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(BaboonBinTools.readUid(wire)))
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // operation: #str
      // entityId: #opt[#uid]
      2
    }
  
    def baboonDomainVersion: String = MutationReceipt.baboonDomainVersion
    
    def baboonDomainIdentifier: String = MutationReceipt.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = MutationReceipt.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[MutationReceipt]] = Lazy(MutationReceipt_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[MutationReceipt]] = cachedLazyInstance
    override def instance: BaboonBinCodec[MutationReceipt] = LazyInstance.value
  }
}