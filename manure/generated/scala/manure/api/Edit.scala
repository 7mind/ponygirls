import scala.util.Try
import io.circe.Decoder.{decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package manure.api {
  final case class Edit(
    revision: Long,
    createdAt: String,
    author: Option[String],
    change: ValueChange
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = Edit.baboonDomainVersion
    override def baboonDomainIdentifier: String = Edit.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = Edit.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = Edit.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = Edit.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = Edit.baboonMinReaderVersions
  }
  
  object Edit {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "manure.api"
    def baboonTypeIdentifier: String = "manure.api/:#Edit"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[Edit] = Edit_JsonCodec.instance
    def codecUeba: BaboonBinCodec[Edit] = Edit_UEBACodec.instance
  }
  
  object Edit_JsonCodec extends BaboonJsonCodec.BaseGenerated[Edit, BaboonJsonCodec[Edit]] {
    def encode(ctx: BaboonCodecContext, value: Edit): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "revision" -> Json.fromString(value.revision.toString),
        "createdAt" -> Json.fromString(value.createdAt),
        "author" -> value.author.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "change" -> ValueChange_JsonCodec.instance.encode(ctx, value.change)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Edit] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            revision <- getField(jsonObject, "revision").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            createdAt <- getField(jsonObject, "createdAt").flatMap(v => decodeString(v.hcursor))
            author <- getField(jsonObject, "author").flatMap(v => decodeOption(decodeString)(v.hcursor))
            change <- getField(jsonObject, "change").flatMap(v => ValueChange_JsonCodec.circeDecoder(v.hcursor))
          } yield Edit(revision,createdAt,author,change)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to Edit: object expected"))
      }
    }
  
    def baboonDomainVersion: String = Edit.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Edit.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Edit.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Edit]] = Lazy(Edit_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[Edit]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[Edit] = LazyInstance.value
  }
  
  
  object Edit_UEBACodec extends BaboonBinCodec.BaseGenerated[Edit, BaboonBinCodec[Edit]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Edit): Unit = {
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
              // revision: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.revision)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // createdAt: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.createdAt)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // author: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.author.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.author.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // change: manure.api/:#ValueChange
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              ValueChange_UEBACodec.instance.encode(ctx, fakeWriter, value.change)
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
        writer.writeLong(value.revision)
        BaboonBinTools.writeString(writer, value.createdAt)
        if (value.author.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.author.get)
        }
        ValueChange_UEBACodec.instance.encode(ctx, writer, value.change)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Edit] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          Edit(
            revision = wire.readLong(),
            createdAt = _root_.ponygirls.wire.Ueba.string(wire),
            author = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            change = ValueChange_UEBACodec.instance.decode(ctx, wire).toTry.get
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // createdAt: #str
      // author: #opt[#str]
      // change: manure.api/:#ValueChange
      3
    }
  
    def baboonDomainVersion: String = Edit.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Edit.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Edit.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Edit]] = Lazy(Edit_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[Edit]] = cachedLazyInstance
    override def instance: BaboonBinCodec[Edit] = LazyInstance.value
  }
}