import scala.util.Try
import io.circe.Decoder.{decodeList, decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ontology.api {
  final case class AcceptanceInput(
    clauses: List[String],
    question: Option[Target]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = AcceptanceInput.baboonDomainVersion
    override def baboonDomainIdentifier: String = AcceptanceInput.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = AcceptanceInput.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = AcceptanceInput.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = AcceptanceInput.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = AcceptanceInput.baboonMinReaderVersions
  }
  
  object AcceptanceInput {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "ontology.api"
    def baboonTypeIdentifier: String = "ontology.api/:#AcceptanceInput"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[AcceptanceInput] = AcceptanceInput_JsonCodec.instance
    def codecUeba: BaboonBinCodec[AcceptanceInput] = AcceptanceInput_UEBACodec.instance
  }
  
  object AcceptanceInput_JsonCodec extends BaboonJsonCodec.BaseGenerated[AcceptanceInput, BaboonJsonCodec[AcceptanceInput]] {
    def encode(ctx: BaboonCodecContext, value: AcceptanceInput): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "clauses" -> Json.fromValues(value.clauses.map(e => Json.fromString(e))),
        "question" -> value.question.map(v => Target_JsonCodec.instance.encode(ctx, v)).getOrElse(Json.Null)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, AcceptanceInput] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            clauses <- getField(jsonObject, "clauses").flatMap(v => decodeList(decodeString)(v.hcursor))
            question <- getField(jsonObject, "question").flatMap(v => decodeOption(Target_JsonCodec.circeDecoder)(v.hcursor))
          } yield AcceptanceInput(clauses,question)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to AcceptanceInput: object expected"))
      }
    }
  
    def baboonDomainVersion: String = AcceptanceInput.baboonDomainVersion
    
    def baboonDomainIdentifier: String = AcceptanceInput.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = AcceptanceInput.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[AcceptanceInput]] = Lazy(AcceptanceInput_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[AcceptanceInput]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[AcceptanceInput] = LazyInstance.value
  }
  
  
  object AcceptanceInput_UEBACodec extends BaboonBinCodec.BaseGenerated[AcceptanceInput, BaboonBinCodec[AcceptanceInput]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: AcceptanceInput): Unit = {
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
              // question: #opt[ontology.api/:#Target]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.question.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                Target_UEBACodec.instance.encode(ctx, fakeWriter, value.question.get)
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
          Target_UEBACodec.instance.encode(ctx, writer, value.question.get)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, AcceptanceInput] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          AcceptanceInput(
            clauses = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => _root_.ponygirls.wire.Ueba.string(wire)).toList,
            question = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(Target_UEBACodec.instance.decode(ctx, wire).toTry.get))
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // clauses: #lst[#str]
      // question: #opt[ontology.api/:#Target]
      2
    }
  
    def baboonDomainVersion: String = AcceptanceInput.baboonDomainVersion
    
    def baboonDomainIdentifier: String = AcceptanceInput.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = AcceptanceInput.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[AcceptanceInput]] = Lazy(AcceptanceInput_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[AcceptanceInput]] = cachedLazyInstance
    override def instance: BaboonBinCodec[AcceptanceInput] = LazyInstance.value
  }
}