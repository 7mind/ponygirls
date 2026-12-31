import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonEnum, LEDataInputStream, LEDataOutputStream, Lazy}

package chronicle.api {
  sealed trait Completion
  
  object Completion extends BaboonEnum[Completion] {
    case object Quiescent extends Completion
    case object Closed extends Completion
    
    def parse(s: String): Option[Completion] = {
      s match {
        case "Quiescent" => Some(Quiescent)
        case "Closed" => Some(Closed)
        case _ => None
      }
    }
    
    def all: List[Completion] = List(
      Quiescent,
      Closed
    ) 
  }
  
  object Completion_JsonCodec extends BaboonJsonCodec.Base[Completion, BaboonJsonCodec[Completion]] {
    def encode(ctx: BaboonCodecContext, value: Completion): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.fromString(value.toString)
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Completion] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asString match {
        case Some(str) =>
          Completion.parse(str.trim) match {
            case Some(result) => Right(result)
            case None => Left(new IllegalArgumentException(s"Cannot decode $wire to Completion: no matching value"))
          }
        case None => Left(new IllegalArgumentException(s"Cannot decode $wire to Completion: string expected"))
      }
    }
  
    def baboonDomainVersion: String = "1.9.0"
    
    def baboonDomainIdentifier: String = "chronicle.api"
    
    def baboonTypeIdentifier: String = "chronicle.api/:#Completion"
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Completion]] = Lazy(Completion_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[Completion]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[Completion] = LazyInstance.value
  }
  
  
  object Completion_UEBACodec extends BaboonBinCodec.Base[Completion, BaboonBinCodec[Completion]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Completion): Unit = {
      if (this ne LazyInstance.value) {
        LazyInstance.value.encode(ctx, writer, value)
        return
      }
      
      value match {
        case Completion.Quiescent => writer.writeByte(0)
        case Completion.Closed => writer.writeByte(1)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Completion] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      val asByte = wire.readByte()
      
      asByte match {
        case 0 => Right(Completion.Quiescent)
        case 1 => Right(Completion.Closed)
        case _ => Left(new RuntimeException(s"Cannot decode {wire} to Completion: no matching value"))
      }
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = "1.9.0"
    
    def baboonDomainIdentifier: String = "chronicle.api"
    
    def baboonTypeIdentifier: String = "chronicle.api/:#Completion"
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Completion]] = Lazy(Completion_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[Completion]] = cachedLazyInstance
    override def instance: BaboonBinCodec[Completion] = LazyInstance.value
  }
}