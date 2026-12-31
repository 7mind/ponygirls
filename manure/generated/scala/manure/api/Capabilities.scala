import scala.util.Try
import io.circe.Decoder.{decodeBoolean, decodeList, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package manure.api {
  final case class Capabilities(
    contentMode: ContentMode,
    searchModes: List[SearchMode],
    metadataOnlySearch: Boolean,
    chunkBytes: Int,
    maxListLimit: Int,
    maxRequestBodyBytes: Long,
    maxFileBytes: Long,
    maxArtifactBytes: Long,
    maxFilesPerArtifact: Int,
    maxTtlSeconds: Int,
    cataloguePolicy: String
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = Capabilities.baboonDomainVersion
    override def baboonDomainIdentifier: String = Capabilities.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = Capabilities.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = Capabilities.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = Capabilities.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = Capabilities.baboonMinReaderVersions
  }
  
  object Capabilities {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "manure.api"
    def baboonTypeIdentifier: String = "manure.api/:#Capabilities"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[Capabilities] = Capabilities_JsonCodec.instance
    def codecUeba: BaboonBinCodec[Capabilities] = Capabilities_UEBACodec.instance
  }
  
  object Capabilities_JsonCodec extends BaboonJsonCodec.BaseGenerated[Capabilities, BaboonJsonCodec[Capabilities]] {
    def encode(ctx: BaboonCodecContext, value: Capabilities): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "contentMode" -> ContentMode_JsonCodec.instance.encode(ctx, value.contentMode),
        "searchModes" -> Json.fromValues(value.searchModes.map(e => SearchMode_JsonCodec.instance.encode(ctx, e))),
        "metadataOnlySearch" -> Json.fromBoolean(value.metadataOnlySearch),
        "chunkBytes" -> Json.fromInt(value.chunkBytes),
        "maxListLimit" -> Json.fromInt(value.maxListLimit),
        "maxRequestBodyBytes" -> Json.fromString(value.maxRequestBodyBytes.toString),
        "maxFileBytes" -> Json.fromString(value.maxFileBytes.toString),
        "maxArtifactBytes" -> Json.fromString(value.maxArtifactBytes.toString),
        "maxFilesPerArtifact" -> Json.fromInt(value.maxFilesPerArtifact),
        "maxTtlSeconds" -> Json.fromInt(value.maxTtlSeconds),
        "cataloguePolicy" -> Json.fromString(value.cataloguePolicy)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Capabilities] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            contentMode <- getField(jsonObject, "contentMode").flatMap(v => ContentMode_JsonCodec.circeDecoder(v.hcursor))
            searchModes <- getField(jsonObject, "searchModes").flatMap(v => decodeList(SearchMode_JsonCodec.circeDecoder)(v.hcursor))
            metadataOnlySearch <- getField(jsonObject, "metadataOnlySearch").flatMap(v => decodeBoolean(v.hcursor))
            chunkBytes <- getField(jsonObject, "chunkBytes").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            maxListLimit <- getField(jsonObject, "maxListLimit").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            maxRequestBodyBytes <- getField(jsonObject, "maxRequestBodyBytes").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            maxFileBytes <- getField(jsonObject, "maxFileBytes").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            maxArtifactBytes <- getField(jsonObject, "maxArtifactBytes").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            maxFilesPerArtifact <- getField(jsonObject, "maxFilesPerArtifact").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            maxTtlSeconds <- getField(jsonObject, "maxTtlSeconds").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            cataloguePolicy <- getField(jsonObject, "cataloguePolicy").flatMap(v => decodeString(v.hcursor))
          } yield Capabilities(contentMode,searchModes,metadataOnlySearch,chunkBytes,maxListLimit,maxRequestBodyBytes,maxFileBytes,maxArtifactBytes,maxFilesPerArtifact,maxTtlSeconds,cataloguePolicy)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to Capabilities: object expected"))
      }
    }
  
    def baboonDomainVersion: String = Capabilities.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Capabilities.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Capabilities.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Capabilities]] = Lazy(Capabilities_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[Capabilities]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[Capabilities] = LazyInstance.value
  }
  
  
  object Capabilities_UEBACodec extends BaboonBinCodec.BaseGenerated[Capabilities, BaboonBinCodec[Capabilities]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Capabilities): Unit = {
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
              // contentMode: manure.api/:#ContentMode
              val before = writeMemoryStream.size()
              ContentMode_UEBACodec.instance.encode(ctx, fakeWriter, value.contentMode)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // searchModes: #lst[manure.api/:#SearchMode]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.searchModes.size)
              value.searchModes.foreach {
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
              // metadataOnlySearch: #bit
              val before = writeMemoryStream.size()
              fakeWriter.writeBoolean(value.metadataOnlySearch)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // chunkBytes: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.chunkBytes)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // maxListLimit: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.maxListLimit)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // maxRequestBodyBytes: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.maxRequestBodyBytes)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // maxFileBytes: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.maxFileBytes)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // maxArtifactBytes: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.maxArtifactBytes)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // maxFilesPerArtifact: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.maxFilesPerArtifact)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // maxTtlSeconds: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.maxTtlSeconds)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // cataloguePolicy: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.cataloguePolicy)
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
        ContentMode_UEBACodec.instance.encode(ctx, writer, value.contentMode)
        writer.writeInt(value.searchModes.size)
        value.searchModes.foreach {
          i =>
            SearchMode_UEBACodec.instance.encode(ctx, writer, i)
        }
        writer.writeBoolean(value.metadataOnlySearch)
        writer.writeInt(value.chunkBytes)
        writer.writeInt(value.maxListLimit)
        writer.writeLong(value.maxRequestBodyBytes)
        writer.writeLong(value.maxFileBytes)
        writer.writeLong(value.maxArtifactBytes)
        writer.writeInt(value.maxFilesPerArtifact)
        writer.writeInt(value.maxTtlSeconds)
        BaboonBinTools.writeString(writer, value.cataloguePolicy)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Capabilities] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          Capabilities(
            contentMode = ContentMode_UEBACodec.instance.decode(ctx, wire).toTry.get,
            searchModes = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => SearchMode_UEBACodec.instance.decode(ctx, wire).toTry.get).toList,
            metadataOnlySearch = _root_.ponygirls.wire.Ueba.flag(wire),
            chunkBytes = wire.readInt(),
            maxListLimit = wire.readInt(),
            maxRequestBodyBytes = wire.readLong(),
            maxFileBytes = wire.readLong(),
            maxArtifactBytes = wire.readLong(),
            maxFilesPerArtifact = wire.readInt(),
            maxTtlSeconds = wire.readInt(),
            cataloguePolicy = _root_.ponygirls.wire.Ueba.string(wire)
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // searchModes: #lst[manure.api/:#SearchMode]
      // cataloguePolicy: #str
      2
    }
  
    def baboonDomainVersion: String = Capabilities.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Capabilities.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Capabilities.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Capabilities]] = Lazy(Capabilities_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[Capabilities]] = cachedLazyInstance
    override def instance: BaboonBinCodec[Capabilities] = LazyInstance.value
  }
}