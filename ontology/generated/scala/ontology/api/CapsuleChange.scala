import scala.util.Try
import io.circe.Decoder.{decodeList, decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ontology.api {
  final case class CapsuleChange(
    previous: Option[Ref],
    current: Option[Ref],
    account: Ref,
    reason: Option[String],
    basis: List[Ref],
    humanBasis: List[Ref]
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = CapsuleChange.baboonDomainVersion
    override def baboonDomainIdentifier: String = CapsuleChange.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = CapsuleChange.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = CapsuleChange.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = CapsuleChange.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = CapsuleChange.baboonMinReaderVersions
  }
  
  object CapsuleChange {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "ontology.api"
    def baboonTypeIdentifier: String = "ontology.api/:#CapsuleChange"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[CapsuleChange] = CapsuleChange_JsonCodec.instance
    def codecUeba: BaboonBinCodec[CapsuleChange] = CapsuleChange_UEBACodec.instance
  }
  
  object CapsuleChange_JsonCodec extends BaboonJsonCodec.BaseGenerated[CapsuleChange, BaboonJsonCodec[CapsuleChange]] {
    def encode(ctx: BaboonCodecContext, value: CapsuleChange): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "previous" -> value.previous.map(v => Ref_JsonCodec.instance.encode(ctx, v)).getOrElse(Json.Null),
        "current" -> value.current.map(v => Ref_JsonCodec.instance.encode(ctx, v)).getOrElse(Json.Null),
        "account" -> Ref_JsonCodec.instance.encode(ctx, value.account),
        "reason" -> value.reason.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "basis" -> Json.fromValues(value.basis.map(e => Ref_JsonCodec.instance.encode(ctx, e))),
        "humanBasis" -> Json.fromValues(value.humanBasis.map(e => Ref_JsonCodec.instance.encode(ctx, e)))
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, CapsuleChange] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            previous <- getField(jsonObject, "previous").flatMap(v => decodeOption(Ref_JsonCodec.circeDecoder)(v.hcursor))
            current <- getField(jsonObject, "current").flatMap(v => decodeOption(Ref_JsonCodec.circeDecoder)(v.hcursor))
            account <- getField(jsonObject, "account").flatMap(v => Ref_JsonCodec.circeDecoder(v.hcursor))
            reason <- getField(jsonObject, "reason").flatMap(v => decodeOption(decodeString)(v.hcursor))
            basis <- getField(jsonObject, "basis").flatMap(v => decodeList(Ref_JsonCodec.circeDecoder)(v.hcursor))
            humanBasis <- getField(jsonObject, "humanBasis").flatMap(v => decodeList(Ref_JsonCodec.circeDecoder)(v.hcursor))
          } yield CapsuleChange(previous,current,account,reason,basis,humanBasis)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to CapsuleChange: object expected"))
      }
    }
  
    def baboonDomainVersion: String = CapsuleChange.baboonDomainVersion
    
    def baboonDomainIdentifier: String = CapsuleChange.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = CapsuleChange.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[CapsuleChange]] = Lazy(CapsuleChange_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[CapsuleChange]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[CapsuleChange] = LazyInstance.value
  }
  
  
  object CapsuleChange_UEBACodec extends BaboonBinCodec.BaseGenerated[CapsuleChange, BaboonBinCodec[CapsuleChange]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: CapsuleChange): Unit = {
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
              // previous: #opt[ontology.api/:#Ref]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.previous.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                Ref_UEBACodec.instance.encode(ctx, fakeWriter, value.previous.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(Set(22, 1).contains(length), "Invalid UEBA field length: " + length)
            }
            {
              // current: #opt[ontology.api/:#Ref]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.current.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                Ref_UEBACodec.instance.encode(ctx, fakeWriter, value.current.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(Set(22, 1).contains(length), "Invalid UEBA field length: " + length)
            }
            {
              // account: ontology.api/:#Ref
              val before = writeMemoryStream.size()
              Ref_UEBACodec.instance.encode(ctx, fakeWriter, value.account)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 21, "Invalid UEBA field length: " + length)
            }
            {
              // reason: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.reason.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.reason.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // basis: #lst[ontology.api/:#Ref]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.basis.size)
              value.basis.foreach {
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
              // humanBasis: #lst[ontology.api/:#Ref]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.humanBasis.size)
              value.humanBasis.foreach {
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
        if (value.previous.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          Ref_UEBACodec.instance.encode(ctx, writer, value.previous.get)
        }
        if (value.current.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          Ref_UEBACodec.instance.encode(ctx, writer, value.current.get)
        }
        Ref_UEBACodec.instance.encode(ctx, writer, value.account)
        if (value.reason.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.reason.get)
        }
        writer.writeInt(value.basis.size)
        value.basis.foreach {
          i =>
            Ref_UEBACodec.instance.encode(ctx, writer, i)
        }
        writer.writeInt(value.humanBasis.size)
        value.humanBasis.foreach {
          i =>
            Ref_UEBACodec.instance.encode(ctx, writer, i)
        }
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, CapsuleChange] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          CapsuleChange(
            previous = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(Ref_UEBACodec.instance.decode(ctx, wire).toTry.get)),
            current = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(Ref_UEBACodec.instance.decode(ctx, wire).toTry.get)),
            account = Ref_UEBACodec.instance.decode(ctx, wire).toTry.get,
            reason = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            basis = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => Ref_UEBACodec.instance.decode(ctx, wire).toTry.get).toList,
            humanBasis = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => Ref_UEBACodec.instance.decode(ctx, wire).toTry.get).toList
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // previous: #opt[ontology.api/:#Ref]
      // current: #opt[ontology.api/:#Ref]
      // reason: #opt[#str]
      // basis: #lst[ontology.api/:#Ref]
      // humanBasis: #lst[ontology.api/:#Ref]
      5
    }
  
    def baboonDomainVersion: String = CapsuleChange.baboonDomainVersion
    
    def baboonDomainIdentifier: String = CapsuleChange.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = CapsuleChange.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[CapsuleChange]] = Lazy(CapsuleChange_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[CapsuleChange]] = cachedLazyInstance
    override def instance: BaboonBinCodec[CapsuleChange] = LazyInstance.value
  }
}