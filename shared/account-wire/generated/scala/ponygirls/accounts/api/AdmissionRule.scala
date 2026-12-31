import scala.util.Try
import io.circe.Decoder.{decodeBoolean, decodeList, decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ponygirls.accounts.api {
  final case class AdmissionRule(
    name: String,
    provider: String,
    everyone: Boolean,
    asserted: List[Requirement],
    identity: Option[RuleIdentity],
    outcome: String
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = AdmissionRule.baboonDomainVersion
    override def baboonDomainIdentifier: String = AdmissionRule.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = AdmissionRule.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = AdmissionRule.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = AdmissionRule.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = AdmissionRule.baboonMinReaderVersions
  }
  
  object AdmissionRule {
    def baboonDomainVersion: String = "1.0.0"
    def baboonDomainIdentifier: String = "ponygirls.accounts.api"
    def baboonTypeIdentifier: String = "ponygirls.accounts.api/:#AdmissionRule"
    private lazy val _baboonSameInVersions: List[String] = List("1.0.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("1.0.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "1.0.0", "prefix-compact" -> "1.0.0", "prefix-any-mode" -> "1.0.0", "identical" -> "1.0.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[AdmissionRule] = AdmissionRule_JsonCodec.instance
    def codecUeba: BaboonBinCodec[AdmissionRule] = AdmissionRule_UEBACodec.instance
  }
  
  object AdmissionRule_JsonCodec extends BaboonJsonCodec.BaseGenerated[AdmissionRule, BaboonJsonCodec[AdmissionRule]] {
    def encode(ctx: BaboonCodecContext, value: AdmissionRule): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "name" -> Json.fromString(value.name),
        "provider" -> Json.fromString(value.provider),
        "everyone" -> Json.fromBoolean(value.everyone),
        "asserted" -> Json.fromValues(value.asserted.map(e => Requirement_JsonCodec.instance.encode(ctx, e))),
        "identity" -> value.identity.map(v => RuleIdentity_JsonCodec.instance.encode(ctx, v)).getOrElse(Json.Null),
        "outcome" -> Json.fromString(value.outcome)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, AdmissionRule] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            name <- getField(jsonObject, "name").flatMap(v => decodeString(v.hcursor))
            provider <- getField(jsonObject, "provider").flatMap(v => decodeString(v.hcursor))
            everyone <- getField(jsonObject, "everyone").flatMap(v => decodeBoolean(v.hcursor))
            asserted <- getField(jsonObject, "asserted").flatMap(v => decodeList(Requirement_JsonCodec.circeDecoder)(v.hcursor))
            identity <- getField(jsonObject, "identity").flatMap(v => decodeOption(RuleIdentity_JsonCodec.circeDecoder)(v.hcursor))
            outcome <- getField(jsonObject, "outcome").flatMap(v => decodeString(v.hcursor))
          } yield AdmissionRule(name,provider,everyone,asserted,identity,outcome)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to AdmissionRule: object expected"))
      }
    }
  
    def baboonDomainVersion: String = AdmissionRule.baboonDomainVersion
    
    def baboonDomainIdentifier: String = AdmissionRule.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = AdmissionRule.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[AdmissionRule]] = Lazy(AdmissionRule_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[AdmissionRule]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[AdmissionRule] = LazyInstance.value
  }
  
  
  object AdmissionRule_UEBACodec extends BaboonBinCodec.BaseGenerated[AdmissionRule, BaboonBinCodec[AdmissionRule]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: AdmissionRule): Unit = {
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
              // name: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.name)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // provider: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.provider)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // everyone: #bit
              val before = writeMemoryStream.size()
              fakeWriter.writeBoolean(value.everyone)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // asserted: #lst[ponygirls.accounts.api/:#Requirement]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.asserted.size)
              value.asserted.foreach {
                i =>
                  Requirement_UEBACodec.instance.encode(ctx, fakeWriter, i)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // identity: #opt[ponygirls.accounts.api/:#RuleIdentity]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.identity.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                RuleIdentity_UEBACodec.instance.encode(ctx, fakeWriter, value.identity.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // outcome: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.outcome)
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
        BaboonBinTools.writeString(writer, value.name)
        BaboonBinTools.writeString(writer, value.provider)
        writer.writeBoolean(value.everyone)
        writer.writeInt(value.asserted.size)
        value.asserted.foreach {
          i =>
            Requirement_UEBACodec.instance.encode(ctx, writer, i)
        }
        if (value.identity.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          RuleIdentity_UEBACodec.instance.encode(ctx, writer, value.identity.get)
        }
        BaboonBinTools.writeString(writer, value.outcome)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, AdmissionRule] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          AdmissionRule(
            name = _root_.ponygirls.wire.Ueba.string(wire),
            provider = _root_.ponygirls.wire.Ueba.string(wire),
            everyone = _root_.ponygirls.wire.Ueba.flag(wire),
            asserted = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => Requirement_UEBACodec.instance.decode(ctx, wire).toTry.get).toList,
            identity = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(RuleIdentity_UEBACodec.instance.decode(ctx, wire).toTry.get)),
            outcome = _root_.ponygirls.wire.Ueba.string(wire)
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // name: #str
      // provider: #str
      // asserted: #lst[ponygirls.accounts.api/:#Requirement]
      // identity: #opt[ponygirls.accounts.api/:#RuleIdentity]
      // outcome: #str
      5
    }
  
    def baboonDomainVersion: String = AdmissionRule.baboonDomainVersion
    
    def baboonDomainIdentifier: String = AdmissionRule.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = AdmissionRule.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[AdmissionRule]] = Lazy(AdmissionRule_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[AdmissionRule]] = cachedLazyInstance
    override def instance: BaboonBinCodec[AdmissionRule] = LazyInstance.value
  }
}