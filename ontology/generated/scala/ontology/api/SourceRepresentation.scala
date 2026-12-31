import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonEnum, LEDataInputStream, LEDataOutputStream, Lazy}

package ontology.api {
  sealed trait SourceRepresentation
  
  object SourceRepresentation extends BaboonEnum[SourceRepresentation] {
    case object Text extends SourceRepresentation
    case object PiTranscript extends SourceRepresentation
    case object HostReceipt extends SourceRepresentation
    case object GraphCommand extends SourceRepresentation
    case object HumanJudgment extends SourceRepresentation
    
    def parse(s: String): Option[SourceRepresentation] = {
      s match {
        case "Text" => Some(Text)
        case "PiTranscript" => Some(PiTranscript)
        case "HostReceipt" => Some(HostReceipt)
        case "GraphCommand" => Some(GraphCommand)
        case "HumanJudgment" => Some(HumanJudgment)
        case _ => None
      }
    }
    
    def all: List[SourceRepresentation] = List(
      Text,
      PiTranscript,
      HostReceipt,
      GraphCommand,
      HumanJudgment
    ) 
  }
  
  object SourceRepresentation_JsonCodec extends BaboonJsonCodec.Base[SourceRepresentation, BaboonJsonCodec[SourceRepresentation]] {
    def encode(ctx: BaboonCodecContext, value: SourceRepresentation): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.fromString(value.toString)
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, SourceRepresentation] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asString match {
        case Some(str) =>
          SourceRepresentation.parse(str.trim) match {
            case Some(result) => Right(result)
            case None => Left(new IllegalArgumentException(s"Cannot decode $wire to SourceRepresentation: no matching value"))
          }
        case None => Left(new IllegalArgumentException(s"Cannot decode $wire to SourceRepresentation: string expected"))
      }
    }
  
    def baboonDomainVersion: String = "0.1.0"
    
    def baboonDomainIdentifier: String = "ontology.api"
    
    def baboonTypeIdentifier: String = "ontology.api/:#SourceRepresentation"
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[SourceRepresentation]] = Lazy(SourceRepresentation_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[SourceRepresentation]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[SourceRepresentation] = LazyInstance.value
  }
  
  
  object SourceRepresentation_UEBACodec extends BaboonBinCodec.Base[SourceRepresentation, BaboonBinCodec[SourceRepresentation]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: SourceRepresentation): Unit = {
      if (this ne LazyInstance.value) {
        LazyInstance.value.encode(ctx, writer, value)
        return
      }
      
      value match {
        case SourceRepresentation.Text => writer.writeByte(0)
        case SourceRepresentation.PiTranscript => writer.writeByte(1)
        case SourceRepresentation.HostReceipt => writer.writeByte(2)
        case SourceRepresentation.GraphCommand => writer.writeByte(3)
        case SourceRepresentation.HumanJudgment => writer.writeByte(4)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, SourceRepresentation] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      val asByte = wire.readByte()
      
      asByte match {
        case 0 => Right(SourceRepresentation.Text)
        case 1 => Right(SourceRepresentation.PiTranscript)
        case 2 => Right(SourceRepresentation.HostReceipt)
        case 3 => Right(SourceRepresentation.GraphCommand)
        case 4 => Right(SourceRepresentation.HumanJudgment)
        case _ => Left(new RuntimeException(s"Cannot decode {wire} to SourceRepresentation: no matching value"))
      }
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = "0.1.0"
    
    def baboonDomainIdentifier: String = "ontology.api"
    
    def baboonTypeIdentifier: String = "ontology.api/:#SourceRepresentation"
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[SourceRepresentation]] = Lazy(SourceRepresentation_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[SourceRepresentation]] = cachedLazyInstance
    override def instance: BaboonBinCodec[SourceRepresentation] = LazyInstance.value
  }
}