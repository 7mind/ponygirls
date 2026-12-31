import scala.util.Try
import io.circe.Decoder.{decodeBoolean, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package reins.api {
  final case class Entry(
    at: String,
    kind: EntryKind,
    label: String,
    text: String,
    cut: Boolean,
    failed: Boolean
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = Entry.baboonDomainVersion
    override def baboonDomainIdentifier: String = Entry.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = Entry.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = Entry.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = Entry.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = Entry.baboonMinReaderVersions
  }
  
  object Entry {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "reins.api"
    def baboonTypeIdentifier: String = "reins.api/:#Entry"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[Entry] = Entry_JsonCodec.instance
    def codecUeba: BaboonBinCodec[Entry] = Entry_UEBACodec.instance
  }
  
  object Entry_JsonCodec extends BaboonJsonCodec.BaseGenerated[Entry, BaboonJsonCodec[Entry]] {
    def encode(ctx: BaboonCodecContext, value: Entry): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "at" -> Json.fromString(value.at),
        "kind" -> EntryKind_JsonCodec.instance.encode(ctx, value.kind),
        "label" -> Json.fromString(value.label),
        "text" -> Json.fromString(value.text),
        "cut" -> Json.fromBoolean(value.cut),
        "failed" -> Json.fromBoolean(value.failed)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Entry] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            at <- getField(jsonObject, "at").flatMap(v => decodeString(v.hcursor))
            kind <- getField(jsonObject, "kind").flatMap(v => EntryKind_JsonCodec.circeDecoder(v.hcursor))
            label <- getField(jsonObject, "label").flatMap(v => decodeString(v.hcursor))
            text <- getField(jsonObject, "text").flatMap(v => decodeString(v.hcursor))
            cut <- getField(jsonObject, "cut").flatMap(v => decodeBoolean(v.hcursor))
            failed <- getField(jsonObject, "failed").flatMap(v => decodeBoolean(v.hcursor))
          } yield Entry(at,kind,label,text,cut,failed)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to Entry: object expected"))
      }
    }
  
    def baboonDomainVersion: String = Entry.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Entry.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Entry.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Entry]] = Lazy(Entry_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[Entry]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[Entry] = LazyInstance.value
  }
  
  
  object Entry_UEBACodec extends BaboonBinCodec.BaseGenerated[Entry, BaboonBinCodec[Entry]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Entry): Unit = {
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
              // kind: reins.api/:#EntryKind
              val before = writeMemoryStream.size()
              EntryKind_UEBACodec.instance.encode(ctx, fakeWriter, value.kind)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // label: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.label)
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
              // cut: #bit
              val before = writeMemoryStream.size()
              fakeWriter.writeBoolean(value.cut)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // failed: #bit
              val before = writeMemoryStream.size()
              fakeWriter.writeBoolean(value.failed)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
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
        BaboonBinTools.writeString(writer, value.at)
        EntryKind_UEBACodec.instance.encode(ctx, writer, value.kind)
        BaboonBinTools.writeString(writer, value.label)
        BaboonBinTools.writeString(writer, value.text)
        writer.writeBoolean(value.cut)
        writer.writeBoolean(value.failed)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Entry] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          Entry(
            at = _root_.ponygirls.wire.Ueba.string(wire),
            kind = EntryKind_UEBACodec.instance.decode(ctx, wire).toTry.get,
            label = _root_.ponygirls.wire.Ueba.string(wire),
            text = _root_.ponygirls.wire.Ueba.string(wire),
            cut = _root_.ponygirls.wire.Ueba.flag(wire),
            failed = _root_.ponygirls.wire.Ueba.flag(wire)
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // at: #str
      // label: #str
      // text: #str
      3
    }
  
    def baboonDomainVersion: String = Entry.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Entry.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Entry.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Entry]] = Lazy(Entry_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[Entry]] = cachedLazyInstance
    override def instance: BaboonBinCodec[Entry] = LazyInstance.value
  }
}