import scala.util.Try
import io.circe.Decoder.{decodeList, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ontology.api {
  final case class Identity(
    actor: Actor,
    scopes: List[String],
    capabilities: List[Capability]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = Identity.baboonDomainVersion
    override def baboonDomainIdentifier: String = Identity.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = Identity.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = Identity.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = Identity.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = Identity.baboonMinReaderVersions
  }
  
  object Identity {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "ontology.api"
    def baboonTypeIdentifier: String = "ontology.api/:#Identity"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[Identity] = Identity_JsonCodec.instance
    def codecUeba: BaboonBinCodec[Identity] = Identity_UEBACodec.instance
  }
  
  object Identity_JsonCodec extends BaboonJsonCodec.BaseGenerated[Identity, BaboonJsonCodec[Identity]] {
    def encode(ctx: BaboonCodecContext, value: Identity): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "actor" -> Actor_JsonCodec.instance.encode(ctx, value.actor),
        "scopes" -> Json.fromValues(value.scopes.map(e => Json.fromString(e))),
        "capabilities" -> Json.fromValues(value.capabilities.map(e => Capability_JsonCodec.instance.encode(ctx, e)))
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Identity] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            actor <- getField(jsonObject, "actor").flatMap(v => Actor_JsonCodec.circeDecoder(v.hcursor))
            scopes <- getField(jsonObject, "scopes").flatMap(v => decodeList(decodeString)(v.hcursor))
            capabilities <- getField(jsonObject, "capabilities").flatMap(v => decodeList(Capability_JsonCodec.circeDecoder)(v.hcursor))
          } yield Identity(actor,scopes,capabilities)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to Identity: object expected"))
      }
    }
  
    def baboonDomainVersion: String = Identity.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Identity.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Identity.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Identity]] = Lazy(Identity_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[Identity]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[Identity] = LazyInstance.value
  }
  
  
  object Identity_UEBACodec extends BaboonBinCodec.BaseGenerated[Identity, BaboonBinCodec[Identity]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Identity): Unit = {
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
              // actor: ontology.api/:#Actor
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              Actor_UEBACodec.instance.encode(ctx, fakeWriter, value.actor)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // scopes: #lst[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.scopes.size)
              value.scopes.foreach {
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
              // capabilities: #lst[ontology.api/:#Capability]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.capabilities.size)
              value.capabilities.foreach {
                i =>
                  Capability_UEBACodec.instance.encode(ctx, fakeWriter, i)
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
        Actor_UEBACodec.instance.encode(ctx, writer, value.actor)
        writer.writeInt(value.scopes.size)
        value.scopes.foreach {
          i =>
            BaboonBinTools.writeString(writer, i)
        }
        writer.writeInt(value.capabilities.size)
        value.capabilities.foreach {
          i =>
            Capability_UEBACodec.instance.encode(ctx, writer, i)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Identity] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          Identity(
            actor = Actor_UEBACodec.instance.decode(ctx, wire).toTry.get,
            scopes = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => _root_.ponygirls.wire.Ueba.string(wire)).toList,
            capabilities = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => Capability_UEBACodec.instance.decode(ctx, wire).toTry.get).toList
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // actor: ontology.api/:#Actor
      // scopes: #lst[#str]
      // capabilities: #lst[ontology.api/:#Capability]
      3
    }
  
    def baboonDomainVersion: String = Identity.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Identity.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Identity.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Identity]] = Lazy(Identity_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[Identity]] = cachedLazyInstance
    override def instance: BaboonBinCodec[Identity] = LazyInstance.value
  }
}