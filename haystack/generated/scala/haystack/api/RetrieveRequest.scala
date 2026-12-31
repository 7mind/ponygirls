import scala.util.Try
import io.circe.Decoder.{decodeBoolean, decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package haystack.api {
  final case class RetrieveRequest(
    query: String,
    mode: RetrievalMode,
    project: Option[String],
    includeArchived: Boolean,
    offset: Int,
    limit: Int
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = RetrieveRequest.baboonDomainVersion
    override def baboonDomainIdentifier: String = RetrieveRequest.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = RetrieveRequest.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = RetrieveRequest.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = RetrieveRequest.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = RetrieveRequest.baboonMinReaderVersions
  }
  
  object RetrieveRequest {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "haystack.api"
    def baboonTypeIdentifier: String = "haystack.api/:#RetrieveRequest"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[RetrieveRequest] = RetrieveRequest_JsonCodec.instance
    def codecUeba: BaboonBinCodec[RetrieveRequest] = RetrieveRequest_UEBACodec.instance
  }
  
  object RetrieveRequest_JsonCodec extends BaboonJsonCodec.BaseGenerated[RetrieveRequest, BaboonJsonCodec[RetrieveRequest]] {
    def encode(ctx: BaboonCodecContext, value: RetrieveRequest): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "query" -> Json.fromString(value.query),
        "mode" -> RetrievalMode_JsonCodec.instance.encode(ctx, value.mode),
        "project" -> value.project.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "includeArchived" -> Json.fromBoolean(value.includeArchived),
        "offset" -> Json.fromInt(value.offset),
        "limit" -> Json.fromInt(value.limit)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, RetrieveRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            query <- getField(jsonObject, "query").flatMap(v => decodeString(v.hcursor))
            mode <- getField(jsonObject, "mode").flatMap(v => RetrievalMode_JsonCodec.circeDecoder(v.hcursor))
            project <- getField(jsonObject, "project").flatMap(v => decodeOption(decodeString)(v.hcursor))
            includeArchived <- getField(jsonObject, "includeArchived").flatMap(v => decodeBoolean(v.hcursor))
            offset <- getField(jsonObject, "offset").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            limit <- getField(jsonObject, "limit").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
          } yield RetrieveRequest(query,mode,project,includeArchived,offset,limit)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to RetrieveRequest: object expected"))
      }
    }
  
    def baboonDomainVersion: String = RetrieveRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = RetrieveRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = RetrieveRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[RetrieveRequest]] = Lazy(RetrieveRequest_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[RetrieveRequest]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[RetrieveRequest] = LazyInstance.value
  }
  
  
  object RetrieveRequest_UEBACodec extends BaboonBinCodec.BaseGenerated[RetrieveRequest, BaboonBinCodec[RetrieveRequest]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: RetrieveRequest): Unit = {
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
              // mode: haystack.api/:#RetrievalMode
              val before = writeMemoryStream.size()
              RetrievalMode_UEBACodec.instance.encode(ctx, fakeWriter, value.mode)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // project: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.project.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.project.get)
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
        RetrievalMode_UEBACodec.instance.encode(ctx, writer, value.mode)
        if (value.project.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.project.get)
        }
        writer.writeBoolean(value.includeArchived)
        writer.writeInt(value.offset)
        writer.writeInt(value.limit)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, RetrieveRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          RetrieveRequest(
            query = _root_.ponygirls.wire.Ueba.string(wire),
            mode = RetrievalMode_UEBACodec.instance.decode(ctx, wire).toTry.get,
            project = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            includeArchived = _root_.ponygirls.wire.Ueba.flag(wire),
            offset = wire.readInt(),
            limit = wire.readInt()
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // query: #str
      // project: #opt[#str]
      2
    }
  
    def baboonDomainVersion: String = RetrieveRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = RetrieveRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = RetrieveRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[RetrieveRequest]] = Lazy(RetrieveRequest_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[RetrieveRequest]] = cachedLazyInstance
    override def instance: BaboonBinCodec[RetrieveRequest] = LazyInstance.value
  }
}