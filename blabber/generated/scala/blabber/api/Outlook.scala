import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonEnum, LEDataInputStream, LEDataOutputStream, Lazy}

package blabber.api {
  sealed trait Outlook
  
  object Outlook extends BaboonEnum[Outlook] {
    case object Busy extends Outlook
    case object Idle extends Outlook
    case object IdleNoWake extends Outlook
    case object BudgetSpent extends Outlook
    case object BudgetRestored extends Outlook
    case object Held extends Outlook
    case object BlockedOnUser extends Outlook
    case object Away extends Outlook
    case object NotAccepting extends Outlook
    case object Present extends Outlook
    case object Unknown extends Outlook
    
    def parse(s: String): Option[Outlook] = {
      s match {
        case "Busy" => Some(Busy)
        case "Idle" => Some(Idle)
        case "IdleNoWake" => Some(IdleNoWake)
        case "BudgetSpent" => Some(BudgetSpent)
        case "BudgetRestored" => Some(BudgetRestored)
        case "Held" => Some(Held)
        case "BlockedOnUser" => Some(BlockedOnUser)
        case "Away" => Some(Away)
        case "NotAccepting" => Some(NotAccepting)
        case "Present" => Some(Present)
        case "Unknown" => Some(Unknown)
        case _ => None
      }
    }
    
    def all: List[Outlook] = List(
      Busy,
      Idle,
      IdleNoWake,
      BudgetSpent,
      BudgetRestored,
      Held,
      BlockedOnUser,
      Away,
      NotAccepting,
      Present,
      Unknown
    ) 
  }
  
  object Outlook_JsonCodec extends BaboonJsonCodec.Base[Outlook, BaboonJsonCodec[Outlook]] {
    def encode(ctx: BaboonCodecContext, value: Outlook): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.fromString(value.toString)
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Outlook] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asString match {
        case Some(str) =>
          Outlook.parse(str.trim) match {
            case Some(result) => Right(result)
            case None => Left(new IllegalArgumentException(s"Cannot decode $wire to Outlook: no matching value"))
          }
        case None => Left(new IllegalArgumentException(s"Cannot decode $wire to Outlook: string expected"))
      }
    }
  
    def baboonDomainVersion: String = "0.2.0"
    
    def baboonDomainIdentifier: String = "blabber.api"
    
    def baboonTypeIdentifier: String = "blabber.api/:#Outlook"
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Outlook]] = Lazy(Outlook_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[Outlook]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[Outlook] = LazyInstance.value
  }
  
  
  object Outlook_UEBACodec extends BaboonBinCodec.Base[Outlook, BaboonBinCodec[Outlook]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Outlook): Unit = {
      if (this ne LazyInstance.value) {
        LazyInstance.value.encode(ctx, writer, value)
        return
      }
      
      value match {
        case Outlook.Busy => writer.writeByte(0)
        case Outlook.Idle => writer.writeByte(1)
        case Outlook.IdleNoWake => writer.writeByte(2)
        case Outlook.BudgetSpent => writer.writeByte(3)
        case Outlook.BudgetRestored => writer.writeByte(4)
        case Outlook.Held => writer.writeByte(5)
        case Outlook.BlockedOnUser => writer.writeByte(6)
        case Outlook.Away => writer.writeByte(7)
        case Outlook.NotAccepting => writer.writeByte(8)
        case Outlook.Present => writer.writeByte(9)
        case Outlook.Unknown => writer.writeByte(10)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Outlook] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      val asByte = wire.readByte()
      
      asByte match {
        case 0 => Right(Outlook.Busy)
        case 1 => Right(Outlook.Idle)
        case 2 => Right(Outlook.IdleNoWake)
        case 3 => Right(Outlook.BudgetSpent)
        case 4 => Right(Outlook.BudgetRestored)
        case 5 => Right(Outlook.Held)
        case 6 => Right(Outlook.BlockedOnUser)
        case 7 => Right(Outlook.Away)
        case 8 => Right(Outlook.NotAccepting)
        case 9 => Right(Outlook.Present)
        case 10 => Right(Outlook.Unknown)
        case _ => Left(new RuntimeException(s"Cannot decode {wire} to Outlook: no matching value"))
      }
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = "0.2.0"
    
    def baboonDomainIdentifier: String = "blabber.api"
    
    def baboonTypeIdentifier: String = "blabber.api/:#Outlook"
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Outlook]] = Lazy(Outlook_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[Outlook]] = cachedLazyInstance
    override def instance: BaboonBinCodec[Outlook] = LazyInstance.value
  }
}