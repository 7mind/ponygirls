import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonEnum, LEDataInputStream, LEDataOutputStream, Lazy}

package chronicle.api {
  sealed trait ActivityClaimOrderSort
  
  object ActivityClaimOrderSort extends BaboonEnum[ActivityClaimOrderSort] {
    case object WaitingSince extends ActivityClaimOrderSort
    case object JobClass extends ActivityClaimOrderSort
    case object WaitingReason extends ActivityClaimOrderSort
    
    def parse(s: String): Option[ActivityClaimOrderSort] = {
      s match {
        case "WaitingSince" => Some(WaitingSince)
        case "JobClass" => Some(JobClass)
        case "WaitingReason" => Some(WaitingReason)
        case _ => None
      }
    }
    
    def all: List[ActivityClaimOrderSort] = List(
      WaitingSince,
      JobClass,
      WaitingReason
    ) 
  }
  
  object ActivityClaimOrderSort_JsonCodec extends BaboonJsonCodec.Base[ActivityClaimOrderSort, BaboonJsonCodec[ActivityClaimOrderSort]] {
    def encode(ctx: BaboonCodecContext, value: ActivityClaimOrderSort): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.fromString(value.toString)
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ActivityClaimOrderSort] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asString match {
        case Some(str) =>
          ActivityClaimOrderSort.parse(str.trim) match {
            case Some(result) => Right(result)
            case None => Left(new IllegalArgumentException(s"Cannot decode $wire to ActivityClaimOrderSort: no matching value"))
          }
        case None => Left(new IllegalArgumentException(s"Cannot decode $wire to ActivityClaimOrderSort: string expected"))
      }
    }
  
    def baboonDomainVersion: String = "1.9.0"
    
    def baboonDomainIdentifier: String = "chronicle.api"
    
    def baboonTypeIdentifier: String = "chronicle.api/:#ActivityClaimOrderSort"
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ActivityClaimOrderSort]] = Lazy(ActivityClaimOrderSort_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[ActivityClaimOrderSort]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[ActivityClaimOrderSort] = LazyInstance.value
  }
  
  
  object ActivityClaimOrderSort_UEBACodec extends BaboonBinCodec.Base[ActivityClaimOrderSort, BaboonBinCodec[ActivityClaimOrderSort]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ActivityClaimOrderSort): Unit = {
      if (this ne LazyInstance.value) {
        LazyInstance.value.encode(ctx, writer, value)
        return
      }
      
      value match {
        case ActivityClaimOrderSort.WaitingSince => writer.writeByte(0)
        case ActivityClaimOrderSort.JobClass => writer.writeByte(1)
        case ActivityClaimOrderSort.WaitingReason => writer.writeByte(2)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ActivityClaimOrderSort] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      val asByte = wire.readByte()
      
      asByte match {
        case 0 => Right(ActivityClaimOrderSort.WaitingSince)
        case 1 => Right(ActivityClaimOrderSort.JobClass)
        case 2 => Right(ActivityClaimOrderSort.WaitingReason)
        case _ => Left(new RuntimeException(s"Cannot decode {wire} to ActivityClaimOrderSort: no matching value"))
      }
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = "1.9.0"
    
    def baboonDomainIdentifier: String = "chronicle.api"
    
    def baboonTypeIdentifier: String = "chronicle.api/:#ActivityClaimOrderSort"
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ActivityClaimOrderSort]] = Lazy(ActivityClaimOrderSort_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[ActivityClaimOrderSort]] = cachedLazyInstance
    override def instance: BaboonBinCodec[ActivityClaimOrderSort] = LazyInstance.value
  }
}