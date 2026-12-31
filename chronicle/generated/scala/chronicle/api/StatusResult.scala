import scala.util.Try
import io.circe.Decoder.decodeList
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package chronicle.api {
  final case class StatusResult(
    jobs: List[JobInfo],
    total: Int
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = StatusResult.baboonDomainVersion
    override def baboonDomainIdentifier: String = StatusResult.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = StatusResult.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = StatusResult.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = StatusResult.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = StatusResult.baboonMinReaderVersions
  }
  
  object StatusResult {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#StatusResult"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[StatusResult] = StatusResult_JsonCodec.instance
    def codecUeba: BaboonBinCodec[StatusResult] = StatusResult_UEBACodec.instance
  }
  
  object StatusResult_JsonCodec extends BaboonJsonCodec.BaseGenerated[StatusResult, BaboonJsonCodec[StatusResult]] {
    def encode(ctx: BaboonCodecContext, value: StatusResult): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "jobs" -> Json.fromValues(value.jobs.map(e => JobInfo_JsonCodec.instance.encode(ctx, e))),
        "total" -> Json.fromInt(value.total)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, StatusResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            jobs <- getField(jsonObject, "jobs").flatMap(v => decodeList(JobInfo_JsonCodec.circeDecoder)(v.hcursor))
            total <- getField(jsonObject, "total").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
          } yield StatusResult(jobs,total)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to StatusResult: object expected"))
      }
    }
  
    def baboonDomainVersion: String = StatusResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = StatusResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = StatusResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[StatusResult]] = Lazy(StatusResult_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[StatusResult]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[StatusResult] = LazyInstance.value
  }
  
  
  object StatusResult_UEBACodec extends BaboonBinCodec.BaseGenerated[StatusResult, BaboonBinCodec[StatusResult]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: StatusResult): Unit = {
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
              // jobs: #lst[chronicle.api/:#JobInfo]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.jobs.size)
              value.jobs.foreach {
                i =>
                  JobInfo_UEBACodec.instance.encode(ctx, fakeWriter, i)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // total: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.total)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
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
        writer.writeInt(value.jobs.size)
        value.jobs.foreach {
          i =>
            JobInfo_UEBACodec.instance.encode(ctx, writer, i)
        }
        writer.writeInt(value.total)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, StatusResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          StatusResult(
            jobs = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => JobInfo_UEBACodec.instance.decode(ctx, wire).toTry.get).toList,
            total = wire.readInt()
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // jobs: #lst[chronicle.api/:#JobInfo]
      1
    }
  
    def baboonDomainVersion: String = StatusResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = StatusResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = StatusResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[StatusResult]] = Lazy(StatusResult_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[StatusResult]] = cachedLazyInstance
    override def instance: BaboonBinCodec[StatusResult] = LazyInstance.value
  }
}