import scala.util.Try
import io.circe.Decoder.{decodeList, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ponygirls.accounts.api {
  final case class Requirement(
    attribute: String,
    values: List[String]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = Requirement.baboonDomainVersion
    override def baboonDomainIdentifier: String = Requirement.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = Requirement.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = Requirement.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = Requirement.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = Requirement.baboonMinReaderVersions
  }
  
  object Requirement {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "ponygirls.accounts.api"
    def baboonTypeIdentifier: String = "ponygirls.accounts.api/:#Requirement"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[Requirement] = Requirement_JsonCodec.instance
    def codecUeba: BaboonBinCodec[Requirement] = Requirement_UEBACodec.instance
  }
  
  object Requirement_JsonCodec extends BaboonJsonCodec.BaseGenerated[Requirement, BaboonJsonCodec[Requirement]] {
    def encode(ctx: BaboonCodecContext, value: Requirement): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "attribute" -> Json.fromString(value.attribute),
        "values" -> Json.fromValues(value.values.map(e => Json.fromString(e)))
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Requirement] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            attribute <- getField(jsonObject, "attribute").flatMap(v => decodeString(v.hcursor))
            values <- getField(jsonObject, "values").flatMap(v => decodeList(decodeString)(v.hcursor))
          } yield Requirement(attribute,values)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to Requirement: object expected"))
      }
    }
  
    def baboonDomainVersion: String = Requirement.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Requirement.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Requirement.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Requirement]] = Lazy(Requirement_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[Requirement]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[Requirement] = LazyInstance.value
  }
  
  
  object Requirement_UEBACodec extends BaboonBinCodec.BaseGenerated[Requirement, BaboonBinCodec[Requirement]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Requirement): Unit = {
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
              // attribute: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.attribute)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // values: #lst[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.values.size)
              value.values.foreach {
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
        BaboonBinTools.writeString(writer, value.attribute)
        writer.writeInt(value.values.size)
        value.values.foreach {
          i =>
            BaboonBinTools.writeString(writer, i)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Requirement] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          Requirement(
            attribute = _root_.ponygirls.wire.Ueba.string(wire),
            values = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => _root_.ponygirls.wire.Ueba.string(wire)).toList
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // attribute: #str
      // values: #lst[#str]
      2
    }
  
    def baboonDomainVersion: String = Requirement.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Requirement.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Requirement.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Requirement]] = Lazy(Requirement_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[Requirement]] = cachedLazyInstance
    override def instance: BaboonBinCodec[Requirement] = LazyInstance.value
  }
}