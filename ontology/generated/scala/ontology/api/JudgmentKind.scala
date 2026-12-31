import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonEnum, LEDataInputStream, LEDataOutputStream, Lazy}

package ontology.api {
  sealed trait JudgmentKind
  
  object JudgmentKind extends BaboonEnum[JudgmentKind] {
    case object Accept extends JudgmentKind
    case object RequestCorrection extends JudgmentKind
    case object NeedEvidence extends JudgmentKind
    case object ReviseIntent extends JudgmentKind
    
    def parse(s: String): Option[JudgmentKind] = {
      s match {
        case "Accept" => Some(Accept)
        case "RequestCorrection" => Some(RequestCorrection)
        case "NeedEvidence" => Some(NeedEvidence)
        case "ReviseIntent" => Some(ReviseIntent)
        case _ => None
      }
    }
    
    def all: List[JudgmentKind] = List(
      Accept,
      RequestCorrection,
      NeedEvidence,
      ReviseIntent
    ) 
  }
  
  object JudgmentKind_JsonCodec extends BaboonJsonCodec.Base[JudgmentKind, BaboonJsonCodec[JudgmentKind]] {
    def encode(ctx: BaboonCodecContext, value: JudgmentKind): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.fromString(value.toString)
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, JudgmentKind] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asString match {
        case Some(str) =>
          JudgmentKind.parse(str.trim) match {
            case Some(result) => Right(result)
            case None => Left(new IllegalArgumentException(s"Cannot decode $wire to JudgmentKind: no matching value"))
          }
        case None => Left(new IllegalArgumentException(s"Cannot decode $wire to JudgmentKind: string expected"))
      }
    }
  
    def baboonDomainVersion: String = "0.1.0"
    
    def baboonDomainIdentifier: String = "ontology.api"
    
    def baboonTypeIdentifier: String = "ontology.api/:#JudgmentKind"
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[JudgmentKind]] = Lazy(JudgmentKind_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[JudgmentKind]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[JudgmentKind] = LazyInstance.value
  }
  
  
  object JudgmentKind_UEBACodec extends BaboonBinCodec.Base[JudgmentKind, BaboonBinCodec[JudgmentKind]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: JudgmentKind): Unit = {
      if (this ne LazyInstance.value) {
        LazyInstance.value.encode(ctx, writer, value)
        return
      }
      
      value match {
        case JudgmentKind.Accept => writer.writeByte(0)
        case JudgmentKind.RequestCorrection => writer.writeByte(1)
        case JudgmentKind.NeedEvidence => writer.writeByte(2)
        case JudgmentKind.ReviseIntent => writer.writeByte(3)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, JudgmentKind] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      val asByte = wire.readByte()
      
      asByte match {
        case 0 => Right(JudgmentKind.Accept)
        case 1 => Right(JudgmentKind.RequestCorrection)
        case 2 => Right(JudgmentKind.NeedEvidence)
        case 3 => Right(JudgmentKind.ReviseIntent)
        case _ => Left(new RuntimeException(s"Cannot decode {wire} to JudgmentKind: no matching value"))
      }
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = "0.1.0"
    
    def baboonDomainIdentifier: String = "ontology.api"
    
    def baboonTypeIdentifier: String = "ontology.api/:#JudgmentKind"
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[JudgmentKind]] = Lazy(JudgmentKind_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[JudgmentKind]] = cachedLazyInstance
    override def instance: BaboonBinCodec[JudgmentKind] = LazyInstance.value
  }
}