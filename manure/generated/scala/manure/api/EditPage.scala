import scala.util.Try
import io.circe.Decoder.{decodeList, decodeOption}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package manure.api {
  final case class EditPage(
    edits: List[Edit],
    nextBefore: Option[Long]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = EditPage.baboonDomainVersion
    override def baboonDomainIdentifier: String = EditPage.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = EditPage.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = EditPage.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = EditPage.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = EditPage.baboonMinReaderVersions
  }
  
  object EditPage {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "manure.api"
    def baboonTypeIdentifier: String = "manure.api/:#EditPage"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[EditPage] = EditPage_JsonCodec.instance
    def codecUeba: BaboonBinCodec[EditPage] = EditPage_UEBACodec.instance
  }
  
  object EditPage_JsonCodec extends BaboonJsonCodec.BaseGenerated[EditPage, BaboonJsonCodec[EditPage]] {
    def encode(ctx: BaboonCodecContext, value: EditPage): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "edits" -> Json.fromValues(value.edits.map(e => Edit_JsonCodec.instance.encode(ctx, e))),
        "nextBefore" -> value.nextBefore.map(v => Json.fromString(v.toString)).getOrElse(Json.Null)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, EditPage] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            edits <- getField(jsonObject, "edits").flatMap(v => decodeList(Edit_JsonCodec.circeDecoder)(v.hcursor))
            nextBefore <- getField(jsonObject, "nextBefore").flatMap(v => decodeOption(BaboonJsonCodec.decodeLong)(v.hcursor))
          } yield EditPage(edits,nextBefore)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to EditPage: object expected"))
      }
    }
  
    def baboonDomainVersion: String = EditPage.baboonDomainVersion
    
    def baboonDomainIdentifier: String = EditPage.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = EditPage.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[EditPage]] = Lazy(EditPage_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[EditPage]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[EditPage] = LazyInstance.value
  }
  
  
  object EditPage_UEBACodec extends BaboonBinCodec.BaseGenerated[EditPage, BaboonBinCodec[EditPage]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: EditPage): Unit = {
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
              // edits: #lst[manure.api/:#Edit]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.edits.size)
              value.edits.foreach {
                i =>
                  Edit_UEBACodec.instance.encode(ctx, fakeWriter, i)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // nextBefore: #opt[#i64]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.nextBefore.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                fakeWriter.writeLong(value.nextBefore.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(Set(9, 1).contains(length), "Invalid UEBA field length: " + length)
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
        writer.writeInt(value.edits.size)
        value.edits.foreach {
          i =>
            Edit_UEBACodec.instance.encode(ctx, writer, i)
        }
        if (value.nextBefore.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          writer.writeLong(value.nextBefore.get)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, EditPage] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          EditPage(
            edits = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => Edit_UEBACodec.instance.decode(ctx, wire).toTry.get).toList,
            nextBefore = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(wire.readLong()))
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // edits: #lst[manure.api/:#Edit]
      // nextBefore: #opt[#i64]
      2
    }
  
    def baboonDomainVersion: String = EditPage.baboonDomainVersion
    
    def baboonDomainIdentifier: String = EditPage.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = EditPage.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[EditPage]] = Lazy(EditPage_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[EditPage]] = cachedLazyInstance
    override def instance: BaboonBinCodec[EditPage] = LazyInstance.value
  }
}