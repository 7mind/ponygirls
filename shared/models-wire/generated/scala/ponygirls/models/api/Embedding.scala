import scala.util.Try
import io.circe.Decoder.{decodeBoolean, decodeList, decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ponygirls.models.api {
  final case class Embedding(
    manifest: Manifest,
    source: String,
    identity: Identity,
    rebuilding: Option[Boolean],
    adopted: Option[Adoption],
    earlier: List[Earlier],
    earlierTruncated: Option[Boolean]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = Embedding.baboonDomainVersion
    override def baboonDomainIdentifier: String = Embedding.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = Embedding.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = Embedding.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = Embedding.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = Embedding.baboonMinReaderVersions
  }
  
  object Embedding {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "ponygirls.models.api"
    def baboonTypeIdentifier: String = "ponygirls.models.api/:#Embedding"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[Embedding] = Embedding_JsonCodec.instance
    def codecUeba: BaboonBinCodec[Embedding] = Embedding_UEBACodec.instance
  }
  
  object Embedding_JsonCodec extends BaboonJsonCodec.BaseGenerated[Embedding, BaboonJsonCodec[Embedding]] {
    def encode(ctx: BaboonCodecContext, value: Embedding): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "manifest" -> Manifest_JsonCodec.instance.encode(ctx, value.manifest),
        "source" -> Json.fromString(value.source),
        "identity" -> Identity_JsonCodec.instance.encode(ctx, value.identity),
        "rebuilding" -> value.rebuilding.map(v => Json.fromBoolean(v)).getOrElse(Json.Null),
        "adopted" -> value.adopted.map(v => Adoption_JsonCodec.instance.encode(ctx, v)).getOrElse(Json.Null),
        "earlier" -> Json.fromValues(value.earlier.map(e => Earlier_JsonCodec.instance.encode(ctx, e))),
        "earlierTruncated" -> value.earlierTruncated.map(v => Json.fromBoolean(v)).getOrElse(Json.Null)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Embedding] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            manifest <- getField(jsonObject, "manifest").flatMap(v => Manifest_JsonCodec.circeDecoder(v.hcursor))
            source <- getField(jsonObject, "source").flatMap(v => decodeString(v.hcursor))
            identity <- getField(jsonObject, "identity").flatMap(v => Identity_JsonCodec.circeDecoder(v.hcursor))
            rebuilding <- getField(jsonObject, "rebuilding").flatMap(v => decodeOption(decodeBoolean)(v.hcursor))
            adopted <- getField(jsonObject, "adopted").flatMap(v => decodeOption(Adoption_JsonCodec.circeDecoder)(v.hcursor))
            earlier <- getField(jsonObject, "earlier").flatMap(v => decodeList(Earlier_JsonCodec.circeDecoder)(v.hcursor))
            earlierTruncated <- getField(jsonObject, "earlierTruncated").flatMap(v => decodeOption(decodeBoolean)(v.hcursor))
          } yield Embedding(manifest,source,identity,rebuilding,adopted,earlier,earlierTruncated)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to Embedding: object expected"))
      }
    }
  
    def baboonDomainVersion: String = Embedding.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Embedding.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Embedding.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Embedding]] = Lazy(Embedding_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[Embedding]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[Embedding] = LazyInstance.value
  }
  
  
  object Embedding_UEBACodec extends BaboonBinCodec.BaseGenerated[Embedding, BaboonBinCodec[Embedding]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Embedding): Unit = {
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
              // manifest: ponygirls.models.api/:#Manifest
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              Manifest_UEBACodec.instance.encode(ctx, fakeWriter, value.manifest)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // source: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.source)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // identity: ponygirls.models.api/:#Identity
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              Identity_UEBACodec.instance.encode(ctx, fakeWriter, value.identity)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // rebuilding: #opt[#bit]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.rebuilding.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                fakeWriter.writeBoolean(value.rebuilding.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(Set(2, 1).contains(length), "Invalid UEBA field length: " + length)
            }
            {
              // adopted: #opt[ponygirls.models.api/:#Adoption]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.adopted.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                Adoption_UEBACodec.instance.encode(ctx, fakeWriter, value.adopted.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // earlier: #lst[ponygirls.models.api/:#Earlier]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.earlier.size)
              value.earlier.foreach {
                i =>
                  Earlier_UEBACodec.instance.encode(ctx, fakeWriter, i)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // earlierTruncated: #opt[#bit]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.earlierTruncated.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                fakeWriter.writeBoolean(value.earlierTruncated.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(Set(2, 1).contains(length), "Invalid UEBA field length: " + length)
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
        Manifest_UEBACodec.instance.encode(ctx, writer, value.manifest)
        BaboonBinTools.writeString(writer, value.source)
        Identity_UEBACodec.instance.encode(ctx, writer, value.identity)
        if (value.rebuilding.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          writer.writeBoolean(value.rebuilding.get)
        }
        if (value.adopted.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          Adoption_UEBACodec.instance.encode(ctx, writer, value.adopted.get)
        }
        writer.writeInt(value.earlier.size)
        value.earlier.foreach {
          i =>
            Earlier_UEBACodec.instance.encode(ctx, writer, i)
        }
        if (value.earlierTruncated.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          writer.writeBoolean(value.earlierTruncated.get)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Embedding] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          Embedding(
            manifest = Manifest_UEBACodec.instance.decode(ctx, wire).toTry.get,
            source = _root_.ponygirls.wire.Ueba.string(wire),
            identity = Identity_UEBACodec.instance.decode(ctx, wire).toTry.get,
            rebuilding = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.flag(wire))),
            adopted = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(Adoption_UEBACodec.instance.decode(ctx, wire).toTry.get)),
            earlier = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => Earlier_UEBACodec.instance.decode(ctx, wire).toTry.get).toList,
            earlierTruncated = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.flag(wire)))
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // manifest: ponygirls.models.api/:#Manifest
      // source: #str
      // identity: ponygirls.models.api/:#Identity
      // rebuilding: #opt[#bit]
      // adopted: #opt[ponygirls.models.api/:#Adoption]
      // earlier: #lst[ponygirls.models.api/:#Earlier]
      // earlierTruncated: #opt[#bit]
      7
    }
  
    def baboonDomainVersion: String = Embedding.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Embedding.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Embedding.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Embedding]] = Lazy(Embedding_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[Embedding]] = cachedLazyInstance
    override def instance: BaboonBinCodec[Embedding] = LazyInstance.value
  }
}