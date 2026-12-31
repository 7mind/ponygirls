import scala.util.Try
import io.circe.Decoder.{decodeList, decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ontology.api {
  final case class FindResult(
    scope: String,
    generation: Long,
    items: List[SearchHit],
    cursor: Option[String]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = FindResult.baboonDomainVersion
    override def baboonDomainIdentifier: String = FindResult.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = FindResult.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = FindResult.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = FindResult.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = FindResult.baboonMinReaderVersions
  }
  
  object FindResult {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "ontology.api"
    def baboonTypeIdentifier: String = "ontology.api/:#FindResult"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[FindResult] = FindResult_JsonCodec.instance
    def codecUeba: BaboonBinCodec[FindResult] = FindResult_UEBACodec.instance
  }
  
  object FindResult_JsonCodec extends BaboonJsonCodec.BaseGenerated[FindResult, BaboonJsonCodec[FindResult]] {
    def encode(ctx: BaboonCodecContext, value: FindResult): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "scope" -> Json.fromString(value.scope),
        "generation" -> Json.fromString(value.generation.toString),
        "items" -> Json.fromValues(value.items.map(e => SearchHit_JsonCodec.instance.encode(ctx, e))),
        "cursor" -> value.cursor.map(v => Json.fromString(v)).getOrElse(Json.Null)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, FindResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            scope <- getField(jsonObject, "scope").flatMap(v => decodeString(v.hcursor))
            generation <- getField(jsonObject, "generation").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            items <- getField(jsonObject, "items").flatMap(v => decodeList(SearchHit_JsonCodec.circeDecoder)(v.hcursor))
            cursor <- getField(jsonObject, "cursor").flatMap(v => decodeOption(decodeString)(v.hcursor))
          } yield FindResult(scope,generation,items,cursor)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to FindResult: object expected"))
      }
    }
  
    def baboonDomainVersion: String = FindResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = FindResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = FindResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[FindResult]] = Lazy(FindResult_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[FindResult]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[FindResult] = LazyInstance.value
  }
  
  
  object FindResult_UEBACodec extends BaboonBinCodec.BaseGenerated[FindResult, BaboonBinCodec[FindResult]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: FindResult): Unit = {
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
              // generation: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.generation)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // items: #lst[ontology.api/:#SearchHit]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.items.size)
              value.items.foreach {
                i =>
                  SearchHit_UEBACodec.instance.encode(ctx, fakeWriter, i)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // cursor: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.cursor.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.cursor.get)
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
        BaboonBinTools.writeString(writer, value.scope)
        writer.writeLong(value.generation)
        writer.writeInt(value.items.size)
        value.items.foreach {
          i =>
            SearchHit_UEBACodec.instance.encode(ctx, writer, i)
        }
        if (value.cursor.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.cursor.get)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, FindResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          FindResult(
            scope = _root_.ponygirls.wire.Ueba.string(wire),
            generation = wire.readLong(),
            items = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => SearchHit_UEBACodec.instance.decode(ctx, wire).toTry.get).toList,
            cursor = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire)))
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // scope: #str
      // items: #lst[ontology.api/:#SearchHit]
      // cursor: #opt[#str]
      3
    }
  
    def baboonDomainVersion: String = FindResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = FindResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = FindResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[FindResult]] = Lazy(FindResult_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[FindResult]] = cachedLazyInstance
    override def instance: BaboonBinCodec[FindResult] = LazyInstance.value
  }
}