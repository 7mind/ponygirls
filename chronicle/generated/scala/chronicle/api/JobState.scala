import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonEnum, LEDataInputStream, LEDataOutputStream, Lazy}

package chronicle.api {
  sealed trait JobState
  
  object JobState extends BaboonEnum[JobState] {
    case object Queued extends JobState
    case object Running extends JobState
    case object Failed extends JobState
    case object Complete extends JobState
    
    def parse(s: String): Option[JobState] = {
      s match {
        case "Queued" => Some(Queued)
        case "Running" => Some(Running)
        case "Failed" => Some(Failed)
        case "Complete" => Some(Complete)
        case _ => None
      }
    }
    
    def all: List[JobState] = List(
      Queued,
      Running,
      Failed,
      Complete
    ) 
  }
  
  object JobState_JsonCodec extends BaboonJsonCodec.Base[JobState, BaboonJsonCodec[JobState]] {
    def encode(ctx: BaboonCodecContext, value: JobState): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.fromString(value.toString)
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, JobState] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asString match {
        case Some(str) =>
          JobState.parse(str.trim) match {
            case Some(result) => Right(result)
            case None => Left(new IllegalArgumentException(s"Cannot decode $wire to JobState: no matching value"))
          }
        case None => Left(new IllegalArgumentException(s"Cannot decode $wire to JobState: string expected"))
      }
    }
  
    def baboonDomainVersion: String = "1.9.0"
    
    def baboonDomainIdentifier: String = "chronicle.api"
    
    def baboonTypeIdentifier: String = "chronicle.api/:#JobState"
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[JobState]] = Lazy(JobState_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[JobState]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[JobState] = LazyInstance.value
  }
  
  
  object JobState_UEBACodec extends BaboonBinCodec.Base[JobState, BaboonBinCodec[JobState]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: JobState): Unit = {
      if (this ne LazyInstance.value) {
        LazyInstance.value.encode(ctx, writer, value)
        return
      }
      
      value match {
        case JobState.Queued => writer.writeByte(0)
        case JobState.Running => writer.writeByte(1)
        case JobState.Failed => writer.writeByte(2)
        case JobState.Complete => writer.writeByte(3)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, JobState] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      val asByte = wire.readByte()
      
      asByte match {
        case 0 => Right(JobState.Queued)
        case 1 => Right(JobState.Running)
        case 2 => Right(JobState.Failed)
        case 3 => Right(JobState.Complete)
        case _ => Left(new RuntimeException(s"Cannot decode {wire} to JobState: no matching value"))
      }
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = "1.9.0"
    
    def baboonDomainIdentifier: String = "chronicle.api"
    
    def baboonTypeIdentifier: String = "chronicle.api/:#JobState"
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[JobState]] = Lazy(JobState_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[JobState]] = cachedLazyInstance
    override def instance: BaboonBinCodec[JobState] = LazyInstance.value
  }
}