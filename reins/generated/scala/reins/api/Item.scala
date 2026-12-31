import scala.util.Try
import io.circe.Decoder.{decodeList, decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package reins.api {
  final case class Item(
    summary: Summary,
    title: String,
    context: String,
    blocker: Option[String],
    content: Content,
    activity: List[Activity],
    nextActivityOffset: Option[Int]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = Item.baboonDomainVersion
    override def baboonDomainIdentifier: String = Item.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = Item.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = Item.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = Item.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = Item.baboonMinReaderVersions
  }
  
  object Item {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "reins.api"
    def baboonTypeIdentifier: String = "reins.api/:#Item"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[Item] = Item_JsonCodec.instance
    def codecUeba: BaboonBinCodec[Item] = Item_UEBACodec.instance
  }
  
  object Item_JsonCodec extends BaboonJsonCodec.BaseGenerated[Item, BaboonJsonCodec[Item]] {
    def encode(ctx: BaboonCodecContext, value: Item): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "summary" -> Summary_JsonCodec.instance.encode(ctx, value.summary),
        "title" -> Json.fromString(value.title),
        "context" -> Json.fromString(value.context),
        "blocker" -> value.blocker.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "content" -> Content_JsonCodec.instance.encode(ctx, value.content),
        "activity" -> Json.fromValues(value.activity.map(e => Activity_JsonCodec.instance.encode(ctx, e))),
        "nextActivityOffset" -> value.nextActivityOffset.map(v => Json.fromInt(v)).getOrElse(Json.Null)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Item] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            summary <- getField(jsonObject, "summary").flatMap(v => Summary_JsonCodec.circeDecoder(v.hcursor))
            title <- getField(jsonObject, "title").flatMap(v => decodeString(v.hcursor))
            context <- getField(jsonObject, "context").flatMap(v => decodeString(v.hcursor))
            blocker <- getField(jsonObject, "blocker").flatMap(v => decodeOption(decodeString)(v.hcursor))
            content <- getField(jsonObject, "content").flatMap(v => Content_JsonCodec.circeDecoder(v.hcursor))
            activity <- getField(jsonObject, "activity").flatMap(v => decodeList(Activity_JsonCodec.circeDecoder)(v.hcursor))
            nextActivityOffset <- getField(jsonObject, "nextActivityOffset").flatMap(v => decodeOption(BaboonJsonCodec.decodeInt)(v.hcursor))
          } yield Item(summary,title,context,blocker,content,activity,nextActivityOffset)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to Item: object expected"))
      }
    }
  
    def baboonDomainVersion: String = Item.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Item.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Item.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Item]] = Lazy(Item_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[Item]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[Item] = LazyInstance.value
  }
  
  
  object Item_UEBACodec extends BaboonBinCodec.BaseGenerated[Item, BaboonBinCodec[Item]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Item): Unit = {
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
              // summary: reins.api/:#Summary
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              Summary_UEBACodec.instance.encode(ctx, fakeWriter, value.summary)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // title: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.title)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // context: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.context)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // blocker: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.blocker.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.blocker.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // content: reins.api/:#Content
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              Content_UEBACodec.instance.encode(ctx, fakeWriter, value.content)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 2, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // activity: #lst[reins.api/:#Activity]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.activity.size)
              value.activity.foreach {
                i =>
                  Activity_UEBACodec.instance.encode(ctx, fakeWriter, i)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // nextActivityOffset: #opt[#i32]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.nextActivityOffset.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                fakeWriter.writeInt(value.nextActivityOffset.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(Set(5, 1).contains(length), "Invalid UEBA field length: " + length)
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
        Summary_UEBACodec.instance.encode(ctx, writer, value.summary)
        BaboonBinTools.writeString(writer, value.title)
        BaboonBinTools.writeString(writer, value.context)
        if (value.blocker.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.blocker.get)
        }
        Content_UEBACodec.instance.encode(ctx, writer, value.content)
        writer.writeInt(value.activity.size)
        value.activity.foreach {
          i =>
            Activity_UEBACodec.instance.encode(ctx, writer, i)
        }
        if (value.nextActivityOffset.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          writer.writeInt(value.nextActivityOffset.get)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Item] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          Item(
            summary = Summary_UEBACodec.instance.decode(ctx, wire).toTry.get,
            title = _root_.ponygirls.wire.Ueba.string(wire),
            context = _root_.ponygirls.wire.Ueba.string(wire),
            blocker = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            content = Content_UEBACodec.instance.decode(ctx, wire).toTry.get,
            activity = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => Activity_UEBACodec.instance.decode(ctx, wire).toTry.get).toList,
            nextActivityOffset = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(wire.readInt()))
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // summary: reins.api/:#Summary
      // title: #str
      // context: #str
      // blocker: #opt[#str]
      // content: reins.api/:#Content
      // activity: #lst[reins.api/:#Activity]
      // nextActivityOffset: #opt[#i32]
      7
    }
  
    def baboonDomainVersion: String = Item.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Item.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Item.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Item]] = Lazy(Item_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[Item]] = cachedLazyInstance
    override def instance: BaboonBinCodec[Item] = LazyInstance.value
  }
}