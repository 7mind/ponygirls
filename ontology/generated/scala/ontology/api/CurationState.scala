import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonEnum, LEDataInputStream, LEDataOutputStream, Lazy}

package ontology.api {
  sealed trait CurationState
  
  object CurationState extends BaboonEnum[CurationState] {
    case object Idle extends CurationState
    case object Pending extends CurationState
    case object Running extends CurationState
    case object Failed extends CurationState
    case object Stale extends CurationState
    case object Interrupted extends CurationState
    
    def parse(s: String): Option[CurationState] = {
      s match {
        case "Idle" => Some(Idle)
        case "Pending" => Some(Pending)
        case "Running" => Some(Running)
        case "Failed" => Some(Failed)
        case "Stale" => Some(Stale)
        case "Interrupted" => Some(Interrupted)
        case _ => None
      }
    }
    
    def all: List[CurationState] = List(
      Idle,
      Pending,
      Running,
      Failed,
      Stale,
      Interrupted
    ) 
  }
  
  object CurationState_JsonCodec extends BaboonJsonCodec.Base[CurationState, BaboonJsonCodec[CurationState]] {
    def encode(ctx: BaboonCodecContext, value: CurationState): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.fromString(value.toString)
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, CurationState] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asString match {
        case Some(str) =>
          CurationState.parse(str.trim) match {
            case Some(result) => Right(result)
            case None => Left(new IllegalArgumentException(s"Cannot decode $wire to CurationState: no matching value"))
          }
        case None => Left(new IllegalArgumentException(s"Cannot decode $wire to CurationState: string expected"))
      }
    }
  
    def baboonDomainVersion: String = "0.1.0"
    
    def baboonDomainIdentifier: String = "ontology.api"
    
    def baboonTypeIdentifier: String = "ontology.api/:#CurationState"
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[CurationState]] = Lazy(CurationState_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[CurationState]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[CurationState] = LazyInstance.value
  }
  
  
  object CurationState_UEBACodec extends BaboonBinCodec.Base[CurationState, BaboonBinCodec[CurationState]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: CurationState): Unit = {
      if (this ne LazyInstance.value) {
        LazyInstance.value.encode(ctx, writer, value)
        return
      }
      
      value match {
        case CurationState.Idle => writer.writeByte(0)
        case CurationState.Pending => writer.writeByte(1)
        case CurationState.Running => writer.writeByte(2)
        case CurationState.Failed => writer.writeByte(3)
        case CurationState.Stale => writer.writeByte(4)
        case CurationState.Interrupted => writer.writeByte(5)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, CurationState] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      val asByte = wire.readByte()
      
      asByte match {
        case 0 => Right(CurationState.Idle)
        case 1 => Right(CurationState.Pending)
        case 2 => Right(CurationState.Running)
        case 3 => Right(CurationState.Failed)
        case 4 => Right(CurationState.Stale)
        case 5 => Right(CurationState.Interrupted)
        case _ => Left(new RuntimeException(s"Cannot decode {wire} to CurationState: no matching value"))
      }
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = "0.1.0"
    
    def baboonDomainIdentifier: String = "ontology.api"
    
    def baboonTypeIdentifier: String = "ontology.api/:#CurationState"
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[CurationState]] = Lazy(CurationState_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[CurationState]] = cachedLazyInstance
    override def instance: BaboonBinCodec[CurationState] = LazyInstance.value
  }
}