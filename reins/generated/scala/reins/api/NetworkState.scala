import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonEnum, LEDataInputStream, LEDataOutputStream, Lazy}

package reins.api {
  sealed trait NetworkState
  
  object NetworkState extends BaboonEnum[NetworkState] {
    case object Off extends NetworkState
    case object Connecting extends NetworkState
    case object Online extends NetworkState
    case object Failed extends NetworkState
    
    def parse(s: String): Option[NetworkState] = {
      s match {
        case "Off" => Some(Off)
        case "Connecting" => Some(Connecting)
        case "Online" => Some(Online)
        case "Failed" => Some(Failed)
        case _ => None
      }
    }
    
    def all: List[NetworkState] = List(
      Off,
      Connecting,
      Online,
      Failed
    ) 
  }
  
  object NetworkState_JsonCodec extends BaboonJsonCodec.Base[NetworkState, BaboonJsonCodec[NetworkState]] {
    def encode(ctx: BaboonCodecContext, value: NetworkState): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.fromString(value.toString)
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, NetworkState] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asString match {
        case Some(str) =>
          NetworkState.parse(str.trim) match {
            case Some(result) => Right(result)
            case None => Left(new IllegalArgumentException(s"Cannot decode $wire to NetworkState: no matching value"))
          }
        case None => Left(new IllegalArgumentException(s"Cannot decode $wire to NetworkState: string expected"))
      }
    }
  
    def baboonDomainVersion: String = "0.1.0"
    
    def baboonDomainIdentifier: String = "reins.api"
    
    def baboonTypeIdentifier: String = "reins.api/:#NetworkState"
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[NetworkState]] = Lazy(NetworkState_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[NetworkState]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[NetworkState] = LazyInstance.value
  }
  
  
  object NetworkState_UEBACodec extends BaboonBinCodec.Base[NetworkState, BaboonBinCodec[NetworkState]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: NetworkState): Unit = {
      if (this ne LazyInstance.value) {
        LazyInstance.value.encode(ctx, writer, value)
        return
      }
      
      value match {
        case NetworkState.Off => writer.writeByte(0)
        case NetworkState.Connecting => writer.writeByte(1)
        case NetworkState.Online => writer.writeByte(2)
        case NetworkState.Failed => writer.writeByte(3)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, NetworkState] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      val asByte = wire.readByte()
      
      asByte match {
        case 0 => Right(NetworkState.Off)
        case 1 => Right(NetworkState.Connecting)
        case 2 => Right(NetworkState.Online)
        case 3 => Right(NetworkState.Failed)
        case _ => Left(new RuntimeException(s"Cannot decode {wire} to NetworkState: no matching value"))
      }
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = "0.1.0"
    
    def baboonDomainIdentifier: String = "reins.api"
    
    def baboonTypeIdentifier: String = "reins.api/:#NetworkState"
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[NetworkState]] = Lazy(NetworkState_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[NetworkState]] = cachedLazyInstance
    override def instance: BaboonBinCodec[NetworkState] = LazyInstance.value
  }
}