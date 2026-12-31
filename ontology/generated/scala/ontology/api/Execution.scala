import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonEnum, LEDataInputStream, LEDataOutputStream, Lazy}

package ontology.api {
  sealed trait Execution
  
  object Execution extends BaboonEnum[Execution] {
    case object Delegated extends Execution
    case object HumanRequired extends Execution
    
    def parse(s: String): Option[Execution] = {
      s match {
        case "Delegated" => Some(Delegated)
        case "HumanRequired" => Some(HumanRequired)
        case _ => None
      }
    }
    
    def all: List[Execution] = List(
      Delegated,
      HumanRequired
    ) 
  }
  
  object Execution_JsonCodec extends BaboonJsonCodec.Base[Execution, BaboonJsonCodec[Execution]] {
    def encode(ctx: BaboonCodecContext, value: Execution): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.fromString(value.toString)
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Execution] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asString match {
        case Some(str) =>
          Execution.parse(str.trim) match {
            case Some(result) => Right(result)
            case None => Left(new IllegalArgumentException(s"Cannot decode $wire to Execution: no matching value"))
          }
        case None => Left(new IllegalArgumentException(s"Cannot decode $wire to Execution: string expected"))
      }
    }
  
    def baboonDomainVersion: String = "0.1.0"
    
    def baboonDomainIdentifier: String = "ontology.api"
    
    def baboonTypeIdentifier: String = "ontology.api/:#Execution"
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Execution]] = Lazy(Execution_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[Execution]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[Execution] = LazyInstance.value
  }
  
  
  object Execution_UEBACodec extends BaboonBinCodec.Base[Execution, BaboonBinCodec[Execution]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Execution): Unit = {
      if (this ne LazyInstance.value) {
        LazyInstance.value.encode(ctx, writer, value)
        return
      }
      
      value match {
        case Execution.Delegated => writer.writeByte(0)
        case Execution.HumanRequired => writer.writeByte(1)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Execution] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      val asByte = wire.readByte()
      
      asByte match {
        case 0 => Right(Execution.Delegated)
        case 1 => Right(Execution.HumanRequired)
        case _ => Left(new RuntimeException(s"Cannot decode {wire} to Execution: no matching value"))
      }
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = "0.1.0"
    
    def baboonDomainIdentifier: String = "ontology.api"
    
    def baboonTypeIdentifier: String = "ontology.api/:#Execution"
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Execution]] = Lazy(Execution_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[Execution]] = cachedLazyInstance
    override def instance: BaboonBinCodec[Execution] = LazyInstance.value
  }
}