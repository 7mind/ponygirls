import scala.util.Try
import io.circe.Decoder.decodeString
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ontology.api {
  final case class ProjectionAckReceipt(
    input: ProjectionAckInput,
    disposition: ProjectionDisposition,
    recordedAt: String
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = ProjectionAckReceipt.baboonDomainVersion
    override def baboonDomainIdentifier: String = ProjectionAckReceipt.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = ProjectionAckReceipt.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = ProjectionAckReceipt.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = ProjectionAckReceipt.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = ProjectionAckReceipt.baboonMinReaderVersions
  }
  
  object ProjectionAckReceipt {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "ontology.api"
    def baboonTypeIdentifier: String = "ontology.api/:#ProjectionAckReceipt"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[ProjectionAckReceipt] = ProjectionAckReceipt_JsonCodec.instance
    def codecUeba: BaboonBinCodec[ProjectionAckReceipt] = ProjectionAckReceipt_UEBACodec.instance
  }
  
  object ProjectionAckReceipt_JsonCodec extends BaboonJsonCodec.BaseGenerated[ProjectionAckReceipt, BaboonJsonCodec[ProjectionAckReceipt]] {
    def encode(ctx: BaboonCodecContext, value: ProjectionAckReceipt): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "input" -> ProjectionAckInput_JsonCodec.instance.encode(ctx, value.input),
        "disposition" -> ProjectionDisposition_JsonCodec.instance.encode(ctx, value.disposition),
        "recordedAt" -> Json.fromString(value.recordedAt)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ProjectionAckReceipt] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            input <- getField(jsonObject, "input").flatMap(v => ProjectionAckInput_JsonCodec.circeDecoder(v.hcursor))
            disposition <- getField(jsonObject, "disposition").flatMap(v => ProjectionDisposition_JsonCodec.circeDecoder(v.hcursor))
            recordedAt <- getField(jsonObject, "recordedAt").flatMap(v => decodeString(v.hcursor))
          } yield ProjectionAckReceipt(input,disposition,recordedAt)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to ProjectionAckReceipt: object expected"))
      }
    }
  
    def baboonDomainVersion: String = ProjectionAckReceipt.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ProjectionAckReceipt.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ProjectionAckReceipt.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ProjectionAckReceipt]] = Lazy(ProjectionAckReceipt_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[ProjectionAckReceipt]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[ProjectionAckReceipt] = LazyInstance.value
  }
  
  
  object ProjectionAckReceipt_UEBACodec extends BaboonBinCodec.BaseGenerated[ProjectionAckReceipt, BaboonBinCodec[ProjectionAckReceipt]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ProjectionAckReceipt): Unit = {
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
              // input: ontology.api/:#ProjectionAckInput
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              ProjectionAckInput_UEBACodec.instance.encode(ctx, fakeWriter, value.input)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // disposition: ontology.api/:#ProjectionDisposition
              val before = writeMemoryStream.size()
              ProjectionDisposition_UEBACodec.instance.encode(ctx, fakeWriter, value.disposition)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // recordedAt: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.recordedAt)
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
        ProjectionAckInput_UEBACodec.instance.encode(ctx, writer, value.input)
        ProjectionDisposition_UEBACodec.instance.encode(ctx, writer, value.disposition)
        BaboonBinTools.writeString(writer, value.recordedAt)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ProjectionAckReceipt] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          ProjectionAckReceipt(
            input = ProjectionAckInput_UEBACodec.instance.decode(ctx, wire).toTry.get,
            disposition = ProjectionDisposition_UEBACodec.instance.decode(ctx, wire).toTry.get,
            recordedAt = _root_.ponygirls.wire.Ueba.string(wire)
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // input: ontology.api/:#ProjectionAckInput
      // recordedAt: #str
      2
    }
  
    def baboonDomainVersion: String = ProjectionAckReceipt.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ProjectionAckReceipt.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ProjectionAckReceipt.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ProjectionAckReceipt]] = Lazy(ProjectionAckReceipt_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[ProjectionAckReceipt]] = cachedLazyInstance
    override def instance: BaboonBinCodec[ProjectionAckReceipt] = LazyInstance.value
  }
}