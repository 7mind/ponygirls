import scala.util.Try
import io.circe.Decoder.{decodeList, decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package manure.api {
  final case class CataloguePage(
    artifacts: List[Artifact],
    nextCursor: Option[String]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = CataloguePage.baboonDomainVersion
    override def baboonDomainIdentifier: String = CataloguePage.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = CataloguePage.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = CataloguePage.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = CataloguePage.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = CataloguePage.baboonMinReaderVersions
  }
  
  object CataloguePage {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "manure.api"
    def baboonTypeIdentifier: String = "manure.api/:#CataloguePage"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[CataloguePage] = CataloguePage_JsonCodec.instance
    def codecUeba: BaboonBinCodec[CataloguePage] = CataloguePage_UEBACodec.instance
  }
  
  object CataloguePage_JsonCodec extends BaboonJsonCodec.BaseGenerated[CataloguePage, BaboonJsonCodec[CataloguePage]] {
    def encode(ctx: BaboonCodecContext, value: CataloguePage): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "artifacts" -> Json.fromValues(value.artifacts.map(e => Artifact_JsonCodec.instance.encode(ctx, e))),
        "nextCursor" -> value.nextCursor.map(v => Json.fromString(v)).getOrElse(Json.Null)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, CataloguePage] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            artifacts <- getField(jsonObject, "artifacts").flatMap(v => decodeList(Artifact_JsonCodec.circeDecoder)(v.hcursor))
            nextCursor <- getField(jsonObject, "nextCursor").flatMap(v => decodeOption(decodeString)(v.hcursor))
          } yield CataloguePage(artifacts,nextCursor)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to CataloguePage: object expected"))
      }
    }
  
    def baboonDomainVersion: String = CataloguePage.baboonDomainVersion
    
    def baboonDomainIdentifier: String = CataloguePage.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = CataloguePage.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[CataloguePage]] = Lazy(CataloguePage_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[CataloguePage]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[CataloguePage] = LazyInstance.value
  }
  
  
  object CataloguePage_UEBACodec extends BaboonBinCodec.BaseGenerated[CataloguePage, BaboonBinCodec[CataloguePage]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: CataloguePage): Unit = {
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
              // artifacts: #lst[manure.api/:#Artifact]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.artifacts.size)
              value.artifacts.foreach {
                i =>
                  Artifact_UEBACodec.instance.encode(ctx, fakeWriter, i)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // nextCursor: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.nextCursor.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.nextCursor.get)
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
        writer.writeInt(value.artifacts.size)
        value.artifacts.foreach {
          i =>
            Artifact_UEBACodec.instance.encode(ctx, writer, i)
        }
        if (value.nextCursor.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.nextCursor.get)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, CataloguePage] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          CataloguePage(
            artifacts = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => Artifact_UEBACodec.instance.decode(ctx, wire).toTry.get).toList,
            nextCursor = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire)))
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // artifacts: #lst[manure.api/:#Artifact]
      // nextCursor: #opt[#str]
      2
    }
  
    def baboonDomainVersion: String = CataloguePage.baboonDomainVersion
    
    def baboonDomainIdentifier: String = CataloguePage.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = CataloguePage.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[CataloguePage]] = Lazy(CataloguePage_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[CataloguePage]] = cachedLazyInstance
    override def instance: BaboonBinCodec[CataloguePage] = LazyInstance.value
  }
}