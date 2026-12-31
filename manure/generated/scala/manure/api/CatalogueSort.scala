import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonEnum, LEDataInputStream, LEDataOutputStream, Lazy}

package manure.api {
  sealed trait CatalogueSort
  
  object CatalogueSort extends BaboonEnum[CatalogueSort] {
    case object Name extends CatalogueSort
    case object CreatedAt extends CatalogueSort
    case object ExpiresAt extends CatalogueSort
    case object TotalBytes extends CatalogueSort
    case object FileCount extends CatalogueSort
    case object Visibility extends CatalogueSort
    case object State extends CatalogueSort
    case object Kind extends CatalogueSort
    case object CreatedByUser extends CatalogueSort
    
    def parse(s: String): Option[CatalogueSort] = {
      s match {
        case "Name" => Some(Name)
        case "CreatedAt" => Some(CreatedAt)
        case "ExpiresAt" => Some(ExpiresAt)
        case "TotalBytes" => Some(TotalBytes)
        case "FileCount" => Some(FileCount)
        case "Visibility" => Some(Visibility)
        case "State" => Some(State)
        case "Kind" => Some(Kind)
        case "CreatedByUser" => Some(CreatedByUser)
        case _ => None
      }
    }
    
    def all: List[CatalogueSort] = List(
      Name,
      CreatedAt,
      ExpiresAt,
      TotalBytes,
      FileCount,
      Visibility,
      State,
      Kind,
      CreatedByUser
    ) 
  }
  
  object CatalogueSort_JsonCodec extends BaboonJsonCodec.Base[CatalogueSort, BaboonJsonCodec[CatalogueSort]] {
    def encode(ctx: BaboonCodecContext, value: CatalogueSort): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.fromString(value.toString)
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, CatalogueSort] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asString match {
        case Some(str) =>
          CatalogueSort.parse(str.trim) match {
            case Some(result) => Right(result)
            case None => Left(new IllegalArgumentException(s"Cannot decode $wire to CatalogueSort: no matching value"))
          }
        case None => Left(new IllegalArgumentException(s"Cannot decode $wire to CatalogueSort: string expected"))
      }
    }
  
    def baboonDomainVersion: String = "1.0.0"
    
    def baboonDomainIdentifier: String = "manure.api"
    
    def baboonTypeIdentifier: String = "manure.api/:#CatalogueSort"
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[CatalogueSort]] = Lazy(CatalogueSort_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[CatalogueSort]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[CatalogueSort] = LazyInstance.value
  }
  
  
  object CatalogueSort_UEBACodec extends BaboonBinCodec.Base[CatalogueSort, BaboonBinCodec[CatalogueSort]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: CatalogueSort): Unit = {
      if (this ne LazyInstance.value) {
        LazyInstance.value.encode(ctx, writer, value)
        return
      }
      
      value match {
        case CatalogueSort.Name => writer.writeByte(0)
        case CatalogueSort.CreatedAt => writer.writeByte(1)
        case CatalogueSort.ExpiresAt => writer.writeByte(2)
        case CatalogueSort.TotalBytes => writer.writeByte(3)
        case CatalogueSort.FileCount => writer.writeByte(4)
        case CatalogueSort.Visibility => writer.writeByte(5)
        case CatalogueSort.State => writer.writeByte(6)
        case CatalogueSort.Kind => writer.writeByte(7)
        case CatalogueSort.CreatedByUser => writer.writeByte(8)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, CatalogueSort] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      val asByte = wire.readByte()
      
      asByte match {
        case 0 => Right(CatalogueSort.Name)
        case 1 => Right(CatalogueSort.CreatedAt)
        case 2 => Right(CatalogueSort.ExpiresAt)
        case 3 => Right(CatalogueSort.TotalBytes)
        case 4 => Right(CatalogueSort.FileCount)
        case 5 => Right(CatalogueSort.Visibility)
        case 6 => Right(CatalogueSort.State)
        case 7 => Right(CatalogueSort.Kind)
        case 8 => Right(CatalogueSort.CreatedByUser)
        case _ => Left(new RuntimeException(s"Cannot decode {wire} to CatalogueSort: no matching value"))
      }
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = "1.0.0"
    
    def baboonDomainIdentifier: String = "manure.api"
    
    def baboonTypeIdentifier: String = "manure.api/:#CatalogueSort"
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[CatalogueSort]] = Lazy(CatalogueSort_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[CatalogueSort]] = cachedLazyInstance
    override def instance: BaboonBinCodec[CatalogueSort] = LazyInstance.value
  }
}