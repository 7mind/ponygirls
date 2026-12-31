import scala.util.Try
import io.circe.Decoder.{decodeBoolean, decodeList, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package blabber.api {
  final case class PostResult(
    seq: Int,
    createdAt: String,
    recipients: List[RecipientOutlook],
    replayed: Boolean
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = PostResult.baboonDomainVersion
    override def baboonDomainIdentifier: String = PostResult.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = PostResult.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = PostResult.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = PostResult.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = PostResult.baboonMinReaderVersions
  }
  
  object PostResult {
    def baboonDomainVersion: String = "0.2.0"
    def baboonDomainIdentifier: String = "blabber.api"
    def baboonTypeIdentifier: String = "blabber.api/:#PostResult"
    private lazy val _baboonSameInVersions: List[String] = List("0.2.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.2.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.2.0", "prefix-compact" -> "0.2.0", "prefix-any-mode" -> "0.2.0", "identical" -> "0.2.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[PostResult] = PostResult_JsonCodec.instance
    def codecUeba: BaboonBinCodec[PostResult] = PostResult_UEBACodec.instance
  }
  
  object PostResult_JsonCodec extends BaboonJsonCodec.BaseGenerated[PostResult, BaboonJsonCodec[PostResult]] {
    def encode(ctx: BaboonCodecContext, value: PostResult): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "seq" -> Json.fromInt(value.seq),
        "createdAt" -> Json.fromString(value.createdAt),
        "recipients" -> Json.fromValues(value.recipients.map(e => RecipientOutlook_JsonCodec.instance.encode(ctx, e))),
        "replayed" -> Json.fromBoolean(value.replayed)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, PostResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            seq <- getField(jsonObject, "seq").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            createdAt <- getField(jsonObject, "createdAt").flatMap(v => decodeString(v.hcursor))
            recipients <- getField(jsonObject, "recipients").flatMap(v => decodeList(RecipientOutlook_JsonCodec.circeDecoder)(v.hcursor))
            replayed <- getField(jsonObject, "replayed").flatMap(v => decodeBoolean(v.hcursor))
          } yield PostResult(seq,createdAt,recipients,replayed)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to PostResult: object expected"))
      }
    }
  
    def baboonDomainVersion: String = PostResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = PostResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = PostResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[PostResult]] = Lazy(PostResult_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[PostResult]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[PostResult] = LazyInstance.value
  }
  
  
  object PostResult_UEBACodec extends BaboonBinCodec.BaseGenerated[PostResult, BaboonBinCodec[PostResult]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: PostResult): Unit = {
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
              // seq: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.seq)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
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
              // recipients: #lst[blabber.api/:#RecipientOutlook]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.recipients.size)
              value.recipients.foreach {
                i =>
                  RecipientOutlook_UEBACodec.instance.encode(ctx, fakeWriter, i)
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
        writer.writeInt(value.seq)
        BaboonBinTools.writeString(writer, value.createdAt)
        writer.writeInt(value.recipients.size)
        value.recipients.foreach {
          i =>
            RecipientOutlook_UEBACodec.instance.encode(ctx, writer, i)
        }
        writer.writeBoolean(value.replayed)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, PostResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          PostResult(
            seq = wire.readInt(),
            createdAt = _root_.ponygirls.wire.Ueba.string(wire),
            recipients = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => RecipientOutlook_UEBACodec.instance.decode(ctx, wire).toTry.get).toList,
            replayed = _root_.ponygirls.wire.Ueba.flag(wire)
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // createdAt: #str
      // recipients: #lst[blabber.api/:#RecipientOutlook]
      2
    }
  
    def baboonDomainVersion: String = PostResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = PostResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = PostResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[PostResult]] = Lazy(PostResult_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[PostResult]] = cachedLazyInstance
    override def instance: BaboonBinCodec[PostResult] = LazyInstance.value
  }
}