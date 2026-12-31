import scala.util.Try
import io.circe.Decoder.{decodeBoolean, decodeOption, decodeString, decodeUUID}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream
import java.util.UUID

package chronicle.api {
  final case class SessionInfo(
    view: ContentView,
    id: UUID,
    ownerId: String,
    revision: Int,
    indexedRevision: Option[Int],
    metadata: Metadata,
    source: SourceIdentity,
    completion: Completion,
    redacted: Boolean
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = SessionInfo.baboonDomainVersion
    override def baboonDomainIdentifier: String = SessionInfo.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = SessionInfo.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = SessionInfo.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = SessionInfo.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = SessionInfo.baboonMinReaderVersions
  }
  
  object SessionInfo {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#SessionInfo"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[SessionInfo] = SessionInfo_JsonCodec.instance
    def codecUeba: BaboonBinCodec[SessionInfo] = SessionInfo_UEBACodec.instance
  }
  
  object SessionInfo_JsonCodec extends BaboonJsonCodec.BaseGenerated[SessionInfo, BaboonJsonCodec[SessionInfo]] {
    def encode(ctx: BaboonCodecContext, value: SessionInfo): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "view" -> ContentView_JsonCodec.instance.encode(ctx, value.view),
        "id" -> Json.fromString(value.id.toString()),
        "ownerId" -> Json.fromString(value.ownerId),
        "revision" -> Json.fromInt(value.revision),
        "indexedRevision" -> value.indexedRevision.map(v => Json.fromInt(v)).getOrElse(Json.Null),
        "metadata" -> Metadata_JsonCodec.instance.encode(ctx, value.metadata),
        "source" -> SourceIdentity_JsonCodec.instance.encode(ctx, value.source),
        "completion" -> Completion_JsonCodec.instance.encode(ctx, value.completion),
        "redacted" -> Json.fromBoolean(value.redacted)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, SessionInfo] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            view <- getField(jsonObject, "view").flatMap(v => ContentView_JsonCodec.circeDecoder(v.hcursor))
            id <- getField(jsonObject, "id").flatMap(v => decodeUUID(v.hcursor))
            ownerId <- getField(jsonObject, "ownerId").flatMap(v => decodeString(v.hcursor))
            revision <- getField(jsonObject, "revision").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            indexedRevision <- getField(jsonObject, "indexedRevision").flatMap(v => decodeOption(BaboonJsonCodec.decodeInt)(v.hcursor))
            metadata <- getField(jsonObject, "metadata").flatMap(v => Metadata_JsonCodec.circeDecoder(v.hcursor))
            source <- getField(jsonObject, "source").flatMap(v => SourceIdentity_JsonCodec.circeDecoder(v.hcursor))
            completion <- getField(jsonObject, "completion").flatMap(v => Completion_JsonCodec.circeDecoder(v.hcursor))
            redacted <- getField(jsonObject, "redacted").flatMap(v => decodeBoolean(v.hcursor))
          } yield SessionInfo(view,id,ownerId,revision,indexedRevision,metadata,source,completion,redacted)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to SessionInfo: object expected"))
      }
    }
  
    def baboonDomainVersion: String = SessionInfo.baboonDomainVersion
    
    def baboonDomainIdentifier: String = SessionInfo.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = SessionInfo.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[SessionInfo]] = Lazy(SessionInfo_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[SessionInfo]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[SessionInfo] = LazyInstance.value
  }
  
  
  object SessionInfo_UEBACodec extends BaboonBinCodec.BaseGenerated[SessionInfo, BaboonBinCodec[SessionInfo]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: SessionInfo): Unit = {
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
            {
              // id: #uid
              val before = writeMemoryStream.size()
              BaboonBinTools.writeUid(fakeWriter, value.id)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 16, "Invalid UEBA field length: " + length)
            }
            {
              // ownerId: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.ownerId)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // revision: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.revision)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // indexedRevision: #opt[#i32]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.indexedRevision.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                fakeWriter.writeInt(value.indexedRevision.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(Set(5, 1).contains(length), "Invalid UEBA field length: " + length)
            }
            {
              // metadata: chronicle.api/:#Metadata
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              Metadata_UEBACodec.instance.encode(ctx, fakeWriter, value.metadata)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // source: chronicle.api/:#SourceIdentity
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              SourceIdentity_UEBACodec.instance.encode(ctx, fakeWriter, value.source)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // completion: chronicle.api/:#Completion
              val before = writeMemoryStream.size()
              Completion_UEBACodec.instance.encode(ctx, fakeWriter, value.completion)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // redacted: #bit
              val before = writeMemoryStream.size()
              fakeWriter.writeBoolean(value.redacted)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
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
        ContentView_UEBACodec.instance.encode(ctx, writer, value.view)
        BaboonBinTools.writeUid(writer, value.id)
        BaboonBinTools.writeString(writer, value.ownerId)
        writer.writeInt(value.revision)
        if (value.indexedRevision.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          writer.writeInt(value.indexedRevision.get)
        }
        Metadata_UEBACodec.instance.encode(ctx, writer, value.metadata)
        SourceIdentity_UEBACodec.instance.encode(ctx, writer, value.source)
        Completion_UEBACodec.instance.encode(ctx, writer, value.completion)
        writer.writeBoolean(value.redacted)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, SessionInfo] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          SessionInfo(
            view = ContentView_UEBACodec.instance.decode(ctx, wire).toTry.get,
            id = BaboonBinTools.readUid(wire),
            ownerId = _root_.ponygirls.wire.Ueba.string(wire),
            revision = wire.readInt(),
            indexedRevision = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(wire.readInt())),
            metadata = Metadata_UEBACodec.instance.decode(ctx, wire).toTry.get,
            source = SourceIdentity_UEBACodec.instance.decode(ctx, wire).toTry.get,
            completion = Completion_UEBACodec.instance.decode(ctx, wire).toTry.get,
            redacted = _root_.ponygirls.wire.Ueba.flag(wire)
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // view: chronicle.api/:#ContentView
      // ownerId: #str
      // indexedRevision: #opt[#i32]
      // metadata: chronicle.api/:#Metadata
      // source: chronicle.api/:#SourceIdentity
      5
    }
  
    def baboonDomainVersion: String = SessionInfo.baboonDomainVersion
    
    def baboonDomainIdentifier: String = SessionInfo.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = SessionInfo.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[SessionInfo]] = Lazy(SessionInfo_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[SessionInfo]] = cachedLazyInstance
    override def instance: BaboonBinCodec[SessionInfo] = LazyInstance.value
  }
}