import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonEnum, LEDataInputStream, LEDataOutputStream, Lazy}

package ontology.api {
  sealed trait DeliveryCutComparison
  
  object DeliveryCutComparison extends BaboonEnum[DeliveryCutComparison] {
    case object SameGraphAndCoverage extends DeliveryCutComparison
    case object ChangedGraphOrCoverage extends DeliveryCutComparison
    
    def parse(s: String): Option[DeliveryCutComparison] = {
      s match {
        case "SameGraphAndCoverage" => Some(SameGraphAndCoverage)
        case "ChangedGraphOrCoverage" => Some(ChangedGraphOrCoverage)
        case _ => None
      }
    }
    
    def all: List[DeliveryCutComparison] = List(
      SameGraphAndCoverage,
      ChangedGraphOrCoverage
    ) 
  }
  
  object DeliveryCutComparison_JsonCodec extends BaboonJsonCodec.Base[DeliveryCutComparison, BaboonJsonCodec[DeliveryCutComparison]] {
    def encode(ctx: BaboonCodecContext, value: DeliveryCutComparison): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.fromString(value.toString)
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, DeliveryCutComparison] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asString match {
        case Some(str) =>
          DeliveryCutComparison.parse(str.trim) match {
            case Some(result) => Right(result)
            case None => Left(new IllegalArgumentException(s"Cannot decode $wire to DeliveryCutComparison: no matching value"))
          }
        case None => Left(new IllegalArgumentException(s"Cannot decode $wire to DeliveryCutComparison: string expected"))
      }
    }
  
    def baboonDomainVersion: String = "0.1.0"
    
    def baboonDomainIdentifier: String = "ontology.api"
    
    def baboonTypeIdentifier: String = "ontology.api/:#DeliveryCutComparison"
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[DeliveryCutComparison]] = Lazy(DeliveryCutComparison_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[DeliveryCutComparison]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[DeliveryCutComparison] = LazyInstance.value
  }
  
  
  object DeliveryCutComparison_UEBACodec extends BaboonBinCodec.Base[DeliveryCutComparison, BaboonBinCodec[DeliveryCutComparison]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: DeliveryCutComparison): Unit = {
      if (this ne LazyInstance.value) {
        LazyInstance.value.encode(ctx, writer, value)
        return
      }
      
      value match {
        case DeliveryCutComparison.SameGraphAndCoverage => writer.writeByte(0)
        case DeliveryCutComparison.ChangedGraphOrCoverage => writer.writeByte(1)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, DeliveryCutComparison] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      val asByte = wire.readByte()
      
      asByte match {
        case 0 => Right(DeliveryCutComparison.SameGraphAndCoverage)
        case 1 => Right(DeliveryCutComparison.ChangedGraphOrCoverage)
        case _ => Left(new RuntimeException(s"Cannot decode {wire} to DeliveryCutComparison: no matching value"))
      }
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = "0.1.0"
    
    def baboonDomainIdentifier: String = "ontology.api"
    
    def baboonTypeIdentifier: String = "ontology.api/:#DeliveryCutComparison"
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[DeliveryCutComparison]] = Lazy(DeliveryCutComparison_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[DeliveryCutComparison]] = cachedLazyInstance
    override def instance: BaboonBinCodec[DeliveryCutComparison] = LazyInstance.value
  }
}