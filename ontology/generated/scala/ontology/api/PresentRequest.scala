import scala.util.Try
import io.circe.Decoder.{decodeList, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ontology.api {
  final case class PresentRequest(
    scope: String,
    targets: List[Ref],
    expectedGeneration: Long
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = PresentRequest.baboonDomainVersion
    override def baboonDomainIdentifier: String = PresentRequest.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = PresentRequest.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = PresentRequest.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = PresentRequest.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = PresentRequest.baboonMinReaderVersions
  }
  
  object PresentRequest {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "ontology.api"
    def baboonTypeIdentifier: String = "ontology.api/:#PresentRequest"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[PresentRequest] = PresentRequest_JsonCodec.instance
    def codecUeba: BaboonBinCodec[PresentRequest] = PresentRequest_UEBACodec.instance
  }
  
  object PresentRequest_JsonCodec extends BaboonJsonCodec.BaseGenerated[PresentRequest, BaboonJsonCodec[PresentRequest]] {
    def encode(ctx: BaboonCodecContext, value: PresentRequest): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "scope" -> Json.fromString(value.scope),
        "targets" -> Json.fromValues(value.targets.map(e => Ref_JsonCodec.instance.encode(ctx, e))),
        "expectedGeneration" -> Json.fromString(value.expectedGeneration.toString)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, PresentRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            scope <- getField(jsonObject, "scope").flatMap(v => decodeString(v.hcursor))
            targets <- getField(jsonObject, "targets").flatMap(v => decodeList(Ref_JsonCodec.circeDecoder)(v.hcursor))
            expectedGeneration <- getField(jsonObject, "expectedGeneration").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
          } yield PresentRequest(scope,targets,expectedGeneration)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to PresentRequest: object expected"))
      }
    }
  
    def baboonDomainVersion: String = PresentRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = PresentRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = PresentRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[PresentRequest]] = Lazy(PresentRequest_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[PresentRequest]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[PresentRequest] = LazyInstance.value
  }
  
  
  object PresentRequest_UEBACodec extends BaboonBinCodec.BaseGenerated[PresentRequest, BaboonBinCodec[PresentRequest]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: PresentRequest): Unit = {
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
              // targets: #lst[ontology.api/:#Ref]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.targets.size)
              value.targets.foreach {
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
              // expectedGeneration: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.expectedGeneration)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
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
        writer.writeInt(value.targets.size)
        value.targets.foreach {
          i =>
            Ref_UEBACodec.instance.encode(ctx, writer, i)
        }
        writer.writeLong(value.expectedGeneration)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, PresentRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          PresentRequest(
            scope = _root_.ponygirls.wire.Ueba.string(wire),
            targets = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => Ref_UEBACodec.instance.decode(ctx, wire).toTry.get).toList,
            expectedGeneration = wire.readLong()
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // scope: #str
      // targets: #lst[ontology.api/:#Ref]
      2
    }
  
    def baboonDomainVersion: String = PresentRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = PresentRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = PresentRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[PresentRequest]] = Lazy(PresentRequest_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[PresentRequest]] = cachedLazyInstance
    override def instance: BaboonBinCodec[PresentRequest] = LazyInstance.value
  }
}