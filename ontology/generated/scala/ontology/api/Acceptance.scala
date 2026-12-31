import scala.util.Try
import io.circe.Decoder.{decodeList, decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ontology.api {
  final case class Acceptance(
    clauses: List[String],
    question: Option[Ref]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = Acceptance.baboonDomainVersion
    override def baboonDomainIdentifier: String = Acceptance.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = Acceptance.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = Acceptance.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = Acceptance.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = Acceptance.baboonMinReaderVersions
  }
  
  object Acceptance {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "ontology.api"
    def baboonTypeIdentifier: String = "ontology.api/:#Acceptance"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[Acceptance] = Acceptance_JsonCodec.instance
    def codecUeba: BaboonBinCodec[Acceptance] = Acceptance_UEBACodec.instance
  }
  
  object Acceptance_JsonCodec extends BaboonJsonCodec.BaseGenerated[Acceptance, BaboonJsonCodec[Acceptance]] {
    def encode(ctx: BaboonCodecContext, value: Acceptance): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "clauses" -> Json.fromValues(value.clauses.map(e => Json.fromString(e))),
        "question" -> value.question.map(v => Ref_JsonCodec.instance.encode(ctx, v)).getOrElse(Json.Null)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Acceptance] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            clauses <- getField(jsonObject, "clauses").flatMap(v => decodeList(decodeString)(v.hcursor))
            question <- getField(jsonObject, "question").flatMap(v => decodeOption(Ref_JsonCodec.circeDecoder)(v.hcursor))
          } yield Acceptance(clauses,question)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to Acceptance: object expected"))
      }
    }
  
    def baboonDomainVersion: String = Acceptance.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Acceptance.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Acceptance.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Acceptance]] = Lazy(Acceptance_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[Acceptance]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[Acceptance] = LazyInstance.value
  }
  
  
  object Acceptance_UEBACodec extends BaboonBinCodec.BaseGenerated[Acceptance, BaboonBinCodec[Acceptance]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Acceptance): Unit = {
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
              // clauses: #lst[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.clauses.size)
              value.clauses.foreach {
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
              // question: #opt[ontology.api/:#Ref]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.question.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                Ref_UEBACodec.instance.encode(ctx, fakeWriter, value.question.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(Set(22, 1).contains(length), "Invalid UEBA field length: " + length)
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
        writer.writeInt(value.clauses.size)
        value.clauses.foreach {
          i =>
            BaboonBinTools.writeString(writer, i)
        }
        if (value.question.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          Ref_UEBACodec.instance.encode(ctx, writer, value.question.get)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Acceptance] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          Acceptance(
            clauses = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => _root_.ponygirls.wire.Ueba.string(wire)).toList,
            question = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(Ref_UEBACodec.instance.decode(ctx, wire).toTry.get))
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // clauses: #lst[#str]
      // question: #opt[ontology.api/:#Ref]
      2
    }
  
    def baboonDomainVersion: String = Acceptance.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Acceptance.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Acceptance.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Acceptance]] = Lazy(Acceptance_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[Acceptance]] = cachedLazyInstance
    override def instance: BaboonBinCodec[Acceptance] = LazyInstance.value
  }
}