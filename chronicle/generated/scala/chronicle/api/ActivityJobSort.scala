import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonEnum, LEDataInputStream, LEDataOutputStream, Lazy}

package chronicle.api {
  sealed trait ActivityJobSort
  
  object ActivityJobSort extends BaboonEnum[ActivityJobSort] {
    case object LastTimestamp extends ActivityJobSort
    case object Title extends ActivityJobSort
    case object Collector extends ActivityJobSort
    case object State extends ActivityJobSort
    case object Revision extends ActivityJobSort
    case object Profile extends ActivityJobSort
    case object Attempts extends ActivityJobSort
    case object CompletedWindows extends ActivityJobSort
    case object TotalWindows extends ActivityJobSort
    case object LeaseExpiresAt extends ActivityJobSort
    case object LeaseState extends ActivityJobSort
    case object Reason extends ActivityJobSort
    case object Classification extends ActivityJobSort
    case object JobId extends ActivityJobSort
    case object SessionId extends ActivityJobSort
    
    def parse(s: String): Option[ActivityJobSort] = {
      s match {
        case "LastTimestamp" => Some(LastTimestamp)
        case "Title" => Some(Title)
        case "Collector" => Some(Collector)
        case "State" => Some(State)
        case "Revision" => Some(Revision)
        case "Profile" => Some(Profile)
        case "Attempts" => Some(Attempts)
        case "CompletedWindows" => Some(CompletedWindows)
        case "TotalWindows" => Some(TotalWindows)
        case "LeaseExpiresAt" => Some(LeaseExpiresAt)
        case "LeaseState" => Some(LeaseState)
        case "Reason" => Some(Reason)
        case "Classification" => Some(Classification)
        case "JobId" => Some(JobId)
        case "SessionId" => Some(SessionId)
        case _ => None
      }
    }
    
    def all: List[ActivityJobSort] = List(
      LastTimestamp,
      Title,
      Collector,
      State,
      Revision,
      Profile,
      Attempts,
      CompletedWindows,
      TotalWindows,
      LeaseExpiresAt,
      LeaseState,
      Reason,
      Classification,
      JobId,
      SessionId
    ) 
  }
  
  object ActivityJobSort_JsonCodec extends BaboonJsonCodec.Base[ActivityJobSort, BaboonJsonCodec[ActivityJobSort]] {
    def encode(ctx: BaboonCodecContext, value: ActivityJobSort): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.fromString(value.toString)
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ActivityJobSort] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asString match {
        case Some(str) =>
          ActivityJobSort.parse(str.trim) match {
            case Some(result) => Right(result)
            case None => Left(new IllegalArgumentException(s"Cannot decode $wire to ActivityJobSort: no matching value"))
          }
        case None => Left(new IllegalArgumentException(s"Cannot decode $wire to ActivityJobSort: string expected"))
      }
    }
  
    def baboonDomainVersion: String = "1.9.0"
    
    def baboonDomainIdentifier: String = "chronicle.api"
    
    def baboonTypeIdentifier: String = "chronicle.api/:#ActivityJobSort"
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ActivityJobSort]] = Lazy(ActivityJobSort_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[ActivityJobSort]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[ActivityJobSort] = LazyInstance.value
  }
  
  
  object ActivityJobSort_UEBACodec extends BaboonBinCodec.Base[ActivityJobSort, BaboonBinCodec[ActivityJobSort]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ActivityJobSort): Unit = {
      if (this ne LazyInstance.value) {
        LazyInstance.value.encode(ctx, writer, value)
        return
      }
      
      value match {
        case ActivityJobSort.LastTimestamp => writer.writeByte(0)
        case ActivityJobSort.Title => writer.writeByte(1)
        case ActivityJobSort.Collector => writer.writeByte(2)
        case ActivityJobSort.State => writer.writeByte(3)
        case ActivityJobSort.Revision => writer.writeByte(4)
        case ActivityJobSort.Profile => writer.writeByte(5)
        case ActivityJobSort.Attempts => writer.writeByte(6)
        case ActivityJobSort.CompletedWindows => writer.writeByte(7)
        case ActivityJobSort.TotalWindows => writer.writeByte(8)
        case ActivityJobSort.LeaseExpiresAt => writer.writeByte(9)
        case ActivityJobSort.LeaseState => writer.writeByte(10)
        case ActivityJobSort.Reason => writer.writeByte(11)
        case ActivityJobSort.Classification => writer.writeByte(12)
        case ActivityJobSort.JobId => writer.writeByte(13)
        case ActivityJobSort.SessionId => writer.writeByte(14)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ActivityJobSort] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      val asByte = wire.readByte()
      
      asByte match {
        case 0 => Right(ActivityJobSort.LastTimestamp)
        case 1 => Right(ActivityJobSort.Title)
        case 2 => Right(ActivityJobSort.Collector)
        case 3 => Right(ActivityJobSort.State)
        case 4 => Right(ActivityJobSort.Revision)
        case 5 => Right(ActivityJobSort.Profile)
        case 6 => Right(ActivityJobSort.Attempts)
        case 7 => Right(ActivityJobSort.CompletedWindows)
        case 8 => Right(ActivityJobSort.TotalWindows)
        case 9 => Right(ActivityJobSort.LeaseExpiresAt)
        case 10 => Right(ActivityJobSort.LeaseState)
        case 11 => Right(ActivityJobSort.Reason)
        case 12 => Right(ActivityJobSort.Classification)
        case 13 => Right(ActivityJobSort.JobId)
        case 14 => Right(ActivityJobSort.SessionId)
        case _ => Left(new RuntimeException(s"Cannot decode {wire} to ActivityJobSort: no matching value"))
      }
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = "1.9.0"
    
    def baboonDomainIdentifier: String = "chronicle.api"
    
    def baboonTypeIdentifier: String = "chronicle.api/:#ActivityJobSort"
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ActivityJobSort]] = Lazy(ActivityJobSort_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[ActivityJobSort]] = cachedLazyInstance
    override def instance: BaboonBinCodec[ActivityJobSort] = LazyInstance.value
  }
}