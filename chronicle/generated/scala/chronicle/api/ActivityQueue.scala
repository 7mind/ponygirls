import scala.util.Try
import io.circe.Decoder.decodeOption
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package chronicle.api {
  final case class ActivityQueue(
    claimOrder: ActivityClaimOrder,
    fresh: ActivityClassQueue,
    bulk: ActivityClassQueue,
    unclassified: ActivityClassQueue,
    awaitingLarge: Long,
    largeAhead: Option[Long],
    activeRunning: Long
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = ActivityQueue.baboonDomainVersion
    override def baboonDomainIdentifier: String = ActivityQueue.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = ActivityQueue.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = ActivityQueue.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = ActivityQueue.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = ActivityQueue.baboonMinReaderVersions
  }
  
  object ActivityQueue {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#ActivityQueue"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[ActivityQueue] = ActivityQueue_JsonCodec.instance
    def codecUeba: BaboonBinCodec[ActivityQueue] = ActivityQueue_UEBACodec.instance
  }
  
  object ActivityQueue_JsonCodec extends BaboonJsonCodec.BaseGenerated[ActivityQueue, BaboonJsonCodec[ActivityQueue]] {
    def encode(ctx: BaboonCodecContext, value: ActivityQueue): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "claimOrder" -> ActivityClaimOrder_JsonCodec.instance.encode(ctx, value.claimOrder),
        "fresh" -> ActivityClassQueue_JsonCodec.instance.encode(ctx, value.fresh),
        "bulk" -> ActivityClassQueue_JsonCodec.instance.encode(ctx, value.bulk),
        "unclassified" -> ActivityClassQueue_JsonCodec.instance.encode(ctx, value.unclassified),
        "awaitingLarge" -> Json.fromString(value.awaitingLarge.toString),
        "largeAhead" -> value.largeAhead.map(v => Json.fromString(v.toString)).getOrElse(Json.Null),
        "activeRunning" -> Json.fromString(value.activeRunning.toString)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ActivityQueue] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            claimOrder <- getField(jsonObject, "claimOrder").flatMap(v => ActivityClaimOrder_JsonCodec.circeDecoder(v.hcursor))
            fresh <- getField(jsonObject, "fresh").flatMap(v => ActivityClassQueue_JsonCodec.circeDecoder(v.hcursor))
            bulk <- getField(jsonObject, "bulk").flatMap(v => ActivityClassQueue_JsonCodec.circeDecoder(v.hcursor))
            unclassified <- getField(jsonObject, "unclassified").flatMap(v => ActivityClassQueue_JsonCodec.circeDecoder(v.hcursor))
            awaitingLarge <- getField(jsonObject, "awaitingLarge").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
            largeAhead <- getField(jsonObject, "largeAhead").flatMap(v => decodeOption(BaboonJsonCodec.decodeLong)(v.hcursor))
            activeRunning <- getField(jsonObject, "activeRunning").flatMap(v => BaboonJsonCodec.decodeLong(v.hcursor))
          } yield ActivityQueue(claimOrder,fresh,bulk,unclassified,awaitingLarge,largeAhead,activeRunning)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to ActivityQueue: object expected"))
      }
    }
  
    def baboonDomainVersion: String = ActivityQueue.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ActivityQueue.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ActivityQueue.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ActivityQueue]] = Lazy(ActivityQueue_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[ActivityQueue]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[ActivityQueue] = LazyInstance.value
  }
  
  
  object ActivityQueue_UEBACodec extends BaboonBinCodec.BaseGenerated[ActivityQueue, BaboonBinCodec[ActivityQueue]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ActivityQueue): Unit = {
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
              // claimOrder: chronicle.api/:#ActivityClaimOrder
              val before = writeMemoryStream.size()
              ActivityClaimOrder_UEBACodec.instance.encode(ctx, fakeWriter, value.claimOrder)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // fresh: chronicle.api/:#ActivityClassQueue
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              ActivityClassQueue_UEBACodec.instance.encode(ctx, fakeWriter, value.fresh)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // bulk: chronicle.api/:#ActivityClassQueue
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              ActivityClassQueue_UEBACodec.instance.encode(ctx, fakeWriter, value.bulk)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // unclassified: chronicle.api/:#ActivityClassQueue
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              ActivityClassQueue_UEBACodec.instance.encode(ctx, fakeWriter, value.unclassified)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // awaitingLarge: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.awaitingLarge)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
            }
            {
              // largeAhead: #opt[#i64]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.largeAhead.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                fakeWriter.writeLong(value.largeAhead.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(Set(9, 1).contains(length), "Invalid UEBA field length: " + length)
            }
            {
              // activeRunning: #i64
              val before = writeMemoryStream.size()
              fakeWriter.writeLong(value.activeRunning)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 8, "Invalid UEBA field length: " + length)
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
        ActivityClaimOrder_UEBACodec.instance.encode(ctx, writer, value.claimOrder)
        ActivityClassQueue_UEBACodec.instance.encode(ctx, writer, value.fresh)
        ActivityClassQueue_UEBACodec.instance.encode(ctx, writer, value.bulk)
        ActivityClassQueue_UEBACodec.instance.encode(ctx, writer, value.unclassified)
        writer.writeLong(value.awaitingLarge)
        if (value.largeAhead.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          writer.writeLong(value.largeAhead.get)
        }
        writer.writeLong(value.activeRunning)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ActivityQueue] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          ActivityQueue(
            claimOrder = ActivityClaimOrder_UEBACodec.instance.decode(ctx, wire).toTry.get,
            fresh = ActivityClassQueue_UEBACodec.instance.decode(ctx, wire).toTry.get,
            bulk = ActivityClassQueue_UEBACodec.instance.decode(ctx, wire).toTry.get,
            unclassified = ActivityClassQueue_UEBACodec.instance.decode(ctx, wire).toTry.get,
            awaitingLarge = wire.readLong(),
            largeAhead = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(wire.readLong())),
            activeRunning = wire.readLong()
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // fresh: chronicle.api/:#ActivityClassQueue
      // bulk: chronicle.api/:#ActivityClassQueue
      // unclassified: chronicle.api/:#ActivityClassQueue
      // largeAhead: #opt[#i64]
      4
    }
  
    def baboonDomainVersion: String = ActivityQueue.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ActivityQueue.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ActivityQueue.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ActivityQueue]] = Lazy(ActivityQueue_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[ActivityQueue]] = cachedLazyInstance
    override def instance: BaboonBinCodec[ActivityQueue] = LazyInstance.value
  }
}