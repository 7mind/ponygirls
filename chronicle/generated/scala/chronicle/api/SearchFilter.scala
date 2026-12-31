import scala.util.Try
import io.circe.Decoder.{decodeList, decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package chronicle.api {
  final case class SearchFilter(
    project: Option[String],
    gitBranch: Option[String],
    after: Option[String],
    before: Option[String],
    tags: List[String]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = SearchFilter.baboonDomainVersion
    override def baboonDomainIdentifier: String = SearchFilter.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = SearchFilter.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = SearchFilter.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = SearchFilter.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = SearchFilter.baboonMinReaderVersions
  }
  
  object SearchFilter {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#SearchFilter"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[SearchFilter] = SearchFilter_JsonCodec.instance
    def codecUeba: BaboonBinCodec[SearchFilter] = SearchFilter_UEBACodec.instance
  }
  
  object SearchFilter_JsonCodec extends BaboonJsonCodec.BaseGenerated[SearchFilter, BaboonJsonCodec[SearchFilter]] {
    def encode(ctx: BaboonCodecContext, value: SearchFilter): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "project" -> value.project.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "gitBranch" -> value.gitBranch.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "after" -> value.after.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "before" -> value.before.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "tags" -> Json.fromValues(value.tags.map(e => Json.fromString(e)))
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, SearchFilter] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            project <- getField(jsonObject, "project").flatMap(v => decodeOption(decodeString)(v.hcursor))
            gitBranch <- getField(jsonObject, "gitBranch").flatMap(v => decodeOption(decodeString)(v.hcursor))
            after <- getField(jsonObject, "after").flatMap(v => decodeOption(decodeString)(v.hcursor))
            before <- getField(jsonObject, "before").flatMap(v => decodeOption(decodeString)(v.hcursor))
            tags <- getField(jsonObject, "tags").flatMap(v => decodeList(decodeString)(v.hcursor))
          } yield SearchFilter(project,gitBranch,after,before,tags)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to SearchFilter: object expected"))
      }
    }
  
    def baboonDomainVersion: String = SearchFilter.baboonDomainVersion
    
    def baboonDomainIdentifier: String = SearchFilter.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = SearchFilter.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[SearchFilter]] = Lazy(SearchFilter_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[SearchFilter]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[SearchFilter] = LazyInstance.value
  }
  
  
  object SearchFilter_UEBACodec extends BaboonBinCodec.BaseGenerated[SearchFilter, BaboonBinCodec[SearchFilter]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: SearchFilter): Unit = {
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
              // project: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.project.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.project.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // gitBranch: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.gitBranch.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.gitBranch.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // after: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.after.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.after.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // before: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.before.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.before.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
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
        if (value.project.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.project.get)
        }
        if (value.gitBranch.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.gitBranch.get)
        }
        if (value.after.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.after.get)
        }
        if (value.before.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.before.get)
        }
        writer.writeInt(value.tags.size)
        value.tags.foreach {
          i =>
            BaboonBinTools.writeString(writer, i)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, SearchFilter] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          SearchFilter(
            project = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            gitBranch = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            after = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            before = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            tags = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => _root_.ponygirls.wire.Ueba.string(wire)).toList
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // project: #opt[#str]
      // gitBranch: #opt[#str]
      // after: #opt[#str]
      // before: #opt[#str]
      // tags: #lst[#str]
      5
    }
  
    def baboonDomainVersion: String = SearchFilter.baboonDomainVersion
    
    def baboonDomainIdentifier: String = SearchFilter.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = SearchFilter.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[SearchFilter]] = Lazy(SearchFilter_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[SearchFilter]] = cachedLazyInstance
    override def instance: BaboonBinCodec[SearchFilter] = LazyInstance.value
  }
}