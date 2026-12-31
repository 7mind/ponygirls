import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonEnum, LEDataInputStream, LEDataOutputStream, Lazy}

package rites.worker {
  sealed trait RunOutcome
  
  object RunOutcome extends BaboonEnum[RunOutcome] {
    case object Completed extends RunOutcome
    case object Failed extends RunOutcome
    case object Cancelled extends RunOutcome
    
    def parse(s: String): Option[RunOutcome] = {
      s match {
        case "Completed" => Some(Completed)
        case "Failed" => Some(Failed)
        case "Cancelled" => Some(Cancelled)
        case _ => None
      }
    }
    
    def all: List[RunOutcome] = List(
      Completed,
      Failed,
      Cancelled
    ) 
  }
  
  object RunOutcome_JsonCodec extends BaboonJsonCodec.Base[RunOutcome, BaboonJsonCodec[RunOutcome]] {
    def encode(ctx: BaboonCodecContext, value: RunOutcome): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.fromString(value.toString)
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, RunOutcome] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asString match {
        case Some(str) =>
          RunOutcome.parse(str.trim) match {
            case Some(result) => Right(result)
            case None => Left(new IllegalArgumentException(s"Cannot decode $wire to RunOutcome: no matching value"))
          }
        case None => Left(new IllegalArgumentException(s"Cannot decode $wire to RunOutcome: string expected"))
      }
    }
  
    def baboonDomainVersion: String = "0.1.0"
    
    def baboonDomainIdentifier: String = "rites.worker"
    
    def baboonTypeIdentifier: String = "rites.worker/:#RunOutcome"
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[RunOutcome]] = Lazy(RunOutcome_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[RunOutcome]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[RunOutcome] = LazyInstance.value
  }
  
  
  object RunOutcome_UEBACodec extends BaboonBinCodec.Base[RunOutcome, BaboonBinCodec[RunOutcome]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: RunOutcome): Unit = {
      if (this ne LazyInstance.value) {
        LazyInstance.value.encode(ctx, writer, value)
        return
      }
      
      value match {
        case RunOutcome.Completed => writer.writeByte(0)
        case RunOutcome.Failed => writer.writeByte(1)
        case RunOutcome.Cancelled => writer.writeByte(2)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, RunOutcome] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      val asByte = wire.readByte()
      
      asByte match {
        case 0 => Right(RunOutcome.Completed)
        case 1 => Right(RunOutcome.Failed)
        case 2 => Right(RunOutcome.Cancelled)
        case _ => Left(new RuntimeException(s"Cannot decode {wire} to RunOutcome: no matching value"))
      }
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = "0.1.0"
    
    def baboonDomainIdentifier: String = "rites.worker"
    
    def baboonTypeIdentifier: String = "rites.worker/:#RunOutcome"
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[RunOutcome]] = Lazy(RunOutcome_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[RunOutcome]] = cachedLazyInstance
    override def instance: BaboonBinCodec[RunOutcome] = LazyInstance.value
  }
}