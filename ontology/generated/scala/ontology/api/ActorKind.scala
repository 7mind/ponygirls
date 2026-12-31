import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonEnum, LEDataInputStream, LEDataOutputStream, Lazy}

package ontology.api {
  sealed trait ActorKind
  
  object ActorKind extends BaboonEnum[ActorKind] {
    case object Human extends ActorKind
    case object Agent extends ActorKind
    case object Collector extends ActorKind
    case object Service extends ActorKind
    case object Unknown extends ActorKind
    
    def parse(s: String): Option[ActorKind] = {
      s match {
        case "Human" => Some(Human)
        case "Agent" => Some(Agent)
        case "Collector" => Some(Collector)
        case "Service" => Some(Service)
        case "Unknown" => Some(Unknown)
        case _ => None
      }
    }
    
    def all: List[ActorKind] = List(
      Human,
      Agent,
      Collector,
      Service,
      Unknown
    ) 
  }
  
  object ActorKind_JsonCodec extends BaboonJsonCodec.Base[ActorKind, BaboonJsonCodec[ActorKind]] {
    def encode(ctx: BaboonCodecContext, value: ActorKind): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.fromString(value.toString)
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ActorKind] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asString match {
        case Some(str) =>
          ActorKind.parse(str.trim) match {
            case Some(result) => Right(result)
            case None => Left(new IllegalArgumentException(s"Cannot decode $wire to ActorKind: no matching value"))
          }
        case None => Left(new IllegalArgumentException(s"Cannot decode $wire to ActorKind: string expected"))
      }
    }
  
    def baboonDomainVersion: String = "0.1.0"
    
    def baboonDomainIdentifier: String = "ontology.api"
    
    def baboonTypeIdentifier: String = "ontology.api/:#ActorKind"
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ActorKind]] = Lazy(ActorKind_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[ActorKind]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[ActorKind] = LazyInstance.value
  }
  
  
  object ActorKind_UEBACodec extends BaboonBinCodec.Base[ActorKind, BaboonBinCodec[ActorKind]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ActorKind): Unit = {
      if (this ne LazyInstance.value) {
        LazyInstance.value.encode(ctx, writer, value)
        return
      }
      
      value match {
        case ActorKind.Human => writer.writeByte(0)
        case ActorKind.Agent => writer.writeByte(1)
        case ActorKind.Collector => writer.writeByte(2)
        case ActorKind.Service => writer.writeByte(3)
        case ActorKind.Unknown => writer.writeByte(4)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ActorKind] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      val asByte = wire.readByte()
      
      asByte match {
        case 0 => Right(ActorKind.Human)
        case 1 => Right(ActorKind.Agent)
        case 2 => Right(ActorKind.Collector)
        case 3 => Right(ActorKind.Service)
        case 4 => Right(ActorKind.Unknown)
        case _ => Left(new RuntimeException(s"Cannot decode {wire} to ActorKind: no matching value"))
      }
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = "0.1.0"
    
    def baboonDomainIdentifier: String = "ontology.api"
    
    def baboonTypeIdentifier: String = "ontology.api/:#ActorKind"
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ActorKind]] = Lazy(ActorKind_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[ActorKind]] = cachedLazyInstance
    override def instance: BaboonBinCodec[ActorKind] = LazyInstance.value
  }
}