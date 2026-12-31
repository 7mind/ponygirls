import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonEnum, LEDataInputStream, LEDataOutputStream, Lazy}

package ontology.api {
  sealed trait InputKind
  
  object InputKind extends BaboonEnum[InputKind] {
    case object GraphMutation extends InputKind
    case object Capture extends InputKind
    case object Curation extends InputKind
    case object PresentationPublication extends InputKind
    case object Judgment extends InputKind
    
    def parse(s: String): Option[InputKind] = {
      s match {
        case "GraphMutation" => Some(GraphMutation)
        case "Capture" => Some(Capture)
        case "Curation" => Some(Curation)
        case "PresentationPublication" => Some(PresentationPublication)
        case "Judgment" => Some(Judgment)
        case _ => None
      }
    }
    
    def all: List[InputKind] = List(
      GraphMutation,
      Capture,
      Curation,
      PresentationPublication,
      Judgment
    ) 
  }
  
  object InputKind_JsonCodec extends BaboonJsonCodec.Base[InputKind, BaboonJsonCodec[InputKind]] {
    def encode(ctx: BaboonCodecContext, value: InputKind): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.fromString(value.toString)
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, InputKind] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asString match {
        case Some(str) =>
          InputKind.parse(str.trim) match {
            case Some(result) => Right(result)
            case None => Left(new IllegalArgumentException(s"Cannot decode $wire to InputKind: no matching value"))
          }
        case None => Left(new IllegalArgumentException(s"Cannot decode $wire to InputKind: string expected"))
      }
    }
  
    def baboonDomainVersion: String = "0.1.0"
    
    def baboonDomainIdentifier: String = "ontology.api"
    
    def baboonTypeIdentifier: String = "ontology.api/:#InputKind"
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[InputKind]] = Lazy(InputKind_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[InputKind]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[InputKind] = LazyInstance.value
  }
  
  
  object InputKind_UEBACodec extends BaboonBinCodec.Base[InputKind, BaboonBinCodec[InputKind]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: InputKind): Unit = {
      if (this ne LazyInstance.value) {
        LazyInstance.value.encode(ctx, writer, value)
        return
      }
      
      value match {
        case InputKind.GraphMutation => writer.writeByte(0)
        case InputKind.Capture => writer.writeByte(1)
        case InputKind.Curation => writer.writeByte(2)
        case InputKind.PresentationPublication => writer.writeByte(3)
        case InputKind.Judgment => writer.writeByte(4)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, InputKind] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      val asByte = wire.readByte()
      
      asByte match {
        case 0 => Right(InputKind.GraphMutation)
        case 1 => Right(InputKind.Capture)
        case 2 => Right(InputKind.Curation)
        case 3 => Right(InputKind.PresentationPublication)
        case 4 => Right(InputKind.Judgment)
        case _ => Left(new RuntimeException(s"Cannot decode {wire} to InputKind: no matching value"))
      }
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = "0.1.0"
    
    def baboonDomainIdentifier: String = "ontology.api"
    
    def baboonTypeIdentifier: String = "ontology.api/:#InputKind"
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[InputKind]] = Lazy(InputKind_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[InputKind]] = cachedLazyInstance
    override def instance: BaboonBinCodec[InputKind] = LazyInstance.value
  }
}