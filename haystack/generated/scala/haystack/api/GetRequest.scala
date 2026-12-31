import scala.util.Try
import io.circe.Decoder.{decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package haystack.api {
  final case class GetRequest(
    key: String,
    revision: Option[Int]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = GetRequest.baboonDomainVersion
    override def baboonDomainIdentifier: String = GetRequest.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = GetRequest.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = GetRequest.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = GetRequest.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = GetRequest.baboonMinReaderVersions
  }
  
  object GetRequest {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "haystack.api"
    def baboonTypeIdentifier: String = "haystack.api/:#GetRequest"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[GetRequest] = GetRequest_JsonCodec.instance
    def codecUeba: BaboonBinCodec[GetRequest] = GetRequest_UEBACodec.instance
  }
  
  object GetRequest_JsonCodec extends BaboonJsonCodec.BaseGenerated[GetRequest, BaboonJsonCodec[GetRequest]] {
    def encode(ctx: BaboonCodecContext, value: GetRequest): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "key" -> Json.fromString(value.key),
        "revision" -> value.revision.map(v => Json.fromInt(v)).getOrElse(Json.Null)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, GetRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            key <- getField(jsonObject, "key").flatMap(v => decodeString(v.hcursor))
            revision <- getField(jsonObject, "revision").flatMap(v => decodeOption(BaboonJsonCodec.decodeInt)(v.hcursor))
          } yield GetRequest(key,revision)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to GetRequest: object expected"))
      }
    }
  
    def baboonDomainVersion: String = GetRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = GetRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = GetRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[GetRequest]] = Lazy(GetRequest_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[GetRequest]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[GetRequest] = LazyInstance.value
  }
  
  
  object GetRequest_UEBACodec extends BaboonBinCodec.BaseGenerated[GetRequest, BaboonBinCodec[GetRequest]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: GetRequest): Unit = {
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
              // key: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.key)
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
        BaboonBinTools.writeString(writer, value.key)
        if (value.revision.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          writer.writeInt(value.revision.get)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, GetRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          GetRequest(
            key = _root_.ponygirls.wire.Ueba.string(wire),
            revision = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(wire.readInt()))
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // key: #str
      // revision: #opt[#i32]
      2
    }
  
    def baboonDomainVersion: String = GetRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = GetRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = GetRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[GetRequest]] = Lazy(GetRequest_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[GetRequest]] = cachedLazyInstance
    override def instance: BaboonBinCodec[GetRequest] = LazyInstance.value
  }
}