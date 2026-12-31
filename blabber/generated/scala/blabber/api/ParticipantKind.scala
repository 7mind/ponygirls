import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonEnum, LEDataInputStream, LEDataOutputStream, Lazy}

package blabber.api {
  sealed trait ParticipantKind
  
  object ParticipantKind extends BaboonEnum[ParticipantKind] {
    case object Agent extends ParticipantKind
    case object Human extends ParticipantKind
    
    def parse(s: String): Option[ParticipantKind] = {
      s match {
        case "Agent" => Some(Agent)
        case "Human" => Some(Human)
        case _ => None
      }
    }
    
    def all: List[ParticipantKind] = List(
      Agent,
      Human
    ) 
  }
  
  object ParticipantKind_JsonCodec extends BaboonJsonCodec.Base[ParticipantKind, BaboonJsonCodec[ParticipantKind]] {
    def encode(ctx: BaboonCodecContext, value: ParticipantKind): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.fromString(value.toString)
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ParticipantKind] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asString match {
        case Some(str) =>
          ParticipantKind.parse(str.trim) match {
            case Some(result) => Right(result)
            case None => Left(new IllegalArgumentException(s"Cannot decode $wire to ParticipantKind: no matching value"))
          }
        case None => Left(new IllegalArgumentException(s"Cannot decode $wire to ParticipantKind: string expected"))
      }
    }
  
    def baboonDomainVersion: String = "0.2.0"
    
    def baboonDomainIdentifier: String = "blabber.api"
    
    def baboonTypeIdentifier: String = "blabber.api/:#ParticipantKind"
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ParticipantKind]] = Lazy(ParticipantKind_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[ParticipantKind]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[ParticipantKind] = LazyInstance.value
  }
  
  
  object ParticipantKind_UEBACodec extends BaboonBinCodec.Base[ParticipantKind, BaboonBinCodec[ParticipantKind]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ParticipantKind): Unit = {
      if (this ne LazyInstance.value) {
        LazyInstance.value.encode(ctx, writer, value)
        return
      }
      
      value match {
        case ParticipantKind.Agent => writer.writeByte(0)
        case ParticipantKind.Human => writer.writeByte(1)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ParticipantKind] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      val asByte = wire.readByte()
      
      asByte match {
        case 0 => Right(ParticipantKind.Agent)
        case 1 => Right(ParticipantKind.Human)
        case _ => Left(new RuntimeException(s"Cannot decode {wire} to ParticipantKind: no matching value"))
      }
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = "0.2.0"
    
    def baboonDomainIdentifier: String = "blabber.api"
    
    def baboonTypeIdentifier: String = "blabber.api/:#ParticipantKind"
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ParticipantKind]] = Lazy(ParticipantKind_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[ParticipantKind]] = cachedLazyInstance
    override def instance: BaboonBinCodec[ParticipantKind] = LazyInstance.value
  }
}