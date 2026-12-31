import scala.util.Try
import io.circe.Decoder.{decodeList, decodeString, decodeUUID}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream
import java.util.UUID

package chronicle.api {
  final case class SearchScope(
    sessionIds: List[UUID],
    producerSessionIds: List[String]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = SearchScope.baboonDomainVersion
    override def baboonDomainIdentifier: String = SearchScope.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = SearchScope.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = SearchScope.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = SearchScope.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = SearchScope.baboonMinReaderVersions
  }
  
  object SearchScope {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#SearchScope"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[SearchScope] = SearchScope_JsonCodec.instance
    def codecUeba: BaboonBinCodec[SearchScope] = SearchScope_UEBACodec.instance
  }
  
  object SearchScope_JsonCodec extends BaboonJsonCodec.BaseGenerated[SearchScope, BaboonJsonCodec[SearchScope]] {
    def encode(ctx: BaboonCodecContext, value: SearchScope): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "sessionIds" -> Json.fromValues(value.sessionIds.map(e => Json.fromString(e.toString()))),
        "producerSessionIds" -> Json.fromValues(value.producerSessionIds.map(e => Json.fromString(e)))
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, SearchScope] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            sessionIds <- getField(jsonObject, "sessionIds").flatMap(v => decodeList(decodeUUID)(v.hcursor))
            producerSessionIds <- getField(jsonObject, "producerSessionIds").flatMap(v => decodeList(decodeString)(v.hcursor))
          } yield SearchScope(sessionIds,producerSessionIds)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to SearchScope: object expected"))
      }
    }
  
    def baboonDomainVersion: String = SearchScope.baboonDomainVersion
    
    def baboonDomainIdentifier: String = SearchScope.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = SearchScope.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[SearchScope]] = Lazy(SearchScope_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[SearchScope]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[SearchScope] = LazyInstance.value
  }
  
  
  object SearchScope_UEBACodec extends BaboonBinCodec.BaseGenerated[SearchScope, BaboonBinCodec[SearchScope]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: SearchScope): Unit = {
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
              // sessionIds: #lst[#uid]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.sessionIds.size)
              value.sessionIds.foreach {
                i =>
                  BaboonBinTools.writeUid(fakeWriter, i)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // producerSessionIds: #lst[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.producerSessionIds.size)
              value.producerSessionIds.foreach {
                i =>
                  BaboonBinTools.writeString(fakeWriter, i)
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
        writer.writeInt(value.sessionIds.size)
        value.sessionIds.foreach {
          i =>
            BaboonBinTools.writeUid(writer, i)
        }
        writer.writeInt(value.producerSessionIds.size)
        value.producerSessionIds.foreach {
          i =>
            BaboonBinTools.writeString(writer, i)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, SearchScope] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          SearchScope(
            sessionIds = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => BaboonBinTools.readUid(wire)).toList,
            producerSessionIds = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => _root_.ponygirls.wire.Ueba.string(wire)).toList
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // sessionIds: #lst[#uid]
      // producerSessionIds: #lst[#str]
      2
    }
  
    def baboonDomainVersion: String = SearchScope.baboonDomainVersion
    
    def baboonDomainIdentifier: String = SearchScope.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = SearchScope.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[SearchScope]] = Lazy(SearchScope_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[SearchScope]] = cachedLazyInstance
    override def instance: BaboonBinCodec[SearchScope] = LazyInstance.value
  }
}