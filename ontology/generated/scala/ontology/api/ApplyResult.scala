import scala.util.Try
import io.circe.Decoder.{decodeBoolean, decodeList, decodeString, decodeUUID}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream
import java.util.UUID

package ontology.api {
  final case class ApplyResult(
    scope: String,
    requestId: UUID,
    generation: Long,
    created: List[AliasRef],
    replayed: Boolean
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = ApplyResult.baboonDomainVersion
    override def baboonDomainIdentifier: String = ApplyResult.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = ApplyResult.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = ApplyResult.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = ApplyResult.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = ApplyResult.baboonMinReaderVersions
  }
  
  object ApplyResult {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "ontology.api"
    def baboonTypeIdentifier: String = "ontology.api/:#ApplyResult"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[ApplyResult] = ApplyResult_JsonCodec.instance
    def codecUeba: BaboonBinCodec[ApplyResult] = ApplyResult_UEBACodec.instance
  }
  
  object ApplyResult_JsonCodec extends BaboonJsonCodec.BaseGenerated[ApplyResult, BaboonJsonCodec[ApplyResult]] {
    def encode(ctx: BaboonCodecContext, value: ApplyResult): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "scope" -> Json.fromString(value.scope),
        "requestId" -> Json.fromString(value.requestId.toString()),
        "generation" -> Json.fromString(value.generation.toString),
        "created" -> Json.fromValues(value.created.map(e => AliasRef_JsonCodec.instance.encode(ctx, e))),
        "replayed" -> Json.fromBoolean(value.replayed)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ApplyResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            scope <- getField(jsonObject, "scope").flatMap(v => decodeString(v.hcursor))
            requestId <- getField(jsonObject, "requestId").flatMap(v => decodeUUID(v.hcursor))
            generation <- getField(jsonObject, "generation").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            created <- getField(jsonObject, "created").flatMap(v => decodeList(AliasRef_JsonCodec.circeDecoder)(v.hcursor))
            replayed <- getField(jsonObject, "replayed").flatMap(v => decodeBoolean(v.hcursor))
          } yield ApplyResult(scope,requestId,generation,created,replayed)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to ApplyResult: object expected"))
      }
    }
  
    def baboonDomainVersion: String = ApplyResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ApplyResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ApplyResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ApplyResult]] = Lazy(ApplyResult_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[ApplyResult]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[ApplyResult] = LazyInstance.value
  }
  
  
  object ApplyResult_UEBACodec extends BaboonBinCodec.BaseGenerated[ApplyResult, BaboonBinCodec[ApplyResult]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ApplyResult): Unit = {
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
              // scope: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.scope)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // requestId: #uid
              val before = writeMemoryStream.size()
              BaboonBinTools.writeUid(fakeWriter, value.requestId)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 16, "Invalid UEBA field length: " + length)
            }
            {
              // generation: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.generation)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // created: #lst[ontology.api/:#AliasRef]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.created.size)
              value.created.foreach {
                i =>
                  AliasRef_UEBACodec.instance.encode(ctx, fakeWriter, i)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // replayed: #bit
              val before = writeMemoryStream.size()
              fakeWriter.writeBoolean(value.replayed)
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
        BaboonBinTools.writeString(writer, value.scope)
        BaboonBinTools.writeUid(writer, value.requestId)
        writer.writeLong(value.generation)
        writer.writeInt(value.created.size)
        value.created.foreach {
          i =>
            AliasRef_UEBACodec.instance.encode(ctx, writer, i)
        }
        writer.writeBoolean(value.replayed)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ApplyResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          ApplyResult(
            scope = _root_.ponygirls.wire.Ueba.string(wire),
            requestId = BaboonBinTools.readUid(wire),
            generation = wire.readLong(),
            created = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => AliasRef_UEBACodec.instance.decode(ctx, wire).toTry.get).toList,
            replayed = _root_.ponygirls.wire.Ueba.flag(wire)
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // scope: #str
      // created: #lst[ontology.api/:#AliasRef]
      2
    }
  
    def baboonDomainVersion: String = ApplyResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ApplyResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ApplyResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ApplyResult]] = Lazy(ApplyResult_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[ApplyResult]] = cachedLazyInstance
    override def instance: BaboonBinCodec[ApplyResult] = LazyInstance.value
  }
}