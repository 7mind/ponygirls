import scala.util.Try
import io.circe.Decoder.{decodeDouble, decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package haystack.api {
  final case class LiveFrame(
    kind: String,
    key: Option[String],
    revision: Option[Int],
    nonce: Option[String],
    clientTs: Option[Double],
    serverTs: Option[Double]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = LiveFrame.baboonDomainVersion
    override def baboonDomainIdentifier: String = LiveFrame.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = LiveFrame.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = LiveFrame.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = LiveFrame.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = LiveFrame.baboonMinReaderVersions
  }
  
  object LiveFrame {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "haystack.api"
    def baboonTypeIdentifier: String = "haystack.api/:#LiveFrame"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[LiveFrame] = LiveFrame_JsonCodec.instance
    def codecUeba: BaboonBinCodec[LiveFrame] = LiveFrame_UEBACodec.instance
  }
  
  object LiveFrame_JsonCodec extends BaboonJsonCodec.BaseGenerated[LiveFrame, BaboonJsonCodec[LiveFrame]] {
    def encode(ctx: BaboonCodecContext, value: LiveFrame): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "kind" -> Json.fromString(value.kind),
        "key" -> value.key.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "revision" -> value.revision.map(v => Json.fromInt(v)).getOrElse(Json.Null),
        "nonce" -> value.nonce.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "clientTs" -> value.clientTs.map(v => Json.fromDouble(v).get).getOrElse(Json.Null),
        "serverTs" -> value.serverTs.map(v => Json.fromDouble(v).get).getOrElse(Json.Null)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, LiveFrame] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            kind <- getField(jsonObject, "kind").flatMap(v => decodeString(v.hcursor))
            key <- getField(jsonObject, "key").flatMap(v => decodeOption(decodeString)(v.hcursor))
            revision <- getField(jsonObject, "revision").flatMap(v => decodeOption(BaboonJsonCodec.decodeInt)(v.hcursor))
            nonce <- getField(jsonObject, "nonce").flatMap(v => decodeOption(decodeString)(v.hcursor))
            clientTs <- getField(jsonObject, "clientTs").flatMap(v => decodeOption(decodeDouble)(v.hcursor))
            serverTs <- getField(jsonObject, "serverTs").flatMap(v => decodeOption(decodeDouble)(v.hcursor))
          } yield LiveFrame(kind,key,revision,nonce,clientTs,serverTs)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to LiveFrame: object expected"))
      }
    }
  
    def baboonDomainVersion: String = LiveFrame.baboonDomainVersion
    
    def baboonDomainIdentifier: String = LiveFrame.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = LiveFrame.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[LiveFrame]] = Lazy(LiveFrame_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[LiveFrame]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[LiveFrame] = LazyInstance.value
  }
  
  
  object LiveFrame_UEBACodec extends BaboonBinCodec.BaseGenerated[LiveFrame, BaboonBinCodec[LiveFrame]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: LiveFrame): Unit = {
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
              // kind: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.kind)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // key: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.key.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.key.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // revision: #opt[#i32]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.revision.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                fakeWriter.writeInt(value.revision.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(Set(5, 1).contains(length), "Invalid UEBA field length: " + length)
            }
            {
              // nonce: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.nonce.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.nonce.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // clientTs: #opt[#f64]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.clientTs.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                fakeWriter.writeDouble(value.clientTs.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(Set(9, 1).contains(length), "Invalid UEBA field length: " + length)
            }
            {
              // serverTs: #opt[#f64]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.serverTs.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                fakeWriter.writeDouble(value.serverTs.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(Set(9, 1).contains(length), "Invalid UEBA field length: " + length)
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
        BaboonBinTools.writeString(writer, value.kind)
        if (value.key.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.key.get)
        }
        if (value.revision.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          writer.writeInt(value.revision.get)
        }
        if (value.nonce.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.nonce.get)
        }
        if (value.clientTs.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          writer.writeDouble(value.clientTs.get)
        }
        if (value.serverTs.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          writer.writeDouble(value.serverTs.get)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, LiveFrame] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          LiveFrame(
            kind = _root_.ponygirls.wire.Ueba.string(wire),
            key = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            revision = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(wire.readInt())),
            nonce = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            clientTs = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(wire.readDouble())),
            serverTs = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(wire.readDouble()))
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // kind: #str
      // key: #opt[#str]
      // revision: #opt[#i32]
      // nonce: #opt[#str]
      // clientTs: #opt[#f64]
      // serverTs: #opt[#f64]
      6
    }
  
    def baboonDomainVersion: String = LiveFrame.baboonDomainVersion
    
    def baboonDomainIdentifier: String = LiveFrame.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = LiveFrame.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[LiveFrame]] = Lazy(LiveFrame_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[LiveFrame]] = cachedLazyInstance
    override def instance: BaboonBinCodec[LiveFrame] = LazyInstance.value
  }
}