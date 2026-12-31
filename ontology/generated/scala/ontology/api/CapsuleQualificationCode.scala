import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonEnum, LEDataInputStream, LEDataOutputStream, Lazy}

package ontology.api {
  sealed trait CapsuleQualificationCode
  
  object CapsuleQualificationCode extends BaboonEnum[CapsuleQualificationCode] {
    case object CoverageLag extends CapsuleQualificationCode
    case object NoCurationPublication extends CapsuleQualificationCode
    case object GraphChangedAfterCuration extends CapsuleQualificationCode
    case object ReportedContextUnknown extends CapsuleQualificationCode
    case object UnresolvedApplicability extends CapsuleQualificationCode
    case object UnboundIntent extends CapsuleQualificationCode
    case object StaleBinding extends CapsuleQualificationCode
    case object StaleWarrant extends CapsuleQualificationCode
    case object MissingHumanBasis extends CapsuleQualificationCode
    case object AmbiguousHumanBasis extends CapsuleQualificationCode
    case object UnresolvedConflict extends CapsuleQualificationCode
    case object UnresolvedChange extends CapsuleQualificationCode
    case object HistoricalEvidence extends CapsuleQualificationCode
    
    def parse(s: String): Option[CapsuleQualificationCode] = {
      s match {
        case "CoverageLag" => Some(CoverageLag)
        case "NoCurationPublication" => Some(NoCurationPublication)
        case "GraphChangedAfterCuration" => Some(GraphChangedAfterCuration)
        case "ReportedContextUnknown" => Some(ReportedContextUnknown)
        case "UnresolvedApplicability" => Some(UnresolvedApplicability)
        case "UnboundIntent" => Some(UnboundIntent)
        case "StaleBinding" => Some(StaleBinding)
        case "StaleWarrant" => Some(StaleWarrant)
        case "MissingHumanBasis" => Some(MissingHumanBasis)
        case "AmbiguousHumanBasis" => Some(AmbiguousHumanBasis)
        case "UnresolvedConflict" => Some(UnresolvedConflict)
        case "UnresolvedChange" => Some(UnresolvedChange)
        case "HistoricalEvidence" => Some(HistoricalEvidence)
        case _ => None
      }
    }
    
    def all: List[CapsuleQualificationCode] = List(
      CoverageLag,
      NoCurationPublication,
      GraphChangedAfterCuration,
      ReportedContextUnknown,
      UnresolvedApplicability,
      UnboundIntent,
      StaleBinding,
      StaleWarrant,
      MissingHumanBasis,
      AmbiguousHumanBasis,
      UnresolvedConflict,
      UnresolvedChange,
      HistoricalEvidence
    ) 
  }
  
  object CapsuleQualificationCode_JsonCodec extends BaboonJsonCodec.Base[CapsuleQualificationCode, BaboonJsonCodec[CapsuleQualificationCode]] {
    def encode(ctx: BaboonCodecContext, value: CapsuleQualificationCode): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.fromString(value.toString)
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, CapsuleQualificationCode] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asString match {
        case Some(str) =>
          CapsuleQualificationCode.parse(str.trim) match {
            case Some(result) => Right(result)
            case None => Left(new IllegalArgumentException(s"Cannot decode $wire to CapsuleQualificationCode: no matching value"))
          }
        case None => Left(new IllegalArgumentException(s"Cannot decode $wire to CapsuleQualificationCode: string expected"))
      }
    }
  
    def baboonDomainVersion: String = "0.1.0"
    
    def baboonDomainIdentifier: String = "ontology.api"
    
    def baboonTypeIdentifier: String = "ontology.api/:#CapsuleQualificationCode"
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[CapsuleQualificationCode]] = Lazy(CapsuleQualificationCode_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[CapsuleQualificationCode]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[CapsuleQualificationCode] = LazyInstance.value
  }
  
  
  object CapsuleQualificationCode_UEBACodec extends BaboonBinCodec.Base[CapsuleQualificationCode, BaboonBinCodec[CapsuleQualificationCode]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: CapsuleQualificationCode): Unit = {
      if (this ne LazyInstance.value) {
        LazyInstance.value.encode(ctx, writer, value)
        return
      }
      
      value match {
        case CapsuleQualificationCode.CoverageLag => writer.writeByte(0)
        case CapsuleQualificationCode.NoCurationPublication => writer.writeByte(1)
        case CapsuleQualificationCode.GraphChangedAfterCuration => writer.writeByte(2)
        case CapsuleQualificationCode.ReportedContextUnknown => writer.writeByte(3)
        case CapsuleQualificationCode.UnresolvedApplicability => writer.writeByte(4)
        case CapsuleQualificationCode.UnboundIntent => writer.writeByte(5)
        case CapsuleQualificationCode.StaleBinding => writer.writeByte(6)
        case CapsuleQualificationCode.StaleWarrant => writer.writeByte(7)
        case CapsuleQualificationCode.MissingHumanBasis => writer.writeByte(8)
        case CapsuleQualificationCode.AmbiguousHumanBasis => writer.writeByte(9)
        case CapsuleQualificationCode.UnresolvedConflict => writer.writeByte(10)
        case CapsuleQualificationCode.UnresolvedChange => writer.writeByte(11)
        case CapsuleQualificationCode.HistoricalEvidence => writer.writeByte(12)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, CapsuleQualificationCode] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      val asByte = wire.readByte()
      
      asByte match {
        case 0 => Right(CapsuleQualificationCode.CoverageLag)
        case 1 => Right(CapsuleQualificationCode.NoCurationPublication)
        case 2 => Right(CapsuleQualificationCode.GraphChangedAfterCuration)
        case 3 => Right(CapsuleQualificationCode.ReportedContextUnknown)
        case 4 => Right(CapsuleQualificationCode.UnresolvedApplicability)
        case 5 => Right(CapsuleQualificationCode.UnboundIntent)
        case 6 => Right(CapsuleQualificationCode.StaleBinding)
        case 7 => Right(CapsuleQualificationCode.StaleWarrant)
        case 8 => Right(CapsuleQualificationCode.MissingHumanBasis)
        case 9 => Right(CapsuleQualificationCode.AmbiguousHumanBasis)
        case 10 => Right(CapsuleQualificationCode.UnresolvedConflict)
        case 11 => Right(CapsuleQualificationCode.UnresolvedChange)
        case 12 => Right(CapsuleQualificationCode.HistoricalEvidence)
        case _ => Left(new RuntimeException(s"Cannot decode {wire} to CapsuleQualificationCode: no matching value"))
      }
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = "0.1.0"
    
    def baboonDomainIdentifier: String = "ontology.api"
    
    def baboonTypeIdentifier: String = "ontology.api/:#CapsuleQualificationCode"
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[CapsuleQualificationCode]] = Lazy(CapsuleQualificationCode_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[CapsuleQualificationCode]] = cachedLazyInstance
    override def instance: BaboonBinCodec[CapsuleQualificationCode] = LazyInstance.value
  }
}