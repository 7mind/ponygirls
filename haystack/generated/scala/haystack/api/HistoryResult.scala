import scala.util.Try
import io.circe.Decoder.decodeList
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package haystack.api {
  final case class HistoryResult(
    revisions: List[RevisionInfo]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = HistoryResult.baboonDomainVersion
    override def baboonDomainIdentifier: String = HistoryResult.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = HistoryResult.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = HistoryResult.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = HistoryResult.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = HistoryResult.baboonMinReaderVersions
  }
  
  object HistoryResult {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "haystack.api"
    def baboonTypeIdentifier: String = "haystack.api/:#HistoryResult"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[HistoryResult] = HistoryResult_JsonCodec.instance
    def codecUeba: BaboonBinCodec[HistoryResult] = HistoryResult_UEBACodec.instance
  }
  
  object HistoryResult_JsonCodec extends BaboonJsonCodec.BaseGenerated[HistoryResult, BaboonJsonCodec[HistoryResult]] {
    def encode(ctx: BaboonCodecContext, value: HistoryResult): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "revisions" -> Json.fromValues(value.revisions.map(e => RevisionInfo_JsonCodec.instance.encode(ctx, e)))
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, HistoryResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            revisions <- getField(jsonObject, "revisions").flatMap(v => decodeList(RevisionInfo_JsonCodec.circeDecoder)(v.hcursor))
          } yield HistoryResult(revisions)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to HistoryResult: object expected"))
      }
    }
  
    def baboonDomainVersion: String = HistoryResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = HistoryResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = HistoryResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[HistoryResult]] = Lazy(HistoryResult_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[HistoryResult]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[HistoryResult] = LazyInstance.value
  }
  
  
  object HistoryResult_UEBACodec extends BaboonBinCodec.BaseGenerated[HistoryResult, BaboonBinCodec[HistoryResult]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: HistoryResult): Unit = {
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
              // revisions: #lst[haystack.api/:#RevisionInfo]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.revisions.size)
              value.revisions.foreach {
                i =>
                  RevisionInfo_UEBACodec.instance.encode(ctx, fakeWriter, i)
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
        writer.writeInt(value.revisions.size)
        value.revisions.foreach {
          i =>
            RevisionInfo_UEBACodec.instance.encode(ctx, writer, i)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, HistoryResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          HistoryResult(
            revisions = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => RevisionInfo_UEBACodec.instance.decode(ctx, wire).toTry.get).toList
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // revisions: #lst[haystack.api/:#RevisionInfo]
      1
    }
  
    def baboonDomainVersion: String = HistoryResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = HistoryResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = HistoryResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[HistoryResult]] = Lazy(HistoryResult_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[HistoryResult]] = cachedLazyInstance
    override def instance: BaboonBinCodec[HistoryResult] = LazyInstance.value
  }
}