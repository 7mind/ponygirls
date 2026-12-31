import scala.util.Try
import io.circe.Decoder.{decodeList, decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

package ontology.api {
  final case class StateEvent(
    ref: Ref,
    scope: String,
    subject: Ref,
    previous: Option[Ref],
    phase: Phase,
    result: Option[Resolution],
    resolution: Option[String],
    evidence: List[Ref],
    uncertainty: String,
    gateBasis: GateBasis,
    provenance: Provenance
  ) extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = StateEvent.baboonDomainVersion
    override def baboonDomainIdentifier: String = StateEvent.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = StateEvent.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = StateEvent.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = StateEvent.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = StateEvent.baboonMinReaderVersions
  }
  
  object StateEvent {
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "ontology.api"
    def baboonTypeIdentifier: String = "ontology.api/:#StateEvent"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[StateEvent] = StateEvent_JsonCodec.instance
    def codecUeba: BaboonBinCodec[StateEvent] = StateEvent_UEBACodec.instance
  }
  
  object StateEvent_JsonCodec extends BaboonJsonCodec.BaseGenerated[StateEvent, BaboonJsonCodec[StateEvent]] {
    def encode(ctx: BaboonCodecContext, value: StateEvent): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.obj(
        "ref" -> Ref_JsonCodec.instance.encode(ctx, value.ref),
        "scope" -> Json.fromString(value.scope),
        "subject" -> Ref_JsonCodec.instance.encode(ctx, value.subject),
        "previous" -> value.previous.map(v => Ref_JsonCodec.instance.encode(ctx, v)).getOrElse(Json.Null),
        "phase" -> Phase_JsonCodec.instance.encode(ctx, value.phase),
        "result" -> value.result.map(v => Resolution_JsonCodec.instance.encode(ctx, v)).getOrElse(Json.Null),
        "resolution" -> value.resolution.map(v => Json.fromString(v)).getOrElse(Json.Null),
        "evidence" -> Json.fromValues(value.evidence.map(e => Ref_JsonCodec.instance.encode(ctx, e))),
        "uncertainty" -> Json.fromString(value.uncertainty),
        "gateBasis" -> GateBasis_JsonCodec.instance.encode(ctx, value.gateBasis),
        "provenance" -> Provenance_JsonCodec.instance.encode(ctx, value.provenance)
      )
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, StateEvent] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) => for {
            ref <- getField(jsonObject, "ref").flatMap(v => Ref_JsonCodec.circeDecoder(v.hcursor))
            scope <- getField(jsonObject, "scope").flatMap(v => decodeString(v.hcursor))
            subject <- getField(jsonObject, "subject").flatMap(v => Ref_JsonCodec.circeDecoder(v.hcursor))
            previous <- getField(jsonObject, "previous").flatMap(v => decodeOption(Ref_JsonCodec.circeDecoder)(v.hcursor))
            phase <- getField(jsonObject, "phase").flatMap(v => Phase_JsonCodec.circeDecoder(v.hcursor))
            result <- getField(jsonObject, "result").flatMap(v => decodeOption(Resolution_JsonCodec.circeDecoder)(v.hcursor))
            resolution <- getField(jsonObject, "resolution").flatMap(v => decodeOption(decodeString)(v.hcursor))
            evidence <- getField(jsonObject, "evidence").flatMap(v => decodeList(Ref_JsonCodec.circeDecoder)(v.hcursor))
            uncertainty <- getField(jsonObject, "uncertainty").flatMap(v => decodeString(v.hcursor))
            gateBasis <- getField(jsonObject, "gateBasis").flatMap(v => GateBasis_JsonCodec.circeDecoder(v.hcursor))
            provenance <- getField(jsonObject, "provenance").flatMap(v => Provenance_JsonCodec.circeDecoder(v.hcursor))
          } yield StateEvent(ref,scope,subject,previous,phase,result,resolution,evidence,uncertainty,gateBasis,provenance)
        case _ => Left(new IllegalArgumentException("Cannot decode $wire to StateEvent: object expected"))
      }
    }
  
    def baboonDomainVersion: String = StateEvent.baboonDomainVersion
    
    def baboonDomainIdentifier: String = StateEvent.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = StateEvent.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[StateEvent]] = Lazy(StateEvent_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[StateEvent]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[StateEvent] = LazyInstance.value
  }
  
  
  object StateEvent_UEBACodec extends BaboonBinCodec.BaseGenerated[StateEvent, BaboonBinCodec[StateEvent]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: StateEvent): Unit = {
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
              // ref: ontology.api/:#Ref
              val before = writeMemoryStream.size()
              Ref_UEBACodec.instance.encode(ctx, fakeWriter, value.ref)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 21, "Invalid UEBA field length: " + length)
            }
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
              // subject: ontology.api/:#Ref
              val before = writeMemoryStream.size()
              Ref_UEBACodec.instance.encode(ctx, fakeWriter, value.subject)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 21, "Invalid UEBA field length: " + length)
            }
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
              // phase: ontology.api/:#Phase
              val before = writeMemoryStream.size()
              Phase_UEBACodec.instance.encode(ctx, fakeWriter, value.phase)
              val after = writeMemoryStream.size()
              val length = after - before
              require(length == 1, "Invalid UEBA field length: " + length)
            }
            {
              // result: #opt[ontology.api/:#Resolution]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.result.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                Resolution_UEBACodec.instance.encode(ctx, fakeWriter, value.result.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(Set(2, 1).contains(length), "Invalid UEBA field length: " + length)
            }
            {
              // resolution: #opt[#str]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              if (value.resolution.isEmpty) {
                fakeWriter.writeByte(0);
              }
              else {
                fakeWriter.writeByte(1);
                BaboonBinTools.writeString(fakeWriter, value.resolution.get)
              }
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // evidence: #lst[ontology.api/:#Ref]
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              fakeWriter.writeInt(value.evidence.size)
              value.evidence.foreach {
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
              // uncertainty: #str
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              BaboonBinTools.writeString(fakeWriter, value.uncertainty)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // gateBasis: ontology.api/:#GateBasis
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              GateBasis_UEBACodec.instance.encode(ctx, fakeWriter, value.gateBasis)
              val after = writeMemoryStream.size()
              val length = after - before
              writer.writeInt(length)
              require(length >= 1, "Invalid UEBA field length: " + length)
              require(length <= 2147483647, "Invalid UEBA field length: " + length)
            }
            {
              // provenance: ontology.api/:#Provenance
              val before = writeMemoryStream.size()
              writer.writeInt(before)
              Provenance_UEBACodec.instance.encode(ctx, fakeWriter, value.provenance)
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
        Ref_UEBACodec.instance.encode(ctx, writer, value.ref)
        BaboonBinTools.writeString(writer, value.scope)
        Ref_UEBACodec.instance.encode(ctx, writer, value.subject)
        if (value.previous.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          Ref_UEBACodec.instance.encode(ctx, writer, value.previous.get)
        }
        Phase_UEBACodec.instance.encode(ctx, writer, value.phase)
        if (value.result.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          Resolution_UEBACodec.instance.encode(ctx, writer, value.result.get)
        }
        if (value.resolution.isEmpty) {
          writer.writeByte(0);
        }
        else {
          writer.writeByte(1);
          BaboonBinTools.writeString(writer, value.resolution.get)
        }
        writer.writeInt(value.evidence.size)
        value.evidence.foreach {
          i =>
            Ref_UEBACodec.instance.encode(ctx, writer, i)
        }
        BaboonBinTools.writeString(writer, value.uncertainty)
        GateBasis_UEBACodec.instance.encode(ctx, writer, value.gateBasis)
        Provenance_UEBACodec.instance.encode(ctx, writer, value.provenance)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, StateEvent] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      for {
        index  <- _root_.ponygirls.wire.Ueba.header(wire)
        _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
        result <- Try {
          StateEvent(
            ref = Ref_UEBACodec.instance.decode(ctx, wire).toTry.get,
            scope = _root_.ponygirls.wire.Ueba.string(wire),
            subject = Ref_UEBACodec.instance.decode(ctx, wire).toTry.get,
            previous = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(Ref_UEBACodec.instance.decode(ctx, wire).toTry.get)),
            phase = Phase_UEBACodec.instance.decode(ctx, wire).toTry.get,
            result = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(Resolution_UEBACodec.instance.decode(ctx, wire).toTry.get)),
            resolution = (if (!_root_.ponygirls.wire.Ueba.flag(wire)) Option.empty else Option(_root_.ponygirls.wire.Ueba.string(wire))),
            evidence = (0 until _root_.ponygirls.wire.Ueba.count(wire)).map(_ => Ref_UEBACodec.instance.decode(ctx, wire).toTry.get).toList,
            uncertainty = _root_.ponygirls.wire.Ueba.string(wire),
            gateBasis = GateBasis_UEBACodec.instance.decode(ctx, wire).toTry.get,
            provenance = Provenance_UEBACodec.instance.decode(ctx, wire).toTry.get
          )
        }.toEither
      } yield result
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      // scope: #str
      // previous: #opt[ontology.api/:#Ref]
      // result: #opt[ontology.api/:#Resolution]
      // resolution: #opt[#str]
      // evidence: #lst[ontology.api/:#Ref]
      // uncertainty: #str
      // gateBasis: ontology.api/:#GateBasis
      // provenance: ontology.api/:#Provenance
      8
    }
  
    def baboonDomainVersion: String = StateEvent.baboonDomainVersion
    
    def baboonDomainIdentifier: String = StateEvent.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = StateEvent.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[StateEvent]] = Lazy(StateEvent_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[StateEvent]] = cachedLazyInstance
    override def instance: BaboonBinCodec[StateEvent] = LazyInstance.value
  }
}