import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonEnum, LEDataInputStream, LEDataOutputStream, Lazy}

package chronicle.api {
  sealed trait ArchiveSort
  
  object ArchiveSort extends BaboonEnum[ArchiveSort] {
    case object LastTimestamp extends ArchiveSort
    case object Title extends ArchiveSort
    case object Owner extends ArchiveSort
    case object Project extends ArchiveSort
    case object Branch extends ArchiveSort
    case object Producer extends ArchiveSort
    case object Format extends ArchiveSort
    case object Model extends ArchiveSort
    case object Status extends ArchiveSort
    case object MessageCount extends ArchiveSort
    case object Tags extends ArchiveSort
    
    def parse(s: String): Option[ArchiveSort] = {
      s match {
        case "LastTimestamp" => Some(LastTimestamp)
        case "Title" => Some(Title)
        case "Owner" => Some(Owner)
        case "Project" => Some(Project)
        case "Branch" => Some(Branch)
        case "Producer" => Some(Producer)
        case "Format" => Some(Format)
        case "Model" => Some(Model)
        case "Status" => Some(Status)
        case "MessageCount" => Some(MessageCount)
        case "Tags" => Some(Tags)
        case _ => None
      }
    }
    
    def all: List[ArchiveSort] = List(
      LastTimestamp,
      Title,
      Owner,
      Project,
      Branch,
      Producer,
      Format,
      Model,
      Status,
      MessageCount,
      Tags
    ) 
  }
  
  object ArchiveSort_JsonCodec extends BaboonJsonCodec.Base[ArchiveSort, BaboonJsonCodec[ArchiveSort]] {
    def encode(ctx: BaboonCodecContext, value: ArchiveSort): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.fromString(value.toString)
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ArchiveSort] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asString match {
        case Some(str) =>
          ArchiveSort.parse(str.trim) match {
            case Some(result) => Right(result)
            case None => Left(new IllegalArgumentException(s"Cannot decode $wire to ArchiveSort: no matching value"))
          }
        case None => Left(new IllegalArgumentException(s"Cannot decode $wire to ArchiveSort: string expected"))
      }
    }
  
    def baboonDomainVersion: String = "1.9.0"
    
    def baboonDomainIdentifier: String = "chronicle.api"
    
    def baboonTypeIdentifier: String = "chronicle.api/:#ArchiveSort"
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ArchiveSort]] = Lazy(ArchiveSort_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[ArchiveSort]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[ArchiveSort] = LazyInstance.value
  }
  
  
  object ArchiveSort_UEBACodec extends BaboonBinCodec.Base[ArchiveSort, BaboonBinCodec[ArchiveSort]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ArchiveSort): Unit = {
      if (this ne LazyInstance.value) {
        LazyInstance.value.encode(ctx, writer, value)
        return
      }
      
      value match {
        case ArchiveSort.LastTimestamp => writer.writeByte(0)
        case ArchiveSort.Title => writer.writeByte(1)
        case ArchiveSort.Owner => writer.writeByte(2)
        case ArchiveSort.Project => writer.writeByte(3)
        case ArchiveSort.Branch => writer.writeByte(4)
        case ArchiveSort.Producer => writer.writeByte(5)
        case ArchiveSort.Format => writer.writeByte(6)
        case ArchiveSort.Model => writer.writeByte(7)
        case ArchiveSort.Status => writer.writeByte(8)
        case ArchiveSort.MessageCount => writer.writeByte(9)
        case ArchiveSort.Tags => writer.writeByte(10)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ArchiveSort] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      val asByte = wire.readByte()
      
      asByte match {
        case 0 => Right(ArchiveSort.LastTimestamp)
        case 1 => Right(ArchiveSort.Title)
        case 2 => Right(ArchiveSort.Owner)
        case 3 => Right(ArchiveSort.Project)
        case 4 => Right(ArchiveSort.Branch)
        case 5 => Right(ArchiveSort.Producer)
        case 6 => Right(ArchiveSort.Format)
        case 7 => Right(ArchiveSort.Model)
        case 8 => Right(ArchiveSort.Status)
        case 9 => Right(ArchiveSort.MessageCount)
        case 10 => Right(ArchiveSort.Tags)
        case _ => Left(new RuntimeException(s"Cannot decode {wire} to ArchiveSort: no matching value"))
      }
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = "1.9.0"
    
    def baboonDomainIdentifier: String = "chronicle.api"
    
    def baboonTypeIdentifier: String = "chronicle.api/:#ArchiveSort"
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ArchiveSort]] = Lazy(ArchiveSort_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[ArchiveSort]] = cachedLazyInstance
    override def instance: BaboonBinCodec[ArchiveSort] = LazyInstance.value
  }
}