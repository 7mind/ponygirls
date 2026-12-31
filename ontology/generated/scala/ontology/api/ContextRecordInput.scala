import scala.util.Try
import io.circe.Decoder.decodeList
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ontology.api {
  final case class ContextRecordInput(
    origin: OriginContextInput,
    reportedInherited: List[ReportedInheritance]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = ContextRecordInput.baboonDomainVersion
    override def baboonDomainIdentifier: String = ContextRecordInput.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = ContextRecordInput.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = ContextRecordInput.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = ContextRecordInput.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = ContextRecordInput.baboonMinReaderVersions
  }
  
  object ContextRecordInput {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "ontology.api"
    def baboonTypeIdentifier: String = "ontology.api/:#ContextRecordInput"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[ContextRecordInput] = ContextRecordInput_JsonCodec.instance
    def codecUeba: BaboonBinCodec[ContextRecordInput] = ContextRecordInput_UEBACodec.instance
  }
  
  object ContextRecordInput_JsonCodec extends BaboonJsonCodec.BaseGenerated[ContextRecordInput, BaboonJsonCodec[ContextRecordInput]] {
    def encode(ctx: BaboonCodecContext, value: ContextRecordInput): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "origin" -> OriginContextInput_JsonCodec.instance.encode(ctx, value.origin),
        "reportedInherited" -> Json.fromValues(value.reportedInherited.map(e => ReportedInheritance_JsonCodec.instance.encode(ctx, e)))
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ContextRecordInput] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            origin <- getField(jsonObject, "origin").flatMap(v => OriginContextInput_JsonCodec.circeDecoder(v.hcursor))
            reportedInherited <- getField(jsonObject, "reportedInherited").flatMap(v => decodeList(ReportedInheritance_JsonCodec.circeDecoder)(v.hcursor))
          } yield ContextRecordInput(origin,reportedInherited)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to ContextRecordInput: object expected"))
      }
    }
  
    def baboonDomainVersion: String = ContextRecordInput.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ContextRecordInput.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ContextRecordInput.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ContextRecordInput]] = Lazy(ContextRecordInput_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[ContextRecordInput]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[ContextRecordInput] = LazyInstance.value
  }
  
  
  object ContextRecordInput_UEBACodec extends BaboonBinCodec.BaseGenerated[ContextRecordInput, BaboonBinCodec[ContextRecordInput]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ContextRecordInput): Unit = {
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
              // origin: ontology.api/:#OriginContextInput
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              OriginContextInput_UEBACodec.instance.encode(ctx, fakeWriter, value.origin)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 2, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // reportedInherited: #lst[ontology.api/:#ReportedInheritance]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.reportedInherited.size)
              value.reportedInherited.foreach {
                i =>
                  ReportedInheritance_UEBACodec.instance.encode(ctx, fakeWriter, i)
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
        OriginContextInput_UEBACodec.instance.encode(ctx, writer, value.origin)
        writer.writeInt(value.reportedInherited.size)
        value.reportedInherited.foreach {
          i =>
            ReportedInheritance_UEBACodec.instance.encode(ctx, writer, i)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ContextRecordInput] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          ContextRecordInput(
            origin = OriginContextInput_UEBACodec.instance.decode(ctx, wire).toTry.get,
            reportedInherited = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => ReportedInheritance_UEBACodec.instance.decode(ctx, wire).toTry.get).toList
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // origin: ontology.api/:#OriginContextInput
      // reportedInherited: #lst[ontology.api/:#ReportedInheritance]
      2
    }
  
    def baboonDomainVersion: String = ContextRecordInput.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ContextRecordInput.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ContextRecordInput.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ContextRecordInput]] = Lazy(ContextRecordInput_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[ContextRecordInput]] = cachedLazyInstance
    override def instance: BaboonBinCodec[ContextRecordInput] = LazyInstance.value
  }
}