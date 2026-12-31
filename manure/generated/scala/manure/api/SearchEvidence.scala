import scala.util.Try
import io.circe.Decoder.{decodeDouble, decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package manure.api {
  final case class SearchEvidence(
    field: EvidenceField,
    path: Option[String],
    text: String,
    score: Double
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = SearchEvidence.baboonDomainVersion
    override def baboonDomainIdentifier: String = SearchEvidence.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = SearchEvidence.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = SearchEvidence.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = SearchEvidence.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = SearchEvidence.baboonMinReaderVersions
  }
  
  object SearchEvidence {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "manure.api"
    def baboonTypeIdentifier: String = "manure.api/:#SearchEvidence"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[SearchEvidence] = SearchEvidence_JsonCodec.instance
    def codecUeba: BaboonBinCodec[SearchEvidence] = SearchEvidence_UEBACodec.instance
  }
  
  object SearchEvidence_JsonCodec extends BaboonJsonCodec.BaseGenerated[SearchEvidence, BaboonJsonCodec[SearchEvidence]] {
    def encode(ctx: BaboonCodecContext, value: SearchEvidence): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "field" -> EvidenceField_JsonCodec.instance.encode(ctx, value.field),
        "path" -> value.path.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "text" -> Json.fromString(value.text),
        "score" -> Json.fromDouble(value.score).get
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, SearchEvidence] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            field <- getField(jsonObject, "field").flatMap(v => EvidenceField_JsonCodec.circeDecoder(v.hcursor))
            path <- getField(jsonObject, "path").flatMap(v => decodeOption(decodeString)(v.hcursor))
            text <- getField(jsonObject, "text").flatMap(v => decodeString(v.hcursor))
            score <- getField(jsonObject, "score").flatMap(v => decodeDouble(v.hcursor))
          } yield SearchEvidence(field,path,text,score)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to SearchEvidence: object expected"))
      }
    }
  
    def baboonDomainVersion: String = SearchEvidence.baboonDomainVersion
    
    def baboonDomainIdentifier: String = SearchEvidence.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = SearchEvidence.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[SearchEvidence]] = Lazy(SearchEvidence_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[SearchEvidence]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[SearchEvidence] = LazyInstance.value
  }
  
  
  object SearchEvidence_UEBACodec extends BaboonBinCodec.BaseGenerated[SearchEvidence, BaboonBinCodec[SearchEvidence]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: SearchEvidence): Unit = {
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
              // field: manure.api/:#EvidenceField
              val before = writeMemoryStream.size()
              EvidenceField_UEBACodec.instance.encode(ctx, fakeWriter, value.field)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // path: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.path.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.path.get)
              }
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
        EvidenceField_UEBACodec.instance.encode(ctx, writer, value.field)
        if (value.path.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.path.get)
        }
        BaboonBinTools.writeString(writer, value.text)
        writer.writeDouble(value.score)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, SearchEvidence] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          SearchEvidence(
            field = EvidenceField_UEBACodec.instance.decode(ctx, wire).toTry.get,
            path = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            text = _root_.ponygirls.wire.Ueba.string(wire),
            score = wire.readDouble()
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // path: #opt[#str]
      // text: #str
      2
    }
  
    def baboonDomainVersion: String = SearchEvidence.baboonDomainVersion
    
    def baboonDomainIdentifier: String = SearchEvidence.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = SearchEvidence.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[SearchEvidence]] = Lazy(SearchEvidence_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[SearchEvidence]] = cachedLazyInstance
    override def instance: BaboonBinCodec[SearchEvidence] = LazyInstance.value
  }
}