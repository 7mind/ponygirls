import scala.util.Try
import io.circe.Decoder.decodeList
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ontology.api {
  final case class CurationProposal(
    expectedGeneration: Long,
    frontier: Long,
    operations: List[Operation]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = CurationProposal.baboonDomainVersion
    override def baboonDomainIdentifier: String = CurationProposal.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = CurationProposal.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = CurationProposal.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = CurationProposal.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = CurationProposal.baboonMinReaderVersions
  }
  
  object CurationProposal {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "ontology.api"
    def baboonTypeIdentifier: String = "ontology.api/:#CurationProposal"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[CurationProposal] = CurationProposal_JsonCodec.instance
    def codecUeba: BaboonBinCodec[CurationProposal] = CurationProposal_UEBACodec.instance
  }
  
  object CurationProposal_JsonCodec extends BaboonJsonCodec.BaseGenerated[CurationProposal, BaboonJsonCodec[CurationProposal]] {
    def encode(ctx: BaboonCodecContext, value: CurationProposal): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "expectedGeneration" -> Json.fromString(value.expectedGeneration.toString),
        "frontier" -> Json.fromString(value.frontier.toString),
        "operations" -> Json.fromValues(value.operations.map(e => Operation_JsonCodec.instance.encode(ctx, e)))
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, CurationProposal] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            expectedGeneration <- getField(jsonObject, "expectedGeneration").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            frontier <- getField(jsonObject, "frontier").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            operations <- getField(jsonObject, "operations").flatMap(v => decodeList(Operation_JsonCodec.circeDecoder)(v.hcursor))
          } yield CurationProposal(expectedGeneration,frontier,operations)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to CurationProposal: object expected"))
      }
    }
  
    def baboonDomainVersion: String = CurationProposal.baboonDomainVersion
    
    def baboonDomainIdentifier: String = CurationProposal.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = CurationProposal.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[CurationProposal]] = Lazy(CurationProposal_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[CurationProposal]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[CurationProposal] = LazyInstance.value
  }
  
  
  object CurationProposal_UEBACodec extends BaboonBinCodec.BaseGenerated[CurationProposal, BaboonBinCodec[CurationProposal]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: CurationProposal): Unit = {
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
              // expectedGeneration: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.expectedGeneration)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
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
              // operations: #lst[ontology.api/:#Operation]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.operations.size)
              value.operations.foreach {
                i =>
                  Operation_UEBACodec.instance.encode(ctx, fakeWriter, i)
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
        writer.writeLong(value.expectedGeneration)
        writer.writeLong(value.frontier)
        writer.writeInt(value.operations.size)
        value.operations.foreach {
          i =>
            Operation_UEBACodec.instance.encode(ctx, writer, i)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, CurationProposal] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          CurationProposal(
            expectedGeneration = wire.readLong(),
            frontier = wire.readLong(),
            operations = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => Operation_UEBACodec.instance.decode(ctx, wire).toTry.get).toList
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // operations: #lst[ontology.api/:#Operation]
      1
    }
  
    def baboonDomainVersion: String = CurationProposal.baboonDomainVersion
    
    def baboonDomainIdentifier: String = CurationProposal.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = CurationProposal.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[CurationProposal]] = Lazy(CurationProposal_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[CurationProposal]] = cachedLazyInstance
    override def instance: BaboonBinCodec[CurationProposal] = LazyInstance.value
  }
}