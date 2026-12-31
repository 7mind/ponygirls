import scala.util.Try
import io.circe.Decoder.{decodeList, decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package manure.api {
  final case class SearchFilter(
    visibility: Option[Visibility],
    kind: Option[ArtifactKind],
    createdByUser: Option[String],
    tags: List[String],
    hostname: Option[String],
    projectPath: Option[String]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = SearchFilter.baboonDomainVersion
    override def baboonDomainIdentifier: String = SearchFilter.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = SearchFilter.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = SearchFilter.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = SearchFilter.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = SearchFilter.baboonMinReaderVersions
  }
  
  object SearchFilter {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "manure.api"
    def baboonTypeIdentifier: String = "manure.api/:#SearchFilter"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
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
        "visibility" -> value.visibility.map(v => Visibility_JsonCodec.instance.encode(ctx, v)).getOrElse(Json.Null),
        "kind" -> value.kind.map(v => ArtifactKind_JsonCodec.instance.encode(ctx, v)).getOrElse(Json.Null),
        "createdByUser" -> value.createdByUser.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "tags" -> Json.fromValues(value.tags.map(e => Json.fromString(e))),
        "hostname" -> value.hostname.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "projectPath" -> value.projectPath.map(v => Json.fromString(v)).getOrElse(Json.Null)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, SearchFilter] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            visibility <- getField(jsonObject, "visibility").flatMap(v => decodeOption(Visibility_JsonCodec.circeDecoder)(v.hcursor))
            kind <- getField(jsonObject, "kind").flatMap(v => decodeOption(ArtifactKind_JsonCodec.circeDecoder)(v.hcursor))
            createdByUser <- getField(jsonObject, "createdByUser").flatMap(v => decodeOption(decodeString)(v.hcursor))
            tags <- getField(jsonObject, "tags").flatMap(v => decodeList(decodeString)(v.hcursor))
            hostname <- getField(jsonObject, "hostname").flatMap(v => decodeOption(decodeString)(v.hcursor))
            projectPath <- getField(jsonObject, "projectPath").flatMap(v => decodeOption(decodeString)(v.hcursor))
          } yield SearchFilter(visibility,kind,createdByUser,tags,hostname,projectPath)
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
              // visibility: #opt[manure.api/:#Visibility]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.visibility.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                Visibility_UEBACodec.instance.encode(ctx, fakeWriter, value.visibility.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(Set(2, 1).contains(length), "Invalid UEBA field length: " + length)
            }
            {
              // kind: #opt[manure.api/:#ArtifactKind]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.kind.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                ArtifactKind_UEBACodec.instance.encode(ctx, fakeWriter, value.kind.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(Set(2, 1).contains(length), "Invalid UEBA field length: " + length)
            }
            {
              // createdByUser: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.createdByUser.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.createdByUser.get)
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
            {
              // hostname: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.hostname.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.hostname.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // projectPath: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.projectPath.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.projectPath.get)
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
        if (value.visibility.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          Visibility_UEBACodec.instance.encode(ctx, writer, value.visibility.get)
        }
        if (value.kind.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          ArtifactKind_UEBACodec.instance.encode(ctx, writer, value.kind.get)
        }
        if (value.createdByUser.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.createdByUser.get)
        }
        writer.writeInt(value.tags.size)
        value.tags.foreach {
          i =>
            BaboonBinTools.writeString(writer, i)
        }
        if (value.hostname.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.hostname.get)
        }
        if (value.projectPath.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.projectPath.get)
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
            visibility = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(Visibility_UEBACodec.instance.decode(ctx, wire).toTry.get)),
            kind = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(ArtifactKind_UEBACodec.instance.decode(ctx, wire).toTry.get)),
            createdByUser = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            tags = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => _root_.ponygirls.wire.Ueba.string(wire)).toList,
            hostname = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            projectPath = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire)))
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // visibility: #opt[manure.api/:#Visibility]
      // kind: #opt[manure.api/:#ArtifactKind]
      // createdByUser: #opt[#str]
      // tags: #lst[#str]
      // hostname: #opt[#str]
      // projectPath: #opt[#str]
      6
    }
  
    def baboonDomainVersion: String = SearchFilter.baboonDomainVersion
    
    def baboonDomainIdentifier: String = SearchFilter.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = SearchFilter.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[SearchFilter]] = Lazy(SearchFilter_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[SearchFilter]] = cachedLazyInstance
    override def instance: BaboonBinCodec[SearchFilter] = LazyInstance.value
  }
}