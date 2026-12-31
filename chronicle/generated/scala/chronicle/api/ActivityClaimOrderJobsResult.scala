import scala.util.Try
import io.circe.Decoder.decodeList
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package chronicle.api {
  final case class ActivityClaimOrderJobsResult(
    page: ActivityJobsResult,
    claimOrder: ActivityClaimOrder,
    jobs: List[ActivityJobClaimOrder]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = ActivityClaimOrderJobsResult.baboonDomainVersion
    override def baboonDomainIdentifier: String = ActivityClaimOrderJobsResult.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = ActivityClaimOrderJobsResult.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = ActivityClaimOrderJobsResult.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = ActivityClaimOrderJobsResult.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = ActivityClaimOrderJobsResult.baboonMinReaderVersions
  }
  
  object ActivityClaimOrderJobsResult {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#ActivityClaimOrderJobsResult"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[ActivityClaimOrderJobsResult] = ActivityClaimOrderJobsResult_JsonCodec.instance
    def codecUeba: BaboonBinCodec[ActivityClaimOrderJobsResult] = ActivityClaimOrderJobsResult_UEBACodec.instance
  }
  
  object ActivityClaimOrderJobsResult_JsonCodec extends BaboonJsonCodec.BaseGenerated[ActivityClaimOrderJobsResult, BaboonJsonCodec[ActivityClaimOrderJobsResult]] {
    def encode(ctx: BaboonCodecContext, value: ActivityClaimOrderJobsResult): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "page" -> ActivityJobsResult_JsonCodec.instance.encode(ctx, value.page),
        "claimOrder" -> ActivityClaimOrder_JsonCodec.instance.encode(ctx, value.claimOrder),
        "jobs" -> Json.fromValues(value.jobs.map(e => ActivityJobClaimOrder_JsonCodec.instance.encode(ctx, e)))
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ActivityClaimOrderJobsResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            page <- getField(jsonObject, "page").flatMap(v => ActivityJobsResult_JsonCodec.circeDecoder(v.hcursor))
            claimOrder <- getField(jsonObject, "claimOrder").flatMap(v => ActivityClaimOrder_JsonCodec.circeDecoder(v.hcursor))
            jobs <- getField(jsonObject, "jobs").flatMap(v => decodeList(ActivityJobClaimOrder_JsonCodec.circeDecoder)(v.hcursor))
          } yield ActivityClaimOrderJobsResult(page,claimOrder,jobs)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to ActivityClaimOrderJobsResult: object expected"))
      }
    }
  
    def baboonDomainVersion: String = ActivityClaimOrderJobsResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ActivityClaimOrderJobsResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ActivityClaimOrderJobsResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ActivityClaimOrderJobsResult]] = Lazy(ActivityClaimOrderJobsResult_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[ActivityClaimOrderJobsResult]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[ActivityClaimOrderJobsResult] = LazyInstance.value
  }
  
  
  object ActivityClaimOrderJobsResult_UEBACodec extends BaboonBinCodec.BaseGenerated[ActivityClaimOrderJobsResult, BaboonBinCodec[ActivityClaimOrderJobsResult]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ActivityClaimOrderJobsResult): Unit = {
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
              // page: chronicle.api/:#ActivityJobsResult
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              ActivityJobsResult_UEBACodec.instance.encode(ctx, fakeWriter, value.page)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // claimOrder: chronicle.api/:#ActivityClaimOrder
              val before = writeMemoryStream.size()
              ActivityClaimOrder_UEBACodec.instance.encode(ctx, fakeWriter, value.claimOrder)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // jobs: #lst[chronicle.api/:#ActivityJobClaimOrder]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.jobs.size)
              value.jobs.foreach {
                i =>
                  ActivityJobClaimOrder_UEBACodec.instance.encode(ctx, fakeWriter, i)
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
        ActivityJobsResult_UEBACodec.instance.encode(ctx, writer, value.page)
        ActivityClaimOrder_UEBACodec.instance.encode(ctx, writer, value.claimOrder)
        writer.writeInt(value.jobs.size)
        value.jobs.foreach {
          i =>
            ActivityJobClaimOrder_UEBACodec.instance.encode(ctx, writer, i)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ActivityClaimOrderJobsResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          ActivityClaimOrderJobsResult(
            page = ActivityJobsResult_UEBACodec.instance.decode(ctx, wire).toTry.get,
            claimOrder = ActivityClaimOrder_UEBACodec.instance.decode(ctx, wire).toTry.get,
            jobs = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => ActivityJobClaimOrder_UEBACodec.instance.decode(ctx, wire).toTry.get).toList
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // page: chronicle.api/:#ActivityJobsResult
      // jobs: #lst[chronicle.api/:#ActivityJobClaimOrder]
      2
    }
  
    def baboonDomainVersion: String = ActivityClaimOrderJobsResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ActivityClaimOrderJobsResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ActivityClaimOrderJobsResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ActivityClaimOrderJobsResult]] = Lazy(ActivityClaimOrderJobsResult_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[ActivityClaimOrderJobsResult]] = cachedLazyInstance
    override def instance: BaboonBinCodec[ActivityClaimOrderJobsResult] = LazyInstance.value
  }
}