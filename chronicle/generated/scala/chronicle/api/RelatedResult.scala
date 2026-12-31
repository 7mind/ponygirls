import scala.util.Try
import io.circe.Decoder.decodeList
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package chronicle.api {
  final case class RelatedResult(
    sessions: List[SearchHit]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = RelatedResult.baboonDomainVersion
    override def baboonDomainIdentifier: String = RelatedResult.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = RelatedResult.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = RelatedResult.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = RelatedResult.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = RelatedResult.baboonMinReaderVersions
  }
  
  object RelatedResult {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#RelatedResult"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[RelatedResult] = RelatedResult_JsonCodec.instance
    def codecUeba: BaboonBinCodec[RelatedResult] = RelatedResult_UEBACodec.instance
  }
  
  object RelatedResult_JsonCodec extends BaboonJsonCodec.BaseGenerated[RelatedResult, BaboonJsonCodec[RelatedResult]] {
    def encode(ctx: BaboonCodecContext, value: RelatedResult): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "sessions" -> Json.fromValues(value.sessions.map(e => SearchHit_JsonCodec.instance.encode(ctx, e)))
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, RelatedResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            sessions <- getField(jsonObject, "sessions").flatMap(v => decodeList(SearchHit_JsonCodec.circeDecoder)(v.hcursor))
          } yield RelatedResult(sessions)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to RelatedResult: object expected"))
      }
    }
  
    def baboonDomainVersion: String = RelatedResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = RelatedResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = RelatedResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[RelatedResult]] = Lazy(RelatedResult_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[RelatedResult]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[RelatedResult] = LazyInstance.value
  }
  
  
  object RelatedResult_UEBACodec extends BaboonBinCodec.BaseGenerated[RelatedResult, BaboonBinCodec[RelatedResult]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: RelatedResult): Unit = {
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
              // sessions: #lst[chronicle.api/:#SearchHit]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.sessions.size)
              value.sessions.foreach {
                i =>
                  SearchHit_UEBACodec.instance.encode(ctx, fakeWriter, i)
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
        writer.writeInt(value.sessions.size)
        value.sessions.foreach {
          i =>
            SearchHit_UEBACodec.instance.encode(ctx, writer, i)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, RelatedResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          RelatedResult(
            sessions = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => SearchHit_UEBACodec.instance.decode(ctx, wire).toTry.get).toList
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // sessions: #lst[chronicle.api/:#SearchHit]
      1
    }
  
    def baboonDomainVersion: String = RelatedResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = RelatedResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = RelatedResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[RelatedResult]] = Lazy(RelatedResult_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[RelatedResult]] = cachedLazyInstance
    override def instance: BaboonBinCodec[RelatedResult] = LazyInstance.value
  }
}