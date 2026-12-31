import scala.util.Try
import io.circe.Decoder.{decodeList, decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ontology.api {
  final case class ReadRequest(
    scope: String,
    view: ReadView,
    targets: List[Ref],
    cursor: Option[String],
    limit: Int
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = ReadRequest.baboonDomainVersion
    override def baboonDomainIdentifier: String = ReadRequest.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = ReadRequest.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = ReadRequest.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = ReadRequest.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = ReadRequest.baboonMinReaderVersions
  }
  
  object ReadRequest {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "ontology.api"
    def baboonTypeIdentifier: String = "ontology.api/:#ReadRequest"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[ReadRequest] = ReadRequest_JsonCodec.instance
    def codecUeba: BaboonBinCodec[ReadRequest] = ReadRequest_UEBACodec.instance
  }
  
  object ReadRequest_JsonCodec extends BaboonJsonCodec.BaseGenerated[ReadRequest, BaboonJsonCodec[ReadRequest]] {
    def encode(ctx: BaboonCodecContext, value: ReadRequest): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "scope" -> Json.fromString(value.scope),
        "view" -> ReadView_JsonCodec.instance.encode(ctx, value.view),
        "targets" -> Json.fromValues(value.targets.map(e => Ref_JsonCodec.instance.encode(ctx, e))),
        "cursor" -> value.cursor.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "limit" -> Json.fromInt(value.limit)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ReadRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            scope <- getField(jsonObject, "scope").flatMap(v => decodeString(v.hcursor))
            view <- getField(jsonObject, "view").flatMap(v => ReadView_JsonCodec.circeDecoder(v.hcursor))
            targets <- getField(jsonObject, "targets").flatMap(v => decodeList(Ref_JsonCodec.circeDecoder)(v.hcursor))
            cursor <- getField(jsonObject, "cursor").flatMap(v => decodeOption(decodeString)(v.hcursor))
            limit <- getField(jsonObject, "limit").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
          } yield ReadRequest(scope,view,targets,cursor,limit)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to ReadRequest: object expected"))
      }
    }
  
    def baboonDomainVersion: String = ReadRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ReadRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ReadRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ReadRequest]] = Lazy(ReadRequest_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[ReadRequest]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[ReadRequest] = LazyInstance.value
  }
  
  
  object ReadRequest_UEBACodec extends BaboonBinCodec.BaseGenerated[ReadRequest, BaboonBinCodec[ReadRequest]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ReadRequest): Unit = {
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
              // view: ontology.api/:#ReadView
              val before = writeMemoryStream.size()
              ReadView_UEBACodec.instance.encode(ctx, fakeWriter, value.view)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // targets: #lst[ontology.api/:#Ref]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.targets.size)
              value.targets.foreach {
                i =>
                  Ref_UEBACodec.instance.encode(ctx, fakeWriter, i)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // cursor: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.cursor.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.cursor.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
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
        BaboonBinTools.writeString(writer, value.scope)
        ReadView_UEBACodec.instance.encode(ctx, writer, value.view)
        writer.writeInt(value.targets.size)
        value.targets.foreach {
          i =>
            Ref_UEBACodec.instance.encode(ctx, writer, i)
        }
        if (value.cursor.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.cursor.get)
        }
        writer.writeInt(value.limit)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ReadRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          ReadRequest(
            scope = _root_.ponygirls.wire.Ueba.string(wire),
            view = ReadView_UEBACodec.instance.decode(ctx, wire).toTry.get,
            targets = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => Ref_UEBACodec.instance.decode(ctx, wire).toTry.get).toList,
            cursor = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            limit = wire.readInt()
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // scope: #str
      // targets: #lst[ontology.api/:#Ref]
      // cursor: #opt[#str]
      3
    }
  
    def baboonDomainVersion: String = ReadRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ReadRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ReadRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ReadRequest]] = Lazy(ReadRequest_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[ReadRequest]] = cachedLazyInstance
    override def instance: BaboonBinCodec[ReadRequest] = LazyInstance.value
  }
}