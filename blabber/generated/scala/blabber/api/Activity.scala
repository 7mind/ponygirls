import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonEnum, LEDataInputStream, LEDataOutputStream, Lazy}

package blabber.api {
  sealed trait Activity
  
  object Activity extends BaboonEnum[Activity] {
    case object Unknown extends Activity
    case object Busy extends Activity
    case object Idle extends Activity
    case object IdleNoWake extends Activity
    case object IdleBudgetSpent extends Activity
    case object IdleHeld extends Activity
    case object BlockedOnUser extends Activity
    
    def parse(s: String): Option[Activity] = {
      s match {
        case "Unknown" => Some(Unknown)
        case "Busy" => Some(Busy)
        case "Idle" => Some(Idle)
        case "IdleNoWake" => Some(IdleNoWake)
        case "IdleBudgetSpent" => Some(IdleBudgetSpent)
        case "IdleHeld" => Some(IdleHeld)
        case "BlockedOnUser" => Some(BlockedOnUser)
        case _ => None
      }
    }
    
    def all: List[Activity] = List(
      Unknown,
      Busy,
      Idle,
      IdleNoWake,
      IdleBudgetSpent,
      IdleHeld,
      BlockedOnUser
    ) 
  }
  
  object Activity_JsonCodec extends BaboonJsonCodec.Base[Activity, BaboonJsonCodec[Activity]] {
    def encode(ctx: BaboonCodecContext, value: Activity): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.fromString(value.toString)
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Activity] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asString match {
        case Some(str) =>
          Activity.parse(str.trim) match {
            case Some(result) => Right(result)
            case None => Left(new IllegalArgumentException(s"Cannot decode $wire to Activity: no matching value"))
          }
        case None => Left(new IllegalArgumentException(s"Cannot decode $wire to Activity: string expected"))
      }
    }
  
    def baboonDomainVersion: String = "0.2.0"
    
    def baboonDomainIdentifier: String = "blabber.api"
    
    def baboonTypeIdentifier: String = "blabber.api/:#Activity"
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Activity]] = Lazy(Activity_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[Activity]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[Activity] = LazyInstance.value
  }
  
  
  object Activity_UEBACodec extends BaboonBinCodec.Base[Activity, BaboonBinCodec[Activity]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Activity): Unit = {
      if (this ne LazyInstance.value) {
        LazyInstance.value.encode(ctx, writer, value)
        return
      }
      
      value match {
        case Activity.Unknown => writer.writeByte(0)
        case Activity.Busy => writer.writeByte(1)
        case Activity.Idle => writer.writeByte(2)
        case Activity.IdleNoWake => writer.writeByte(3)
        case Activity.IdleBudgetSpent => writer.writeByte(4)
        case Activity.IdleHeld => writer.writeByte(5)
        case Activity.BlockedOnUser => writer.writeByte(6)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Activity] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      val asByte = wire.readByte()
      
      asByte match {
        case 0 => Right(Activity.Unknown)
        case 1 => Right(Activity.Busy)
        case 2 => Right(Activity.Idle)
        case 3 => Right(Activity.IdleNoWake)
        case 4 => Right(Activity.IdleBudgetSpent)
        case 5 => Right(Activity.IdleHeld)
        case 6 => Right(Activity.BlockedOnUser)
        case _ => Left(new RuntimeException(s"Cannot decode {wire} to Activity: no matching value"))
      }
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = "0.2.0"
    
    def baboonDomainIdentifier: String = "blabber.api"
    
    def baboonTypeIdentifier: String = "blabber.api/:#Activity"
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Activity]] = Lazy(Activity_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[Activity]] = cachedLazyInstance
    override def instance: BaboonBinCodec[Activity] = LazyInstance.value
  }
}