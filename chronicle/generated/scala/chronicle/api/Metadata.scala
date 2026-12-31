import scala.util.Try
import io.circe.Decoder.{decodeList, decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package chronicle.api {
  final case class Metadata(
    title: String,
    project: Option[String],
    workdir: Option[String],
    gitRemote: Option[String],
    gitBranch: Option[String],
    gitCommit: Option[String],
    producer: String,
    model: Option[String],
    startedAt: Option[String],
    endedAt: Option[String],
    tags: List[String]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = Metadata.baboonDomainVersion
    override def baboonDomainIdentifier: String = Metadata.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = Metadata.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = Metadata.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = Metadata.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = Metadata.baboonMinReaderVersions
  }
  
  object Metadata {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#Metadata"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[Metadata] = Metadata_JsonCodec.instance
    def codecUeba: BaboonBinCodec[Metadata] = Metadata_UEBACodec.instance
  }
  
  object Metadata_JsonCodec extends BaboonJsonCodec.BaseGenerated[Metadata, BaboonJsonCodec[Metadata]] {
    def encode(ctx: BaboonCodecContext, value: Metadata): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "title" -> Json.fromString(value.title),
        "project" -> value.project.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "workdir" -> value.workdir.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "gitRemote" -> value.gitRemote.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "gitBranch" -> value.gitBranch.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "gitCommit" -> value.gitCommit.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "producer" -> Json.fromString(value.producer),
        "model" -> value.model.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "startedAt" -> value.startedAt.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "endedAt" -> value.endedAt.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "tags" -> Json.fromValues(value.tags.map(e => Json.fromString(e)))
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Metadata] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            title <- getField(jsonObject, "title").flatMap(v => decodeString(v.hcursor))
            project <- getField(jsonObject, "project").flatMap(v => decodeOption(decodeString)(v.hcursor))
            workdir <- getField(jsonObject, "workdir").flatMap(v => decodeOption(decodeString)(v.hcursor))
            gitRemote <- getField(jsonObject, "gitRemote").flatMap(v => decodeOption(decodeString)(v.hcursor))
            gitBranch <- getField(jsonObject, "gitBranch").flatMap(v => decodeOption(decodeString)(v.hcursor))
            gitCommit <- getField(jsonObject, "gitCommit").flatMap(v => decodeOption(decodeString)(v.hcursor))
            producer <- getField(jsonObject, "producer").flatMap(v => decodeString(v.hcursor))
            model <- getField(jsonObject, "model").flatMap(v => decodeOption(decodeString)(v.hcursor))
            startedAt <- getField(jsonObject, "startedAt").flatMap(v => decodeOption(decodeString)(v.hcursor))
            endedAt <- getField(jsonObject, "endedAt").flatMap(v => decodeOption(decodeString)(v.hcursor))
            tags <- getField(jsonObject, "tags").flatMap(v => decodeList(decodeString)(v.hcursor))
          } yield Metadata(title,project,workdir,gitRemote,gitBranch,gitCommit,producer,model,startedAt,endedAt,tags)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to Metadata: object expected"))
      }
    }
  
    def baboonDomainVersion: String = Metadata.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Metadata.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Metadata.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Metadata]] = Lazy(Metadata_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[Metadata]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[Metadata] = LazyInstance.value
  }
  
  
  object Metadata_UEBACodec extends BaboonBinCodec.BaseGenerated[Metadata, BaboonBinCodec[Metadata]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Metadata): Unit = {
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
              // title: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.title)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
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
              // workdir: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.workdir.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.workdir.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // gitRemote: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.gitRemote.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.gitRemote.get)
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
              // gitCommit: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.gitCommit.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.gitCommit.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // producer: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.producer)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // model: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.model.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.model.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // startedAt: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.startedAt.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.startedAt.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // endedAt: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.endedAt.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.endedAt.get)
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
        BaboonBinTools.writeString(writer, value.title)
        if (value.project.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.project.get)
        }
        if (value.workdir.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.workdir.get)
        }
        if (value.gitRemote.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.gitRemote.get)
        }
        if (value.gitBranch.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.gitBranch.get)
        }
        if (value.gitCommit.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.gitCommit.get)
        }
        BaboonBinTools.writeString(writer, value.producer)
        if (value.model.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.model.get)
        }
        if (value.startedAt.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.startedAt.get)
        }
        if (value.endedAt.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.endedAt.get)
        }
        writer.writeInt(value.tags.size)
        value.tags.foreach {
          i =>
            BaboonBinTools.writeString(writer, i)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Metadata] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          Metadata(
            title = _root_.ponygirls.wire.Ueba.string(wire),
            project = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            workdir = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            gitRemote = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            gitBranch = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            gitCommit = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            producer = _root_.ponygirls.wire.Ueba.string(wire),
            model = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            startedAt = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            endedAt = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            tags = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => _root_.ponygirls.wire.Ueba.string(wire)).toList
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // title: #str
      // project: #opt[#str]
      // workdir: #opt[#str]
      // gitRemote: #opt[#str]
      // gitBranch: #opt[#str]
      // gitCommit: #opt[#str]
      // producer: #str
      // model: #opt[#str]
      // startedAt: #opt[#str]
      // endedAt: #opt[#str]
      // tags: #lst[#str]
      11
    }
  
    def baboonDomainVersion: String = Metadata.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Metadata.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Metadata.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Metadata]] = Lazy(Metadata_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[Metadata]] = cachedLazyInstance
    override def instance: BaboonBinCodec[Metadata] = LazyInstance.value
  }
}