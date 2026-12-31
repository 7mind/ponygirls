import scala.util.Try
import io.circe.Decoder.{decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package chronicle.api {
  final case class Message(
    id: String,
    parentId: Option[String],
    role: String,
    text: String,
    timestamp: Option[String],
    recordIndex: Int
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = Message.baboonDomainVersion
    override def baboonDomainIdentifier: String = Message.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = Message.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = Message.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = Message.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = Message.baboonMinReaderVersions
  }
  
  object Message {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#Message"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[Message] = Message_JsonCodec.instance
    def codecUeba: BaboonBinCodec[Message] = Message_UEBACodec.instance
  }
  
  object Message_JsonCodec extends BaboonJsonCodec.BaseGenerated[Message, BaboonJsonCodec[Message]] {
    def encode(ctx: BaboonCodecContext, value: Message): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "id" -> Json.fromString(value.id),
        "parentId" -> value.parentId.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "role" -> Json.fromString(value.role),
        "text" -> Json.fromString(value.text),
        "timestamp" -> value.timestamp.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "recordIndex" -> Json.fromInt(value.recordIndex)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Message] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            id <- getField(jsonObject, "id").flatMap(v => decodeString(v.hcursor))
            parentId <- getField(jsonObject, "parentId").flatMap(v => decodeOption(decodeString)(v.hcursor))
            role <- getField(jsonObject, "role").flatMap(v => decodeString(v.hcursor))
            text <- getField(jsonObject, "text").flatMap(v => decodeString(v.hcursor))
            timestamp <- getField(jsonObject, "timestamp").flatMap(v => decodeOption(decodeString)(v.hcursor))
            recordIndex <- getField(jsonObject, "recordIndex").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
          } yield Message(id,parentId,role,text,timestamp,recordIndex)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to Message: object expected"))
      }
    }
  
    def baboonDomainVersion: String = Message.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Message.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Message.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Message]] = Lazy(Message_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[Message]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[Message] = LazyInstance.value
  }
  
  
  object Message_UEBACodec extends BaboonBinCodec.BaseGenerated[Message, BaboonBinCodec[Message]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Message): Unit = {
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
              // id: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.id)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // parentId: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.parentId.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.parentId.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // role: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.role)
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
              // timestamp: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.timestamp.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.timestamp.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // recordIndex: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.recordIndex)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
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
        BaboonBinTools.writeString(writer, value.id)
        if (value.parentId.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.parentId.get)
        }
        BaboonBinTools.writeString(writer, value.role)
        BaboonBinTools.writeString(writer, value.text)
        if (value.timestamp.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.timestamp.get)
        }
        writer.writeInt(value.recordIndex)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Message] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          Message(
            id = _root_.ponygirls.wire.Ueba.string(wire),
            parentId = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            role = _root_.ponygirls.wire.Ueba.string(wire),
            text = _root_.ponygirls.wire.Ueba.string(wire),
            timestamp = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            recordIndex = wire.readInt()
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // id: #str
      // parentId: #opt[#str]
      // role: #str
      // text: #str
      // timestamp: #opt[#str]
      5
    }
  
    def baboonDomainVersion: String = Message.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Message.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Message.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Message]] = Lazy(Message_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[Message]] = cachedLazyInstance
    override def instance: BaboonBinCodec[Message] = LazyInstance.value
  }
}