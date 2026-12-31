import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonEnum, LEDataInputStream, LEDataOutputStream, Lazy}

package ontology.api {
  sealed trait Phase
  
  object Phase extends BaboonEnum[Phase] {
    case object Planned extends Phase
    case object Active extends Phase
    case object Blocked extends Phase
    case object Completed extends Phase
    case object Cancelled extends Phase
    case object Open extends Phase
    case object Resolved extends Phase
    
    def parse(s: String): Option[Phase] = {
      s match {
        case "Planned" => Some(Planned)
        case "Active" => Some(Active)
        case "Blocked" => Some(Blocked)
        case "Completed" => Some(Completed)
        case "Cancelled" => Some(Cancelled)
        case "Open" => Some(Open)
        case "Resolved" => Some(Resolved)
        case _ => None
      }
    }
    
    def all: List[Phase] = List(
      Planned,
      Active,
      Blocked,
      Completed,
      Cancelled,
      Open,
      Resolved
    ) 
  }
  
  object Phase_JsonCodec extends BaboonJsonCodec.Base[Phase, BaboonJsonCodec[Phase]] {
    def encode(ctx: BaboonCodecContext, value: Phase): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.fromString(value.toString)
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Phase] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asString match {
        case Some(str) =>
          Phase.parse(str.trim) match {
            case Some(result) => Right(result)
            case None => Left(new IllegalArgumentException(s"Cannot decode $wire to Phase: no matching value"))
          }
        case None => Left(new IllegalArgumentException(s"Cannot decode $wire to Phase: string expected"))
      }
    }
  
    def baboonDomainVersion: String = "0.1.0"
    
    def baboonDomainIdentifier: String = "ontology.api"
    
    def baboonTypeIdentifier: String = "ontology.api/:#Phase"
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Phase]] = Lazy(Phase_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[Phase]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[Phase] = LazyInstance.value
  }
  
  
  object Phase_UEBACodec extends BaboonBinCodec.Base[Phase, BaboonBinCodec[Phase]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Phase): Unit = {
      if (this ne LazyInstance.value) {
        LazyInstance.value.encode(ctx, writer, value)
        return
      }
      
      value match {
        case Phase.Planned => writer.writeByte(0)
        case Phase.Active => writer.writeByte(1)
        case Phase.Blocked => writer.writeByte(2)
        case Phase.Completed => writer.writeByte(3)
        case Phase.Cancelled => writer.writeByte(4)
        case Phase.Open => writer.writeByte(5)
        case Phase.Resolved => writer.writeByte(6)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Phase] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      val asByte = wire.readByte()
      
      asByte match {
        case 0 => Right(Phase.Planned)
        case 1 => Right(Phase.Active)
        case 2 => Right(Phase.Blocked)
        case 3 => Right(Phase.Completed)
        case 4 => Right(Phase.Cancelled)
        case 5 => Right(Phase.Open)
        case 6 => Right(Phase.Resolved)
        case _ => Left(new RuntimeException(s"Cannot decode {wire} to Phase: no matching value"))
      }
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = "0.1.0"
    
    def baboonDomainIdentifier: String = "ontology.api"
    
    def baboonTypeIdentifier: String = "ontology.api/:#Phase"
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Phase]] = Lazy(Phase_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[Phase]] = cachedLazyInstance
    override def instance: BaboonBinCodec[Phase] = LazyInstance.value
  }
}