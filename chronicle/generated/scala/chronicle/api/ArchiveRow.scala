import scala.util.Try
import io.circe.Decoder.{decodeList, decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package chronicle.api {
  final case class ArchiveRow(
    head: SessionInfo,
    publishedView: Option[ContentView],
    matchedView: Option[ContentView],
    lastTimestamp: Option[String],
    messageCount: Int,
    tags: List[String],
    headJob: Option[JobInfo],
    publishedFormat: Option[PassageFormat]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = ArchiveRow.baboonDomainVersion
    override def baboonDomainIdentifier: String = ArchiveRow.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = ArchiveRow.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = ArchiveRow.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = ArchiveRow.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = ArchiveRow.baboonMinReaderVersions
  }
  
  object ArchiveRow {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#ArchiveRow"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[ArchiveRow] = ArchiveRow_JsonCodec.instance
    def codecUeba: BaboonBinCodec[ArchiveRow] = ArchiveRow_UEBACodec.instance
  }
  
  object ArchiveRow_JsonCodec extends BaboonJsonCodec.BaseGenerated[ArchiveRow, BaboonJsonCodec[ArchiveRow]] {
    def encode(ctx: BaboonCodecContext, value: ArchiveRow): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "head" -> SessionInfo_JsonCodec.instance.encode(ctx, value.head),
        "publishedView" -> value.publishedView.map(v => ContentView_JsonCodec.instance.encode(ctx, v)).getOrElse(Json.Null),
        "matchedView" -> value.matchedView.map(v => ContentView_JsonCodec.instance.encode(ctx, v)).getOrElse(Json.Null),
        "lastTimestamp" -> value.lastTimestamp.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "messageCount" -> Json.fromInt(value.messageCount),
        "tags" -> Json.fromValues(value.tags.map(e => Json.fromString(e))),
        "headJob" -> value.headJob.map(v => JobInfo_JsonCodec.instance.encode(ctx, v)).getOrElse(Json.Null),
        "publishedFormat" -> value.publishedFormat.map(v => PassageFormat_JsonCodec.instance.encode(ctx, v)).getOrElse(Json.Null)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ArchiveRow] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            head <- getField(jsonObject, "head").flatMap(v => SessionInfo_JsonCodec.circeDecoder(v.hcursor))
            publishedView <- getField(jsonObject, "publishedView").flatMap(v => decodeOption(ContentView_JsonCodec.circeDecoder)(v.hcursor))
            matchedView <- getField(jsonObject, "matchedView").flatMap(v => decodeOption(ContentView_JsonCodec.circeDecoder)(v.hcursor))
            lastTimestamp <- getField(jsonObject, "lastTimestamp").flatMap(v => decodeOption(decodeString)(v.hcursor))
            messageCount <- getField(jsonObject, "messageCount").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            tags <- getField(jsonObject, "tags").flatMap(v => decodeList(decodeString)(v.hcursor))
            headJob <- getField(jsonObject, "headJob").flatMap(v => decodeOption(JobInfo_JsonCodec.circeDecoder)(v.hcursor))
            publishedFormat <- getField(jsonObject, "publishedFormat").flatMap(v => decodeOption(PassageFormat_JsonCodec.circeDecoder)(v.hcursor))
          } yield ArchiveRow(head,publishedView,matchedView,lastTimestamp,messageCount,tags,headJob,publishedFormat)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to ArchiveRow: object expected"))
      }
    }
  
    def baboonDomainVersion: String = ArchiveRow.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ArchiveRow.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ArchiveRow.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ArchiveRow]] = Lazy(ArchiveRow_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[ArchiveRow]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[ArchiveRow] = LazyInstance.value
  }
  
  
  object ArchiveRow_UEBACodec extends BaboonBinCodec.BaseGenerated[ArchiveRow, BaboonBinCodec[ArchiveRow]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ArchiveRow): Unit = {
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
              // head: chronicle.api/:#SessionInfo
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              SessionInfo_UEBACodec.instance.encode(ctx, fakeWriter, value.head)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // publishedView: #opt[chronicle.api/:#ContentView]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.publishedView.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                ContentView_UEBACodec.instance.encode(ctx, fakeWriter, value.publishedView.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // matchedView: #opt[chronicle.api/:#ContentView]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.matchedView.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                ContentView_UEBACodec.instance.encode(ctx, fakeWriter, value.matchedView.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // lastTimestamp: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.lastTimestamp.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.lastTimestamp.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // messageCount: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.messageCount)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // tags: #lst[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.tags.size)
              value.tags.foreach {
                i =>
                  BaboonBinTools.writeString(fakeWriter, i)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // headJob: #opt[chronicle.api/:#JobInfo]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.headJob.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                JobInfo_UEBACodec.instance.encode(ctx, fakeWriter, value.headJob.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // publishedFormat: #opt[chronicle.api/:#PassageFormat]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.publishedFormat.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                PassageFormat_UEBACodec.instance.encode(ctx, fakeWriter, value.publishedFormat.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(Set(2, 1).contains(length), "Invalid UEBA field length: " + length)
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
        SessionInfo_UEBACodec.instance.encode(ctx, writer, value.head)
        if (value.publishedView.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          ContentView_UEBACodec.instance.encode(ctx, writer, value.publishedView.get)
        }
        if (value.matchedView.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          ContentView_UEBACodec.instance.encode(ctx, writer, value.matchedView.get)
        }
        if (value.lastTimestamp.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.lastTimestamp.get)
        }
        writer.writeInt(value.messageCount)
        writer.writeInt(value.tags.size)
        value.tags.foreach {
          i =>
            BaboonBinTools.writeString(writer, i)
        }
        if (value.headJob.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          JobInfo_UEBACodec.instance.encode(ctx, writer, value.headJob.get)
        }
        if (value.publishedFormat.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          PassageFormat_UEBACodec.instance.encode(ctx, writer, value.publishedFormat.get)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ArchiveRow] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          ArchiveRow(
            head = SessionInfo_UEBACodec.instance.decode(ctx, wire).toTry.get,
            publishedView = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(ContentView_UEBACodec.instance.decode(ctx, wire).toTry.get)),
            matchedView = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(ContentView_UEBACodec.instance.decode(ctx, wire).toTry.get)),
            lastTimestamp = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            messageCount = wire.readInt(),
            tags = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => _root_.ponygirls.wire.Ueba.string(wire)).toList,
            headJob = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(JobInfo_UEBACodec.instance.decode(ctx, wire).toTry.get)),
            publishedFormat = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(PassageFormat_UEBACodec.instance.decode(ctx, wire).toTry.get))
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // head: chronicle.api/:#SessionInfo
      // publishedView: #opt[chronicle.api/:#ContentView]
      // matchedView: #opt[chronicle.api/:#ContentView]
      // lastTimestamp: #opt[#str]
      // tags: #lst[#str]
      // headJob: #opt[chronicle.api/:#JobInfo]
      // publishedFormat: #opt[chronicle.api/:#PassageFormat]
      7
    }
  
    def baboonDomainVersion: String = ArchiveRow.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ArchiveRow.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ArchiveRow.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ArchiveRow]] = Lazy(ArchiveRow_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[ArchiveRow]] = cachedLazyInstance
    override def instance: BaboonBinCodec[ArchiveRow] = LazyInstance.value
  }
}