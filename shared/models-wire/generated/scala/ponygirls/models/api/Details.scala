import scala.util.Try
import io.circe.Decoder.{decodeList, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ponygirls.models.api {
  final case class Details(
    name: String,
    weights: String,
    runtime: String,
    dtype: String,
    pooling: String,
    maxInputTokens: Int,
    nativeDimensions: Int,
    matryoshka: List[Int]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = Details.baboonDomainVersion
    override def baboonDomainIdentifier: String = Details.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = Details.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = Details.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = Details.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = Details.baboonMinReaderVersions
  }
  
  object Details {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "ponygirls.models.api"
    def baboonTypeIdentifier: String = "ponygirls.models.api/:#Details"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[Details] = Details_JsonCodec.instance
    def codecUeba: BaboonBinCodec[Details] = Details_UEBACodec.instance
  }
  
  object Details_JsonCodec extends BaboonJsonCodec.BaseGenerated[Details, BaboonJsonCodec[Details]] {
    def encode(ctx: BaboonCodecContext, value: Details): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "name" -> Json.fromString(value.name),
        "weights" -> Json.fromString(value.weights),
        "runtime" -> Json.fromString(value.runtime),
        "dtype" -> Json.fromString(value.dtype),
        "pooling" -> Json.fromString(value.pooling),
        "maxInputTokens" -> Json.fromInt(value.maxInputTokens),
        "nativeDimensions" -> Json.fromInt(value.nativeDimensions),
        "matryoshka" -> Json.fromValues(value.matryoshka.map(e => Json.fromInt(e)))
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Details] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            name <- getField(jsonObject, "name").flatMap(v => decodeString(v.hcursor))
            weights <- getField(jsonObject, "weights").flatMap(v => decodeString(v.hcursor))
            runtime <- getField(jsonObject, "runtime").flatMap(v => decodeString(v.hcursor))
            dtype <- getField(jsonObject, "dtype").flatMap(v => decodeString(v.hcursor))
            pooling <- getField(jsonObject, "pooling").flatMap(v => decodeString(v.hcursor))
            maxInputTokens <- getField(jsonObject, "maxInputTokens").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            nativeDimensions <- getField(jsonObject, "nativeDimensions").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            matryoshka <- getField(jsonObject, "matryoshka").flatMap(v => decodeList(BaboonJsonCodec.decodeInt)(v.hcursor))
          } yield Details(name,weights,runtime,dtype,pooling,maxInputTokens,nativeDimensions,matryoshka)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to Details: object expected"))
      }
    }
  
    def baboonDomainVersion: String = Details.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Details.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Details.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Details]] = Lazy(Details_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[Details]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[Details] = LazyInstance.value
  }
  
  
  object Details_UEBACodec extends BaboonBinCodec.BaseGenerated[Details, BaboonBinCodec[Details]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Details): Unit = {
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
              // name: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.name)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // weights: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.weights)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // runtime: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.runtime)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // dtype: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.dtype)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // pooling: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.pooling)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // maxInputTokens: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.maxInputTokens)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // nativeDimensions: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.nativeDimensions)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // matryoshka: #lst[#i32]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.matryoshka.size)
              value.matryoshka.foreach {
                i =>
                  fakeWriter.writeInt(i)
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
        BaboonBinTools.writeString(writer, value.name)
        BaboonBinTools.writeString(writer, value.weights)
        BaboonBinTools.writeString(writer, value.runtime)
        BaboonBinTools.writeString(writer, value.dtype)
        BaboonBinTools.writeString(writer, value.pooling)
        writer.writeInt(value.maxInputTokens)
        writer.writeInt(value.nativeDimensions)
        writer.writeInt(value.matryoshka.size)
        value.matryoshka.foreach {
          i =>
            writer.writeInt(i)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Details] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          Details(
            name = _root_.ponygirls.wire.Ueba.string(wire),
            weights = _root_.ponygirls.wire.Ueba.string(wire),
            runtime = _root_.ponygirls.wire.Ueba.string(wire),
            dtype = _root_.ponygirls.wire.Ueba.string(wire),
            pooling = _root_.ponygirls.wire.Ueba.string(wire),
            maxInputTokens = wire.readInt(),
            nativeDimensions = wire.readInt(),
            matryoshka = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => wire.readInt()).toList
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // name: #str
      // weights: #str
      // runtime: #str
      // dtype: #str
      // pooling: #str
      // matryoshka: #lst[#i32]
      6
    }
  
    def baboonDomainVersion: String = Details.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Details.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Details.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Details]] = Lazy(Details_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[Details]] = cachedLazyInstance
    override def instance: BaboonBinCodec[Details] = LazyInstance.value
  }
}