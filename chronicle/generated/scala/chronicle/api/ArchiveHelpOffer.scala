import scala.util.Try
import io.circe.Decoder.{decodeBoolean, decodeUUID}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream
import java.util.UUID

package chronicle.api {
  final case class ArchiveHelpOffer(
    requestId: UUID,
    operation: Operation,
    wantArchiveReader: Boolean
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = ArchiveHelpOffer.baboonDomainVersion
    override def baboonDomainIdentifier: String = ArchiveHelpOffer.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = ArchiveHelpOffer.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = ArchiveHelpOffer.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = ArchiveHelpOffer.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = ArchiveHelpOffer.baboonMinReaderVersions
  }
  
  object ArchiveHelpOffer {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#ArchiveHelpOffer"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[ArchiveHelpOffer] = ArchiveHelpOffer_JsonCodec.instance
    def codecUeba: BaboonBinCodec[ArchiveHelpOffer] = ArchiveHelpOffer_UEBACodec.instance
  }
  
  object ArchiveHelpOffer_JsonCodec extends BaboonJsonCodec.BaseGenerated[ArchiveHelpOffer, BaboonJsonCodec[ArchiveHelpOffer]] {
    def encode(ctx: BaboonCodecContext, value: ArchiveHelpOffer): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "requestId" -> Json.fromString(value.requestId.toString()),
        "operation" -> Operation_JsonCodec.instance.encode(ctx, value.operation),
        "wantArchiveReader" -> Json.fromBoolean(value.wantArchiveReader)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ArchiveHelpOffer] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            requestId <- getField(jsonObject, "requestId").flatMap(v => decodeUUID(v.hcursor))
            operation <- getField(jsonObject, "operation").flatMap(v => Operation_JsonCodec.circeDecoder(v.hcursor))
            wantArchiveReader <- getField(jsonObject, "wantArchiveReader").flatMap(v => decodeBoolean(v.hcursor))
          } yield ArchiveHelpOffer(requestId,operation,wantArchiveReader)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to ArchiveHelpOffer: object expected"))
      }
    }
  
    def baboonDomainVersion: String = ArchiveHelpOffer.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ArchiveHelpOffer.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ArchiveHelpOffer.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ArchiveHelpOffer]] = Lazy(ArchiveHelpOffer_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[ArchiveHelpOffer]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[ArchiveHelpOffer] = LazyInstance.value
  }
  
  
  object ArchiveHelpOffer_UEBACodec extends BaboonBinCodec.BaseGenerated[ArchiveHelpOffer, BaboonBinCodec[ArchiveHelpOffer]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ArchiveHelpOffer): Unit = {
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
              // operation: chronicle.api/:#Operation
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              Operation_UEBACodec.instance.encode(ctx, fakeWriter, value.operation)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // wantArchiveReader: #bit
              val before = writeMemoryStream.size()
              fakeWriter.writeBoolean(value.wantArchiveReader)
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
        BaboonBinTools.writeUid(writer, value.requestId)
        Operation_UEBACodec.instance.encode(ctx, writer, value.operation)
        writer.writeBoolean(value.wantArchiveReader)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ArchiveHelpOffer] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          ArchiveHelpOffer(
            requestId = BaboonBinTools.readUid(wire),
            operation = Operation_UEBACodec.instance.decode(ctx, wire).toTry.get,
            wantArchiveReader = _root_.ponygirls.wire.Ueba.flag(wire)
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // operation: chronicle.api/:#Operation
      1
    }
  
    def baboonDomainVersion: String = ArchiveHelpOffer.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ArchiveHelpOffer.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ArchiveHelpOffer.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ArchiveHelpOffer]] = Lazy(ArchiveHelpOffer_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[ArchiveHelpOffer]] = cachedLazyInstance
    override def instance: BaboonBinCodec[ArchiveHelpOffer] = LazyInstance.value
  }
}