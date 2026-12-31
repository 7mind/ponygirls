import scala.util.Try
import io.circe.Decoder.decodeList
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package haystack.api {
  final case class RetrievalCapabilities(
    modes: List[RetrievalMode]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = RetrievalCapabilities.baboonDomainVersion
    override def baboonDomainIdentifier: String = RetrievalCapabilities.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = RetrievalCapabilities.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = RetrievalCapabilities.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = RetrievalCapabilities.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = RetrievalCapabilities.baboonMinReaderVersions
  }
  
  object RetrievalCapabilities {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "haystack.api"
    def baboonTypeIdentifier: String = "haystack.api/:#RetrievalCapabilities"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[RetrievalCapabilities] = RetrievalCapabilities_JsonCodec.instance
    def codecUeba: BaboonBinCodec[RetrievalCapabilities] = RetrievalCapabilities_UEBACodec.instance
  }
  
  object RetrievalCapabilities_JsonCodec extends BaboonJsonCodec.BaseGenerated[RetrievalCapabilities, BaboonJsonCodec[RetrievalCapabilities]] {
    def encode(ctx: BaboonCodecContext, value: RetrievalCapabilities): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "modes" -> Json.fromValues(value.modes.map(e => RetrievalMode_JsonCodec.instance.encode(ctx, e)))
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, RetrievalCapabilities] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            modes <- getField(jsonObject, "modes").flatMap(v => decodeList(RetrievalMode_JsonCodec.circeDecoder)(v.hcursor))
          } yield RetrievalCapabilities(modes)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to RetrievalCapabilities: object expected"))
      }
    }
  
    def baboonDomainVersion: String = RetrievalCapabilities.baboonDomainVersion
    
    def baboonDomainIdentifier: String = RetrievalCapabilities.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = RetrievalCapabilities.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[RetrievalCapabilities]] = Lazy(RetrievalCapabilities_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[RetrievalCapabilities]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[RetrievalCapabilities] = LazyInstance.value
  }
  
  
  object RetrievalCapabilities_UEBACodec extends BaboonBinCodec.BaseGenerated[RetrievalCapabilities, BaboonBinCodec[RetrievalCapabilities]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: RetrievalCapabilities): Unit = {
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
              // modes: #lst[haystack.api/:#RetrievalMode]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.modes.size)
              value.modes.foreach {
                i =>
                  RetrievalMode_UEBACodec.instance.encode(ctx, fakeWriter, i)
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
        writer.writeInt(value.modes.size)
        value.modes.foreach {
          i =>
            RetrievalMode_UEBACodec.instance.encode(ctx, writer, i)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, RetrievalCapabilities] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          RetrievalCapabilities(
            modes = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => RetrievalMode_UEBACodec.instance.decode(ctx, wire).toTry.get).toList
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // modes: #lst[haystack.api/:#RetrievalMode]
      1
    }
  
    def baboonDomainVersion: String = RetrievalCapabilities.baboonDomainVersion
    
    def baboonDomainIdentifier: String = RetrievalCapabilities.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = RetrievalCapabilities.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[RetrievalCapabilities]] = Lazy(RetrievalCapabilities_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[RetrievalCapabilities]] = cachedLazyInstance
    override def instance: BaboonBinCodec[RetrievalCapabilities] = LazyInstance.value
  }
}