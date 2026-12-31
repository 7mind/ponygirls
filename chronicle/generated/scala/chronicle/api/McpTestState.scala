import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonEnum, LEDataInputStream, LEDataOutputStream, Lazy}

package chronicle.api {
  sealed trait McpTestState
  
  object McpTestState extends BaboonEnum[McpTestState] {
    case object Queued extends McpTestState
    case object Running extends McpTestState
    case object Complete extends McpTestState
    case object Failed extends McpTestState
    case object Cancelled extends McpTestState
    case object AuthorizationLost extends McpTestState
    case object Expired extends McpTestState
    
    def parse(s: String): Option[McpTestState] = {
      s match {
        case "Queued" => Some(Queued)
        case "Running" => Some(Running)
        case "Complete" => Some(Complete)
        case "Failed" => Some(Failed)
        case "Cancelled" => Some(Cancelled)
        case "AuthorizationLost" => Some(AuthorizationLost)
        case "Expired" => Some(Expired)
        case _ => None
      }
    }
    
    def all: List[McpTestState] = List(
      Queued,
      Running,
      Complete,
      Failed,
      Cancelled,
      AuthorizationLost,
      Expired
    ) 
  }
  
  object McpTestState_JsonCodec extends BaboonJsonCodec.Base[McpTestState, BaboonJsonCodec[McpTestState]] {
    def encode(ctx: BaboonCodecContext, value: McpTestState): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.fromString(value.toString)
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, McpTestState] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asString match {
        case Some(str) =>
          McpTestState.parse(str.trim) match {
            case Some(result) => Right(result)
            case None => Left(new IllegalArgumentException(s"Cannot decode $wire to McpTestState: no matching value"))
          }
        case None => Left(new IllegalArgumentException(s"Cannot decode $wire to McpTestState: string expected"))
      }
    }
  
    def baboonDomainVersion: String = "1.9.0"
    
    def baboonDomainIdentifier: String = "chronicle.api"
    
    def baboonTypeIdentifier: String = "chronicle.api/:#McpTestState"
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[McpTestState]] = Lazy(McpTestState_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[McpTestState]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[McpTestState] = LazyInstance.value
  }
  
  
  object McpTestState_UEBACodec extends BaboonBinCodec.Base[McpTestState, BaboonBinCodec[McpTestState]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: McpTestState): Unit = {
      if (this ne LazyInstance.value) {
        LazyInstance.value.encode(ctx, writer, value)
        return
      }
      
      value match {
        case McpTestState.Queued => writer.writeByte(0)
        case McpTestState.Running => writer.writeByte(1)
        case McpTestState.Complete => writer.writeByte(2)
        case McpTestState.Failed => writer.writeByte(3)
        case McpTestState.Cancelled => writer.writeByte(4)
        case McpTestState.AuthorizationLost => writer.writeByte(5)
        case McpTestState.Expired => writer.writeByte(6)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, McpTestState] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      val asByte = wire.readByte()
      
      asByte match {
        case 0 => Right(McpTestState.Queued)
        case 1 => Right(McpTestState.Running)
        case 2 => Right(McpTestState.Complete)
        case 3 => Right(McpTestState.Failed)
        case 4 => Right(McpTestState.Cancelled)
        case 5 => Right(McpTestState.AuthorizationLost)
        case 6 => Right(McpTestState.Expired)
        case _ => Left(new RuntimeException(s"Cannot decode {wire} to McpTestState: no matching value"))
      }
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = "1.9.0"
    
    def baboonDomainIdentifier: String = "chronicle.api"
    
    def baboonTypeIdentifier: String = "chronicle.api/:#McpTestState"
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[McpTestState]] = Lazy(McpTestState_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[McpTestState]] = cachedLazyInstance
    override def instance: BaboonBinCodec[McpTestState] = LazyInstance.value
  }
}