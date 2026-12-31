import scala.util.Try
import io.circe.Decoder.{decodeString, decodeUUID}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream
import java.util.UUID

package ontology.api {
  final case class ReviewResponseLink(
    presentationId: UUID,
    judgmentId: UUID,
    presentationSource: Ref,
    payloadDigest: String
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = ReviewResponseLink.baboonDomainVersion
    override def baboonDomainIdentifier: String = ReviewResponseLink.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = ReviewResponseLink.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = ReviewResponseLink.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = ReviewResponseLink.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = ReviewResponseLink.baboonMinReaderVersions
  }
  
  object ReviewResponseLink {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "ontology.api"
    def baboonTypeIdentifier: String = "ontology.api/:#ReviewResponseLink"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[ReviewResponseLink] = ReviewResponseLink_JsonCodec.instance
    def codecUeba: BaboonBinCodec[ReviewResponseLink] = ReviewResponseLink_UEBACodec.instance
  }
  
  object ReviewResponseLink_JsonCodec extends BaboonJsonCodec.BaseGenerated[ReviewResponseLink, BaboonJsonCodec[ReviewResponseLink]] {
    def encode(ctx: BaboonCodecContext, value: ReviewResponseLink): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "presentationId" -> Json.fromString(value.presentationId.toString()),
        "judgmentId" -> Json.fromString(value.judgmentId.toString()),
        "presentationSource" -> Ref_JsonCodec.instance.encode(ctx, value.presentationSource),
        "payloadDigest" -> Json.fromString(value.payloadDigest)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ReviewResponseLink] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            presentationId <- getField(jsonObject, "presentationId").flatMap(v => decodeUUID(v.hcursor))
            judgmentId <- getField(jsonObject, "judgmentId").flatMap(v => decodeUUID(v.hcursor))
            presentationSource <- getField(jsonObject, "presentationSource").flatMap(v => Ref_JsonCodec.circeDecoder(v.hcursor))
            payloadDigest <- getField(jsonObject, "payloadDigest").flatMap(v => decodeString(v.hcursor))
          } yield ReviewResponseLink(presentationId,judgmentId,presentationSource,payloadDigest)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to ReviewResponseLink: object expected"))
      }
    }
  
    def baboonDomainVersion: String = ReviewResponseLink.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ReviewResponseLink.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ReviewResponseLink.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ReviewResponseLink]] = Lazy(ReviewResponseLink_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[ReviewResponseLink]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[ReviewResponseLink] = LazyInstance.value
  }
  
  
  object ReviewResponseLink_UEBACodec extends BaboonBinCodec.BaseGenerated[ReviewResponseLink, BaboonBinCodec[ReviewResponseLink]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ReviewResponseLink): Unit = {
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
              // presentationId: #uid
              val before = writeMemoryStream.size()
              BaboonBinTools.writeUid(fakeWriter, value.presentationId)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 16, "Invalid UEBA field length: " + length)
            }
            {
              // judgmentId: #uid
              val before = writeMemoryStream.size()
              BaboonBinTools.writeUid(fakeWriter, value.judgmentId)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 16, "Invalid UEBA field length: " + length)
            }
            {
              // presentationSource: ontology.api/:#Ref
              val before = writeMemoryStream.size()
              Ref_UEBACodec.instance.encode(ctx, fakeWriter, value.presentationSource)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 21, "Invalid UEBA field length: " + length)
            }
            {
              // payloadDigest: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.payloadDigest)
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
        BaboonBinTools.writeUid(writer, value.presentationId)
        BaboonBinTools.writeUid(writer, value.judgmentId)
        Ref_UEBACodec.instance.encode(ctx, writer, value.presentationSource)
        BaboonBinTools.writeString(writer, value.payloadDigest)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ReviewResponseLink] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          ReviewResponseLink(
            presentationId = BaboonBinTools.readUid(wire),
            judgmentId = BaboonBinTools.readUid(wire),
            presentationSource = Ref_UEBACodec.instance.decode(ctx, wire).toTry.get,
            payloadDigest = _root_.ponygirls.wire.Ueba.string(wire)
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // payloadDigest: #str
      1
    }
  
    def baboonDomainVersion: String = ReviewResponseLink.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ReviewResponseLink.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ReviewResponseLink.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ReviewResponseLink]] = Lazy(ReviewResponseLink_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[ReviewResponseLink]] = cachedLazyInstance
    override def instance: BaboonBinCodec[ReviewResponseLink] = LazyInstance.value
  }
}