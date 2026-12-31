import scala.util.Try
import io.circe.Decoder.decodeList
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package chronicle.api {
  final case class SessionResult(
    session: SessionInfo,
    chunks: List[Chunk]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = SessionResult.baboonDomainVersion
    override def baboonDomainIdentifier: String = SessionResult.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = SessionResult.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = SessionResult.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = SessionResult.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = SessionResult.baboonMinReaderVersions
  }
  
  object SessionResult {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#SessionResult"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[SessionResult] = SessionResult_JsonCodec.instance
    def codecUeba: BaboonBinCodec[SessionResult] = SessionResult_UEBACodec.instance
  }
  
  object SessionResult_JsonCodec extends BaboonJsonCodec.BaseGenerated[SessionResult, BaboonJsonCodec[SessionResult]] {
    def encode(ctx: BaboonCodecContext, value: SessionResult): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "session" -> SessionInfo_JsonCodec.instance.encode(ctx, value.session),
        "chunks" -> Json.fromValues(value.chunks.map(e => Chunk_JsonCodec.instance.encode(ctx, e)))
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, SessionResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            session <- getField(jsonObject, "session").flatMap(v => SessionInfo_JsonCodec.circeDecoder(v.hcursor))
            chunks <- getField(jsonObject, "chunks").flatMap(v => decodeList(Chunk_JsonCodec.circeDecoder)(v.hcursor))
          } yield SessionResult(session,chunks)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to SessionResult: object expected"))
      }
    }
  
    def baboonDomainVersion: String = SessionResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = SessionResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = SessionResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[SessionResult]] = Lazy(SessionResult_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[SessionResult]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[SessionResult] = LazyInstance.value
  }
  
  
  object SessionResult_UEBACodec extends BaboonBinCodec.BaseGenerated[SessionResult, BaboonBinCodec[SessionResult]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: SessionResult): Unit = {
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
              // session: chronicle.api/:#SessionInfo
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              SessionInfo_UEBACodec.instance.encode(ctx, fakeWriter, value.session)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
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
        SessionInfo_UEBACodec.instance.encode(ctx, writer, value.session)
        writer.writeInt(value.chunks.size)
        value.chunks.foreach {
          i =>
            Chunk_UEBACodec.instance.encode(ctx, writer, i)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, SessionResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          SessionResult(
            session = SessionInfo_UEBACodec.instance.decode(ctx, wire).toTry.get,
            chunks = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => Chunk_UEBACodec.instance.decode(ctx, wire).toTry.get).toList
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // session: chronicle.api/:#SessionInfo
      // chunks: #lst[chronicle.api/:#Chunk]
      2
    }
  
    def baboonDomainVersion: String = SessionResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = SessionResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = SessionResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[SessionResult]] = Lazy(SessionResult_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[SessionResult]] = cachedLazyInstance
    override def instance: BaboonBinCodec[SessionResult] = LazyInstance.value
  }
}