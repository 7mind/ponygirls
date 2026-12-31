import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonEnum, LEDataInputStream, LEDataOutputStream, Lazy}

package ontology.api {
  sealed trait CapsuleRole
  
  object CapsuleRole extends BaboonEnum[CapsuleRole] {
    case object RecordAccount extends CapsuleRole
    case object IntentAccount extends CapsuleRole
    case object HumanBasisAccount extends CapsuleRole
    case object DerivedAccount extends CapsuleRole
    case object Observation extends CapsuleRole
    case object Binding extends CapsuleRole
    case object Selection extends CapsuleRole
    case object Progress extends CapsuleRole
    case object Relation extends CapsuleRole
    case object SourceBasis extends CapsuleRole
    case object Artifact extends CapsuleRole
    case object Attribution extends CapsuleRole
    
    def parse(s: String): Option[CapsuleRole] = {
      s match {
        case "RecordAccount" => Some(RecordAccount)
        case "IntentAccount" => Some(IntentAccount)
        case "HumanBasisAccount" => Some(HumanBasisAccount)
        case "DerivedAccount" => Some(DerivedAccount)
        case "Observation" => Some(Observation)
        case "Binding" => Some(Binding)
        case "Selection" => Some(Selection)
        case "Progress" => Some(Progress)
        case "Relation" => Some(Relation)
        case "SourceBasis" => Some(SourceBasis)
        case "Artifact" => Some(Artifact)
        case "Attribution" => Some(Attribution)
        case _ => None
      }
    }
    
    def all: List[CapsuleRole] = List(
      RecordAccount,
      IntentAccount,
      HumanBasisAccount,
      DerivedAccount,
      Observation,
      Binding,
      Selection,
      Progress,
      Relation,
      SourceBasis,
      Artifact,
      Attribution
    ) 
  }
  
  object CapsuleRole_JsonCodec extends BaboonJsonCodec.Base[CapsuleRole, BaboonJsonCodec[CapsuleRole]] {
    def encode(ctx: BaboonCodecContext, value: CapsuleRole): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.fromString(value.toString)
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, CapsuleRole] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asString match {
        case Some(str) =>
          CapsuleRole.parse(str.trim) match {
            case Some(result) => Right(result)
            case None => Left(new IllegalArgumentException(s"Cannot decode $wire to CapsuleRole: no matching value"))
          }
        case None => Left(new IllegalArgumentException(s"Cannot decode $wire to CapsuleRole: string expected"))
      }
    }
  
    def baboonDomainVersion: String = "0.1.0"
    
    def baboonDomainIdentifier: String = "ontology.api"
    
    def baboonTypeIdentifier: String = "ontology.api/:#CapsuleRole"
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[CapsuleRole]] = Lazy(CapsuleRole_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[CapsuleRole]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[CapsuleRole] = LazyInstance.value
  }
  
  
  object CapsuleRole_UEBACodec extends BaboonBinCodec.Base[CapsuleRole, BaboonBinCodec[CapsuleRole]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: CapsuleRole): Unit = {
      if (this ne LazyInstance.value) {
        LazyInstance.value.encode(ctx, writer, value)
        return
      }
      
      value match {
        case CapsuleRole.RecordAccount => writer.writeByte(0)
        case CapsuleRole.IntentAccount => writer.writeByte(1)
        case CapsuleRole.HumanBasisAccount => writer.writeByte(2)
        case CapsuleRole.DerivedAccount => writer.writeByte(3)
        case CapsuleRole.Observation => writer.writeByte(4)
        case CapsuleRole.Binding => writer.writeByte(5)
        case CapsuleRole.Selection => writer.writeByte(6)
        case CapsuleRole.Progress => writer.writeByte(7)
        case CapsuleRole.Relation => writer.writeByte(8)
        case CapsuleRole.SourceBasis => writer.writeByte(9)
        case CapsuleRole.Artifact => writer.writeByte(10)
        case CapsuleRole.Attribution => writer.writeByte(11)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, CapsuleRole] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      val asByte = wire.readByte()
      
      asByte match {
        case 0 => Right(CapsuleRole.RecordAccount)
        case 1 => Right(CapsuleRole.IntentAccount)
        case 2 => Right(CapsuleRole.HumanBasisAccount)
        case 3 => Right(CapsuleRole.DerivedAccount)
        case 4 => Right(CapsuleRole.Observation)
        case 5 => Right(CapsuleRole.Binding)
        case 6 => Right(CapsuleRole.Selection)
        case 7 => Right(CapsuleRole.Progress)
        case 8 => Right(CapsuleRole.Relation)
        case 9 => Right(CapsuleRole.SourceBasis)
        case 10 => Right(CapsuleRole.Artifact)
        case 11 => Right(CapsuleRole.Attribution)
        case _ => Left(new RuntimeException(s"Cannot decode {wire} to CapsuleRole: no matching value"))
      }
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = "0.1.0"
    
    def baboonDomainIdentifier: String = "ontology.api"
    
    def baboonTypeIdentifier: String = "ontology.api/:#CapsuleRole"
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[CapsuleRole]] = Lazy(CapsuleRole_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[CapsuleRole]] = cachedLazyInstance
    override def instance: BaboonBinCodec[CapsuleRole] = LazyInstance.value
  }
}