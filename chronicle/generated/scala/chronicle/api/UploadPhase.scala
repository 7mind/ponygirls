import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonEnum, LEDataInputStream, LEDataOutputStream, Lazy}

package chronicle.api {
  sealed trait UploadPhase
  
  object UploadPhase extends BaboonEnum[UploadPhase] {
    case object Open extends UploadPhase
    case object Committed extends UploadPhase
    case object Aborted extends UploadPhase
    case object Expired extends UploadPhase
    case object Failed extends UploadPhase
    
    def parse(s: String): Option[UploadPhase] = {
      s match {
        case "Open" => Some(Open)
        case "Committed" => Some(Committed)
        case "Aborted" => Some(Aborted)
        case "Expired" => Some(Expired)
        case "Failed" => Some(Failed)
        case _ => None
      }
    }
    
    def all: List[UploadPhase] = List(
      Open,
      Committed,
      Aborted,
      Expired,
      Failed
    ) 
  }
  
  object UploadPhase_JsonCodec extends BaboonJsonCodec.Base[UploadPhase, BaboonJsonCodec[UploadPhase]] {
    def encode(ctx: BaboonCodecContext, value: UploadPhase): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.fromString(value.toString)
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, UploadPhase] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asString match {
        case Some(str) =>
          UploadPhase.parse(str.trim) match {
            case Some(result) => Right(result)
            case None => Left(new IllegalArgumentException(s"Cannot decode $wire to UploadPhase: no matching value"))
          }
        case None => Left(new IllegalArgumentException(s"Cannot decode $wire to UploadPhase: string expected"))
      }
    }
  
    def baboonDomainVersion: String = "1.9.0"
    
    def baboonDomainIdentifier: String = "chronicle.api"
    
    def baboonTypeIdentifier: String = "chronicle.api/:#UploadPhase"
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[UploadPhase]] = Lazy(UploadPhase_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[UploadPhase]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[UploadPhase] = LazyInstance.value
  }
  
  
  object UploadPhase_UEBACodec extends BaboonBinCodec.Base[UploadPhase, BaboonBinCodec[UploadPhase]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: UploadPhase): Unit = {
      if (this ne LazyInstance.value) {
        LazyInstance.value.encode(ctx, writer, value)
        return
      }
      
      value match {
        case UploadPhase.Open => writer.writeByte(0)
        case UploadPhase.Committed => writer.writeByte(1)
        case UploadPhase.Aborted => writer.writeByte(2)
        case UploadPhase.Expired => writer.writeByte(3)
        case UploadPhase.Failed => writer.writeByte(4)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, UploadPhase] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      val asByte = wire.readByte()
      
      asByte match {
        case 0 => Right(UploadPhase.Open)
        case 1 => Right(UploadPhase.Committed)
        case 2 => Right(UploadPhase.Aborted)
        case 3 => Right(UploadPhase.Expired)
        case 4 => Right(UploadPhase.Failed)
        case _ => Left(new RuntimeException(s"Cannot decode {wire} to UploadPhase: no matching value"))
      }
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = "1.9.0"
    
    def baboonDomainIdentifier: String = "chronicle.api"
    
    def baboonTypeIdentifier: String = "chronicle.api/:#UploadPhase"
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[UploadPhase]] = Lazy(UploadPhase_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[UploadPhase]] = cachedLazyInstance
    override def instance: BaboonBinCodec[UploadPhase] = LazyInstance.value
  }
}