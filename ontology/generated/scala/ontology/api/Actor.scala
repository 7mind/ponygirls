import scala.util.Try
import io.circe.Decoder.decodeString
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ontology.api {
  final case class Actor(
    id: String,
    kind: ActorKind
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = Actor.baboonDomainVersion
    override def baboonDomainIdentifier: String = Actor.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = Actor.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = Actor.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = Actor.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = Actor.baboonMinReaderVersions
  }
  
  object Actor {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "ontology.api"
    def baboonTypeIdentifier: String = "ontology.api/:#Actor"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[Actor] = Actor_JsonCodec.instance
    def codecUeba: BaboonBinCodec[Actor] = Actor_UEBACodec.instance
  }
  
  object Actor_JsonCodec extends BaboonJsonCodec.BaseGenerated[Actor, BaboonJsonCodec[Actor]] {
    def encode(ctx: BaboonCodecContext, value: Actor): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "id" -> Json.fromString(value.id),
        "kind" -> ActorKind_JsonCodec.instance.encode(ctx, value.kind)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Actor] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            id <- getField(jsonObject, "id").flatMap(v => decodeString(v.hcursor))
            kind <- getField(jsonObject, "kind").flatMap(v => ActorKind_JsonCodec.circeDecoder(v.hcursor))
          } yield Actor(id,kind)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to Actor: object expected"))
      }
    }
  
    def baboonDomainVersion: String = Actor.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Actor.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Actor.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Actor]] = Lazy(Actor_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[Actor]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[Actor] = LazyInstance.value
  }
  
  
  object Actor_UEBACodec extends BaboonBinCodec.BaseGenerated[Actor, BaboonBinCodec[Actor]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Actor): Unit = {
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
              // kind: ontology.api/:#ActorKind
              val before = writeMemoryStream.size()
              ActorKind_UEBACodec.instance.encode(ctx, fakeWriter, value.kind)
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
        BaboonBinTools.writeString(writer, value.id)
        ActorKind_UEBACodec.instance.encode(ctx, writer, value.kind)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Actor] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          Actor(
            id = _root_.ponygirls.wire.Ueba.string(wire),
            kind = ActorKind_UEBACodec.instance.decode(ctx, wire).toTry.get
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // id: #str
      1
    }
  
    def baboonDomainVersion: String = Actor.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Actor.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Actor.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Actor]] = Lazy(Actor_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[Actor]] = cachedLazyInstance
    override def instance: BaboonBinCodec[Actor] = LazyInstance.value
  }
}