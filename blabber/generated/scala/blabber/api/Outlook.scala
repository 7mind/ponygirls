import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonCodecContext, BaboonEnum, Lazy}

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
}