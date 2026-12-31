import scala.util.Try
import io.circe.Decoder.{decodeDouble, decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package haystack.api {
  final case class RetrievedSource(
    key: String,
    revision: Int,
    pointer: String,
    text: String,
    score: Double,
    generation: String,
    profile: Option[String],
    embeddingSpace: Option[String],
    policy: String,
    field: String,
    start: Option[Int],
    `end`: Option[Int]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = RetrievedSource.baboonDomainVersion
    override def baboonDomainIdentifier: String = RetrievedSource.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = RetrievedSource.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = RetrievedSource.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = RetrievedSource.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = RetrievedSource.baboonMinReaderVersions
  }
  
  object RetrievedSource {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "haystack.api"
    def baboonTypeIdentifier: String = "haystack.api/:#RetrievedSource"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[RetrievedSource] = RetrievedSource_JsonCodec.instance
    def codecUeba: BaboonBinCodec[RetrievedSource] = RetrievedSource_UEBACodec.instance
  }
  
  object RetrievedSource_JsonCodec extends BaboonJsonCodec.BaseGenerated[RetrievedSource, BaboonJsonCodec[RetrievedSource]] {
    def encode(ctx: BaboonCodecContext, value: RetrievedSource): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "key" -> Json.fromString(value.key),
        "revision" -> Json.fromInt(value.revision),
        "pointer" -> Json.fromString(value.pointer),
        "text" -> Json.fromString(value.text),
        "score" -> Json.fromDouble(value.score).get,
        "generation" -> Json.fromString(value.generation),
        "profile" -> value.profile.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "embeddingSpace" -> value.embeddingSpace.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "policy" -> Json.fromString(value.policy),
        "field" -> Json.fromString(value.field),
        "start" -> value.start.map(v => Json.fromInt(v)).getOrElse(Json.Null),
        "end" -> value.`end`.map(v => Json.fromInt(v)).getOrElse(Json.Null)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, RetrievedSource] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            key <- getField(jsonObject, "key").flatMap(v => decodeString(v.hcursor))
            revision <- getField(jsonObject, "revision").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            pointer <- getField(jsonObject, "pointer").flatMap(v => decodeString(v.hcursor))
            text <- getField(jsonObject, "text").flatMap(v => decodeString(v.hcursor))
            score <- getField(jsonObject, "score").flatMap(v => decodeDouble(v.hcursor))
            generation <- getField(jsonObject, "generation").flatMap(v => decodeString(v.hcursor))
            profile <- getField(jsonObject, "profile").flatMap(v => decodeOption(decodeString)(v.hcursor))
            embeddingSpace <- getField(jsonObject, "embeddingSpace").flatMap(v => decodeOption(decodeString)(v.hcursor))
            policy <- getField(jsonObject, "policy").flatMap(v => decodeString(v.hcursor))
            field <- getField(jsonObject, "field").flatMap(v => decodeString(v.hcursor))
            start <- getField(jsonObject, "start").flatMap(v => decodeOption(BaboonJsonCodec.decodeInt)(v.hcursor))
            `end` <- getField(jsonObject, "end").flatMap(v => decodeOption(BaboonJsonCodec.decodeInt)(v.hcursor))
          } yield RetrievedSource(key,revision,pointer,text,score,generation,profile,embeddingSpace,policy,field,start,`end`)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to RetrievedSource: object expected"))
      }
    }
  
    def baboonDomainVersion: String = RetrievedSource.baboonDomainVersion
    
    def baboonDomainIdentifier: String = RetrievedSource.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = RetrievedSource.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[RetrievedSource]] = Lazy(RetrievedSource_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[RetrievedSource]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[RetrievedSource] = LazyInstance.value
  }
  
  
  object RetrievedSource_UEBACodec extends BaboonBinCodec.BaseGenerated[RetrievedSource, BaboonBinCodec[RetrievedSource]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: RetrievedSource): Unit = {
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
              // key: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.key)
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
              // pointer: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.pointer)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // text: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.text)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // score: #f64
              val before = writeMemoryStream.size()
              fakeWriter.writeDouble(value.score)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // generation: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.generation)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // profile: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.profile.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.profile.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // embeddingSpace: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.embeddingSpace.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.embeddingSpace.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // policy: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.policy)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // field: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.field)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // start: #opt[#i32]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.start.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                fakeWriter.writeInt(value.start.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(Set(5, 1).contains(length), "Invalid UEBA field length: " + length)
            }
            {
              // end: #opt[#i32]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.`end`.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                fakeWriter.writeInt(value.`end`.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(Set(5, 1).contains(length), "Invalid UEBA field length: " + length)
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
        BaboonBinTools.writeString(writer, value.key)
        writer.writeInt(value.revision)
        BaboonBinTools.writeString(writer, value.pointer)
        BaboonBinTools.writeString(writer, value.text)
        writer.writeDouble(value.score)
        BaboonBinTools.writeString(writer, value.generation)
        if (value.profile.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.profile.get)
        }
        if (value.embeddingSpace.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.embeddingSpace.get)
        }
        BaboonBinTools.writeString(writer, value.policy)
        BaboonBinTools.writeString(writer, value.field)
        if (value.start.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          writer.writeInt(value.start.get)
        }
        if (value.`end`.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          writer.writeInt(value.`end`.get)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, RetrievedSource] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          RetrievedSource(
            key = _root_.ponygirls.wire.Ueba.string(wire),
            revision = wire.readInt(),
            pointer = _root_.ponygirls.wire.Ueba.string(wire),
            text = _root_.ponygirls.wire.Ueba.string(wire),
            score = wire.readDouble(),
            generation = _root_.ponygirls.wire.Ueba.string(wire),
            profile = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            embeddingSpace = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            policy = _root_.ponygirls.wire.Ueba.string(wire),
            field = _root_.ponygirls.wire.Ueba.string(wire),
            start = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(wire.readInt())),
            `end` = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(wire.readInt()))
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // key: #str
      // pointer: #str
      // text: #str
      // generation: #str
      // profile: #opt[#str]
      // embeddingSpace: #opt[#str]
      // policy: #str
      // field: #str
      // start: #opt[#i32]
      // end: #opt[#i32]
      10
    }
  
    def baboonDomainVersion: String = RetrievedSource.baboonDomainVersion
    
    def baboonDomainIdentifier: String = RetrievedSource.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = RetrievedSource.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[RetrievedSource]] = Lazy(RetrievedSource_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[RetrievedSource]] = cachedLazyInstance
    override def instance: BaboonBinCodec[RetrievedSource] = LazyInstance.value
  }
}