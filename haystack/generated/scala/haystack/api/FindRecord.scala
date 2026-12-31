import scala.util.Try
import io.circe.Decoder.{decodeList, decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package haystack.api {
  final case class FindRecord(
    summary: Summary,
    score: Option[String],
    description: Option[FindDescription],
    evidence: List[FindEvidence]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = FindRecord.baboonDomainVersion
    override def baboonDomainIdentifier: String = FindRecord.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = FindRecord.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = FindRecord.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = FindRecord.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = FindRecord.baboonMinReaderVersions
  }
  
  object FindRecord {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "haystack.api"
    def baboonTypeIdentifier: String = "haystack.api/:#FindRecord"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[FindRecord] = FindRecord_JsonCodec.instance
    def codecUeba: BaboonBinCodec[FindRecord] = FindRecord_UEBACodec.instance
  }
  
  object FindRecord_JsonCodec extends BaboonJsonCodec.BaseGenerated[FindRecord, BaboonJsonCodec[FindRecord]] {
    def encode(ctx: BaboonCodecContext, value: FindRecord): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "summary" -> Summary_JsonCodec.instance.encode(ctx, value.summary),
        "score" -> value.score.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "description" -> value.description.map(v => FindDescription_JsonCodec.instance.encode(ctx, v)).getOrElse(Json.Null),
        "evidence" -> Json.fromValues(value.evidence.map(e => FindEvidence_JsonCodec.instance.encode(ctx, e)))
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, FindRecord] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            summary <- getField(jsonObject, "summary").flatMap(v => Summary_JsonCodec.circeDecoder(v.hcursor))
            score <- getField(jsonObject, "score").flatMap(v => decodeOption(decodeString)(v.hcursor))
            description <- getField(jsonObject, "description").flatMap(v => decodeOption(FindDescription_JsonCodec.circeDecoder)(v.hcursor))
            evidence <- getField(jsonObject, "evidence").flatMap(v => decodeList(FindEvidence_JsonCodec.circeDecoder)(v.hcursor))
          } yield FindRecord(summary,score,description,evidence)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to FindRecord: object expected"))
      }
    }
  
    def baboonDomainVersion: String = FindRecord.baboonDomainVersion
    
    def baboonDomainIdentifier: String = FindRecord.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = FindRecord.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[FindRecord]] = Lazy(FindRecord_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[FindRecord]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[FindRecord] = LazyInstance.value
  }
  
  
  object FindRecord_UEBACodec extends BaboonBinCodec.BaseGenerated[FindRecord, BaboonBinCodec[FindRecord]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: FindRecord): Unit = {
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
              // summary: haystack.api/:#Summary
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              Summary_UEBACodec.instance.encode(ctx, fakeWriter, value.summary)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // score: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.score.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.score.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // description: #opt[haystack.api/:#FindDescription]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.description.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                FindDescription_UEBACodec.instance.encode(ctx, fakeWriter, value.description.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // evidence: #lst[haystack.api/:#FindEvidence]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.evidence.size)
              value.evidence.foreach {
                i =>
                  FindEvidence_UEBACodec.instance.encode(ctx, fakeWriter, i)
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
        Summary_UEBACodec.instance.encode(ctx, writer, value.summary)
        if (value.score.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.score.get)
        }
        if (value.description.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          FindDescription_UEBACodec.instance.encode(ctx, writer, value.description.get)
        }
        writer.writeInt(value.evidence.size)
        value.evidence.foreach {
          i =>
            FindEvidence_UEBACodec.instance.encode(ctx, writer, i)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, FindRecord] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          FindRecord(
            summary = Summary_UEBACodec.instance.decode(ctx, wire).toTry.get,
            score = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            description = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(FindDescription_UEBACodec.instance.decode(ctx, wire).toTry.get)),
            evidence = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => FindEvidence_UEBACodec.instance.decode(ctx, wire).toTry.get).toList
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // summary: haystack.api/:#Summary
      // score: #opt[#str]
      // description: #opt[haystack.api/:#FindDescription]
      // evidence: #lst[haystack.api/:#FindEvidence]
      4
    }
  
    def baboonDomainVersion: String = FindRecord.baboonDomainVersion
    
    def baboonDomainIdentifier: String = FindRecord.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = FindRecord.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[FindRecord]] = Lazy(FindRecord_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[FindRecord]] = cachedLazyInstance
    override def instance: BaboonBinCodec[FindRecord] = LazyInstance.value
  }
}