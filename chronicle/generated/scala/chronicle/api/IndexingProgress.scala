import scala.util.Try
import io.circe.Decoder.{decodeList, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package chronicle.api {
  final case class IndexingProgress(
    owner: String,
    sessions: IndexingSessions,
    annotation: IndexingAnnotation,
    tagging: IndexingTagging,
    embedding: IndexingEmbedding,
    failures: List[IndexingFailureGroup]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = IndexingProgress.baboonDomainVersion
    override def baboonDomainIdentifier: String = IndexingProgress.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = IndexingProgress.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = IndexingProgress.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = IndexingProgress.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = IndexingProgress.baboonMinReaderVersions
  }
  
  object IndexingProgress {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#IndexingProgress"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[IndexingProgress] = IndexingProgress_JsonCodec.instance
    def codecUeba: BaboonBinCodec[IndexingProgress] = IndexingProgress_UEBACodec.instance
  }
  
  object IndexingProgress_JsonCodec extends BaboonJsonCodec.BaseGenerated[IndexingProgress, BaboonJsonCodec[IndexingProgress]] {
    def encode(ctx: BaboonCodecContext, value: IndexingProgress): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "owner" -> Json.fromString(value.owner),
        "sessions" -> IndexingSessions_JsonCodec.instance.encode(ctx, value.sessions),
        "annotation" -> IndexingAnnotation_JsonCodec.instance.encode(ctx, value.annotation),
        "tagging" -> IndexingTagging_JsonCodec.instance.encode(ctx, value.tagging),
        "embedding" -> IndexingEmbedding_JsonCodec.instance.encode(ctx, value.embedding),
        "failures" -> Json.fromValues(value.failures.map(e => IndexingFailureGroup_JsonCodec.instance.encode(ctx, e)))
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, IndexingProgress] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            owner <- getField(jsonObject, "owner").flatMap(v => decodeString(v.hcursor))
            sessions <- getField(jsonObject, "sessions").flatMap(v => IndexingSessions_JsonCodec.circeDecoder(v.hcursor))
            annotation <- getField(jsonObject, "annotation").flatMap(v => IndexingAnnotation_JsonCodec.circeDecoder(v.hcursor))
            tagging <- getField(jsonObject, "tagging").flatMap(v => IndexingTagging_JsonCodec.circeDecoder(v.hcursor))
            embedding <- getField(jsonObject, "embedding").flatMap(v => IndexingEmbedding_JsonCodec.circeDecoder(v.hcursor))
            failures <- getField(jsonObject, "failures").flatMap(v => decodeList(IndexingFailureGroup_JsonCodec.circeDecoder)(v.hcursor))
          } yield IndexingProgress(owner,sessions,annotation,tagging,embedding,failures)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to IndexingProgress: object expected"))
      }
    }
  
    def baboonDomainVersion: String = IndexingProgress.baboonDomainVersion
    
    def baboonDomainIdentifier: String = IndexingProgress.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = IndexingProgress.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[IndexingProgress]] = Lazy(IndexingProgress_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[IndexingProgress]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[IndexingProgress] = LazyInstance.value
  }
  
  
  object IndexingProgress_UEBACodec extends BaboonBinCodec.BaseGenerated[IndexingProgress, BaboonBinCodec[IndexingProgress]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: IndexingProgress): Unit = {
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
              // owner: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.owner)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // sessions: chronicle.api/:#IndexingSessions
              val before = writeMemoryStream.size()
              IndexingSessions_UEBACodec.instance.encode(ctx, fakeWriter, value.sessions)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 65, "Invalid UEBA field length: " + length)
            }
            {
              // annotation: chronicle.api/:#IndexingAnnotation
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              IndexingAnnotation_UEBACodec.instance.encode(ctx, fakeWriter, value.annotation)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // tagging: chronicle.api/:#IndexingTagging
              val before = writeMemoryStream.size()
              IndexingTagging_UEBACodec.instance.encode(ctx, fakeWriter, value.tagging)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 25, "Invalid UEBA field length: " + length)
            }
            {
              // embedding: chronicle.api/:#IndexingEmbedding
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              IndexingEmbedding_UEBACodec.instance.encode(ctx, fakeWriter, value.embedding)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // failures: #lst[chronicle.api/:#IndexingFailureGroup]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.failures.size)
              value.failures.foreach {
                i =>
                  IndexingFailureGroup_UEBACodec.instance.encode(ctx, fakeWriter, i)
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
        BaboonBinTools.writeString(writer, value.owner)
        IndexingSessions_UEBACodec.instance.encode(ctx, writer, value.sessions)
        IndexingAnnotation_UEBACodec.instance.encode(ctx, writer, value.annotation)
        IndexingTagging_UEBACodec.instance.encode(ctx, writer, value.tagging)
        IndexingEmbedding_UEBACodec.instance.encode(ctx, writer, value.embedding)
        writer.writeInt(value.failures.size)
        value.failures.foreach {
          i =>
            IndexingFailureGroup_UEBACodec.instance.encode(ctx, writer, i)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, IndexingProgress] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          IndexingProgress(
            owner = _root_.ponygirls.wire.Ueba.string(wire),
            sessions = IndexingSessions_UEBACodec.instance.decode(ctx, wire).toTry.get,
            annotation = IndexingAnnotation_UEBACodec.instance.decode(ctx, wire).toTry.get,
            tagging = IndexingTagging_UEBACodec.instance.decode(ctx, wire).toTry.get,
            embedding = IndexingEmbedding_UEBACodec.instance.decode(ctx, wire).toTry.get,
            failures = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => IndexingFailureGroup_UEBACodec.instance.decode(ctx, wire).toTry.get).toList
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // owner: #str
      // annotation: chronicle.api/:#IndexingAnnotation
      // embedding: chronicle.api/:#IndexingEmbedding
      // failures: #lst[chronicle.api/:#IndexingFailureGroup]
      4
    }
  
    def baboonDomainVersion: String = IndexingProgress.baboonDomainVersion
    
    def baboonDomainIdentifier: String = IndexingProgress.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = IndexingProgress.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[IndexingProgress]] = Lazy(IndexingProgress_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[IndexingProgress]] = cachedLazyInstance
    override def instance: BaboonBinCodec[IndexingProgress] = LazyInstance.value
  }
}