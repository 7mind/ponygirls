import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonEnum, LEDataInputStream, LEDataOutputStream, Lazy}

package reins.api {
  sealed trait Failure
  
  object Failure extends BaboonEnum[Failure] {
    case object Offline extends Failure
    case object Conflict extends Failure
    case object Invalid extends Failure
    case object Unavailable extends Failure
    case object Uncertain extends Failure
    case object NotFound extends Failure
    case object Busy extends Failure
    
    def parse(s: String): Option[Failure] = {
      s match {
        case "Offline" => Some(Offline)
        case "Conflict" => Some(Conflict)
        case "Invalid" => Some(Invalid)
        case "Unavailable" => Some(Unavailable)
        case "Uncertain" => Some(Uncertain)
        case "NotFound" => Some(NotFound)
        case "Busy" => Some(Busy)
        case _ => None
      }
    }
    
    def all: List[Failure] = List(
      Offline,
      Conflict,
      Invalid,
      Unavailable,
      Uncertain,
      NotFound,
      Busy
    ) 
  }
  
  object Failure_JsonCodec extends BaboonJsonCodec.Base[Failure, BaboonJsonCodec[Failure]] {
    def encode(ctx: BaboonCodecContext, value: Failure): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.fromString(value.toString)
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Failure] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asString match {
        case Some(str) =>
          Failure.parse(str.trim) match {
            case Some(result) => Right(result)
            case None => Left(new IllegalArgumentException(s"Cannot decode $wire to Failure: no matching value"))
          }
        case None => Left(new IllegalArgumentException(s"Cannot decode $wire to Failure: string expected"))
      }
    }
  
    def baboonDomainVersion: String = "0.1.0"
    
    def baboonDomainIdentifier: String = "reins.api"
    
    def baboonTypeIdentifier: String = "reins.api/:#Failure"
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Failure]] = Lazy(Failure_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[Failure]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[Failure] = LazyInstance.value
  }
  
  
  object Failure_UEBACodec extends BaboonBinCodec.Base[Failure, BaboonBinCodec[Failure]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Failure): Unit = {
      if (this ne LazyInstance.value) {
        LazyInstance.value.encode(ctx, writer, value)
        return
      }
      
      value match {
        case Failure.Offline => writer.writeByte(0)
        case Failure.Conflict => writer.writeByte(1)
        case Failure.Invalid => writer.writeByte(2)
        case Failure.Unavailable => writer.writeByte(3)
        case Failure.Uncertain => writer.writeByte(4)
        case Failure.NotFound => writer.writeByte(5)
        case Failure.Busy => writer.writeByte(6)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Failure] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      val asByte = wire.readByte()
      
      asByte match {
        case 0 => Right(Failure.Offline)
        case 1 => Right(Failure.Conflict)
        case 2 => Right(Failure.Invalid)
        case 3 => Right(Failure.Unavailable)
        case 4 => Right(Failure.Uncertain)
        case 5 => Right(Failure.NotFound)
        case 6 => Right(Failure.Busy)
        case _ => Left(new RuntimeException(s"Cannot decode {wire} to Failure: no matching value"))
      }
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = "0.1.0"
    
    def baboonDomainIdentifier: String = "reins.api"
    
    def baboonTypeIdentifier: String = "reins.api/:#Failure"
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Failure]] = Lazy(Failure_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[Failure]] = cachedLazyInstance
    override def instance: BaboonBinCodec[Failure] = LazyInstance.value
  }
}