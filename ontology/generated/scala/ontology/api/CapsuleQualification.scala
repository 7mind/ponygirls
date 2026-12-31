import scala.util.Try
import io.circe.Decoder.decodeList
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ontology.api {
  final case class CapsuleQualification(
    code: CapsuleQualificationCode,
    subjects: List[Ref]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = CapsuleQualification.baboonDomainVersion
    override def baboonDomainIdentifier: String = CapsuleQualification.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = CapsuleQualification.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = CapsuleQualification.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = CapsuleQualification.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = CapsuleQualification.baboonMinReaderVersions
  }
  
  object CapsuleQualification {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "ontology.api"
    def baboonTypeIdentifier: String = "ontology.api/:#CapsuleQualification"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[CapsuleQualification] = CapsuleQualification_JsonCodec.instance
    def codecUeba: BaboonBinCodec[CapsuleQualification] = CapsuleQualification_UEBACodec.instance
  }
  
  object CapsuleQualification_JsonCodec extends BaboonJsonCodec.BaseGenerated[CapsuleQualification, BaboonJsonCodec[CapsuleQualification]] {
    def encode(ctx: BaboonCodecContext, value: CapsuleQualification): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "code" -> CapsuleQualificationCode_JsonCodec.instance.encode(ctx, value.code),
        "subjects" -> Json.fromValues(value.subjects.map(e => Ref_JsonCodec.instance.encode(ctx, e)))
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, CapsuleQualification] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            code <- getField(jsonObject, "code").flatMap(v => CapsuleQualificationCode_JsonCodec.circeDecoder(v.hcursor))
            subjects <- getField(jsonObject, "subjects").flatMap(v => decodeList(Ref_JsonCodec.circeDecoder)(v.hcursor))
          } yield CapsuleQualification(code,subjects)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to CapsuleQualification: object expected"))
      }
    }
  
    def baboonDomainVersion: String = CapsuleQualification.baboonDomainVersion
    
    def baboonDomainIdentifier: String = CapsuleQualification.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = CapsuleQualification.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[CapsuleQualification]] = Lazy(CapsuleQualification_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[CapsuleQualification]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[CapsuleQualification] = LazyInstance.value
  }
  
  
  object CapsuleQualification_UEBACodec extends BaboonBinCodec.BaseGenerated[CapsuleQualification, BaboonBinCodec[CapsuleQualification]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: CapsuleQualification): Unit = {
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
              // code: ontology.api/:#CapsuleQualificationCode
              val before = writeMemoryStream.size()
              CapsuleQualificationCode_UEBACodec.instance.encode(ctx, fakeWriter, value.code)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // subjects: #lst[ontology.api/:#Ref]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.subjects.size)
              value.subjects.foreach {
                i =>
                  Ref_UEBACodec.instance.encode(ctx, fakeWriter, i)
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
        CapsuleQualificationCode_UEBACodec.instance.encode(ctx, writer, value.code)
        writer.writeInt(value.subjects.size)
        value.subjects.foreach {
          i =>
            Ref_UEBACodec.instance.encode(ctx, writer, i)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, CapsuleQualification] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          CapsuleQualification(
            code = CapsuleQualificationCode_UEBACodec.instance.decode(ctx, wire).toTry.get,
            subjects = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => Ref_UEBACodec.instance.decode(ctx, wire).toTry.get).toList
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // subjects: #lst[ontology.api/:#Ref]
      1
    }
  
    def baboonDomainVersion: String = CapsuleQualification.baboonDomainVersion
    
    def baboonDomainIdentifier: String = CapsuleQualification.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = CapsuleQualification.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[CapsuleQualification]] = Lazy(CapsuleQualification_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[CapsuleQualification]] = cachedLazyInstance
    override def instance: BaboonBinCodec[CapsuleQualification] = LazyInstance.value
  }
}