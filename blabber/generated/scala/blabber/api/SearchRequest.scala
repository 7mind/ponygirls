import scala.util.Try
import io.circe.Decoder.{decodeBoolean, decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package blabber.api {
  final case class SearchRequest(
    query: String,
    mode: SearchMode,
    room: Option[String],
    direct: Option[Boolean],
    sender: Option[String],
    includeArchived: Boolean,
    othersDirect: Boolean,
    offset: Int,
    limit: Int
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = SearchRequest.baboonDomainVersion
    override def baboonDomainIdentifier: String = SearchRequest.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = SearchRequest.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = SearchRequest.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = SearchRequest.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = SearchRequest.baboonMinReaderVersions
  }
  
  object SearchRequest {
    def baboonDomainVersion: String = "0.2.0"
    def baboonDomainIdentifier: String = "blabber.api"
    def baboonTypeIdentifier: String = "blabber.api/:#SearchRequest"
    private lazy val _baboonSameInVersions: List[String] = List("0.2.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.2.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.2.0", "prefix-compact" -> "0.2.0", "prefix-any-mode" -> "0.2.0", "identical" -> "0.2.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[SearchRequest] = SearchRequest_JsonCodec.instance
    def codecUeba: BaboonBinCodec[SearchRequest] = SearchRequest_UEBACodec.instance
  }
  
  object SearchRequest_JsonCodec extends BaboonJsonCodec.BaseGenerated[SearchRequest, BaboonJsonCodec[SearchRequest]] {
    def encode(ctx: BaboonCodecContext, value: SearchRequest): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "query" -> Json.fromString(value.query),
        "mode" -> SearchMode_JsonCodec.instance.encode(ctx, value.mode),
        "room" -> value.room.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "direct" -> value.direct.map(v => Json.fromBoolean(v)).getOrElse(Json.Null),
        "sender" -> value.sender.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "includeArchived" -> Json.fromBoolean(value.includeArchived),
        "othersDirect" -> Json.fromBoolean(value.othersDirect),
        "offset" -> Json.fromInt(value.offset),
        "limit" -> Json.fromInt(value.limit)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, SearchRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            query <- getField(jsonObject, "query").flatMap(v => decodeString(v.hcursor))
            mode <- getField(jsonObject, "mode").flatMap(v => SearchMode_JsonCodec.circeDecoder(v.hcursor))
            room <- getField(jsonObject, "room").flatMap(v => decodeOption(decodeString)(v.hcursor))
            direct <- getField(jsonObject, "direct").flatMap(v => decodeOption(decodeBoolean)(v.hcursor))
            sender <- getField(jsonObject, "sender").flatMap(v => decodeOption(decodeString)(v.hcursor))
            includeArchived <- getField(jsonObject, "includeArchived").flatMap(v => decodeBoolean(v.hcursor))
            othersDirect <- getField(jsonObject, "othersDirect").flatMap(v => decodeBoolean(v.hcursor))
            offset <- getField(jsonObject, "offset").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            limit <- getField(jsonObject, "limit").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
          } yield SearchRequest(query,mode,room,direct,sender,includeArchived,othersDirect,offset,limit)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to SearchRequest: object expected"))
      }
    }
  
    def baboonDomainVersion: String = SearchRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = SearchRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = SearchRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[SearchRequest]] = Lazy(SearchRequest_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[SearchRequest]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[SearchRequest] = LazyInstance.value
  }
  
  
  object SearchRequest_UEBACodec extends BaboonBinCodec.BaseGenerated[SearchRequest, BaboonBinCodec[SearchRequest]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: SearchRequest): Unit = {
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
              // query: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.query)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // mode: blabber.api/:#SearchMode
              val before = writeMemoryStream.size()
              SearchMode_UEBACodec.instance.encode(ctx, fakeWriter, value.mode)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // room: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.room.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.room.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // direct: #opt[#bit]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.direct.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                fakeWriter.writeBoolean(value.direct.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(Set(2, 1).contains(length), "Invalid UEBA field length: " + length)
            }
            {
              // sender: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.sender.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.sender.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // includeArchived: #bit
              val before = writeMemoryStream.size()
              fakeWriter.writeBoolean(value.includeArchived)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // othersDirect: #bit
              val before = writeMemoryStream.size()
              fakeWriter.writeBoolean(value.othersDirect)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // offset: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.offset)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
            }
            {
              // limit: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.limit)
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
        BaboonBinTools.writeString(writer, value.query)
        SearchMode_UEBACodec.instance.encode(ctx, writer, value.mode)
        if (value.room.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.room.get)
        }
        if (value.direct.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          writer.writeBoolean(value.direct.get)
        }
        if (value.sender.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.sender.get)
        }
        writer.writeBoolean(value.includeArchived)
        writer.writeBoolean(value.othersDirect)
        writer.writeInt(value.offset)
        writer.writeInt(value.limit)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, SearchRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          SearchRequest(
            query = _root_.ponygirls.wire.Ueba.string(wire),
            mode = SearchMode_UEBACodec.instance.decode(ctx, wire).toTry.get,
            room = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            direct = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.flag(wire))),
            sender = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            includeArchived = _root_.ponygirls.wire.Ueba.flag(wire),
            othersDirect = _root_.ponygirls.wire.Ueba.flag(wire),
            offset = wire.readInt(),
            limit = wire.readInt()
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // query: #str
      // room: #opt[#str]
      // direct: #opt[#bit]
      // sender: #opt[#str]
      4
    }
  
    def baboonDomainVersion: String = SearchRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = SearchRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = SearchRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[SearchRequest]] = Lazy(SearchRequest_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[SearchRequest]] = cachedLazyInstance
    override def instance: BaboonBinCodec[SearchRequest] = LazyInstance.value
  }
}