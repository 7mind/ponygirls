import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonEnum, LEDataInputStream, LEDataOutputStream, Lazy}

package chronicle.api {
  sealed trait ActivityCollectorSort
  
  object ActivityCollectorSort extends BaboonEnum[ActivityCollectorSort] {
    case object CollectorId extends ActivityCollectorSort
    case object Phase extends ActivityCollectorSort
    case object Freshness extends ActivityCollectorSort
    case object ReceivedAt extends ActivityCollectorSort
    case object ArchiveHeads extends ActivityCollectorSort
    case object HeadsWithoutTargetJob extends ActivityCollectorSort
    case object CurrentTotal extends ActivityCollectorSort
    case object CurrentQueued extends ActivityCollectorSort
    case object CurrentRunning extends ActivityCollectorSort
    case object CurrentFailed extends ActivityCollectorSort
    case object CurrentComplete extends ActivityCollectorSort
    case object CurrentActiveRunning extends ActivityCollectorSort
    case object CurrentExpiredRunning extends ActivityCollectorSort
    case object CurrentUnleasedRunning extends ActivityCollectorSort
    case object HistoricalTotal extends ActivityCollectorSort
    case object HistoricalQueued extends ActivityCollectorSort
    case object HistoricalRunning extends ActivityCollectorSort
    case object HistoricalFailed extends ActivityCollectorSort
    case object HistoricalComplete extends ActivityCollectorSort
    case object HistoricalActiveRunning extends ActivityCollectorSort
    case object HistoricalExpiredRunning extends ActivityCollectorSort
    case object HistoricalUnleasedRunning extends ActivityCollectorSort
    
    def parse(s: String): Option[ActivityCollectorSort] = {
      s match {
        case "CollectorId" => Some(CollectorId)
        case "Phase" => Some(Phase)
        case "Freshness" => Some(Freshness)
        case "ReceivedAt" => Some(ReceivedAt)
        case "ArchiveHeads" => Some(ArchiveHeads)
        case "HeadsWithoutTargetJob" => Some(HeadsWithoutTargetJob)
        case "CurrentTotal" => Some(CurrentTotal)
        case "CurrentQueued" => Some(CurrentQueued)
        case "CurrentRunning" => Some(CurrentRunning)
        case "CurrentFailed" => Some(CurrentFailed)
        case "CurrentComplete" => Some(CurrentComplete)
        case "CurrentActiveRunning" => Some(CurrentActiveRunning)
        case "CurrentExpiredRunning" => Some(CurrentExpiredRunning)
        case "CurrentUnleasedRunning" => Some(CurrentUnleasedRunning)
        case "HistoricalTotal" => Some(HistoricalTotal)
        case "HistoricalQueued" => Some(HistoricalQueued)
        case "HistoricalRunning" => Some(HistoricalRunning)
        case "HistoricalFailed" => Some(HistoricalFailed)
        case "HistoricalComplete" => Some(HistoricalComplete)
        case "HistoricalActiveRunning" => Some(HistoricalActiveRunning)
        case "HistoricalExpiredRunning" => Some(HistoricalExpiredRunning)
        case "HistoricalUnleasedRunning" => Some(HistoricalUnleasedRunning)
        case _ => None
      }
    }
    
    def all: List[ActivityCollectorSort] = List(
      CollectorId,
      Phase,
      Freshness,
      ReceivedAt,
      ArchiveHeads,
      HeadsWithoutTargetJob,
      CurrentTotal,
      CurrentQueued,
      CurrentRunning,
      CurrentFailed,
      CurrentComplete,
      CurrentActiveRunning,
      CurrentExpiredRunning,
      CurrentUnleasedRunning,
      HistoricalTotal,
      HistoricalQueued,
      HistoricalRunning,
      HistoricalFailed,
      HistoricalComplete,
      HistoricalActiveRunning,
      HistoricalExpiredRunning,
      HistoricalUnleasedRunning
    ) 
  }
  
  object ActivityCollectorSort_JsonCodec extends BaboonJsonCodec.Base[ActivityCollectorSort, BaboonJsonCodec[ActivityCollectorSort]] {
    def encode(ctx: BaboonCodecContext, value: ActivityCollectorSort): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.fromString(value.toString)
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ActivityCollectorSort] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asString match {
        case Some(str) =>
          ActivityCollectorSort.parse(str.trim) match {
            case Some(result) => Right(result)
            case None => Left(new IllegalArgumentException(s"Cannot decode $wire to ActivityCollectorSort: no matching value"))
          }
        case None => Left(new IllegalArgumentException(s"Cannot decode $wire to ActivityCollectorSort: string expected"))
      }
    }
  
    def baboonDomainVersion: String = "1.9.0"
    
    def baboonDomainIdentifier: String = "chronicle.api"
    
    def baboonTypeIdentifier: String = "chronicle.api/:#ActivityCollectorSort"
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ActivityCollectorSort]] = Lazy(ActivityCollectorSort_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[ActivityCollectorSort]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[ActivityCollectorSort] = LazyInstance.value
  }
  
  
  object ActivityCollectorSort_UEBACodec extends BaboonBinCodec.Base[ActivityCollectorSort, BaboonBinCodec[ActivityCollectorSort]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ActivityCollectorSort): Unit = {
      if (this ne LazyInstance.value) {
        LazyInstance.value.encode(ctx, writer, value)
        return
      }
      
      value match {
        case ActivityCollectorSort.CollectorId => writer.writeByte(0)
        case ActivityCollectorSort.Phase => writer.writeByte(1)
        case ActivityCollectorSort.Freshness => writer.writeByte(2)
        case ActivityCollectorSort.ReceivedAt => writer.writeByte(3)
        case ActivityCollectorSort.ArchiveHeads => writer.writeByte(4)
        case ActivityCollectorSort.HeadsWithoutTargetJob => writer.writeByte(5)
        case ActivityCollectorSort.CurrentTotal => writer.writeByte(6)
        case ActivityCollectorSort.CurrentQueued => writer.writeByte(7)
        case ActivityCollectorSort.CurrentRunning => writer.writeByte(8)
        case ActivityCollectorSort.CurrentFailed => writer.writeByte(9)
        case ActivityCollectorSort.CurrentComplete => writer.writeByte(10)
        case ActivityCollectorSort.CurrentActiveRunning => writer.writeByte(11)
        case ActivityCollectorSort.CurrentExpiredRunning => writer.writeByte(12)
        case ActivityCollectorSort.CurrentUnleasedRunning => writer.writeByte(13)
        case ActivityCollectorSort.HistoricalTotal => writer.writeByte(14)
        case ActivityCollectorSort.HistoricalQueued => writer.writeByte(15)
        case ActivityCollectorSort.HistoricalRunning => writer.writeByte(16)
        case ActivityCollectorSort.HistoricalFailed => writer.writeByte(17)
        case ActivityCollectorSort.HistoricalComplete => writer.writeByte(18)
        case ActivityCollectorSort.HistoricalActiveRunning => writer.writeByte(19)
        case ActivityCollectorSort.HistoricalExpiredRunning => writer.writeByte(20)
        case ActivityCollectorSort.HistoricalUnleasedRunning => writer.writeByte(21)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ActivityCollectorSort] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      val asByte = wire.readByte()
      
      asByte match {
        case 0 => Right(ActivityCollectorSort.CollectorId)
        case 1 => Right(ActivityCollectorSort.Phase)
        case 2 => Right(ActivityCollectorSort.Freshness)
        case 3 => Right(ActivityCollectorSort.ReceivedAt)
        case 4 => Right(ActivityCollectorSort.ArchiveHeads)
        case 5 => Right(ActivityCollectorSort.HeadsWithoutTargetJob)
        case 6 => Right(ActivityCollectorSort.CurrentTotal)
        case 7 => Right(ActivityCollectorSort.CurrentQueued)
        case 8 => Right(ActivityCollectorSort.CurrentRunning)
        case 9 => Right(ActivityCollectorSort.CurrentFailed)
        case 10 => Right(ActivityCollectorSort.CurrentComplete)
        case 11 => Right(ActivityCollectorSort.CurrentActiveRunning)
        case 12 => Right(ActivityCollectorSort.CurrentExpiredRunning)
        case 13 => Right(ActivityCollectorSort.CurrentUnleasedRunning)
        case 14 => Right(ActivityCollectorSort.HistoricalTotal)
        case 15 => Right(ActivityCollectorSort.HistoricalQueued)
        case 16 => Right(ActivityCollectorSort.HistoricalRunning)
        case 17 => Right(ActivityCollectorSort.HistoricalFailed)
        case 18 => Right(ActivityCollectorSort.HistoricalComplete)
        case 19 => Right(ActivityCollectorSort.HistoricalActiveRunning)
        case 20 => Right(ActivityCollectorSort.HistoricalExpiredRunning)
        case 21 => Right(ActivityCollectorSort.HistoricalUnleasedRunning)
        case _ => Left(new RuntimeException(s"Cannot decode {wire} to ActivityCollectorSort: no matching value"))
      }
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = "1.9.0"
    
    def baboonDomainIdentifier: String = "chronicle.api"
    
    def baboonTypeIdentifier: String = "chronicle.api/:#ActivityCollectorSort"
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ActivityCollectorSort]] = Lazy(ActivityCollectorSort_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[ActivityCollectorSort]] = cachedLazyInstance
    override def instance: BaboonBinCodec[ActivityCollectorSort] = LazyInstance.value
  }
}