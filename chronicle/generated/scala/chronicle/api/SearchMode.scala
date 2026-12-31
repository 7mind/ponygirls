import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonEnum, LEDataInputStream, LEDataOutputStream, Lazy}

package chronicle.api {
  sealed trait SearchMode
  
  object SearchMode extends BaboonEnum[SearchMode] {
    case object Lexical extends SearchMode
    case object Semantic extends SearchMode
    case object Hybrid extends SearchMode
    
    def parse(s: String): Option[SearchMode] = {
      s match {
        case "Lexical" => Some(Lexical)
        case "Semantic" => Some(Semantic)
        case "Hybrid" => Some(Hybrid)
        case _ => None
      }
    }
    
    def all: List[SearchMode] = List(
      Lexical,
      Semantic,
      Hybrid
    ) 
  }
  
  object SearchMode_JsonCodec extends BaboonJsonCodec.Base[SearchMode, BaboonJsonCodec[SearchMode]] {
    def encode(ctx: BaboonCodecContext, value: SearchMode): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.fromString(value.toString)
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, SearchMode] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asString match {
        case Some(str) =>
          SearchMode.parse(str.trim) match {
            case Some(result) => Right(result)
            case None => Left(new IllegalArgumentException(s"Cannot decode $wire to SearchMode: no matching value"))
          }
        case None => Left(new IllegalArgumentException(s"Cannot decode $wire to SearchMode: string expected"))
      }
    }
  
    def baboonDomainVersion: String = "1.9.0"
    
    def baboonDomainIdentifier: String = "chronicle.api"
    
    def baboonTypeIdentifier: String = "chronicle.api/:#SearchMode"
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[SearchMode]] = Lazy(SearchMode_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[SearchMode]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[SearchMode] = LazyInstance.value
  }
  
  
  object SearchMode_UEBACodec extends BaboonBinCodec.Base[SearchMode, BaboonBinCodec[SearchMode]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: SearchMode): Unit = {
      if (this ne LazyInstance.value) {
        LazyInstance.value.encode(ctx, writer, value)
        return
      }
      
      value match {
        case SearchMode.Lexical => writer.writeByte(0)
        case SearchMode.Semantic => writer.writeByte(1)
        case SearchMode.Hybrid => writer.writeByte(2)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, SearchMode] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      val asByte = wire.readByte()
      
      asByte match {
        case 0 => Right(SearchMode.Lexical)
        case 1 => Right(SearchMode.Semantic)
        case 2 => Right(SearchMode.Hybrid)
        case _ => Left(new RuntimeException(s"Cannot decode {wire} to SearchMode: no matching value"))
      }
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = "1.9.0"
    
    def baboonDomainIdentifier: String = "chronicle.api"
    
    def baboonTypeIdentifier: String = "chronicle.api/:#SearchMode"
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[SearchMode]] = Lazy(SearchMode_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[SearchMode]] = cachedLazyInstance
    override def instance: BaboonBinCodec[SearchMode] = LazyInstance.value
  }
}