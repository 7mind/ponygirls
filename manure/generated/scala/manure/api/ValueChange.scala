import scala.util.Try
import io.circe.Decoder.{decodeList, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package manure.api {
  final case class ValueChange(
    set: List[ValueEntry],
    remove: List[String]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = ValueChange.baboonDomainVersion
    override def baboonDomainIdentifier: String = ValueChange.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = ValueChange.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = ValueChange.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = ValueChange.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = ValueChange.baboonMinReaderVersions
  }
  
  object ValueChange {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "manure.api"
    def baboonTypeIdentifier: String = "manure.api/:#ValueChange"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[ValueChange] = ValueChange_JsonCodec.instance
    def codecUeba: BaboonBinCodec[ValueChange] = ValueChange_UEBACodec.instance
  }
  
  object ValueChange_JsonCodec extends BaboonJsonCodec.BaseGenerated[ValueChange, BaboonJsonCodec[ValueChange]] {
    def encode(ctx: BaboonCodecContext, value: ValueChange): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "set" -> Json.fromValues(value.set.map(e => ValueEntry_JsonCodec.instance.encode(ctx, e))),
        "remove" -> Json.fromValues(value.remove.map(e => Json.fromString(e)))
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ValueChange] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            set <- getField(jsonObject, "set").flatMap(v => decodeList(ValueEntry_JsonCodec.circeDecoder)(v.hcursor))
            remove <- getField(jsonObject, "remove").flatMap(v => decodeList(decodeString)(v.hcursor))
          } yield ValueChange(set,remove)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to ValueChange: object expected"))
      }
    }
  
    def baboonDomainVersion: String = ValueChange.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ValueChange.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ValueChange.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ValueChange]] = Lazy(ValueChange_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[ValueChange]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[ValueChange] = LazyInstance.value
  }
  
  
  object ValueChange_UEBACodec extends BaboonBinCodec.BaseGenerated[ValueChange, BaboonBinCodec[ValueChange]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ValueChange): Unit = {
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
              // set: #lst[manure.api/:#ValueEntry]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.set.size)
              value.set.foreach {
                i =>
                  ValueEntry_UEBACodec.instance.encode(ctx, fakeWriter, i)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // remove: #lst[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.remove.size)
              value.remove.foreach {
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
        writer.writeInt(value.set.size)
        value.set.foreach {
          i =>
            ValueEntry_UEBACodec.instance.encode(ctx, writer, i)
        }
        writer.writeInt(value.remove.size)
        value.remove.foreach {
          i =>
            BaboonBinTools.writeString(writer, i)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ValueChange] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          ValueChange(
            set = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => ValueEntry_UEBACodec.instance.decode(ctx, wire).toTry.get).toList,
            remove = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => _root_.ponygirls.wire.Ueba.string(wire)).toList
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // set: #lst[manure.api/:#ValueEntry]
      // remove: #lst[#str]
      2
    }
  
    def baboonDomainVersion: String = ValueChange.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ValueChange.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ValueChange.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ValueChange]] = Lazy(ValueChange_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[ValueChange]] = cachedLazyInstance
    override def instance: BaboonBinCodec[ValueChange] = LazyInstance.value
  }
}