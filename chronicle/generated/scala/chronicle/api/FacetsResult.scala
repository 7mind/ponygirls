import scala.util.Try
import io.circe.Decoder.decodeList
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package chronicle.api {
  final case class FacetsResult(
    projects: List[Facet],
    branches: List[Facet],
    tags: List[Facet]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = FacetsResult.baboonDomainVersion
    override def baboonDomainIdentifier: String = FacetsResult.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = FacetsResult.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = FacetsResult.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = FacetsResult.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = FacetsResult.baboonMinReaderVersions
  }
  
  object FacetsResult {
    def baboonDomainVersion: String = "1.9.0"
    def baboonDomainIdentifier: String = "chronicle.api"
    def baboonTypeIdentifier: String = "chronicle.api/:#FacetsResult"
    private lazy val _baboonSameInVersions: List[String] = List("1.9.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.9.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.9.0", "prefix-compact" -> "1.9.0", "prefix-any-mode" -> "1.9.0", "identical" -> "1.9.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[FacetsResult] = FacetsResult_JsonCodec.instance
    def codecUeba: BaboonBinCodec[FacetsResult] = FacetsResult_UEBACodec.instance
  }
  
  object FacetsResult_JsonCodec extends BaboonJsonCodec.BaseGenerated[FacetsResult, BaboonJsonCodec[FacetsResult]] {
    def encode(ctx: BaboonCodecContext, value: FacetsResult): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "projects" -> Json.fromValues(value.projects.map(e => Facet_JsonCodec.instance.encode(ctx, e))),
        "branches" -> Json.fromValues(value.branches.map(e => Facet_JsonCodec.instance.encode(ctx, e))),
        "tags" -> Json.fromValues(value.tags.map(e => Facet_JsonCodec.instance.encode(ctx, e)))
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, FacetsResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            projects <- getField(jsonObject, "projects").flatMap(v => decodeList(Facet_JsonCodec.circeDecoder)(v.hcursor))
            branches <- getField(jsonObject, "branches").flatMap(v => decodeList(Facet_JsonCodec.circeDecoder)(v.hcursor))
            tags <- getField(jsonObject, "tags").flatMap(v => decodeList(Facet_JsonCodec.circeDecoder)(v.hcursor))
          } yield FacetsResult(projects,branches,tags)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to FacetsResult: object expected"))
      }
    }
  
    def baboonDomainVersion: String = FacetsResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = FacetsResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = FacetsResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[FacetsResult]] = Lazy(FacetsResult_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[FacetsResult]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[FacetsResult] = LazyInstance.value
  }
  
  
  object FacetsResult_UEBACodec extends BaboonBinCodec.BaseGenerated[FacetsResult, BaboonBinCodec[FacetsResult]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: FacetsResult): Unit = {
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
              // projects: #lst[chronicle.api/:#Facet]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.projects.size)
              value.projects.foreach {
                i =>
                  Facet_UEBACodec.instance.encode(ctx, fakeWriter, i)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // branches: #lst[chronicle.api/:#Facet]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.branches.size)
              value.branches.foreach {
                i =>
                  Facet_UEBACodec.instance.encode(ctx, fakeWriter, i)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // tags: #lst[chronicle.api/:#Facet]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.tags.size)
              value.tags.foreach {
                i =>
                  Facet_UEBACodec.instance.encode(ctx, fakeWriter, i)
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
        writer.writeInt(value.projects.size)
        value.projects.foreach {
          i =>
            Facet_UEBACodec.instance.encode(ctx, writer, i)
        }
        writer.writeInt(value.branches.size)
        value.branches.foreach {
          i =>
            Facet_UEBACodec.instance.encode(ctx, writer, i)
        }
        writer.writeInt(value.tags.size)
        value.tags.foreach {
          i =>
            Facet_UEBACodec.instance.encode(ctx, writer, i)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, FacetsResult] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          FacetsResult(
            projects = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => Facet_UEBACodec.instance.decode(ctx, wire).toTry.get).toList,
            branches = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => Facet_UEBACodec.instance.decode(ctx, wire).toTry.get).toList,
            tags = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => Facet_UEBACodec.instance.decode(ctx, wire).toTry.get).toList
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // projects: #lst[chronicle.api/:#Facet]
      // branches: #lst[chronicle.api/:#Facet]
      // tags: #lst[chronicle.api/:#Facet]
      3
    }
  
    def baboonDomainVersion: String = FacetsResult.baboonDomainVersion
    
    def baboonDomainIdentifier: String = FacetsResult.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = FacetsResult.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[FacetsResult]] = Lazy(FacetsResult_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[FacetsResult]] = cachedLazyInstance
    override def instance: BaboonBinCodec[FacetsResult] = LazyInstance.value
  }
}