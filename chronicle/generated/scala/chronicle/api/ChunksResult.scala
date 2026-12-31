import scala.util.Try
import io.circe.Decoder.decodeList
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package chronicle.api {
  final case class ChunksResult(
    chunks: List[Chunk],
    total: Int,
    offset: Int,
    view: ContentView
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = ChunksResult.baboonDomainVersion
    override def baboonDomainIdentifier: String = ChunksResult.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = ChunksResult.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = ChunksResult.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = ChunksResult.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = ChunksResult.baboonMinReaderVersions
  }
  
  object ChunksResult {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#ChunksResult"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[ChunksResult] = ChunksResult_JsonCodec.instance
    def codecUeba: BaboonBinCodec[ChunksResult] = ChunksResult_UEBACodec.instance
  }
  
  object ChunksResult_JsonCodec extends BaboonJsonCodec.BaseGenerated[ChunksResult, BaboonJsonCodec[ChunksResult]] {
    def encode(ctx: BaboonCodecContext, value: ChunksResult): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "chunks" -> Json.fromValues(value.chunks.map(e => Chunk_JsonCodec.instance.encode(ctx, e))),
        "total" -> Json.fromInt(value.total),
        "offset" -> Json.fromInt(value.offset),
        "view" -> ContentView_JsonCodec.instance.encode(ctx, value.view)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ChunksResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            chunks <- getField(jsonObject, "chunks").flatMap(v => decodeList(Chunk_JsonCodec.circeDecoder)(v.hcursor))
            total <- getField(jsonObject, "total").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            offset <- getField(jsonObject, "offset").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            view <- getField(jsonObject, "view").flatMap(v => ContentView_JsonCodec.circeDecoder(v.hcursor))
          } yield ChunksResult(chunks,total,offset,view)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to ChunksResult: object expected"))
      }
    }
  
    def baboonDomainVersion: String = ChunksResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ChunksResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ChunksResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ChunksResult]] = Lazy(ChunksResult_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[ChunksResult]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[ChunksResult] = LazyInstance.value
  }
  
  
  object ChunksResult_UEBACodec extends BaboonBinCodec.BaseGenerated[ChunksResult, BaboonBinCodec[ChunksResult]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ChunksResult): Unit = {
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
              // chunks: #lst[chronicle.api/:#Chunk]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.chunks.size)
              value.chunks.foreach {
                i =>
                  Chunk_UEBACodec.instance.encode(ctx, fakeWriter, i)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // total: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.total)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // offset: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.offset)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // view: chronicle.api/:#ContentView
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              ContentView_UEBACodec.instance.encode(ctx, fakeWriter, value.view)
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
        writer.writeInt(value.chunks.size)
        value.chunks.foreach {
          i =>
            Chunk_UEBACodec.instance.encode(ctx, writer, i)
        }
        writer.writeInt(value.total)
        writer.writeInt(value.offset)
        ContentView_UEBACodec.instance.encode(ctx, writer, value.view)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ChunksResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          ChunksResult(
            chunks = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => Chunk_UEBACodec.instance.decode(ctx, wire).toTry.get).toList,
            total = wire.readInt(),
            offset = wire.readInt(),
            view = ContentView_UEBACodec.instance.decode(ctx, wire).toTry.get
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // chunks: #lst[chronicle.api/:#Chunk]
      // view: chronicle.api/:#ContentView
      2
    }
  
    def baboonDomainVersion: String = ChunksResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ChunksResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ChunksResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ChunksResult]] = Lazy(ChunksResult_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[ChunksResult]] = cachedLazyInstance
    override def instance: BaboonBinCodec[ChunksResult] = LazyInstance.value
  }
}