import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonEnum, LEDataInputStream, LEDataOutputStream, Lazy}

package chronicle.api {
  sealed trait SearchCountScope
  
  object SearchCountScope extends BaboonEnum[SearchCountScope] {
    case object ExactMatches extends SearchCountScope
    case object CandidateWindow extends SearchCountScope
    
    def parse(s: String): Option[SearchCountScope] = {
      s match {
        case "ExactMatches" => Some(ExactMatches)
        case "CandidateWindow" => Some(CandidateWindow)
        case _ => None
      }
    }
    
    def all: List[SearchCountScope] = List(
      ExactMatches,
      CandidateWindow
    ) 
  }
  
  object SearchCountScope_JsonCodec extends BaboonJsonCodec.Base[SearchCountScope, BaboonJsonCodec[SearchCountScope]] {
    def encode(ctx: BaboonCodecContext, value: SearchCountScope): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.fromString(value.toString)
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, SearchCountScope] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asString match {
        case Some(str) =>
          SearchCountScope.parse(str.trim) match {
            case Some(result) => Right(result)
            case None => Left(new IllegalArgumentException(s"Cannot decode $wire to SearchCountScope: no matching value"))
          }
        case None => Left(new IllegalArgumentException(s"Cannot decode $wire to SearchCountScope: string expected"))
      }
    }
  
    def baboonDomainVersion: String = "1.9.0"
    
    def baboonDomainIdentifier: String = "chronicle.api"
    
    def baboonTypeIdentifier: String = "chronicle.api/:#SearchCountScope"
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[SearchCountScope]] = Lazy(SearchCountScope_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[SearchCountScope]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[SearchCountScope] = LazyInstance.value
  }
  
  
  object SearchCountScope_UEBACodec extends BaboonBinCodec.Base[SearchCountScope, BaboonBinCodec[SearchCountScope]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: SearchCountScope): Unit = {
      if (this ne LazyInstance.value) {
        LazyInstance.value.encode(ctx, writer, value)
        return
      }
      
      value match {
        case SearchCountScope.ExactMatches => writer.writeByte(0)
        case SearchCountScope.CandidateWindow => writer.writeByte(1)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, SearchCountScope] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      val asByte = wire.readByte()
      
      asByte match {
        case 0 => Right(SearchCountScope.ExactMatches)
        case 1 => Right(SearchCountScope.CandidateWindow)
        case _ => Left(new RuntimeException(s"Cannot decode {wire} to SearchCountScope: no matching value"))
      }
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = "1.9.0"
    
    def baboonDomainIdentifier: String = "chronicle.api"
    
    def baboonTypeIdentifier: String = "chronicle.api/:#SearchCountScope"
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[SearchCountScope]] = Lazy(SearchCountScope_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[SearchCountScope]] = cachedLazyInstance
    override def instance: BaboonBinCodec[SearchCountScope] = LazyInstance.value
  }
}