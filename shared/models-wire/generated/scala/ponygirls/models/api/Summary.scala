import scala.util.Try
import io.circe.Decoder.{decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ponygirls.models.api {
  final case class Summary(
    version: Int,
    at: String,
    embedding: Option[Embedding],
    annotation: Option[Annotation],
    index: Option[IndexReading]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = Summary.baboonDomainVersion
    override def baboonDomainIdentifier: String = Summary.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = Summary.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = Summary.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = Summary.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = Summary.baboonMinReaderVersions
  }
  
  object Summary {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "ponygirls.models.api"
    def baboonTypeIdentifier: String = "ponygirls.models.api/:#Summary"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[Summary] = Summary_JsonCodec.instance
    def codecUeba: BaboonBinCodec[Summary] = Summary_UEBACodec.instance
  }
  
  object Summary_JsonCodec extends BaboonJsonCodec.BaseGenerated[Summary, BaboonJsonCodec[Summary]] {
    def encode(ctx: BaboonCodecContext, value: Summary): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "version" -> Json.fromInt(value.version),
        "at" -> Json.fromString(value.at),
        "embedding" -> value.embedding.map(v => Embedding_JsonCodec.instance.encode(ctx, v)).getOrElse(Json.Null),
        "annotation" -> value.annotation.map(v => Annotation_JsonCodec.instance.encode(ctx, v)).getOrElse(Json.Null),
        "index" -> value.index.map(v => IndexReading_JsonCodec.instance.encode(ctx, v)).getOrElse(Json.Null)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Summary] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            version <- getField(jsonObject, "version").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            at <- getField(jsonObject, "at").flatMap(v => decodeString(v.hcursor))
            embedding <- getField(jsonObject, "embedding").flatMap(v => decodeOption(Embedding_JsonCodec.circeDecoder)(v.hcursor))
            annotation <- getField(jsonObject, "annotation").flatMap(v => decodeOption(Annotation_JsonCodec.circeDecoder)(v.hcursor))
            index <- getField(jsonObject, "index").flatMap(v => decodeOption(IndexReading_JsonCodec.circeDecoder)(v.hcursor))
          } yield Summary(version,at,embedding,annotation,index)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to Summary: object expected"))
      }
    }
  
    def baboonDomainVersion: String = Summary.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Summary.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Summary.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Summary]] = Lazy(Summary_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[Summary]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[Summary] = LazyInstance.value
  }
  
  
  object Summary_UEBACodec extends BaboonBinCodec.BaseGenerated[Summary, BaboonBinCodec[Summary]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Summary): Unit = {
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
              // version: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.version)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // at: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.at)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // embedding: #opt[ponygirls.models.api/:#Embedding]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.embedding.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                Embedding_UEBACodec.instance.encode(ctx, fakeWriter, value.embedding.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // annotation: #opt[ponygirls.models.api/:#Annotation]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.annotation.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                Annotation_UEBACodec.instance.encode(ctx, fakeWriter, value.annotation.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // index: #opt[ponygirls.models.api/:#IndexReading]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.index.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                IndexReading_UEBACodec.instance.encode(ctx, fakeWriter, value.index.get)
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
        writer.writeInt(value.version)
        BaboonBinTools.writeString(writer, value.at)
        if (value.embedding.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          Embedding_UEBACodec.instance.encode(ctx, writer, value.embedding.get)
        }
        if (value.annotation.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          Annotation_UEBACodec.instance.encode(ctx, writer, value.annotation.get)
        }
        if (value.index.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          IndexReading_UEBACodec.instance.encode(ctx, writer, value.index.get)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Summary] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          Summary(
            version = wire.readInt(),
            at = _root_.ponygirls.wire.Ueba.string(wire),
            embedding = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(Embedding_UEBACodec.instance.decode(ctx, wire).toTry.get)),
            annotation = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(Annotation_UEBACodec.instance.decode(ctx, wire).toTry.get)),
            index = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(IndexReading_UEBACodec.instance.decode(ctx, wire).toTry.get))
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // at: #str
      // embedding: #opt[ponygirls.models.api/:#Embedding]
      // annotation: #opt[ponygirls.models.api/:#Annotation]
      // index: #opt[ponygirls.models.api/:#IndexReading]
      4
    }
  
    def baboonDomainVersion: String = Summary.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Summary.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Summary.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Summary]] = Lazy(Summary_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[Summary]] = cachedLazyInstance
    override def instance: BaboonBinCodec[Summary] = LazyInstance.value
  }
}