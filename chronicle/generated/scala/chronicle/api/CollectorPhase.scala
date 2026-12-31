import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonEnum, LEDataInputStream, LEDataOutputStream, Lazy}

package chronicle.api {
  sealed trait CollectorPhase
  
  object CollectorPhase extends BaboonEnum[CollectorPhase] {
    case object Discovering extends CollectorPhase
    case object Scanning extends CollectorPhase
    case object Uploading extends CollectorPhase
    case object Idle extends CollectorPhase
    case object Failed extends CollectorPhase
    
    def parse(s: String): Option[CollectorPhase] = {
      s match {
        case "Discovering" => Some(Discovering)
        case "Scanning" => Some(Scanning)
        case "Uploading" => Some(Uploading)
        case "Idle" => Some(Idle)
        case "Failed" => Some(Failed)
        case _ => None
      }
    }
    
    def all: List[CollectorPhase] = List(
      Discovering,
      Scanning,
      Uploading,
      Idle,
      Failed
    ) 
  }
  
  object CollectorPhase_JsonCodec extends BaboonJsonCodec.Base[CollectorPhase, BaboonJsonCodec[CollectorPhase]] {
    def encode(ctx: BaboonCodecContext, value: CollectorPhase): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.fromString(value.toString)
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, CollectorPhase] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asString match {
        case Some(str) =>
          CollectorPhase.parse(str.trim) match {
            case Some(result) => Right(result)
            case None => Left(new IllegalArgumentException(s"Cannot decode $wire to CollectorPhase: no matching value"))
          }
        case None => Left(new IllegalArgumentException(s"Cannot decode $wire to CollectorPhase: string expected"))
      }
    }
  
    def baboonDomainVersion: String = "1.9.0"
    
    def baboonDomainIdentifier: String = "chronicle.api"
    
    def baboonTypeIdentifier: String = "chronicle.api/:#CollectorPhase"
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[CollectorPhase]] = Lazy(CollectorPhase_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[CollectorPhase]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[CollectorPhase] = LazyInstance.value
  }
  
  
  object CollectorPhase_UEBACodec extends BaboonBinCodec.Base[CollectorPhase, BaboonBinCodec[CollectorPhase]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: CollectorPhase): Unit = {
      if (this ne LazyInstance.value) {
        LazyInstance.value.encode(ctx, writer, value)
        return
      }
      
      value match {
        case CollectorPhase.Discovering => writer.writeByte(0)
        case CollectorPhase.Scanning => writer.writeByte(1)
        case CollectorPhase.Uploading => writer.writeByte(2)
        case CollectorPhase.Idle => writer.writeByte(3)
        case CollectorPhase.Failed => writer.writeByte(4)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, CollectorPhase] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      val asByte = wire.readByte()
      
      asByte match {
        case 0 => Right(CollectorPhase.Discovering)
        case 1 => Right(CollectorPhase.Scanning)
        case 2 => Right(CollectorPhase.Uploading)
        case 3 => Right(CollectorPhase.Idle)
        case 4 => Right(CollectorPhase.Failed)
        case _ => Left(new RuntimeException(s"Cannot decode {wire} to CollectorPhase: no matching value"))
      }
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = "1.9.0"
    
    def baboonDomainIdentifier: String = "chronicle.api"
    
    def baboonTypeIdentifier: String = "chronicle.api/:#CollectorPhase"
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[CollectorPhase]] = Lazy(CollectorPhase_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[CollectorPhase]] = cachedLazyInstance
    override def instance: BaboonBinCodec[CollectorPhase] = LazyInstance.value
  }
}