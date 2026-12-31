import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonEnum, LEDataInputStream, LEDataOutputStream, Lazy}

package manure.api {
  sealed trait ArtifactState
  
  object ArtifactState extends BaboonEnum[ArtifactState] {
    case object Uploading extends ArtifactState
    case object Publishing extends ArtifactState
    case object Ready extends ArtifactState
    
    def parse(s: String): Option[ArtifactState] = {
      s match {
        case "Uploading" => Some(Uploading)
        case "Publishing" => Some(Publishing)
        case "Ready" => Some(Ready)
        case _ => None
      }
    }
    
    def all: List[ArtifactState] = List(
      Uploading,
      Publishing,
      Ready
    ) 
  }
  
  object ArtifactState_JsonCodec extends BaboonJsonCodec.Base[ArtifactState, BaboonJsonCodec[ArtifactState]] {
    def encode(ctx: BaboonCodecContext, value: ArtifactState): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.fromString(value.toString)
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ArtifactState] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asString match {
        case Some(str) =>
          ArtifactState.parse(str.trim) match {
            case Some(result) => Right(result)
            case None => Left(new IllegalArgumentException(s"Cannot decode $wire to ArtifactState: no matching value"))
          }
        case None => Left(new IllegalArgumentException(s"Cannot decode $wire to ArtifactState: string expected"))
      }
    }
  
    def baboonDomainVersion: String = "1.0.0"
    
    def baboonDomainIdentifier: String = "manure.api"
    
    def baboonTypeIdentifier: String = "manure.api/:#ArtifactState"
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ArtifactState]] = Lazy(ArtifactState_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[ArtifactState]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[ArtifactState] = LazyInstance.value
  }
  
  
  object ArtifactState_UEBACodec extends BaboonBinCodec.Base[ArtifactState, BaboonBinCodec[ArtifactState]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ArtifactState): Unit = {
      if (this ne LazyInstance.value) {
        LazyInstance.value.encode(ctx, writer, value)
        return
      }
      
      value match {
        case ArtifactState.Uploading => writer.writeByte(0)
        case ArtifactState.Publishing => writer.writeByte(1)
        case ArtifactState.Ready => writer.writeByte(2)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ArtifactState] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      val asByte = wire.readByte()
      
      asByte match {
        case 0 => Right(ArtifactState.Uploading)
        case 1 => Right(ArtifactState.Publishing)
        case 2 => Right(ArtifactState.Ready)
        case _ => Left(new RuntimeException(s"Cannot decode {wire} to ArtifactState: no matching value"))
      }
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = "1.0.0"
    
    def baboonDomainIdentifier: String = "manure.api"
    
    def baboonTypeIdentifier: String = "manure.api/:#ArtifactState"
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ArtifactState]] = Lazy(ArtifactState_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[ArtifactState]] = cachedLazyInstance
    override def instance: BaboonBinCodec[ArtifactState] = LazyInstance.value
  }
}