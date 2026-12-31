import scala.util.Try
import io.circe.Decoder.{decodeBoolean, decodeList, decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package manure.api {
  final case class CatalogueQuery(
    query: String,
    includeExpired: Boolean,
    visibility: Option[Visibility],
    state: Option[ArtifactState],
    sort: CatalogueSort,
    direction: SortDirection,
    limit: Int,
    cursor: Option[String],
    tags: List[String],
    hostname: Option[String],
    projectPath: Option[String]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = CatalogueQuery.baboonDomainVersion
    override def baboonDomainIdentifier: String = CatalogueQuery.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = CatalogueQuery.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = CatalogueQuery.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = CatalogueQuery.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = CatalogueQuery.baboonMinReaderVersions
  }
  
  object CatalogueQuery {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "manure.api"
    def baboonTypeIdentifier: String = "manure.api/:#CatalogueQuery"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[CatalogueQuery] = CatalogueQuery_JsonCodec.instance
    def codecUeba: BaboonBinCodec[CatalogueQuery] = CatalogueQuery_UEBACodec.instance
  }
  
  object CatalogueQuery_JsonCodec extends BaboonJsonCodec.BaseGenerated[CatalogueQuery, BaboonJsonCodec[CatalogueQuery]] {
    def encode(ctx: BaboonCodecContext, value: CatalogueQuery): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "query" -> Json.fromString(value.query),
        "includeExpired" -> Json.fromBoolean(value.includeExpired),
        "visibility" -> value.visibility.map(v => Visibility_JsonCodec.instance.encode(ctx, v)).getOrElse(Json.Null),
        "state" -> value.state.map(v => ArtifactState_JsonCodec.instance.encode(ctx, v)).getOrElse(Json.Null),
        "sort" -> CatalogueSort_JsonCodec.instance.encode(ctx, value.sort),
        "direction" -> SortDirection_JsonCodec.instance.encode(ctx, value.direction),
        "limit" -> Json.fromInt(value.limit),
        "cursor" -> value.cursor.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "tags" -> Json.fromValues(value.tags.map(e => Json.fromString(e))),
        "hostname" -> value.hostname.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "projectPath" -> value.projectPath.map(v => Json.fromString(v)).getOrElse(Json.Null)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, CatalogueQuery] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            query <- getField(jsonObject, "query").flatMap(v => decodeString(v.hcursor))
            includeExpired <- getField(jsonObject, "includeExpired").flatMap(v => decodeBoolean(v.hcursor))
            visibility <- getField(jsonObject, "visibility").flatMap(v => decodeOption(Visibility_JsonCodec.circeDecoder)(v.hcursor))
            state <- getField(jsonObject, "state").flatMap(v => decodeOption(ArtifactState_JsonCodec.circeDecoder)(v.hcursor))
            sort <- getField(jsonObject, "sort").flatMap(v => CatalogueSort_JsonCodec.circeDecoder(v.hcursor))
            direction <- getField(jsonObject, "direction").flatMap(v => SortDirection_JsonCodec.circeDecoder(v.hcursor))
            limit <- getField(jsonObject, "limit").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            cursor <- getField(jsonObject, "cursor").flatMap(v => decodeOption(decodeString)(v.hcursor))
            tags <- getField(jsonObject, "tags").flatMap(v => decodeList(decodeString)(v.hcursor))
            hostname <- getField(jsonObject, "hostname").flatMap(v => decodeOption(decodeString)(v.hcursor))
            projectPath <- getField(jsonObject, "projectPath").flatMap(v => decodeOption(decodeString)(v.hcursor))
          } yield CatalogueQuery(query,includeExpired,visibility,state,sort,direction,limit,cursor,tags,hostname,projectPath)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to CatalogueQuery: object expected"))
      }
    }
  
    def baboonDomainVersion: String = CatalogueQuery.baboonDomainVersion
    
    def baboonDomainIdentifier: String = CatalogueQuery.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = CatalogueQuery.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[CatalogueQuery]] = Lazy(CatalogueQuery_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[CatalogueQuery]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[CatalogueQuery] = LazyInstance.value
  }
  
  
  object CatalogueQuery_UEBACodec extends BaboonBinCodec.BaseGenerated[CatalogueQuery, BaboonBinCodec[CatalogueQuery]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: CatalogueQuery): Unit = {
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
              // includeExpired: #bit
              val before = writeMemoryStream.size()
              fakeWriter.writeBoolean(value.includeExpired)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // visibility: #opt[manure.api/:#Visibility]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.visibility.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                Visibility_UEBACodec.instance.encode(ctx, fakeWriter, value.visibility.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(Set(2, 1).contains(length), "Invalid UEBA field length: " + length)
            }
            {
              // state: #opt[manure.api/:#ArtifactState]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.state.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                ArtifactState_UEBACodec.instance.encode(ctx, fakeWriter, value.state.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(Set(2, 1).contains(length), "Invalid UEBA field length: " + length)
            }
            {
              // sort: manure.api/:#CatalogueSort
              val before = writeMemoryStream.size()
              CatalogueSort_UEBACodec.instance.encode(ctx, fakeWriter, value.sort)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // direction: manure.api/:#SortDirection
              val before = writeMemoryStream.size()
              SortDirection_UEBACodec.instance.encode(ctx, fakeWriter, value.direction)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // limit: #i32
              val before = writeMemoryStream.size()
              fakeWriter.writeInt(value.limit)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 4, "Invalid UEBA field length: " + length)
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
              // tags: #lst[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.tags.size)
              value.tags.foreach {
                i =>
                  BaboonBinTools.writeString(fakeWriter, i)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // hostname: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.hostname.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.hostname.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // projectPath: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.projectPath.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.projectPath.get)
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
        BaboonBinTools.writeString(writer, value.query)
        writer.writeBoolean(value.includeExpired)
        if (value.visibility.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          Visibility_UEBACodec.instance.encode(ctx, writer, value.visibility.get)
        }
        if (value.state.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          ArtifactState_UEBACodec.instance.encode(ctx, writer, value.state.get)
        }
        CatalogueSort_UEBACodec.instance.encode(ctx, writer, value.sort)
        SortDirection_UEBACodec.instance.encode(ctx, writer, value.direction)
        writer.writeInt(value.limit)
        if (value.cursor.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.cursor.get)
        }
        writer.writeInt(value.tags.size)
        value.tags.foreach {
          i =>
            BaboonBinTools.writeString(writer, i)
        }
        if (value.hostname.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.hostname.get)
        }
        if (value.projectPath.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.projectPath.get)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, CatalogueQuery] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          CatalogueQuery(
            query = _root_.ponygirls.wire.Ueba.string(wire),
            includeExpired = _root_.ponygirls.wire.Ueba.flag(wire),
            visibility = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(Visibility_UEBACodec.instance.decode(ctx, wire).toTry.get)),
            state = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(ArtifactState_UEBACodec.instance.decode(ctx, wire).toTry.get)),
            sort = CatalogueSort_UEBACodec.instance.decode(ctx, wire).toTry.get,
            direction = SortDirection_UEBACodec.instance.decode(ctx, wire).toTry.get,
            limit = wire.readInt(),
            cursor = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            tags = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => _root_.ponygirls.wire.Ueba.string(wire)).toList,
            hostname = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            projectPath = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire)))
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // query: #str
      // visibility: #opt[manure.api/:#Visibility]
      // state: #opt[manure.api/:#ArtifactState]
      // cursor: #opt[#str]
      // tags: #lst[#str]
      // hostname: #opt[#str]
      // projectPath: #opt[#str]
      7
    }
  
    def baboonDomainVersion: String = CatalogueQuery.baboonDomainVersion
    
    def baboonDomainIdentifier: String = CatalogueQuery.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = CatalogueQuery.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[CatalogueQuery]] = Lazy(CatalogueQuery_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[CatalogueQuery]] = cachedLazyInstance
    override def instance: BaboonBinCodec[CatalogueQuery] = LazyInstance.value
  }
}