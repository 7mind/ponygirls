import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonEnum, LEDataInputStream, LEDataOutputStream, Lazy}

package ontology.api {
  sealed trait ConflictState
  
  object ConflictState extends BaboonEnum[ConflictState] {
    case object Open extends ConflictState
    case object Resolved extends ConflictState
    
    def parse(s: String): Option[ConflictState] = {
      s match {
        case "Open" => Some(Open)
        case "Resolved" => Some(Resolved)
        case _ => None
      }
    }
    
    def all: List[ConflictState] = List(
      Open,
      Resolved
    ) 
  }
  
  object ConflictState_JsonCodec extends BaboonJsonCodec.Base[ConflictState, BaboonJsonCodec[ConflictState]] {
    def encode(ctx: BaboonCodecContext, value: ConflictState): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.fromString(value.toString)
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ConflictState] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asString match {
        case Some(str) =>
          ConflictState.parse(str.trim) match {
            case Some(result) => Right(result)
            case None => Left(new IllegalArgumentException(s"Cannot decode $wire to ConflictState: no matching value"))
          }
        case None => Left(new IllegalArgumentException(s"Cannot decode $wire to ConflictState: string expected"))
      }
    }
  
    def baboonDomainVersion: String = "0.1.0"
    
    def baboonDomainIdentifier: String = "ontology.api"
    
    def baboonTypeIdentifier: String = "ontology.api/:#ConflictState"
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ConflictState]] = Lazy(ConflictState_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[ConflictState]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[ConflictState] = LazyInstance.value
  }
  
  
  object ConflictState_UEBACodec extends BaboonBinCodec.Base[ConflictState, BaboonBinCodec[ConflictState]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ConflictState): Unit = {
      if (this ne LazyInstance.value) {
        LazyInstance.value.encode(ctx, writer, value)
        return
      }
      
      value match {
        case ConflictState.Open => writer.writeByte(0)
        case ConflictState.Resolved => writer.writeByte(1)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ConflictState] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      val asByte = wire.readByte()
      
      asByte match {
        case 0 => Right(ConflictState.Open)
        case 1 => Right(ConflictState.Resolved)
        case _ => Left(new RuntimeException(s"Cannot decode {wire} to ConflictState: no matching value"))
      }
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = "0.1.0"
    
    def baboonDomainIdentifier: String = "ontology.api"
    
    def baboonTypeIdentifier: String = "ontology.api/:#ConflictState"
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ConflictState]] = Lazy(ConflictState_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[ConflictState]] = cachedLazyInstance
    override def instance: BaboonBinCodec[ConflictState] = LazyInstance.value
  }
}