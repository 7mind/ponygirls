import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonEnum, LEDataInputStream, LEDataOutputStream, Lazy}

package ontology.api {
  sealed trait EventOrigin
  
  object EventOrigin extends BaboonEnum[EventOrigin] {
    case object UserMessage extends EventOrigin
    case object WorkerMessage extends EventOrigin
    case object ToolOutput extends EventOrigin
    case object GraphCommand extends EventOrigin
    
    def parse(s: String): Option[EventOrigin] = {
      s match {
        case "UserMessage" => Some(UserMessage)
        case "WorkerMessage" => Some(WorkerMessage)
        case "ToolOutput" => Some(ToolOutput)
        case "GraphCommand" => Some(GraphCommand)
        case _ => None
      }
    }
    
    def all: List[EventOrigin] = List(
      UserMessage,
      WorkerMessage,
      ToolOutput,
      GraphCommand
    ) 
  }
  
  object EventOrigin_JsonCodec extends BaboonJsonCodec.Base[EventOrigin, BaboonJsonCodec[EventOrigin]] {
    def encode(ctx: BaboonCodecContext, value: EventOrigin): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.fromString(value.toString)
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, EventOrigin] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asString match {
        case Some(str) =>
          EventOrigin.parse(str.trim) match {
            case Some(result) => Right(result)
            case None => Left(new IllegalArgumentException(s"Cannot decode $wire to EventOrigin: no matching value"))
          }
        case None => Left(new IllegalArgumentException(s"Cannot decode $wire to EventOrigin: string expected"))
      }
    }
  
    def baboonDomainVersion: String = "0.1.0"
    
    def baboonDomainIdentifier: String = "ontology.api"
    
    def baboonTypeIdentifier: String = "ontology.api/:#EventOrigin"
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[EventOrigin]] = Lazy(EventOrigin_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[EventOrigin]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[EventOrigin] = LazyInstance.value
  }
  
  
  object EventOrigin_UEBACodec extends BaboonBinCodec.Base[EventOrigin, BaboonBinCodec[EventOrigin]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: EventOrigin): Unit = {
      if (this ne LazyInstance.value) {
        LazyInstance.value.encode(ctx, writer, value)
        return
      }
      
      value match {
        case EventOrigin.UserMessage => writer.writeByte(0)
        case EventOrigin.WorkerMessage => writer.writeByte(1)
        case EventOrigin.ToolOutput => writer.writeByte(2)
        case EventOrigin.GraphCommand => writer.writeByte(3)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, EventOrigin] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      val asByte = wire.readByte()
      
      asByte match {
        case 0 => Right(EventOrigin.UserMessage)
        case 1 => Right(EventOrigin.WorkerMessage)
        case 2 => Right(EventOrigin.ToolOutput)
        case 3 => Right(EventOrigin.GraphCommand)
        case _ => Left(new RuntimeException(s"Cannot decode {wire} to EventOrigin: no matching value"))
      }
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = "0.1.0"
    
    def baboonDomainIdentifier: String = "ontology.api"
    
    def baboonTypeIdentifier: String = "ontology.api/:#EventOrigin"
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[EventOrigin]] = Lazy(EventOrigin_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[EventOrigin]] = cachedLazyInstance
    override def instance: BaboonBinCodec[EventOrigin] = LazyInstance.value
  }
}