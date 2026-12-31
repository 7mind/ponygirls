import scala.util.Try
import io.circe.Decoder.decodeList
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package blabber.api {
  final case class SearchCapabilities(
    modes: List[SearchMode],
    directModes: List[SearchMode]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = SearchCapabilities.baboonDomainVersion
    override def baboonDomainIdentifier: String = SearchCapabilities.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = SearchCapabilities.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = SearchCapabilities.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = SearchCapabilities.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = SearchCapabilities.baboonMinReaderVersions
  }
  
  object SearchCapabilities {
    def baboonDomainVersion: String = "0.2.0"
    def baboonDomainIdentifier: String = "blabber.api"
    def baboonTypeIdentifier: String = "blabber.api/:#SearchCapabilities"
    private lazy val _baboonSameInVersions: List[String] = List("0.2.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.2.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.2.0", "prefix-compact" -> "0.2.0", "prefix-any-mode" -> "0.2.0", "identical" -> "0.2.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[SearchCapabilities] = SearchCapabilities_JsonCodec.instance
    def codecUeba: BaboonBinCodec[SearchCapabilities] = SearchCapabilities_UEBACodec.instance
  }
  
  object SearchCapabilities_JsonCodec extends BaboonJsonCodec.BaseGenerated[SearchCapabilities, BaboonJsonCodec[SearchCapabilities]] {
    def encode(ctx: BaboonCodecContext, value: SearchCapabilities): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "modes" -> Json.fromValues(value.modes.map(e => SearchMode_JsonCodec.instance.encode(ctx, e))),
        "directModes" -> Json.fromValues(value.directModes.map(e => SearchMode_JsonCodec.instance.encode(ctx, e)))
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, SearchCapabilities] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            modes <- getField(jsonObject, "modes").flatMap(v => decodeList(SearchMode_JsonCodec.circeDecoder)(v.hcursor))
            directModes <- getField(jsonObject, "directModes").flatMap(v => decodeList(SearchMode_JsonCodec.circeDecoder)(v.hcursor))
          } yield SearchCapabilities(modes,directModes)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to SearchCapabilities: object expected"))
      }
    }
  
    def baboonDomainVersion: String = SearchCapabilities.baboonDomainVersion
    
    def baboonDomainIdentifier: String = SearchCapabilities.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = SearchCapabilities.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[SearchCapabilities]] = Lazy(SearchCapabilities_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[SearchCapabilities]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[SearchCapabilities] = LazyInstance.value
  }
  
  
  object SearchCapabilities_UEBACodec extends BaboonBinCodec.BaseGenerated[SearchCapabilities, BaboonBinCodec[SearchCapabilities]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: SearchCapabilities): Unit = {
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
              // modes: #lst[blabber.api/:#SearchMode]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.modes.size)
              value.modes.foreach {
                i =>
                  SearchMode_UEBACodec.instance.encode(ctx, fakeWriter, i)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // directModes: #lst[blabber.api/:#SearchMode]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.directModes.size)
              value.directModes.foreach {
                i =>
                  SearchMode_UEBACodec.instance.encode(ctx, fakeWriter, i)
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
            SearchMode_UEBACodec.instance.encode(ctx, writer, i)
        }
        writer.writeInt(value.directModes.size)
        value.directModes.foreach {
          i =>
            SearchMode_UEBACodec.instance.encode(ctx, writer, i)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, SearchCapabilities] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          SearchCapabilities(
            modes = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => SearchMode_UEBACodec.instance.decode(ctx, wire).toTry.get).toList,
            directModes = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => SearchMode_UEBACodec.instance.decode(ctx, wire).toTry.get).toList
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // modes: #lst[blabber.api/:#SearchMode]
      // directModes: #lst[blabber.api/:#SearchMode]
      2
    }
  
    def baboonDomainVersion: String = SearchCapabilities.baboonDomainVersion
    
    def baboonDomainIdentifier: String = SearchCapabilities.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = SearchCapabilities.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[SearchCapabilities]] = Lazy(SearchCapabilities_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[SearchCapabilities]] = cachedLazyInstance
    override def instance: BaboonBinCodec[SearchCapabilities] = LazyInstance.value
  }
}